package com.pampa.store.account

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.pampa.store.BuildConfig
import com.pampa.store.PampaStoreApplication
import com.pampa.store.StoreBuildConfig
import com.pampa.store.data.StorePersistence
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.host.AccountChangedBroadcaster
import dev.antigravity.fluidengine.account.host.AccountHostProvider
import dev.antigravity.fluidengine.account.host.AccountProtocolHandler
import dev.antigravity.fluidengine.account.host.AccountSession
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.AppearanceStore
import dev.antigravity.fluidengine.account.host.CustodyService
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.account.host.PlacesConsent
import dev.antigravity.fluidengine.account.host.PlacesStore
import dev.antigravity.fluidengine.account.host.backup.BackupScheduler
import dev.antigravity.fluidengine.account.host.backup.ServerBackupDirectory
import dev.antigravity.fluidengine.account.host.backup.StoreBackupJob
import dev.antigravity.fluidengine.account.host.custody.AndroidKeystoreVault
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyLostException
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyring
import dev.antigravity.fluidengine.account.host.custody.CustodyVault
import dev.antigravity.fluidengine.account.host.custody.KeystoreCustodyVault
import dev.antigravity.fluidengine.account.host.custody.WorkKeyGrant
import dev.antigravity.fluidengine.account.host.server.AccountHttp
import dev.antigravity.fluidengine.account.host.server.AccountServerClient
import dev.antigravity.fluidengine.account.host.server.AndroidKeystoreDeviceKey
import dev.antigravity.fluidengine.account.host.server.DeviceKey
import dev.antigravity.fluidengine.account.host.server.DeviceProof
import dev.antigravity.fluidengine.account.host.server.SessionStore
import dev.antigravity.fluidengine.account.host.server.TokenCache
import dev.antigravity.fluidengine.account.host.server.UrlConnectionHttp
import dev.antigravity.fluidengine.account.host.sync.AppearanceSync
import dev.antigravity.fluidengine.account.host.sync.PlacesSync
import dev.antigravity.fluidengine.foundation.readOrAbsent
import dev.antigravity.fluidengine.people.OutboxScheduler
import dev.antigravity.fluidengine.people.client.PeopleHttp
import dev.antigravity.fluidengine.people.client.UrlPeopleHttp
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal enum class WorkKeysRefreshOutcome {
    Refreshed,
    UpToDate,
    Locked,
    NoCustody,
    KeyLost,
}

