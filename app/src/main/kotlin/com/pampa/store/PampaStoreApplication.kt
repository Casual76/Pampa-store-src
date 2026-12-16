package com.pampa.store

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.work.Configuration
import com.pampa.store.account.PeoplePollWorker
import com.pampa.store.account.StoreAccountHost
import com.pampa.store.platform.StoreNotifyChannels
import com.pampa.store.watch.adb.LibAdbSession
import com.pampa.store.watch.adb.WatchAdbFailure
import com.pampa.store.watch.adb.WatchAdbInstaller
import com.pampa.store.watch.adb.WatchFailure
import com.pampa.store.watch.adb.watchDiscovery
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.host.backup.AccountHostOwner
import dev.antigravity.fluidengine.account.host.backup.StoreBackupJob
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyConfig
import dev.antigravity.fluidengine.people.PeopleClient
import dev.antigravity.fluidengine.people.PeopleWorkHost
import dev.antigravity.fluidengine.people.groups.PeopleGroups
import dev.antigravity.fluidengine.push.PampaPushHost
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.transfer.FluidTransferHost
import dev.antigravity.fluidengine.transfer.FluidTransfers
import dev.antigravity.fluidengine.transfer.LiveTransferNotifications
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Punto di ingresso del processo di Pampa Store.
 *
 * Implementa [Configuration.Provider] per garantire l'inizializzazione deterministica di
 * WorkManager anche quando il processo viene avviato in sottofondo (aggiornamenti periodici,
 * trasferimenti, backup, coda persone/chat).
 */
