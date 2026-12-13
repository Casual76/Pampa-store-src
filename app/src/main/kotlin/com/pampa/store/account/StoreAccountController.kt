package com.pampa.store.account

import android.app.Activity
import android.os.Build
import androidx.annotation.StringRes
import com.pampa.store.BuildConfig
import com.pampa.store.R
import com.pampa.store.data.Channel
import com.pampa.store.data.StoreApp
import com.pampa.store.data.versionFor
import dev.antigravity.fluidengine.account.BackupInfo
import dev.antigravity.fluidengine.account.backup.PampaBackupFormat
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.TokenOutcome
import dev.antigravity.fluidengine.account.host.backup.StoreBackupJob
import dev.antigravity.fluidengine.account.host.custody.AppKeyPurpose
import dev.antigravity.fluidengine.account.host.custody.CustodyBehindException
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyLostException
import dev.antigravity.fluidengine.account.host.custody.CustodyLockedException
import dev.antigravity.fluidengine.account.host.custody.CustodyTamperedException
import dev.antigravity.fluidengine.account.host.custody.DoorSecret
import dev.antigravity.fluidengine.account.host.custody.EpochKind
import dev.antigravity.fluidengine.account.host.custody.KeyCustody
import dev.antigravity.fluidengine.account.host.custody.NeedsDoorException
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import dev.antigravity.fluidengine.account.host.custody.StorePrf
import dev.antigravity.fluidengine.account.host.TransferEndedException
import dev.antigravity.fluidengine.account.host.custody.TransferOffer
import dev.antigravity.fluidengine.account.host.custody.TransferQr
import dev.antigravity.fluidengine.account.host.server.AccountServerException
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.auth.AuthResult
import dev.antigravity.fluidengine.auth.FluidPasskeyResult
import dev.antigravity.fluidengine.auth.FluidPasskeys
import dev.antigravity.fluidengine.auth.FluidPasswords
import dev.antigravity.fluidengine.auth.FluidPrfInput
import dev.antigravity.fluidengine.auth.google.FluidGoogleSignIn
import dev.antigravity.fluidengine.auth.phrase
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.auth.FluidAuthLabels
import dev.antigravity.fluidengine.security.FluidAppLock
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class StoreAccountState(
    val profile: JsonObject? = null,
    val wait: SecurityWait? = null,
    val needsDoor: Boolean = false,
    val encryptionOffer: Boolean = false,
    val hasPendingCode: Boolean = false,
    val hasCustody: Boolean = false,
    val hasRemoteExit: Boolean = false,
    val persistedRecovery: Boolean = false,
    val tampered: Boolean = false,
    val busy: Boolean = false,
    val transferPolling: Boolean = false,
    val activeRecoveryCode: RecoveryCode? = null,
    @param:StringRes val notice: Int? = null,
    val credentialNotice: String? = null,
) {
    val hasRecovery: Boolean get() = profile?.obj("methods")?.let { it.flag("recovery") } ?: persistedRecovery
    val pending: List<SecurityWait> get() = (listOfNotNull(wait) + profile?.rows("pending").orEmpty().mapNotNull(SecurityWait::from))
        .distinctBy { it.id }

    override fun toString(): String =
        "StoreAccountState(hasCustody=$hasCustody, needsDoor=$needsDoor, tampered=$tampered, busy=$busy, transferPolling=$transferPolling, hasPendingCode=$hasPendingCode, hasActiveCode=${activeRecoveryCode != null})"
}

internal class StoreAccountInput(@param:StringRes val label: Int) : Exception()

/** M-26 § 3.8 punto 10 · Restano uscite dai gruppi da completare prima di eliminare l'account o fare «Ricomincia». */
internal class GroupsExitPendingException(val remaining: Int) : Exception()

internal interface AccountCredentials {
    suspend fun passkey(options: String, create: Boolean): FluidPasskeyResult
    suspend fun google(webClientId: String, nonce: String): String
    suspend fun saveRecovery(code: RecoveryCode)
}

internal class AndroidAccountCredentials(
    private val activity: Activity,
    private val appLock: FluidAppLock?,
) : AccountCredentials {
    override suspend fun passkey(options: String, create: Boolean) = withContext(Dispatchers.Main.immediate) {
        appLock?.allowLeaving()
        try {
            val result = if (create) FluidPasskeys.create(activity, options, prf = FluidPrfInput.PampaV1)
            else FluidPasskeys.get(activity, options, prf = FluidPrfInput.PampaV1)
            result.requireValue()
        } finally {
            appLock?.cancelLeaving()
        }
    }

    override suspend fun google(webClientId: String, nonce: String) = withContext(Dispatchers.Main.immediate) {
        appLock?.allowLeaving()
        try {
            FluidGoogleSignIn.idToken(activity, webClientId, nonce, returning = false).requireValue().idToken()
        } finally {
            appLock?.cancelLeaving()
        }
    }

    override suspend fun saveRecovery(code: RecoveryCode) = withContext(Dispatchers.Main.immediate) {
        appLock?.allowLeaving()
        try {
            FluidPasswords.save(activity, activity.getString(R.string.hub_recovery_code), code.display).requireValue()
        } finally {
            appLock?.cancelLeaving()
        }
    }

    private fun <T> AuthResult<T>.requireValue(): T {
        if (this is AuthResult.Ok) return value
        throw CredentialStopped(phrase(FluidAuthLabels.of(FluidLanguage.of(activity))))
    }
}

private class CredentialStopped(val label: String?) : Exception()
internal class TransferConfirmation(val qr: TransferQr, val deviceName: String?) {
    fun snapshotQr(): TransferQr = TransferQr(qr.transferId, qr.n.copyOf(), qr.s.copyOf())

    fun forget() {
        qr.s.fill(0)
        qr.n.fill(0)
    }
}