internal class StoreAccountHost private constructor(
    private val context: Context,
    private val root: File,
    http: AccountHttp,
    custodyVault: CustodyVault,
    placesVault: CustodyVault,
    chatGrantsVault: CustodyVault,
    private val deviceKey: DeviceKey,
    val policy: AppPolicy,
    private val notify: (List<String>) -> Unit,
    private val notifySyncData: (String) -> Boolean,
    private val scheduleBackup: (Boolean) -> Unit,
    val scope: CoroutineScope,
    peopleDeps: StorePeopleDeps?,
    fcm: StoreFcmConfig,
    pushBackend: StorePushBackend,
    pollScheduler: StorePollScheduler,
    private val installed: () -> Collection<String>?,
    private val storeVersionCode: Int,
) {
    private val baseUrl = StoreBuildConfig.resolveAccountBaseUrl(BuildConfig.ACCOUNT_BASE_URL)
    private val persistence = StorePersistence(context)
    private val _changes = MutableStateFlow(0)
    val changes = _changes.asStateFlow()
    private val tokens = TokenCache()
    private val stateMetaLock = Any()
    private val workKeysLock = Any()
    private val recoveryFlagFile = File(root, "recovery-flag")
    private val forgottenDoorsFile = File(root, "forgotten-doors.json")
    private val pendingWorkKeysFile = File(root, "pending-work-keys")
    private val workKeysStampFile = File(root, "work-keys-stamp")
    /** La data in cui il server cancella l'account: la dice solo quando si conferma, quindi la si tiene. */
    val deletionMark = AccountMark(File(root, "delete-after")) { signedIn()?.accountId }
    /** Dei dispositivi usciranno più tardi: quando, e il numero della richiesta. */
    val leaveMark = AccountMark(File(root, "devices-leaving")) { signedIn()?.accountId }
    /** Dei dispositivi sono usciti: il numero della chiave che avevano. Se è ancora quella, è da cambiare. */
    val keyMark = AccountMark(File(root, "key-change")) { signedIn()?.accountId }
    /** L'ultima conferma con la passkey: `dispositivo|momento`, sull'orologio che riparte all'accensione. */
    val proofMark = AccountMark(File(root, "last-proof")) { signedIn()?.accountId }
    val usedCode = UsedRecoveryCode(File(root, "recovery-used"), custodyVault, { signedIn()?.accountId }, { signedIn()?.deviceId })
    val redeemMark = RedeemAttemptMark(File(root, "redeem-attempt"), custodyVault)
    val ageGate = AgeGate(File(root, "age-gate"))
    val deviceName = DeviceName(File(root, "device-name"), proposedDeviceName(context))
    @Volatile private var cachedHasRecovery = false

    val keyring = CustodyKeyring(custodyVault, File(root, "custody"))
    val placesStore = PlacesStore(placesVault, File(root, "places"), policy, onChange = ::publish)
    val appearanceStore = AppearanceStore(File(root, "appearance"), onChange = ::publish)
    val placesConsent = PlacesConsent(placesStore, policy)
    val client = AccountServerClient(baseUrl, BuildConfig.VERSION_NAME, watchingRevocation(http))
    val session: AccountSession = AccountSession(
        client, baseUrl, SessionStore(custodyVault, File(root, "session")), deviceKey, tokens,
        keyring, policy, ::sessionChanged,
    )
    val custody = CustodyService(
        client, session, keyring, policy,
        accountId = { signedIn()?.accountId },
        installed = installed,
        deviceId = { signedIn()?.deviceId },
    )

    /**
     * Il campanello (`engine-push-fcm`) e il suo ripiego: acceso solo con qualcuno dentro, Firebase solo con le quattro
     * coordinate `BuildConfig.FCM_*`. Il gettone va al server con `PUT /v1/devices/{id}/push` (`{"token":"…"}`, o
     * `{"token":null}` all'uscita come verificato su `Pampa-account`).
     */
    val push = StorePushManager(fcm, pushBackend, pollScheduler, ::signedIn, { sessionUnreadable }) { deviceId, token ->
        api.change("PUT", "/v1/devices/${StoreAccountApi.segment(deviceId)}/push", buildJsonObject { put("token", token) })
    }

    private val peopleSync = StorePeopleSync(client, session, keyring, File(File(root, "people"), "sync-versions.json"))

    /** Persone, rubrica, Chat di Pampa Mail (M-20), gruppi (M-26, spenti) e sigilli (M-41, pronti per R36). */
    val people = StorePeople(
        context, root, custodyVault, chatGrantsVault, policy,
        peopleDeps ?: StorePeopleDeps(
            http = UrlPeopleHttp(baseUrl, peopleStoreVersion),
            socketUrl = socketUrlFor(baseUrl),
        ),
        scope, peopleStoreVersion,
        sessionState = { session.state.value },
        storeToken = { session.storeToken() },
        push = { push.state.value },
        peopleSync = peopleSync,
        currentRootEpoch = { runCatching { keyring.loadCustody()?.rootOfChain() ?: 0 }.getOrDefault(0) },
        onRevoked = { reason -> session.onRevoked(reason) },
        verifySession = { controller.checkRevocationOrRefresh() },
        deviceName = { deviceName.current.value },
    )

    // Il pacchetto Android della build identifica il dispositivo. Le chiavi, l'AAD e il token
    // delle raccolte dello Store usano il pacchetto canonico del contratto, anche in debug.
    private val placesSync = PlacesSync(placesStore, client, session, keyring, AppPolicy.STORE)
    val appearance = StoreAppearanceBridge(persistence, appearanceStore, AppearanceSync(client, session, appearanceStore))
    val backupDirectory = ServerBackupDirectory(session, client)
    val storeBackupJob = StoreBackupJob(
        session, client, keyring, { signedIn()?.accountId },
        content = {
            StoreBackupJob.storeContent(
                context, policy, BuildConfig.VERSION_NAME, persistence.preferences.first().sharedAppearance(),
            ).copy(app = AppPolicy.STORE)
        },
        stateDir = File(root, "backup"),
        storePackage = AppPolicy.STORE,
    )
    val api = StoreAccountApi(client, session, tokens::clear, apart = AccountServerClient(baseUrl, BuildConfig.VERSION_NAME, http))
    val controller = StoreAccountController(this, BuildConfig.GOOGLE_WEB_CLIENT_ID)
    val protocol = AccountProtocolHandler(
        session, custody, policy, placesStore, appearanceStore, backupDirectory, BuildConfig.VERSION_NAME,
        hasRecovery = { cachedHasRecovery }, people = people.providerMethods, chat = people.protocolChatMethods,
        // Mai `null`: per le altre app un campo che manca vuol dire aperto. Un disco che non risponde fa fallire la domanda, e
        // l'app resta a quello che sapeva; un «chiuso» le toglierebbe l'invito, e nessun avviso glielo ridarebbe.
        accountOpen = { runBlocking { withTimeoutOrNull(5_000) { persistence.accountOffered() } } ?: throw IOException("preferenze lente") },
    )

    private val migration = Mutex()
    private var placesMigrated = false
    private val placeSyncLock = Mutex()
    private val backupLock = Mutex()
    private val rereadLock = Any()

    init {
        session.restore()
        afterRestore()
        scope.launch { retryLater { people.completePendingPersonaResetIfNeeded() } }
        scope.launch { retryLater { appearance.initialize() } }
        scope.launch { retryLater { preparePlaces() } }
    }

    /** Quello che segue la lettura della sessione dal disco: all'avvio, e quando se ne legge una che prima non si leggeva. */
    private fun afterRestore() {
        // E-318 · Un elenco che non si legge vale «ci sono»: su questa risposta si cancella la persona.
        val sessionFilesPresent = !File(root, "session").surelyEmpty()
        // Prima le persone, poi gli avvisi: Mail che rilegge adesso deve già trovare il suo ingresso di prima.
        // R3 · La persona non nasce qui: si ricollega solo se già presente; se i file di sessione esistono ancora su
        // disco durante un restore fallito (A1), non si cancella nulla.
        people.onSession(session.state.value, restored = true, sessionFilesPresent = sessionFilesPresent)
        signedIn()?.let { rememberWho(it.accountId) }
        cachedHasRecovery = readPersistedRecoveryFlag(signedIn()?.accountId)
        controller.syncLocalFlags(
            hasCustody = keyring.hasCustody,
            hasRemoteExit = session.lastRemoteExit != 0L,
            hasRecovery = cachedHasRecovery,
            hasPendingCode = runCatching { custody.pendingRecoveryCode() != null }.getOrDefault(false),
            dataWaiting = usedCode.waitingFor(signedIn()?.accountId) && !keyring.hasCustody,
            persistedLeavingAt = persistedLeavingAt(),
        )
        if (signedIn() != null) {
            scheduleBackup(true)
            // Q-36 punto 2c/2b · Al primo avvio dopo update Store / cambio tabella AppPolicy (o con flag di attesa
            // rimasto dopo uno stato locked) ricava subito le chiavi di lavoro e avvisa le app con `keys`.
            if (keyring.hasCustody) refreshWorkKeysAndNotify(force = false)
        }
        syncPush()
    }

    /** E-318 · C'è un accesso ma adesso non si legge. Non è un'uscita: niente si cancella, si scollega o si spegne. */
    val sessionUnreadable: Boolean get() = session.state.value is HostSession.Unreadable

    /**
     * Riprova a leggere un accesso che non si leggeva: a ogni ritorno nello Store, allo sblocco, al campanello e quando lo chiede
     * la persona. Falso se ancora non si sa se qualcuno è dentro.
     */
    fun rereadSession(): Boolean = synchronized(rereadLock) {
        if (!sessionUnreadable) return true
        session.restore()
        if (sessionUnreadable) return false
        afterRestore()
        publish(listOf("state"))
        true
    }

    private fun watchingRevocation(http: AccountHttp) = AccountHttp { base, request ->
        val before = signedIn()
        val response = http.execute(base, request)
        if (before != null && response.status == 401 && request.path != AccountSession.REFRESH_PATH) {
            val error = response.json
            val after = signedIn()
            if (error?.text("error") == "session_revoked" &&
                after?.accountId == before.accountId && after.deviceId == before.deviceId
            ) {
                session.onRevoked(error.text("reason"))
            }
        }
        response
    }

    /** Identificatore stabile della chiave pubblica del dispositivo corrente (mai la privata). */
    fun deviceKeyId(): String = deviceKey.publicJwk.toString()

    /** Istante della disconnessione degli altri dispositivi salvato sul disco prima del profilo. */
    fun persistedLeavingAt(): Long? = leaveMark.read()?.substringBefore('|')?.toLongOrNull()

    /** Dice al server che la richiesta parte da questo dispositivo. Vale cinque minuti, per un indirizzo solo e con l'ora del server. */
    fun deviceProof(path: String, bound: String): String =
        DeviceProof.create(deviceKey, "POST", baseUrl.trimEnd('/') + path, bound, client.serverNow())

    fun signedIn(): HostSession.SignedIn? = session.state.value as? HostSession.SignedIn

    /**
     * Di chi è l'accesso di qui, anche quando non si legge: lo dice il segno del recupero, che sta in chiaro col numero dell'account
     * e se ne va solo uscendo. `null` se non si sa.
     */
    fun accountHere(): String? = signedIn()?.accountId
        ?: runCatching { readOrAbsent(recoveryFlagFile) }.getOrNull()?.decodeToString()?.substringBefore('|', "")?.trim()?.ifEmpty { null }

    /** Il segno nasce con l'ingresso, non col primo profilo arrivato: senza, [accountHere] non riconoscerebbe nessuno. */
    private fun rememberWho(accountId: String) = synchronized(stateMetaLock) {
        if (runCatching { !recoveryFlagFile.presentOrThrow() }.getOrDefault(false)) writePersistedRecoveryFlag(accountId, false)
    }

    fun updateHasRecovery(value: Boolean) {
        if (sessionUnreadable) return
        val accountId = signedIn()?.accountId
        val changed = synchronized(stateMetaLock) {
            val effective = accountId != null && value
            writePersistedRecoveryFlag(accountId, effective)
            val diff = cachedHasRecovery != effective
            cachedHasRecovery = effective
            diff
        }
        if (changed) publish(listOf("state"))
    }

    fun recordPendingDoorRemoval(accountId: String, pendingId: String, doorId: String) {
        synchronized(stateMetaLock) {
            val current = readPendingDoorRemovalsLocked(accountId).toMutableMap()
            current[pendingId] = doorId
            writePendingDoorRemovalsLocked(accountId, current)
        }
    }

    fun cancelPendingDoorRemoval(pendingId: String) {
        val accountId = signedIn()?.accountId ?: return
        synchronized(stateMetaLock) {
            val current = readPendingDoorRemovalsLocked(accountId).toMutableMap()
            if (current.remove(pendingId) != null) {
                writePendingDoorRemovalsLocked(accountId, current)
            }
        }
    }

    fun pendingDoorRemovals(accountId: String): Map<String, String> = synchronized(stateMetaLock) {
        readPendingDoorRemovalsLocked(accountId)
    }

    fun clearPendingDoorRemovals() {
        synchronized(stateMetaLock) {
            runCatching { forgottenDoorsFile.delete() }
        }
    }

    private fun readPersistedRecoveryFlag(accountId: String?): Boolean {
        if (accountId == null || !recoveryFlagFile.exists()) return false
        return runCatching {
            val parts = recoveryFlagFile.readText().trim().split('|', limit = 2)
            parts.size == 2 && parts[0] == accountId && parts[1] == "1"
        }.getOrDefault(false)
    }

    private fun writePersistedRecoveryFlag(accountId: String?, value: Boolean) {
        runCatching {
            if (accountId == null) {
                recoveryFlagFile.delete()
            } else {
                root.mkdirs()
                val tmp = File(root, "recovery-flag.tmp")
                tmp.writeText("$accountId|${if (value) "1" else "0"}")
                if (!tmp.renameTo(recoveryFlagFile)) {
                    recoveryFlagFile.writeText("$accountId|${if (value) "1" else "0"}")
                    tmp.delete()
                }
            }
        }
    }

    private fun readPendingDoorRemovalsLocked(accountId: String): Map<String, String> {
        if (!forgottenDoorsFile.exists()) return emptyMap()
        return runCatching {
            val obj = Json.parseToJsonElement(forgottenDoorsFile.readText()) as? JsonObject ?: return emptyMap()
            if (obj.text("accountId") != accountId) return emptyMap()
            val doors = obj.obj("doors") ?: return emptyMap()
            doors.mapNotNull { (pendingId, elem) ->
                val doorId = (elem as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
                pendingId to doorId
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun writePendingDoorRemovalsLocked(accountId: String, entries: Map<String, String>) {
        runCatching {
            if (entries.isEmpty()) {
                forgottenDoorsFile.delete()
                return
            }
            root.mkdirs()
            val payload = buildJsonObject {
                put("accountId", accountId)
                put("doors", buildJsonObject {
                    entries.forEach { (pendingId, doorId) -> put(pendingId, doorId) }
                })
            }.toString()
            val tmp = File(root, "forgotten-doors.json.tmp")
            tmp.writeText(payload)
            if (!tmp.renameTo(forgottenDoorsFile)) {
                forgottenDoorsFile.writeText(payload)
                tmp.delete()
            }
        }
    }

    suspend fun preparePlaces() = migration.withLock {
        if (!placesMigrated) {
            placesStore.migrateLegacy()
            placesMigrated = true
        }
    }

    suspend fun syncPlaces() = placeSyncLock.withLock {
        preparePlaces()
        placesSync.sync()
    }

    suspend fun runBackup() = backupLock.withLock { storeBackupJob.run() }

    fun syncAppearanceLater() {
        scope.launch { retryLater { appearance.synchronize() } }
    }

    fun workKeyGrants(): List<WorkKeyGrant> = policy.workKeyGrants(installed())

    /**
     * Se la chiave `MOTHER` del Keystore è andata persa mentre la cifratura non è mai partita (`!hasCustody` e
     * `e2e.enabled == false` sul server), ripulisce il solo `in-sospeso.bin` ormai illeggibile senza toccare la
     * cassaforte condivisa con `SessionStore`.
     */
    fun clearUnreadablePendingCustodyIfNoCustody() {
        synchronized(workKeysLock) {
            if (keyring.hasCustody) return
            val pendingFile = File(File(root, "custody"), "in-sospeso.bin")
            if (pendingFile.exists()) {
                runCatching { pendingFile.writeBytes(ByteArray(pendingFile.length().toInt().coerceAtLeast(0))) }
                runCatching { pendingFile.delete() }
            }
        }
    }

    val isPendingWorkKeysRefresh: Boolean
        get() = synchronized(workKeysLock) { pendingWorkKeysFile.exists() }

    /**
     * Q-36 punti 2–3 · Ricava le chiavi di lavoro dalla custodia (`CustodyService.refreshWorkKeys()`), gestisce
     * `false` (madre chiusa → persiste [pendingWorkKeysFile] per il retry allo sblocco) e `CustodyKeyLostException`
     * (porta da riaprire, mai crash in receiver/sottofondo). Se riesce, manda subito `AccountProtocol.What.KEYS`.
     */
    fun refreshWorkKeysAndNotify(
        force: Boolean = true,
        extraWhat: List<String> = emptyList(),
    ): WorkKeysRefreshOutcome {
        val outcome = synchronized(workKeysLock) {
            if (!keyring.hasCustody) {
                setPendingWorkKeysRefreshLocked(false)
                return@synchronized WorkKeysRefreshOutcome.NoCustody
            }
            val currentStamp = currentWorkKeysStamp()
            if (!force && !pendingWorkKeysFile.exists() && readWorkKeysStampLocked() == currentStamp) {
                return@synchronized WorkKeysRefreshOutcome.UpToDate
            }
            try {
                if (custody.refreshWorkKeys()) {
                    setPendingWorkKeysRefreshLocked(false)
                    writeWorkKeysStampLocked(currentStamp)
                    WorkKeysRefreshOutcome.Refreshed
                } else {
                    if (keyring.hasCustody) setPendingWorkKeysRefreshLocked(true)
                    WorkKeysRefreshOutcome.Locked
                }
            } catch (_: CustodyKeyLostException) {
                setPendingWorkKeysRefreshLocked(false)
                WorkKeysRefreshOutcome.KeyLost
            } catch (_: IOException) {
                if (keyring.hasCustody) setPendingWorkKeysRefreshLocked(true)
                WorkKeysRefreshOutcome.Locked
            } catch (_: Exception) {
                if (keyring.hasCustody) setPendingWorkKeysRefreshLocked(true)
                WorkKeysRefreshOutcome.Locked
            }
        }
        when (outcome) {
            WorkKeysRefreshOutcome.Refreshed -> {
                val what = (extraWhat + AccountProtocol.What.KEYS).distinct()
                publish(what)
            }
            WorkKeysRefreshOutcome.KeyLost -> {
                controller.markNeedsDoor()
                if (extraWhat.isNotEmpty()) publish(extraWhat)
            }
            WorkKeysRefreshOutcome.UpToDate, WorkKeysRefreshOutcome.Locked, WorkKeysRefreshOutcome.NoCustody -> {
                if (extraWhat.isNotEmpty()) publish(extraWhat)
            }
        }
        return outcome
    }

    private fun isStorePackage(pkg: String): Boolean =
        pkg == context.packageName ||
            pkg == AppPolicy.STORE ||
            AppPolicy.DEV_SUFFIXES.any { suffix -> pkg == AppPolicy.STORE + suffix }

    /** Q-36 punto 2a · App della tabella `AppPolicy` installata/aggiornata (da sistema o dallo Store). */
    fun onPolicyPackageChanged(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.takeIf(String::isNotEmpty) ?: return false
        if (isStorePackage(pkg)) return false
        if (policy.entryFor(pkg) == null) return false
        if (signedIn() == null || !keyring.hasCustody) return false
        refreshWorkKeysAndNotify(force = true)
        return true
    }

    /** Q-36 punto 2b · Sblocco del dispositivo (`ACTION_USER_PRESENT` / `ACTION_USER_UNLOCKED`). */
    fun onDeviceUnlocked() {
        rereadSession()
        if (signedIn() == null || !keyring.hasCustody) return
        refreshWorkKeysAndNotify(force = false)
    }

    /**
     * E-148 (FW-11) · Campanello FCM del relay per `sync.data`: valida rigorosamente che il pacchetto sia nella
     * tabella `AppPolicy` e abilitato allo scope `sync.data` (mai broadcast arbitrari o verso lo Store stesso),
     * poi invia `AccountChangedBroadcaster.notifySyncData(pkg)`.
     */
    fun onSyncDataBell(data: Map<String, String>): Boolean {
        if (signedIn() == null) return false
        val candidates = listOfNotNull(data["package"], data["app"], data["pkg"], data["p"])
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
        val pkg = candidates.singleOrNull() ?: return false
        if (isStorePackage(pkg)) return false
        if (!policy.allows(pkg, "sync", setOf("sync.data"))) return false
        if (policy.devBuild && pkg in policy.apps) {
            val targets = buildList {
                add(pkg)
                AppPolicy.DEV_SUFFIXES.forEach { suffix -> add(pkg + suffix) }
            }
            return targets.fold(false) { sent, target -> notifySyncData(target) || sent }
        }
        return notifySyncData(pkg)
    }

    private fun currentWorkKeysStamp(): String {
        fun formatGrants(grants: List<WorkKeyGrant>): String = grants
            .sortedBy(WorkKeyGrant::packageName)
            .joinToString(",") { g ->
                "${g.packageName}:${g.purposes.map { it.wire }.sorted().joinToString("+")}"
            }
        val account = signedIn()?.accountId.orEmpty()
        return "v1|$account|$storeVersionCode|${formatGrants(policy.workKeyGrants(null))}|${formatGrants(workKeyGrants())}"
    }

    private fun setPendingWorkKeysRefreshLocked(pending: Boolean) {
        runCatching {
            if (!pending) {
                pendingWorkKeysFile.delete()
            } else {
                root.mkdirs()
                val tmp = File(root, "pending-work-keys.tmp")
                tmp.writeText("1")
                if (!tmp.renameTo(pendingWorkKeysFile)) {
                    pendingWorkKeysFile.writeText("1")
                    tmp.delete()
                }
            }
        }
    }

    private fun readWorkKeysStampLocked(): String? {
        if (!workKeysStampFile.exists()) return null
        return runCatching { workKeysStampFile.readText().trim().takeIf(String::isNotEmpty) }.getOrNull()
    }

    private fun writeWorkKeysStampLocked(stamp: String) {
        runCatching {
            root.mkdirs()
            val tmp = File(root, "work-keys-stamp.tmp")
            tmp.writeText(stamp)
            if (!tmp.renameTo(workKeysStampFile)) {
                workKeysStampFile.writeText(stamp)
                tmp.delete()
            }
        }
    }

    fun custodyReady() {
        if (signedIn() != null) {
            scheduleBackup(true)
            scope.launch { retryLater { people.restoreFromServerIfPresent() } }
        }
        refreshWorkKeysAndNotify(force = true, extraWhat = listOf(AccountProtocol.What.STATE))
    }

    /** Rimuove il gettone FCM sul server (`PUT /v1/devices/{id}/push` con `{"token":null}`) prima dell'uscita volontaria. */
    suspend fun clearPushTokenBestEffort() {
        val current = signedIn() ?: return
        if (!push.enabled) return
        runCatching {
            api.change(
                "PUT",
                "/v1/devices/${StoreAccountApi.segment(current.deviceId)}/push",
                buildJsonObject { put("token", JsonNull) },
            )
        }
    }

    /** Il campanello d'accordo con la sessione di adesso (acceso dentro, spento fuori). */
    fun syncPush() {
        scope.launch { retryLater { push.sync() } }
    }

    fun appConnectionChanged(packageName: String) {
        tokens.forget(packageName)
        publish(listOf("state"))
    }

    private fun sessionChanged(what: List<String>) {
        if (sessionUnreadable) return publish(what)
        val current = signedIn()
        // Persone e Chat prima di avvisare le app: all'uscita la coda di Mail e la persona se ne vanno subito.
        people.onSession(session.state.value)
        syncPush()
        if (current == null) {
            synchronized(stateMetaLock) {
                cachedHasRecovery = false
                writePersistedRecoveryFlag(null, false)
                runCatching { forgottenDoorsFile.delete() }
            }
            synchronized(workKeysLock) {
                runCatching { pendingWorkKeysFile.delete() }
                runCatching { workKeysStampFile.delete() }
            }
            controller.clearRemoteState(hasRemoteExit = session.lastRemoteExit != 0L)
            if ("wiped" in what) placesStore.wipe()
            scheduleBackup(false)
        } else {
            rememberWho(current.accountId)
            val persisted = readPersistedRecoveryFlag(current.accountId)
            synchronized(stateMetaLock) {
                if (cachedHasRecovery != persisted) {
                    cachedHasRecovery = persisted
                }
            }
            controller.syncLocalFlags(
                hasCustody = keyring.hasCustody,
                hasRemoteExit = session.lastRemoteExit != 0L,
                hasRecovery = persisted,
                dataWaiting = usedCode.waitingFor(current.accountId) && !keyring.hasCustody,
                persistedLeavingAt = persistedLeavingAt(),
            )
            scheduleBackup(true)
        }
        publish(what)
    }

    private fun publish(what: List<String>) {
        _changes.update { it + 1 }
        notify(what)
    }

    private suspend fun retryLater(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Le pagine e il prossimo ON_RESUME riprovano quando il telefono o la rete sono disponibili.
        }
    }

    companion object {
        fun create(context: Context): StoreAccountHost {
            val app = context.applicationContext
            val broadcaster = AccountChangedBroadcaster(app)
            val policy = AppPolicy(devBuild = BuildConfig.DEBUG)
            return StoreAccountHost(
                app, File(app.noBackupFilesDir, "pampa-account"), UrlConnectionHttp,
                AndroidKeystoreVault(app, KeystoreCustodyVault.Config(aliasPrefix = "dev.pampa.account.custody")),
                AndroidKeystoreVault(app, KeystoreCustodyVault.Config(aliasPrefix = "dev.pampa.account.places")),
                // Il sì alla Chat ha la sua chiave: resta all'uscita (che distrugge la custodia) e a «Ricomincia».
                AndroidKeystoreVault(app, KeystoreCustodyVault.Config(aliasPrefix = StoreChatGrantsSeal.ALIAS_PREFIX)),
                AndroidKeystoreDeviceKey(app), policy, { broadcaster.send(it) }, { broadcaster.notifySyncData(it) },
                { if (it) BackupScheduler.schedule(app) else BackupScheduler.cancel(app) },
                CoroutineScope(SupervisorJob() + Dispatchers.IO),
                // M-26 · Produzione: i gruppi restano spenti (PeopleChatOptions(groups = false)), nessun flag remoto.
                peopleDeps = null,
                fcm = StoreFcmConfig.fromBuildConfig(),
                pushBackend = FirebasePushBackend(app),
                pollScheduler = WorkManagerPollScheduler(app),
                installed = { installedPolicyPackages(app, policy) },
                storeVersionCode = BuildConfig.VERSION_CODE,
            )
        }

        /** I pacchetti canonici di [policy] attualmente installati sul telefono (sempre compreso lo Store canonico). */
        internal fun installedPolicyPackages(context: Context, policy: AppPolicy): Set<String> {
            val pm = context.packageManager
            val found = linkedSetOf(AppPolicy.STORE)
            for (pkg in policy.apps.keys) {
                if (pkg == AppPolicy.STORE) continue
                val isInstalled = pm.isPackageInstalled(pkg) ||
                    (policy.devBuild && AppPolicy.DEV_SUFFIXES.any { suffix ->
                        pm.isPackageInstalled(pkg + suffix)
                    })
                if (isInstalled) found += pkg
            }
            return found
        }

        private fun PackageManager.isPackageInstalled(pkg: String): Boolean = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                getPackageInfo(pkg, 0)
            }
        }.isSuccess

        /** La versione dello Store per le buste (`minStore`): solo i numeri, senza `-debug`. */
        val peopleStoreVersion: String = BuildConfig.VERSION_NAME.substringBefore('-')

        /** Il canale aperto della casella: `wss://<server dell'account>/v1/casella/ws`. */
        fun socketUrlFor(baseUrl: String): String? = when {
            baseUrl.startsWith("https://") -> "wss://" + baseUrl.removePrefix("https://").trimEnd('/') + "/v1/casella/ws"
            else -> null
        }

        fun forTesting(
            context: Context,
            http: AccountHttp,
            custodyVault: CustodyVault,
            placesVault: CustodyVault,
            deviceKey: DeviceKey,
            root: File,
            policy: AppPolicy,
            notify: (List<String>) -> Unit = {},
            scheduleBackup: (Boolean) -> Unit = {},
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            /** La cassaforte del sì alla Chat: nelle prove una sua, distinta da custodia e luoghi come nello Store vero. */
            chatGrantsVault: CustodyVault,
            /** Le persone delle prove: di serie un trasporto che non va in rete (ogni chiamata è «senza rete»). */
            peopleDeps: StorePeopleDeps = StorePeopleDeps(
                http = PeopleHttp { throw IOException("nessuna rete nelle prove") },
                outbox = OutboxScheduler.None,
            ),
            fcm: StoreFcmConfig = StoreFcmConfig("", "", "", ""),
            pushBackend: StorePushBackend = object : StorePushBackend {
                override fun enable(config: StoreFcmConfig) = error("Firebase non si accende nelle prove senza un campanello finto")
                override suspend fun token(): String? = null
                override suspend fun disable() = Unit
            },
            pollScheduler: StorePollScheduler = object : StorePollScheduler {
                override fun schedule() = Unit
                override fun cancel() = Unit
            },
            notifySyncData: (String) -> Boolean = AccountChangedBroadcaster(context)::notifySyncData,
            installed: () -> Collection<String>? = { null },
            storeVersionCode: Int = BuildConfig.VERSION_CODE,
        ) = StoreAccountHost(
            context, root, http, custodyVault, placesVault, chatGrantsVault, deviceKey, policy, notify, notifySyncData,
            scheduleBackup, scope, peopleDeps, fcm, pushBackend, pollScheduler, installed, storeVersionCode,
        )
    }
}

open class StoreAccountHostProvider : AccountHostProvider() {
    override fun handler(): AccountProtocolHandler =
        (checkNotNull(context).applicationContext as PampaStoreApplication).accountHost.protocol
}