open class PampaStoreApplication :
    Application(),
    Configuration.Provider,
    FluidTransferHost,
    AccountHostOwner,
    PeopleWorkHost,
    PampaPushHost {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val watches by lazy { com.pampa.store.watch.PhoneWatches(this, appScope) }
    internal val watchInstaller by lazy {
        WatchAdbInstaller(appScope, watchDiscovery(this, appScope), factory = {
            if (Build.VERSION.SDK_INT < 31) throw WatchFailure(WatchAdbFailure.PhoneSdk)
            LibAdbSession()
        })
    }
    private val foregroundMutex = Mutex()
    @Volatile private var foregroundRequested = false
    private val _accountHostState = MutableStateFlow<StoreAccountHost?>(null)

    internal open val accountHost: StoreAccountHost by lazy { StoreAccountHost.create(this) }
    internal open val accountHostState: StateFlow<StoreAccountHost?> get() = _accountHostState.asStateFlow()
    val appLock: FluidAppLock by lazy { FluidAppLock(this) }

    internal fun ensureAccountHostAsync() {
        if (_accountHostState.value != null) return
        appScope.launch {
            _accountHostState.value = accountHost
        }
    }

    internal fun onForegroundResume() {
        foregroundRequested = true
        appScope.launch {
            foregroundMutex.withLock {
                val host = accountHost
                _accountHostState.value = host
                if (!foregroundRequested) {
                    host.people.foreground(false)
                    return@withLock
                }
                host.controller.resume()
                // Smistamento rimasto, scheda da pubblicare e canale aperto della casella: solo in primo piano.
                host.people.foreground(true)
            }
        }
    }

    /** Lo Store va in sottofondo: serializzato con [foregroundMutex], così uno stop prima dell'init non si perde (M2). */
    internal fun onForegroundStop() {
        foregroundRequested = false
        appScope.launch {
            foregroundMutex.withLock {
                if (foregroundRequested) return@withLock
                _accountHostState.value?.people?.foreground(false)
            }
        }
    }

    // ── PeopleWorkHost: il lavoro della coda in uscita, anche nel processo svegliato da WorkManager ─────────────────

    /**
     * Il cliente delle persone, già collegato al gestore della Chat (`PeopleChatMethods.attach`) quando l'host lo crea:
     * anche a freddo, la riconciliazione gira prima del primo svuotamento. `null` senza account o senza persona (R3).
     */
    override fun peopleClient(): PeopleClient? = accountHost.people.peopleClient()

    /** Il motore dei gruppi, solo con i gruppi accesi (mai in produzione, M-26). */
    override fun peopleGroups(): PeopleGroups? = accountHost.people.peopleGroups()

    // ── PampaPushHost: il campanello FCM, data-only e vuoto ─────────────────────────────────────────────────────────

    override suspend fun onBell(data: Map<String, String>) {
        val host = accountHost
        if (host.signedIn() == null) return
        val kind = data["k"]
        var completed = false
        try {
            when (kind) {
                null, BELL_MAIL -> host.people.ring(data)
                BELL_ACCOUNT -> host.controller.checkRevocationOrRefresh()
                BELL_SYNC_DATA, BELL_SYNC -> host.onSyncDataBell(data)
            }
            completed = true
        } catch (e: CancellationException) {
            // A6 · Campanello FCM interrotto dal timeout Android (~9 s): accoda recupero durevole anche con FCM attivo.
            enqueueBellRecovery(kind)
            throw e
        } catch (_: Exception) {
            enqueueBellRecovery(kind)
        } finally {
            if (!completed) {
                enqueueBellRecovery(kind)
            }
        }
    }

    /** Hook sovrascrivibile nelle prove per verificare il recupero durevole di un campanello FCM interrotto. */
    internal open fun enqueueBellRecovery(kind: String?) {
        runCatching { PeoplePollWorker.enqueueRecovery(this, kind) }
    }

    override suspend fun onPushToken(token: String) {
        accountHost.push.onNewToken(token)
    }

    override fun storeBackupJob(): StoreBackupJob = accountHost.storeBackupJob

    /**
     * F8.126b + F10.9 (Q-36) · Allo sblocco del telefono la classe consegna e la chiave madre si aprono: usa
     * `goAsync()` (M5) per completare l'eventuale retry di `refreshWorkKeys()` pendente e lo smistamento delle
     * persone entro il budget del ricevitore senza che il sistema interrompa il processo.
     */
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pending = runCatching { goAsync() }.getOrNull()
            appScope.launch {
                try {
                    val finished = withTimeoutOrNull(UNLOCK_DISPATCH_MS) {
                        runCatching { accountHost.onDeviceUnlocked() }
                        runCatching { accountHost.people.dispatchPending() }
                        true
                    } == true
                    if (!finished) enqueueBellRecovery(BELL_MAIL)
                } finally {
                    runCatching { pending?.finish() }
                }
            }
        }
    }

    /**
     * F10.9 (Q-36 punto 2a) · Quando un'app della tabella `AppPolicy` viene installata o aggiornata (anche fuori dallo
     * Store), ricava subito le chiavi di lavoro e invia `AccountProtocol.What.KEYS` così sigillo e backup partono
     * senza attendere il giro successivo.
     */
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            if (action == Intent.ACTION_PACKAGE_ADDED && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                return
            }
            val pkg = intent.data?.schemeSpecificPart?.takeIf(String::isNotBlank) ?: return
            val pending = runCatching { goAsync() }.getOrNull()
            appScope.launch {
                try {
                    withTimeoutOrNull(UNLOCK_DISPATCH_MS) {
                        runCatching { accountHost.onPolicyPackageChanged(pkg) }
                    }
                } finally {
                    runCatching { pending?.finish() }
                }
            }
        }
    }

    /** Fallback di [com.pampa.store.platform.PackageInstallResultReceiver] quando il processo si riavvia durante il prompt di Android. */
    internal fun onPackageInstallCompleted(
        packageName: String,
        pending: BroadcastReceiver.PendingResult? = null,
    ) {
        if (packageName.isBlank()) {
            runCatching { pending?.finish() }
            return
        }
        val job = appScope.launch {
            withTimeoutOrNull(UNLOCK_DISPATCH_MS) {
                runCatching { accountHost.onPolicyPackageChanged(packageName) }
            }
        }
        job.invokeOnCompletion { runCatching { pending?.finish() } }
    }

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(
            this,
            unlockReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_USER_UNLOCKED)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            // Le due azioni sono broadcast protetti: li manda solo il sistema. `NOT_EXPORTED` sotto Android 13
            // chiederebbe a ContextCompat un permesso dinamico da dichiarare, senza proteggere niente in più.
            ContextCompat.RECEIVER_EXPORTED,
        )
        ContextCompat.registerReceiver(
            this,
            packageReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            },
            // Azioni protette del PackageManager: consegnate solo dal sistema.
            ContextCompat.RECEIVER_EXPORTED,
        )
        FluidNotify.install(
            this,
            FluidNotifyConfig(
                channels = StoreNotifyChannels.all(this),
                smallIcon = R.drawable.ic_stat_update,
                launchActivity = MainActivity::class.java,
            ),
        )
    }

    override val fluidTransfers: FluidTransfers by lazy {
        val live = FluidNotify.get(this).liveUpdates
        FluidTransfers.open(
            context = this,
            notifications = LiveTransferNotifications(
                live = live,
                foreground = live::foreground,
                open = StoreDeepLinks.UPDATES,
            ),
        )
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    private companion object {
        const val BELL_MAIL = "posta"
        const val BELL_ACCOUNT = "account"
        const val BELL_SYNC_DATA = AccountProtocol.What.SYNC_DATA
        const val BELL_SYNC = "sync"
        const val UNLOCK_DISPATCH_MS = 8_000L
    }
}
