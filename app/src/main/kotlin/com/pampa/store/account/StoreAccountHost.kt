package com.pampa.store.account

import android.content.Context
import com.pampa.store.BuildConfig
import com.pampa.store.PampaStoreApplication
import com.pampa.store.StoreBuildConfig
import com.pampa.store.data.StorePersistence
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
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyring
import dev.antigravity.fluidengine.account.host.custody.CustodyVault
import dev.antigravity.fluidengine.account.host.custody.KeystoreCustodyVault
import dev.antigravity.fluidengine.account.host.server.AccountHttp
import dev.antigravity.fluidengine.account.host.server.AccountServerClient
import dev.antigravity.fluidengine.account.host.server.AndroidKeystoreDeviceKey
import dev.antigravity.fluidengine.account.host.server.DeviceKey
import dev.antigravity.fluidengine.account.host.server.SessionStore
import dev.antigravity.fluidengine.account.host.server.TokenCache
import dev.antigravity.fluidengine.account.host.server.UrlConnectionHttp
import dev.antigravity.fluidengine.account.host.sync.AppearanceSync
import dev.antigravity.fluidengine.account.host.sync.PlacesSync
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class StoreAccountHost private constructor(
    private val context: Context,
    private val root: File,
    http: AccountHttp,
    custodyVault: CustodyVault,
    placesVault: CustodyVault,
    deviceKey: DeviceKey,
    val policy: AppPolicy,
    private val notify: (List<String>) -> Unit,
    private val scheduleBackup: (Boolean) -> Unit,
    val scope: CoroutineScope,
) {
    private val baseUrl = StoreBuildConfig.resolveAccountBaseUrl(BuildConfig.ACCOUNT_BASE_URL)
    private val persistence = StorePersistence(context)
    private val _changes = MutableStateFlow(0)
    val changes = _changes.asStateFlow()
    private val tokens = TokenCache()
    private val stateMetaLock = Any()
    private val recoveryFlagFile = File(root, "recovery-flag")
    private val forgottenDoorsFile = File(root, "forgotten-doors.json")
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
    val custody = CustodyService(client, session, keyring, policy, { signedIn()?.accountId }, deviceId = { signedIn()?.deviceId })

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
    val api = StoreAccountApi(client, session)
    val controller = StoreAccountController(this, BuildConfig.GOOGLE_WEB_CLIENT_ID)
    val protocol = AccountProtocolHandler(
        session, custody, policy, placesStore, appearanceStore, backupDirectory, BuildConfig.VERSION_NAME,
        hasRecovery = { cachedHasRecovery }, people = null, chat = null,
    )

    private val migration = Mutex()
    private var placesMigrated = false
    private val placeSyncLock = Mutex()
    private val backupLock = Mutex()

    init {
        session.restore()
        cachedHasRecovery = readPersistedRecoveryFlag(signedIn()?.accountId)
        controller.syncLocalFlags(
            hasCustody = keyring.hasCustody,
            hasRemoteExit = session.lastRemoteExit != 0L,
            hasRecovery = cachedHasRecovery,
        )
        if (signedIn() != null) scheduleBackup(true)
        scope.launch { retryLater { appearance.initialize() } }
        scope.launch { retryLater { preparePlaces() } }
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

    fun signedIn(): HostSession.SignedIn? = session.state.value as? HostSession.SignedIn

    fun updateHasRecovery(value: Boolean) {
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

    fun custodyReady() {
        if (signedIn() != null) scheduleBackup(true)
        publish(listOf("state"))
    }

    fun appConnectionChanged(packageName: String) {
        tokens.forget(packageName)
        publish(listOf("state"))
    }

    private fun sessionChanged(what: List<String>) {
        val current = signedIn()
        if (current == null) {
            synchronized(stateMetaLock) {
                cachedHasRecovery = false
                writePersistedRecoveryFlag(null, false)
                runCatching { forgottenDoorsFile.delete() }
            }
            controller.clearRemoteState(hasRemoteExit = session.lastRemoteExit != 0L)
            if ("wiped" in what) placesStore.wipe()
            scheduleBackup(false)
        } else {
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
            return StoreAccountHost(
                app, File(app.noBackupFilesDir, "pampa-account"), UrlConnectionHttp,
                AndroidKeystoreVault(app, KeystoreCustodyVault.Config(aliasPrefix = "dev.pampa.account.custody")),
                AndroidKeystoreVault(app, KeystoreCustodyVault.Config(aliasPrefix = "dev.pampa.account.places")),
                AndroidKeystoreDeviceKey(app), AppPolicy(devBuild = BuildConfig.DEBUG), { broadcaster.send(it) },
                { if (it) BackupScheduler.schedule(app) else BackupScheduler.cancel(app) },
                CoroutineScope(SupervisorJob() + Dispatchers.IO),
            )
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
        ) = StoreAccountHost(context, root, http, custodyVault, placesVault, deviceKey, policy, notify, scheduleBackup, scope)
    }
}

open class StoreAccountHostProvider : AccountHostProvider() {
    override fun handler(): AccountProtocolHandler =
        (checkNotNull(context).applicationContext as PampaStoreApplication).accountHost.protocol
}