internal class StoreAccountController(
    private val host: StoreAccountHost,
    private val googleWebClientId: String,
    private val deviceName: String = Build.MODEL.orEmpty(),
    private val devicePackage: String = BuildConfig.APPLICATION_ID,
) {
    private val api get() = host.api
    private val session get() = host.session
    private val custody get() = host.custody
    private val operation = Mutex()
    private val transferPollLock = Mutex()
    private val _state = MutableStateFlow(StoreAccountState())
    val state = _state.asStateFlow()
    val googleEnabled: Boolean get() = googleWebClientId.isNotBlank()

    fun syncLocalFlags(
        hasCustody: Boolean,
        hasRemoteExit: Boolean,
        hasRecovery: Boolean,
        hasPendingCode: Boolean = _state.value.hasPendingCode,
    ) {
        _state.update {
            it.copy(
                hasCustody = hasCustody,
                hasRemoteExit = hasRemoteExit,
                persistedRecovery = hasRecovery,
                hasPendingCode = hasPendingCode,
            )
        }
    }

    fun markNeedsDoor() = needsDoor()

    fun clearRemoteState(hasRemoteExit: Boolean = _state.value.hasRemoteExit) {
        _state.value = StoreAccountState(
            busy = _state.value.busy,
            hasCustody = false,
            hasRemoteExit = hasRemoteExit,
        )
    }

    fun clearNotice() = _state.update { it.copy(notice = null, credentialNotice = null) }

    /** Le azioni della UI e il recupero al rientro non possono modificare la custodia in parallelo. */
    suspend fun <T> perform(block: suspend () -> T): T? {
        if (!operation.tryLock()) return null
        _state.update { it.copy(busy = true, notice = null, credentialNotice = null) }
        return try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: CredentialStopped) {
            _state.update { it.copy(credentialNotice = e.label) }
            null
        } catch (e: AccountServerException) {
            if (e.isWaiting || e.status == 202) {
                val wait = SecurityWait.from(e.body)
                _state.update { it.copy(wait = wait ?: it.wait, notice = if (wait == null) R.string.hub_waiting_generic else null) }
                updatePendingCode()
            } else {
                notice(serverNotice(e))
            }
            null
        } catch (_: CustodyTamperedException) {
            _state.update { it.copy(tampered = true, notice = R.string.hub_custody_tampered) }
            null
        } catch (_: CustodyBehindException) {
            needsDoor()
            null
        } catch (_: CustodyKeyLostException) {
            if (isServerE2eEnabled() || host.keyring.hasCustody) {
                needsDoor()
            } else {
                host.clearUnreadablePendingCustodyIfNoCustody()
                _state.update { it.copy(needsDoor = false, encryptionOffer = true, notice = R.string.hub_operation_failed) }
            }
            null
        } catch (_: CustodyLockedException) {
            notice(R.string.hub_backup_needs_keys)
            null
        } catch (_: TransferEndedException) {
            notice(R.string.hub_qr_ended)
            null
        } catch (_: IOException) {
            updatePendingCode()
            notice(R.string.hub_offline)
            null
        } catch (_: GroupsExitPendingException) {
            notice(R.string.people_groups_exit_pending)
            null
        } catch (e: StoreAccountInput) {
            notice(e.label)
            null
        } catch (_: Exception) {
            notice(R.string.hub_operation_failed)
            null
        } finally {
            _state.update { it.copy(busy = false) }
            operation.unlock()
        }
    }

    fun resume() {
        host.scope.launch { refreshNow() }
    }

    /**
     * Il rientro, aspettato fino in fondo: lo usano il campanello (`k = account`, revoca da remoto compresa) e il
     * controllo di ripiego, che hanno pochi secondi e vogliono sapere quando è finito.
     */
    suspend fun refreshNow() {
        if (host.signedIn() == null) {
            _state.update { it.copy(hasRemoteExit = session.lastRemoteExit != 0L, hasCustody = false) }
            return
        }
        host.syncAppearanceLater()
        host.syncPush()
        perform { refreshLocked() }
    }

    /**
     * Verifica revoca/stato garantita (A6): per campanelli `k = account` e chiusura WebSocket `4003` aspetta il lock
     * invece di saltare il controllo se il controller era momentaneamente occupato.
     */
    suspend fun checkRevocationOrRefresh() {
        if (host.signedIn() == null) {
            _state.update { it.copy(hasRemoteExit = session.lastRemoteExit != 0L, hasCustody = false) }
            return
        }
        operation.withLock {
            try {
                withContext(Dispatchers.IO) { refreshLocked() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: CustodyTamperedException) {
                _state.update { it.copy(tampered = true, notice = R.string.hub_custody_tampered) }
            } catch (_: CustodyBehindException) {
                needsDoor()
            } catch (_: CustodyKeyLostException) {
                needsDoor()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun refreshLocked() {
        host.preparePlaces()
        val hasLocalCustody = host.keyring.hasCustody
        _state.update { it.copy(hasCustody = hasLocalCustody, hasRemoteExit = false) }
        if (hasLocalCustody) host.refreshWorkKeysAndNotify(force = false)
        refreshProfile()
        // «I tuoi dispositivi» e `chat.hello` contano gli altri dispositivi: solo con la persona attiva.
        if (host.people.exists) runCatching { host.people.updateDevices(api.get("/v1/devices")) }
        if (host.keyring.hasCustody) {
            reconcilePendingForgottenDoors()
            val beforeEpoch = runCatching { host.keyring.loadCustody()?.current }.getOrNull()
            val caught = custody.catchUp()
            if (beforeEpoch == null || caught.current != beforeEpoch) {
                host.refreshWorkKeysAndNotify(force = true)
            }
            _state.update { it.copy(needsDoor = false, tampered = false, hasCustody = true) }
            host.syncPlaces()
            host.people.completePendingPersonaResetIfNeeded()
            if (!host.people.exists) {
                runCatching { host.people.restoreFromServerIfPresent() }
            } else {
                runCatching { host.people.syncCopies() }
            }
        }
    }

    suspend fun refreshProfile() {
        val account = host.signedIn() ?: return
        val profile = api.get("/v1/account")
        if (host.signedIn()?.deviceId != account.deviceId) return
        publishProfile(profile)
    }

    private fun publishProfile(profile: JsonObject) {
        profile.text("displayName")?.takeIf(String::isNotBlank)?.let { serverName ->
            runCatching { session.updateDisplayName(serverName) }
        }
        val hasLocalCustody = host.keyring.hasCustody
        val recovery = profile.obj("methods")?.flag("recovery") == true
        host.updateHasRecovery(recovery)
        _state.update {
            it.copy(
                profile = profile,
                hasCustody = hasLocalCustody,
                persistedRecovery = recovery,
                wait = it.wait?.takeIf { waiting -> waiting.executeAt > host.client.serverNow() },
                needsDoor = profile.obj("e2e")?.flag("enabled") == true && (!hasLocalCustody || it.needsDoor),
                encryptionOffer = profile.obj("e2e")?.flag("enabled") == false && !hasLocalCustody,
            )
        }
        updatePendingCode()
    }

    suspend fun rowData(path: String) = api.get(path)

    suspend fun register(name: String, ageConfirmed: Boolean, credentials: AccountCredentials) {
        val chosenName = name.trim().takeIf { it.isNotEmpty() && it.length <= 80 && ageConfirmed }
            ?: throw StoreAccountInput(R.string.hub_registration_required)
        val challenge = api.challenge("/v1/passkeys/register/options", buildJsonObject {
            put("displayName", chosenName)
            put("ageConfirmed", true)
        })
        val result = credentials.passkey(challenge.options, create = true)
        val prf = result.prfOutput()
        try {
            val response = api.publicPost("/v1/passkeys/register/verify", challenge.proof(result, device()))
            adopt(response, chosenName)
            _state.update { it.copy(encryptionOffer = true) }
            // Q-36 punto 1 · Avvio automatico E2E isolato: la registrazione già conclusa (adopt) e afterSignIn()
            // non devono fallire se rete o Keystore interrompono la cifratura; pendingRecoveryCode() resta salvo.
            val prfDoor = if (prf != null && result.authenticatorData.backedUp) {
                DoorSecret.prf(result.credentialId, prf, synced = true)
            } else {
                null
            }
            tryAutoStartEncryption(credentials, prfDoor = prfDoor)
            afterSignInBestEffort()
        } finally {
            prf?.fill(0)
        }
    }

    suspend fun login(credentials: AccountCredentials) {
        val challenge = api.challenge("/v1/passkeys/login/options")
        val result = credentials.passkey(challenge.options, create = false)
        val prf = result.prfOutput()
        try {
            val response = api.publicPost("/v1/passkeys/login/verify", challenge.proof(result, device()))
            adopt(response)
            afterSignInBestEffort()
            if (host.keyring.hasCustody) {
                custodyReady()
                return
            }
            if (_state.value.needsDoor) {
                if (prf != null) {
                    val door = DoorSecret.prf(result.credentialId, prf, result.authenticatorData.backedUp)
                    try {
                        if (response.flag("prfDoor") || custody.keysView().door(door.doorId) != null) {
                            api.strong(reauth(credentials)) { custody.openWithDoor(door) }
                            custodyReady()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: AccountServerException) {
                        if (e.isSessionRevoked) throw e
                        notice(serverNotice(e))
                    } catch (_: CustodyLockedException) {
                        notice(R.string.hub_backup_needs_keys)
                    } catch (_: IOException) {
                        notice(R.string.hub_offline)
                    } catch (_: Exception) {
                        notice(R.string.hub_operation_failed)
                    }
                }
            } else if (_state.value.encryptionOffer && host.signedIn()?.kind == SessionKind.FULL) {
                // Q-36 punto 1 · Account senza cifratura ancora avviata: avvia subito E2E all'ingresso in modo isolato.
                val prfDoor = if (prf != null && result.authenticatorData.backedUp) {
                    DoorSecret.prf(result.credentialId, prf, synced = true)
                } else {
                    null
                }
                tryAutoStartEncryption(credentials, prfDoor = prfDoor)
            }
        } finally {
            prf?.fill(0)
        }
    }

    suspend fun googleLogin(credentials: AccountCredentials) {
        adopt(api.publicPost("/v1/google/login", googleProof(credentials, includeDevice = true)))
        afterSignInBestEffort()
        // Q-36 punto 1 · Se l'account non ha ancora E2E attiva, avvia subito la cifratura con codice di recupero
        // in modo isolato; su dispositivo nuovo con E2E già attiva (`needsDoor = true`) preserva `openWithDoor` / QR.
        if (!host.keyring.hasCustody && !_state.value.needsDoor && _state.value.encryptionOffer && host.signedIn()?.kind == SessionKind.FULL) {
            tryAutoStartEncryption(credentials)
        }
    }

    suspend fun linkGoogle(credentials: AccountCredentials) {
        val wasRecovery = host.signedIn()?.kind == SessionKind.RECOVERY
        val proof = googleProof(credentials, includeDevice = false)
        api.change("POST", "/v1/google/link", proof, reauthenticate = reauth(credentials))
        promote(credentials)
        if (wasRecovery && !host.keyring.hasCustody && !_state.value.needsDoor) {
            tryAutoStartEncryption(credentials, checkServerNotStarted = true)
        }
        refreshProfileBestEffort()
    }

    suspend fun recoveryLogin(text: String) {
        val code = parsedRecovery(text)
        val response = api.publicPost("/v1/recovery/redeem", buildJsonObject {
            put("auth", code.auth)
            put("device", device())
        })
        adopt(JsonObject(response + ("kind" to kotlinx.serialization.json.JsonPrimitive(SessionKind.RECOVERY.wire))))
        if (custody.keysView().started) {
            custody.openWithDoor(DoorSecret.recovery(code))
            custodyReady()
        }
        afterSignIn()
    }

    suspend fun startEncryption(credentials: AccountCredentials): RecoveryCode {
        val pending = readPendingRecoveryCodeSafely()
        if (pending == null) {
            // Una registrazione PRF interrotta può aver già inviato l'epoca, anche senza un codice pendente.
            val resumedPrf = try {
                api.strong(reauth(credentials)) { custody.startEncryption(null) }
                true
            } catch (_: NeedsDoorException) {
                false
            }
            if (resumedPrf) {
                custodyReady()
                return createRecoveryCode(credentials)
            }
        }
        val code = pending ?: RecoveryCode.generate()
        api.strong(reauth(credentials)) { custody.startEncryption(code) }
        withContext(NonCancellable) {
            host.updateHasRecovery(true)
            _state.update { it.copy(activeRecoveryCode = code) }
            custodyReady()
        }
        return code
    }

    suspend fun createRecoveryCode(credentials: AccountCredentials): RecoveryCode {
        val pending = custody.pendingRecoveryCode()
        if (pending != null) {
            // Dopo un riavvio il codice può essere già attivo, ancora in attesa, o da ritrasmettere.
            refreshProfile()
            if (_state.value.pending.any { it.action?.startsWith("recovery.") == true } || runsCurrentRecoveryDoor(pending)) {
                _state.update { it.copy(activeRecoveryCode = pending) }
                return pending
            }
        }
        return api.strong(reauth(credentials), custody::createRecoveryCode).also { code ->
            withContext(NonCancellable) {
                host.updateHasRecovery(true)
                _state.update { it.copy(activeRecoveryCode = code) }
                updatePendingCode()
            }
        }
    }

    private suspend fun runsCurrentRecoveryDoor(code: RecoveryCode): Boolean {
        val account = host.signedIn() ?: return false
        val view = custody.keysView()
        if (!view.started) return _state.value.profile?.obj("methods")?.flag("recovery") == true
        return runCatching { KeyCustody.openWithDoor(account.accountId, view, DoorSecret.recovery(code)) }.isSuccess
    }

    suspend fun recoveryCodeSeen() {
        withContext(NonCancellable) {
            custody.recoveryCodeSeen()
            _state.update { it.copy(activeRecoveryCode = null) }
            updatePendingCode()
        }
    }

    suspend fun addPasskey(name: String?, credentials: AccountCredentials) {
        val wasRecovery = host.signedIn()?.kind == SessionKind.RECOVERY
        val prove = reauth(credentials)
        val challenge = api.challenge("/v1/passkeys/add/options", authenticated = true, reauthenticate = prove)
        val result = credentials.passkey(challenge.options, create = true)
        val output = result.prfOutput()
        try {
            api.change("POST", "/v1/passkeys/add/verify", challenge.proof(result, name = name), reauthenticate = prove)
            promote(credentials)
            if (host.keyring.hasCustody && output != null) {
                api.strong(prove) { custody.addPrfDoor(result.credentialId, output, result.authenticatorData.backedUp) }
            } else if (wasRecovery && !host.keyring.hasCustody && !_state.value.needsDoor) {
                val prfDoor = if (output != null && result.authenticatorData.backedUp) {
                    DoorSecret.prf(result.credentialId, output, synced = true)
                } else {
                    null
                }
                tryAutoStartEncryption(
                    credentials = credentials,
                    prfDoor = prfDoor,
                    reauthProof = prove,
                    checkServerNotStarted = true,
                )
            }
            refreshProfileBestEffort()
        } finally {
            output?.fill(0)
        }
    }

    suspend fun openWithPasskey(credentials: AccountCredentials) {
        openWithPasskey(reauthenticate(credentials), credentials)
    }

    private suspend fun openWithPasskey(result: FluidPasskeyResult, credentials: AccountCredentials) {
        val prf = result.prfOutput() ?: throw StoreAccountInput(R.string.hub_passkey_no_door)
        try {
            val door = DoorSecret.prf(result.credentialId, prf, result.authenticatorData.backedUp)
            api.strong(reauth(credentials)) { custody.openWithDoor(door) }
            custodyReady()
        } finally {
            prf.fill(0)
        }
    }

    suspend fun openWithRecovery(text: String, credentials: AccountCredentials) {
        val door = DoorSecret.recovery(parsedRecovery(text))
        api.strong(reauth(credentials)) { custody.openWithDoor(door) }
        custodyReady()
    }

    suspend fun updateDisplayName(name: String, credentials: AccountCredentials) {
        val trimmed = name.trim().takeIf { it.isNotEmpty() && it.length <= 80 }
            ?: throw StoreAccountInput(R.string.hub_display_name_invalid)
        change("PATCH", "/v1/account", credentials, buildJsonObject { put("displayName", trimmed) })
        withContext(NonCancellable) {
            session.updateDisplayName(trimmed)
            runCatching { refreshProfile() }
        }
    }

    suspend fun change(
        method: String,
        path: String,
        credentials: AccountCredentials,
        body: JsonObject? = if (method == "DELETE") null else StoreAccountApi.Empty,
        strong: Boolean = false,
        idempotent: Boolean = true,
    ): JsonObject {
        return api.change(method, path, body, idempotent, if (strong) reauth(credentials) else null)
    }

    suspend fun removeDoor(path: String, doorId: String, credentials: AccountCredentials) {
        val account = host.signedIn() ?: throw StoreAccountInput(R.string.hub_signin_required)
        try {
            change("DELETE", path, credentials, strong = true)
        } catch (e: AccountServerException) {
            if (e.isWaiting || e.status == 202) {
                withContext(NonCancellable) {
                    SecurityWait.from(e.body)?.let { wait ->
                        host.recordPendingDoorRemoval(account.accountId, wait.id, doorId)
                    }
                }
            }
            throw e
        }
        withContext(NonCancellable) {
            runCatching { host.keyring.loadCustody() }.getOrNull()?.let { mine ->
                mine.forgetDoor(doorId)
                host.keyring.saveCustody(mine, host.workKeyGrants())
            }
            if (doorId == DoorSecret.RECOVERY_DOOR) host.updateHasRecovery(false)
            runCatching { refreshProfile() }
        }
    }

    private suspend fun reconcilePendingForgottenDoors() {
        val account = host.signedIn() ?: return
        val pending = host.pendingDoorRemovals(account.accountId)
        if (pending.isEmpty() || !host.keyring.hasCustody) return
        val view = custody.keysView()
        val disappeared = pending.filterValues { doorId -> view.door(doorId) == null }
        if (disappeared.isEmpty()) return
        withContext(NonCancellable) {
            runCatching { host.keyring.loadCustody() }.getOrNull()?.let { mine ->
                disappeared.values.forEach { mine.forgetDoor(it) }
                host.keyring.saveCustody(mine, host.workKeyGrants())
            }
            disappeared.keys.forEach { host.cancelPendingDoorRemoval(it) }
            if (DoorSecret.RECOVERY_DOOR in disappeared.values) host.updateHasRecovery(false)
        }
    }

    suspend fun cancelPending(wait: SecurityWait, credentials: AccountCredentials) {
        change("DELETE", "/v1/pending/${StoreAccountApi.segment(wait.id)}", credentials, strong = true, idempotent = false)
        withContext(NonCancellable) {
            host.cancelPendingDoorRemoval(wait.id)
            _state.update { if (it.wait?.id == wait.id) it.copy(wait = null) else it }
            if (wait.action?.startsWith("recovery.") == true) {
                custody.recoveryCodeSeen()
                _state.update { it.copy(activeRecoveryCode = null) }
            }
            runCatching { refreshProfile() }
        }
    }

    suspend fun rotateLost(credentials: AccountCredentials) {
        api.strong(reauth(credentials)) { custody.rotate(EpochKind.LOST) }
        custodyReady()
    }

    /**
     * «Ricomincia» (`b/chiavi.md` § 5): funziona anche da `needsDoor` senza custodia precedente.
     * - Se la riautenticazione produce una passkey sincronizzata con PRF, resetta subito sulla porta
     *   `prf:<credId>` (valida anche senza `recovery_codes` sul server) e restituisce `null`.
     * - Altrimenti genera un nuovo codice di recupero (porta `recovery`, che richiede `recovery_codes`
     *   già presente sul server in base a `assertDoorOwners`), esegue `POST /v1/keys/reset` con il
     *   payload esatto `{ confirm, epoch, doors }`, poi aggiorna `auth` + porta tramite `POST /v1/recovery`
     *   e restituisce il codice da mostrare sotto `FLAG_SECURE`.
     */
    suspend fun reset(credentials: AccountCredentials, forceGroupsExit: Boolean = false): RecoveryCode? {
        val account = host.signedIn() ?: throw StoreAccountInput(R.string.hub_signin_required)
        val view = custody.keysView()
        if (!view.started) return startEncryption(credentials)
        val startGen = host.people.currentConsentSession()?.first
        val reauthPasskey = reauthenticate(credentials)
        val prf = reauthPasskey.prfOutput()
        var prfCopy: ByteArray? = null
        try {
            val syncedPrfDoor = try {
                if (prf != null && reauthPasskey.authenticatorData.backedUp) {
                    prfCopy = prf.copyOf()
                    DoorSecret.prf(reauthPasskey.credentialId, prf, synced = true)
                } else {
                    null
                }
            } finally {
                prf?.fill(0)
            }
            val reauthHook = reauth(credentials)
            // Prima di uscire dai gruppi o toccare `CustodyService.reset` (che persiste `CustodyPending` prima
            // della rete), nel ramo codice verifichiamo `methods.recovery = true` sul server: evita sia di uscire
            // inutilmente dai gruppi sia di incastrare un 409 `no_recovery_code` nel pending di custodia.
            if (syncedPrfDoor == null) {
                val profile = api.get("/v1/account")
                publishProfile(profile)
                if (profile.obj("methods")?.flag("recovery") != true) {
                    throw StoreAccountInput(R.string.hub_reset_needs_door_or_recovery)
                }
            }
            // M-26 § 3.8 punto 10 · Prima di «Ricomincia» lo Store esce dai gruppi; se ne restano chiede conferma (M3).
            val remaining = host.people.leaveGroupsBeforeExit()
            if (remaining != 0 && !forceGroupsExit) throw GroupsExitPendingException(remaining)
            // N1 · Se resta solo un vecchio codice già inviato e non ancora confermato visto, lo chiude senza
            // toccare eventuali richieste pendenti (`isReset()` resta intatto).
            custody.recoveryCodeSeen()
            val localRootEpoch = runCatching { host.keyring.loadCustody()?.rootOfChain() ?: 0 }.getOrDefault(0)
            val epochBeforeReset = if (localRootEpoch > 0) localRootEpoch else view.epoch
            if (syncedPrfDoor != null) {
                // Scrive il segno PRIMA di `custody.reset` con `epochBeforeReset`: elimina la finestra di crash fra
                // `keyring.saveCustody` dentro `CustodyService.reset` e `personaAfterReset` (A4).
                host.people.markPendingPersonaReset(account.accountId, epochBeforeReset, account.displayName)
                val nextCustody = api.strong(reauthHook) { custody.reset(listOf(syncedPrfDoor)) }
                withContext(NonCancellable) {
                    try {
                        host.clearPendingDoorRemovals()
                        host.people.personaAfterReset(account.displayName, expectedGen = startGen)
                        runCatching { api.strong(reauthHook) { custody.ensureDeviceDoor(nextCustody) } }
                        // Se `custody.reset` ha ripreso un reset pendente nato nel ramo codice, le `doors` passate
                        // vengono ignorate dal pending: verifichiamo che la passkey PRF sia presente e la aggiungiamo.
                        val copied = prfCopy
                        if (copied != null && runCatching { custody.keysView().door(syncedPrfDoor.doorId) == null }.getOrDefault(true)) {
                            api.strong(reauthHook) { custody.addPrfDoor(reauthPasskey.credentialId, copied, synced = true) }
                        }
                    } finally {
                        custodyReady()
                    }
                }
                return null
            }
            val bootstrapCode = RecoveryCode.generate()
            host.people.markPendingPersonaReset(account.accountId, epochBeforeReset, account.displayName)
            val nextCustody = api.strong(reauthHook) { custody.reset(listOf(DoorSecret.recovery(bootstrapCode))) }
            return withContext(NonCancellable) {
                host.clearPendingDoorRemovals()
                // A4 · Nuova persona e `personaChanged()` prima delle operazioni secondarie fallibili (`POST /v1/recovery`).
                host.people.personaAfterReset(account.displayName, expectedGen = startGen)
                runCatching { api.strong(reauthHook) { custody.ensureDeviceDoor(nextCustody) } }
                val finalCode = try {
                    api.strong(reauthHook) { custody.createRecoveryCode() }
                } catch (e: AccountServerException) {
                    // Se il dispositivo è nuovo o di recupero, /v1/recovery risponde 202 waiting:
                    // `createRecoveryCode()` ha già salvato il codice in `pendingRecoveryCode()`.
                    if (e.isWaiting || e.status == 202) {
                        val waiting = SecurityWait.from(e.body)
                        val pendingCode = custody.pendingRecoveryCode()
                        host.updateHasRecovery(true)
                        _state.update {
                            it.copy(
                                activeRecoveryCode = pendingCode ?: it.activeRecoveryCode,
                                wait = waiting ?: it.wait,
                            )
                        }
                        custodyReady()
                        return@withContext pendingCode
                    }
                    host.updateHasRecovery(false)
                    custodyReady()
                    throw StoreAccountInput(R.string.hub_reset_recovery_followup)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    val savedPending = custody.pendingRecoveryCode()
                    if (savedPending != null) {
                        _state.update { it.copy(activeRecoveryCode = savedPending) }
                    } else {
                        host.updateHasRecovery(false)
                    }
                    custodyReady()
                    throw StoreAccountInput(R.string.hub_reset_recovery_followup)
                }
                host.updateHasRecovery(true)
                _state.update { it.copy(activeRecoveryCode = finalCode) }
                custodyReady()
                finalCode
            }
        } finally {
            prfCopy?.fill(0)
        }
    }

    suspend fun signOut() {
        // B1 · Prima dell'uscita volontaria sincronizziamo le copie cifrate `K_com(persona)` / `K_com(rubrica)` e
        // ripuliamo il token FCM lato server (`{"token":null}`).
        withTimeoutOrNull(3_000L) { runCatching { host.people.syncCopies() } }
        withTimeoutOrNull(2_000L) { host.clearPushTokenBestEffort() }
        session.signOut()
    }

    /**
     * «Elimina l'account»: prima lo Store esce dai gruppi (M-26 § 3.8 punto 10); se restano uscite pendenti e
     * [forceGroupsExit] è `false`, solleva [GroupsExitPendingException] così la UI chiede «Aspetta» o «Elimina lo stesso».
     */
    suspend fun deleteAccount(credentials: AccountCredentials, forceGroupsExit: Boolean = false) {
        val remaining = host.people.leaveGroupsBeforeExit()
        if (remaining != 0 && !forceGroupsExit) throw GroupsExitPendingException(remaining)
        change("DELETE", "/v1/account", credentials, strong = true)
        refreshProfile()
    }

    suspend fun revokeDevice(deviceId: String, credentials: AccountCredentials) {
        if (host.signedIn()?.deviceId == deviceId) {
            session.signOut()
            return
        }
        change("DELETE", "/v1/devices/${StoreAccountApi.segment(deviceId)}", credentials, strong = true)
    }

    suspend fun beginTransfer(): TransferOffer = custody.beginTransfer()

    suspend fun awaitTransfer(offer: TransferOffer) {
        try {
            while (true) {
                val received = try {
                    custody.pollTransfer(offer)
                } catch (_: IOException) {
                    null
                } catch (e: AccountServerException) {
                    if (e.status == 404 || e.status == 410) throw TransferEndedException(offer.transferId, "expired")
                    if (e.status < 500) throw e
                    null
                }
                if (received != null) {
                    custodyReady()
                    return
                }
                delay(2_500)
            }
        } finally {
            offer.forget()
        }
    }

    /**
     * Attesa del passaggio QR senza tenere bloccato il mutex globale `operation` (e quindi l'intero
     * Hub) per 10 minuti: il mutex si prende solo durante il singolo controllo di rete/custodia.
     */
    suspend fun pollTransferSession(offer: TransferOffer): Boolean {
        if (!transferPollLock.tryLock()) return false
        _state.update { it.copy(transferPolling = true, notice = null, credentialNotice = null) }
        return try {
            withContext(Dispatchers.IO) {
                while (true) {
                    val received = operation.withLock {
                        try {
                            custody.pollTransfer(offer)
                        } catch (_: IOException) {
                            null
                        } catch (e: AccountServerException) {
                            if (e.status == 404 || e.status == 410) throw TransferEndedException(offer.transferId, "expired")
                            if (e.status < 500) throw e
                            null
                        }
                    }
                    if (received != null) {
                        custodyReady()
                        return@withContext true
                    }
                    delay(2_500)
                }
                @Suppress("UNREACHABLE_CODE")
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: CustodyTamperedException) {
            _state.update { it.copy(tampered = true, notice = R.string.hub_custody_tampered) }
            false
        } catch (_: TransferEndedException) {
            notice(R.string.hub_qr_ended)
            false
        } catch (e: AccountServerException) {
            notice(when (e.code) {
                "session_revoked" -> R.string.hub_remote_exit
                "store_outdated" -> R.string.hub_update_required
                "rate_limited" -> R.string.hub_try_later
                else -> if (e.status >= 500) R.string.hub_offline else R.string.hub_operation_failed
            })
            false
        } catch (_: Exception) {
            notice(R.string.hub_operation_failed)
            false
        } finally {
            offer.forget()
            _state.update { it.copy(transferPolling = false) }
            transferPollLock.unlock()
        }
    }

    suspend fun inspectTransfer(text: String): TransferConfirmation {
        val qr = TransferQr.parse(text) ?: throw StoreAccountInput(R.string.hub_qr_invalid)
        val confirmation = TransferConfirmation(qr, null)
        return try {
            TransferConfirmation(qr, custody.transferInfo(qr).text("deviceName"))
        } catch (e: Exception) {
            confirmation.forget()
            throw e
        }
    }

    suspend fun confirmTransfer(transfer: TransferConfirmation, credentials: AccountCredentials) {
        val copy = transfer.snapshotQr()
        try {
            api.strong(reauth(credentials)) { custody.confirmTransfer(copy) }
        } finally {
            copy.n.fill(0)
            copy.s.fill(0)
        }
    }

    suspend fun refuseTransfer(transfer: TransferConfirmation): String {
        val copy = transfer.snapshotQr()
        return try {
            custody.refuseTransfer(copy)
        } finally {
            copy.n.fill(0)
            copy.s.fill(0)
        }
    }

    suspend fun lastBackup(): BackupInfo? = listStoreBackups(backupToken()).maxByOrNull(BackupInfo::n)

    private suspend fun listStoreBackups(token: String): List<BackupInfo> =
        StoreBackupJob.list(host.client, token).filter { it.first == AppPolicy.STORE }.map { it.second }

    private suspend fun backupToken(): String = when (val result = session.appToken(AppPolicy.STORE, "sync", setOf("sync.backup"))) {
        is TokenOutcome.Ok -> result.token
        TokenOutcome.Offline -> throw IOException()
        else -> throw StoreAccountInput(R.string.hub_backup_unavailable)
    }

    suspend fun restorePackages(): Set<String>? {
        val signedIn = host.signedIn() ?: throw StoreAccountInput(R.string.hub_signin_required)
        val keys = host.keyring.workKeys(AppPolicy.STORE, AppKeyPurpose.BACKUP)
            ?: throw StoreAccountInput(R.string.hub_backup_needs_keys)
        val token = backupToken()
        val latest = listStoreBackups(token).maxByOrNull(BackupInfo::n) ?: return null
        val blob = host.client.download("/v1/backups/${latest.n}", token)
        val backup = PampaBackupFormat.open(blob, keys.keys::get, signedIn.accountId, AppPolicy.STORE, latest.n)
        if (host.signedIn()?.deviceId != signedIn.deviceId) return null
        val apps = Json.parseToJsonElement(checkNotNull(backup.file("apps.json")).bytes.decodeToString()) as JsonArray
        return apps.filterIsInstance<JsonObject>().mapNotNull { it.text("package") }
            .filter { it != AppPolicy.STORE && host.policy.entryFor(it) != null }.toSet()
    }

    private suspend fun afterSignIn() {
        if (_state.value.profile == null) refreshProfile()
    }

    private suspend fun afterSignInBestEffort() {
        try {
            afterSignIn()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AccountServerException) {
            if (e.isSessionRevoked) throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun refreshProfileBestEffort() {
        try {
            refreshProfile()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AccountServerException) {
            if (e.isSessionRevoked) throw e
        } catch (_: Exception) {
        }
    }

    private fun isServerE2eEnabled(): Boolean =
        _state.value.profile?.obj("e2e")?.flag("enabled") == true

    private suspend fun readPendingRecoveryCodeSafely(): RecoveryCode? = try {
        custody.pendingRecoveryCode()
    } catch (e: CustodyKeyLostException) {
        val serverStarted = runCatching { custody.keysView().started }.getOrDefault(isServerE2eEnabled())
        if (!host.keyring.hasCustody && !serverStarted) {
            host.clearUnreadablePendingCustodyIfNoCustody()
            null
        } else {
            throw e
        }
    }

    /**
     * Q-36 punto 1 · Avvio automatico E2E nei flussi di ingresso e promozione: gli errori di rete, attesa 202 o
     * custodia bloccata/persa non annullano mai un `adopt()`/`promote()` già riuscito e non impostano mai
     * `needsDoor = true` quando `e2e.enabled == false`.
     */
    private suspend fun tryAutoStartEncryption(
        credentials: AccountCredentials,
        prfDoor: DoorSecret? = null,
        reauthProof: suspend () -> Unit = reauth(credentials),
        checkServerNotStarted: Boolean = false,
    ) {
        try {
            if (checkServerNotStarted && custody.keysView().started) return
            val hasPending = readPendingRecoveryCodeSafely() != null
            if (!hasPending && prfDoor != null) {
                api.strong(reauthProof) { custody.startEncryption(null, listOf(prfDoor)) }
                custodyReady()
            } else {
                startEncryption(credentials)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AccountServerException) {
            if (e.isSessionRevoked) throw e
            if (e.isWaiting || e.status == 202) {
                val wait = SecurityWait.from(e.body)
                _state.update {
                    it.copy(
                        wait = wait ?: it.wait,
                        notice = if (wait == null) R.string.hub_waiting_generic else null,
                    )
                }
            } else {
                notice(serverNotice(e))
            }
            finishAutoStartFailure()
        } catch (_: CustodyTamperedException) {
            _state.update { it.copy(tampered = true, notice = R.string.hub_custody_tampered) }
            finishAutoStartFailure()
        } catch (_: CustodyBehindException) {
            if (isServerE2eEnabled()) needsDoor() else notice(R.string.hub_operation_failed)
            finishAutoStartFailure()
        } catch (_: CustodyKeyLostException) {
            if (isServerE2eEnabled()) {
                needsDoor()
            } else {
                host.clearUnreadablePendingCustodyIfNoCustody()
                notice(R.string.hub_operation_failed)
            }
            finishAutoStartFailure()
        } catch (_: CustodyLockedException) {
            notice(R.string.hub_backup_needs_keys)
            finishAutoStartFailure()
        } catch (_: CredentialStopped) {
            finishAutoStartFailure()
        } catch (_: IOException) {
            notice(R.string.hub_offline)
            finishAutoStartFailure()
        } catch (_: Exception) {
            notice(R.string.hub_operation_failed)
            finishAutoStartFailure()
        }
    }

    private fun finishAutoStartFailure() {
        val hasCustodyNow = host.keyring.hasCustody
        val e2eStartedOnServer = isServerE2eEnabled()
        _state.update {
            it.copy(
                hasCustody = hasCustodyNow,
                needsDoor = if (e2eStartedOnServer) it.needsDoor else false,
                encryptionOffer = !hasCustodyNow && !e2eStartedOnServer,
            )
        }
        updatePendingCode()
    }

    @StringRes
    private fun serverNotice(e: AccountServerException): Int = when (e.code) {
        "session_revoked" -> R.string.hub_remote_exit
        "store_outdated" -> R.string.hub_update_required
        "reauth_required" -> R.string.hub_reauth_required
        "rate_limited" -> R.string.hub_try_later
        "google_in_use" -> R.string.hub_google_in_use
        else -> if (e.status >= 500) R.string.hub_offline else R.string.hub_operation_failed
    }

    private suspend fun adopt(response: JsonObject, name: String = response.text("displayName").orEmpty()) {
        // Le risposte verify e redeem possono omettere il nome. Quello scritto da adopt è anche
        // il nome offline che il provider pubblica alle altre app.
        val profile = if (name.isBlank()) {
            try {
                api.profileBeforeAdoption(response)
            } catch (_: IOException) {
                null
            } catch (e: AccountServerException) {
                if (e.isSessionRevoked) throw e
                null
            }
        } else null
        clearRemoteState(hasRemoteExit = false)
        session.adopt(response, profile?.text("displayName") ?: name, devicePackage)
        // A5 · Ogni nuovo ingresso (anche sulla stessa coppia account/dispositivo) rinnova generazione, `signIn` e `g`.
        host.signedIn()?.let { adopted -> host.people.onNewSignIn(adopted.accountId, adopted.deviceId) }
        if (profile != null) publishProfile(profile)
        host.syncAppearanceLater()
    }

    private suspend fun promote(credentials: AccountCredentials) {
        if (host.signedIn()?.kind != SessionKind.RECOVERY) return
        session.promote()
        if (host.keyring.hasCustody) api.strong(reauth(credentials)) { custody.ensureDeviceDoor() }
    }

    private fun reauth(credentials: AccountCredentials): suspend () -> Unit = {
        reauthenticate(credentials)
    }

    private suspend fun reauthenticate(credentials: AccountCredentials): FluidPasskeyResult {
        val before = host.signedIn() ?: throw StoreAccountInput(R.string.hub_signin_required)
        val challenge = api.challenge("/v1/reauth/options", authenticated = true)
        val result = credentials.passkey(challenge.options, create = false)
        if (host.signedIn()?.deviceId != before.deviceId) throw StoreAccountInput(R.string.hub_signin_required)
        api.change("POST", "/v1/reauth/verify", challenge.proof(result), idempotent = false)
        return result
    }

    private suspend fun googleProof(credentials: AccountCredentials, includeDevice: Boolean): JsonObject {
        if (!googleEnabled) throw StoreAccountInput(R.string.hub_google_disabled)
        val nonce = api.publicPost("/v1/google/nonce")
        val idToken = credentials.google(googleWebClientId, checkNotNull(nonce.text("nonce")))
        return buildJsonObject {
            put("nonceId", checkNotNull(nonce.text("nonceId")))
            put("idToken", idToken)
            if (includeDevice) put("device", device())
        }
    }

    private fun device() = session.deviceField(deviceName.ifBlank { "Android" }, devicePackage, Build.VERSION.SDK_INT, BuildConfig.VERSION_NAME)

    private fun parsedRecovery(text: String) = RecoveryCode.parse(text) ?: throw StoreAccountInput(R.string.hub_recovery_invalid)

    private fun updatePendingCode() {
        val pending = runCatching { custody.pendingRecoveryCode() }.getOrNull()
        _state.update { it.copy(hasPendingCode = pending != null) }
    }

    private fun custodyReady() {
        _state.update {
            it.copy(
                needsDoor = false,
                encryptionOffer = false,
                tampered = false,
                hasCustody = host.keyring.hasCustody,
                hasRemoteExit = false,
            )
        }
        updatePendingCode()
        host.custodyReady()
    }

    private fun needsDoor() = _state.update { it.copy(needsDoor = true, encryptionOffer = false) }

    private fun notice(@StringRes message: Int) = _state.update { it.copy(notice = message) }
}

internal fun List<StoreApp>.restoreCandidates(packages: Set<String>): List<StoreApp> =
    filter { it.entry.packageName in packages && it.installedVersion == null && it.entry.versionFor(Channel.STABLE) != null }
