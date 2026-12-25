package com.pampa.store.account

import android.app.Activity
import android.os.Build
import android.os.SystemClock
import androidx.annotation.StringRes
import com.pampa.store.BuildConfig
import com.pampa.store.R
import com.pampa.store.data.Channel
import com.pampa.store.data.StoreApp
import com.pampa.store.data.versionFor
import dev.antigravity.fluidengine.account.BackupInfo
import dev.antigravity.fluidengine.account.backup.PampaBackupFormat
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.crypto.PampaCrypto
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.TokenOutcome
import dev.antigravity.fluidengine.account.host.TransferEndedException
import dev.antigravity.fluidengine.account.host.backup.StoreBackupJob
import dev.antigravity.fluidengine.account.host.custody.AppKeyPurpose
import dev.antigravity.fluidengine.account.host.custody.CustodyBehindException
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyLostException
import dev.antigravity.fluidengine.account.host.custody.CustodyLockedException
import dev.antigravity.fluidengine.account.host.custody.CustodyMath
import dev.antigravity.fluidengine.account.host.custody.CustodyTamperedException
import dev.antigravity.fluidengine.account.host.custody.DoorKind
import dev.antigravity.fluidengine.account.host.custody.DoorSecret
import dev.antigravity.fluidengine.account.host.custody.EpochKind
import dev.antigravity.fluidengine.account.host.custody.KeyCustody
import dev.antigravity.fluidengine.account.host.custody.KeysView
import dev.antigravity.fluidengine.account.host.custody.NeedsDoorException
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import dev.antigravity.fluidengine.account.host.custody.StorePrf
import dev.antigravity.fluidengine.account.host.custody.TransferOffer
import dev.antigravity.fluidengine.account.host.custody.TransferQr
import dev.antigravity.fluidengine.account.host.server.AccountHeaders
import dev.antigravity.fluidengine.account.host.server.AccountServerException
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.auth.AuthResult
import dev.antigravity.fluidengine.auth.FluidAuthLabels
import dev.antigravity.fluidengine.auth.FluidPasskeyResult
import dev.antigravity.fluidengine.auth.FluidPasskeys
import dev.antigravity.fluidengine.auth.FluidPasswords
import dev.antigravity.fluidengine.auth.FluidPrfInput
import dev.antigravity.fluidengine.auth.phrase
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.security.FluidAppLock
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
    /** Quando l'account sparisce dal server, se è in eliminazione e il server l'ha detto. */
    val deleteAfter: Long? = null,
    /** Quel momento è passato: il server sta già cancellando, e non si può più annullare. */
    val deletionStarted: Boolean = false,
    val needsDoor: Boolean = false,
    val encryptionOffer: Boolean = false,
    val hasPendingCode: Boolean = false,
    val hasCustody: Boolean = false,
    val hasRemoteExit: Boolean = false,
    val persistedRecovery: Boolean = false,
    val tampered: Boolean = false,
    /** L'ultima lettura del profilo non è arrivata al server: quello che si vede è di prima, o non c'è. */
    val unreachable: Boolean = false,
    /** Il server non riconosce più questo dispositivo, e non è una revoca: si rientra, e intanto qui non si cancella niente. */
    val sessionEnded: Boolean = false,
    /** Si è rientrati col codice di recupero, che il server ha cancellato: ora si può fare il nuovo. */
    val codeSpent: Boolean = false,
    /** Dei dispositivi sono usciti e la chiave dei dati è ancora quella che avevano. */
    val keyChangeDue: Boolean = false,
    /** Uno di loro è stato tolto come perso o rubato: la chiave va cambiata, «non serve» non è una risposta. */
    val keyChangeLost: Boolean = false,
    /** Disconnessione degli altri dispositivi persistita su disco prima del primo `GET /v1/account`. */
    val persistedLeavingAt: Long? = null,
    /** Entrati col codice di recupero, ma i dati non si sono ancora aperti: succede da solo appena torna la rete. */
    val dataWaiting: Boolean = false,
    /** Il gestore di questo dispositivo ha già una passkey dell'account: chi è entrato col codice può entrare con quella. */
    val passkeyHere: Boolean = false,
    val busy: Boolean = false,
    /** A che passo è l'azione in corso, se è una di quelle che durano. */
    val work: AccountWork? = null,
    /** Un controllo in sottofondo: non occupa i comandi. */
    val refreshing: Boolean = false,
    val transferPolling: Boolean = false,
    val activeRecoveryCode: RecoveryCode? = null,
    @param:StringRes val notice: Int? = null,
    val credentialNotice: String? = null,
) {
    /** Quando usciranno i dispositivi che qualcuno ha chiesto di disconnettere, se la richiesta sta aspettando. */
    val leavingAt: Long?
        get() = pending.filter { it.action?.startsWith("device") == true }.maxOfOrNull(SecurityWait::executeAt)
            ?: if (profile == null) persistedLeavingAt else null
    /**
     * Da quando conviene cambiare la chiave dei dati: prima, la riceve anche chi sta per uscire, che sia un dispositivo, una passkey o
     * il codice vecchio. È un consiglio e non un blocco: dopo un furto deve potersi cambiare subito, o basterebbe una richiesta aperta
     * per fermarla. Per i dispositivi che escono dopo, [leaveMark][StoreAccountHost.leaveMark] la fa proporre di nuovo.
     */
    val keyBetterFrom: Long?
        get() = (pending.filter { wait -> wait.action?.let { it.startsWith("passkey") || it.startsWith("recovery") } == true }.map(SecurityWait::executeAt) + listOfNotNull(leavingAt)).maxOrNull()
    val deleting: Boolean get() = profile?.text("status") == "deleting"
    /** Rientrare serve solo se l'account c'è ancora. */
    val canSignInAgain: Boolean get() = sessionEnded && !deletionStarted
    val hasRecovery: Boolean get() = profile?.obj("methods")?.let { it.flag("recovery") } ?: persistedRecovery
    val pending: List<SecurityWait> get() = (listOfNotNull(wait) + profile?.rows("pending").orEmpty().mapNotNull(SecurityWait::from))
        .distinctBy { it.id }

    override fun toString(): String =
        "StoreAccountState(hasCustody=$hasCustody, needsDoor=$needsDoor, tampered=$tampered, busy=$busy, transferPolling=$transferPolling, hasPendingCode=$hasPendingCode, hasActiveCode=${activeRecoveryCode != null})"
}

/** I passi di un'azione che dura, con le parole che vede chi aspetta. */
internal enum class WorkStep(@param:StringRes val label: Int, /** Si aspetta la persona, non il server. */ val person: Boolean = false) {
    Prepare(R.string.acct_step_prepare),
    Confirm(R.string.acct_step_confirm, person = true),
    CheckCode(R.string.acct_step_check_code),
    MakePasskey(R.string.acct_step_make_passkey, person = true),
    AddPasskey(R.string.acct_step_add_passkey),
    CreateAccount(R.string.acct_step_create_account),
    SignIn(R.string.acct_step_sign_in),
    OpenData(R.string.acct_step_open_data),
    Encrypt(R.string.acct_step_encrypt),
    NewCode(R.string.acct_step_new_code),
    NewKey(R.string.acct_step_new_key),
    Save(R.string.acct_step_save),
}

internal data class AccountWork(val steps: List<WorkStep>, val at: Int = 0) {
    val now: WorkStep get() = steps[at]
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
            result.requireValue(create)
        } finally {
            appLock?.cancelLeaving()
        }
    }

    override suspend fun google(webClientId: String, nonce: String) = withContext(Dispatchers.Main.immediate) {
        appLock?.allowLeaving()
        try {
            googleIdToken(activity, webClientId, nonce).requireValue()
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

    private fun <T> AuthResult<T>.requireValue(create: Boolean = false): T {
        if (this is AuthResult.Ok) return value
        val labels = FluidAuthLabels.of(FluidLanguage.of(activity))
        throw CredentialStopped(phrase(labels), exists = create && isAlreadyThere(labels))
    }
}

/** Quanto vale il riepilogo prima di richiederlo: `GET /v1/sync/usage` ne ammette dieci al minuto. */
private const val OVERVIEW_AGE_MILLIS = 60_000L
private const val BACKGROUND_WAIT_MILLIS = 10_000L
private const val REDEEM_RETRIES = 2
private const val LOST_MARK = "!"
private const val CLOCK_SLACK_MILLIS = 60_000L
/** Quanto il server tiene buona una conferma. Qui il conto parte quando la risposta è già arrivata: passati questi, per lui è scaduta di sicuro. */
private const val ProofMillis = 300_000L
private const val REDEEM_PATH = "/v1/recovery/redeem"
private const val RECOVERY_BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
private const val RECOVERY_SALT_BYTES = 16
private const val MIN_SEAL_BYTES = 80

/** L'engine dice `InvalidStateError` solo con la sua frase. Un gestore che lo mostra da sé e risponde «annullato» qui non si riconosce. */
internal fun AuthResult<*>.isAlreadyThere(labels: FluidAuthLabels): Boolean = (this as? AuthResult.Failed)?.message == labels.alreadyExists

/** [exists]: non si crea perché il gestore ne ha già una di questo account, e il server esclude i doppioni. */
internal class CredentialStopped(val label: String?, val exists: Boolean = false) : Exception()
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
    private val devicePackage: String = BuildConfig.APPLICATION_ID,
) {
    private val api get() = host.api
    private val session get() = host.session
    private val custody get() = host.custody
    private val operation = Mutex()
    private val acting = AtomicBoolean()
    private val queuedCheck = AtomicReference<CompletableDeferred<Boolean>?>()
    /** Quanto un tocco aspetta il controllo che lo precede. */
    internal var backgroundWaitMillis = BACKGROUND_WAIT_MILLIS
    private val transferPollLock = Mutex()
    private val _state = MutableStateFlow(StoreAccountState())
    val state = _state.asStateFlow()
    private val _overview = MutableStateFlow(AccountOverview())
    val overview = _overview.asStateFlow()
    @Volatile private var overviewAt = 0L
    val googleEnabled: Boolean get() = googleWebClientId.isNotBlank()

    fun syncLocalFlags(
        hasCustody: Boolean,
        hasRemoteExit: Boolean,
        hasRecovery: Boolean,
        hasPendingCode: Boolean = _state.value.hasPendingCode,
        dataWaiting: Boolean = _state.value.dataWaiting,
        persistedLeavingAt: Long? = _state.value.persistedLeavingAt,
    ) {
        _state.update {
            it.copy(
                hasCustody = hasCustody,
                hasRemoteExit = hasRemoteExit,
                persistedRecovery = hasRecovery,
                hasPendingCode = hasPendingCode,
                dataWaiting = dataWaiting && !hasCustody,
                persistedLeavingAt = persistedLeavingAt,
            )
        }
    }

    /** Aggiorna [StoreAccountState.deletionStarted] se `deleteAfter` è stato superato mentre la pagina era aperta. */
    fun refreshDeletionDeadline(): Boolean {
        val current = _state.value
        val at = current.deleteAfter
        if (!current.deleting || at == null) return true
        if (current.deletionStarted) return true
        if (host.client.serverNow() < at) return false
        _state.update { it.copy(deletionStarted = true) }
        return true
    }

    fun markNeedsDoor() = needsDoor()

    fun clearRemoteState(hasRemoteExit: Boolean = _state.value.hasRemoteExit, keepUsedCode: Boolean = false) {
        if (!keepUsedCode) host.usedCode.forget()
        _overview.value = AccountOverview()
        overviewAt = 0
        _state.value = StoreAccountState(
            busy = _state.value.busy,
            work = _state.value.work,
            hasCustody = false,
            hasRemoteExit = hasRemoteExit,
        )
    }

    /** L'esito di un'azione riuscita: senza, chi ha toccato non sa se è successo qualcosa. */
    fun done(@StringRes message: Int) = _state.update { if (it.notice == null) it.copy(notice = message) else it }

    fun clearNotice() = _state.update { it.copy(notice = null, credentialNotice = null) }

    @Volatile private var carried = false

    /** L'esito segue l'azione nella pagina che sta per aprire lei: altrimenti sparirebbe prima di essere letto. */
    fun carryNotice() { carried = true }

    /** Si apre una pagina: quello che è successo in un'altra non la riguarda, tranne l'esito portato da [carryNotice]. */
    fun enterPage() {
        if (carried) carried = false else clearNotice()
    }

    /**
     * Le azioni della UI e il recupero al rientro non possono modificare la custodia in parallelo. Un secondo tocco mentre la
     * prima azione lavora si ignora; un controllo in sottofondo invece si aspetta, o il tocco di chi conferma cadrebbe nel vuoto.
     */
    suspend fun <T> perform(block: suspend () -> T): T? {
        if (!acting.compareAndSet(false, true)) return null
        _state.update { it.copy(busy = true, work = null, notice = null, credentialNotice = null) }
        var ready = false
        try {
            // Un controllo che non finisce vuol dire rete ferma: meglio dirlo che far comparire la passkey quando si è già altrove.
            withTimeoutOrNull(backgroundWaitMillis) {
                operation.lock()
                ready = true
            }
        } catch (e: CancellationException) {
            if (ready) operation.unlock()
            actionEnded()
            throw e
        }
        if (!ready) {
            actionEnded()
            notice(R.string.hub_offline)
            return null
        }
        return try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: CredentialStopped) {
            _state.update { it.copy(credentialNotice = e.label, passkeyHere = it.passkeyHere || e.exists) }
            null
        } catch (e: AccountServerException) {
            if (e.isWaiting || e.status == 202) {
                val wait = SecurityWait.from(e.body)
                _state.update { it.copy(wait = wait ?: it.wait, notice = if (wait == null) R.string.hub_waiting_generic else R.string.acct_done_waiting) }
                updatePendingCode()
            } else {
                // Può essere la conferma a essere rifiutata, non la sessione: lo dice il profilo.
                if (e.code == "unauthorized" && host.signedIn() != null) {
                    try {
                        withContext(Dispatchers.IO) { refreshProfile() }
                    } catch (stop: CancellationException) {
                        throw stop
                    } catch (_: Exception) {
                    }
                }
                val now = _state.value
                notice(if (!now.sessionEnded) serverNotice(e) else if (now.deletionStarted) R.string.acct_gone_title else R.string.acct_again_title)
            }
            null
        } catch (_: CustodyTamperedException) {
            _state.update { it.copy(tampered = true, notice = R.string.hub_custody_tampered) }
            null
        } catch (_: CustodyBehindException) {
            needsDoor()
            null
        } catch (_: CustodyKeyLostException) {
            if (!custodyKeyLost()) notice(R.string.hub_operation_failed)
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
            overviewAt = 0
            operation.unlock()
            actionEnded()
        }
    }

    /** Prima si lascia il posto e poi lo si dice: se intanto è partita un'altra azione, il «lavoro in corso» resta suo. */
    private fun actionEnded() {
        acting.set(false)
        _state.update { if (acting.get()) it else it.copy(busy = false, work = null) }
    }

    /** I passi li decide l'azione che è stata toccata: quelle che lei chiama al suo interno non li cambiano. */
    private fun plan(vararg steps: WorkStep) = _state.update { if (it.busy && it.work == null) it.copy(work = AccountWork(steps.toList())) else it }

    /** Solo in avanti: una seconda conferma a metà lavoro non riporta indietro la barra. */
    private fun reach(step: WorkStep) = _state.update {
        val next = it.work?.steps?.indexOf(step) ?: -1
        if (it.work != null && next > it.work.at) it.copy(work = it.work.copy(at = next)) else it
    }

    /** Data la conferma si lavora già al passo dopo: tenere scritto «conferma» farebbe cercare qualcosa da toccare. */
    private fun confirmGiven() {
        val work = _state.value.work ?: return
        if (work.now == WorkStep.Confirm) work.steps.getOrNull(work.at + 1)?.let(::reach)
    }

    /** La chiave sul dispositivo non si legge più. Vero se c'era qualcosa da riaprire, falso se la cifratura è ancora da avviare. */
    private fun custodyKeyLost(): Boolean {
        if (isServerE2eEnabled() || host.keyring.hasCustody) {
            needsDoor()
            return true
        }
        host.clearUnreadablePendingCustodyIfNoCustody()
        _state.update { it.copy(needsDoor = false, encryptionOffer = true) }
        return false
    }

    fun resume() {
        host.scope.launch { refreshNow() }
    }

    /**
     * Il rientro, aspettato fino in fondo: lo usano il campanello (`k = account`, revoca da remoto compresa) e il
     * controllo di ripiego, che hanno pochi secondi e vogliono sapere quando è finito.
     */
    suspend fun refreshNow() {
        if (!host.rereadSession()) return
        if (host.signedIn() == null) {
            _state.update { it.copy(hasRemoteExit = session.lastRemoteExit != 0L, hasCustody = false) }
            return
        }
        host.syncAppearanceLater()
        host.syncPush()
        refreshInBackground()
        overviewAt = 0
    }

    /**
     * Verifica revoca/stato garantita (A6): per campanelli `k = account` e chiusura WebSocket `4003` aspetta il lock
     * invece di saltare il controllo se il controller era momentaneamente occupato.
     */
    suspend fun checkRevocationOrRefresh() {
        if (!host.rereadSession()) return
        if (host.signedIn() == null) {
            _state.update { it.copy(hasRemoteExit = session.lastRemoteExit != 0L, hasCustody = false) }
            return
        }
        refreshInBackground()
    }

    /** Parte a ogni ritorno nello Store: tiene ferma la custodia ma non il posto di chi tocca ([perform]), che lo aspetta. */
    private suspend fun refreshInBackground() {
        val mine = CompletableDeferred<Boolean>()
        while (!queuedCheck.compareAndSet(null, mine)) {
            // Uno in attesa vedrà anche quello che ha fatto partire questo: in fila, terrebbero fermo chi tocca.
            if (queuedCheck.get()?.await() == true) return
        }
        var seen = false
        _state.update { it.copy(refreshing = true) }
        try {
            operation.withLock {
                queuedCheck.compareAndSet(mine, null)
                // Mentre aspettava può essere arrivata l'uscita da remoto: qui non c'è più niente da aggiornare.
                if (host.signedIn() == null) return@withLock
                try {
                    withContext(Dispatchers.IO) { refreshLocked() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: CustodyTamperedException) {
                    _state.update { it.copy(tampered = true, notice = R.string.hub_custody_tampered) }
                } catch (_: CustodyBehindException) {
                    needsDoor()
                } catch (_: CustodyKeyLostException) {
                    custodyKeyLost()
                } catch (_: Exception) {
                    // Senza rete lo dice già la scheda (`unreachable`): nessuno ha toccato niente, non serve un avviso.
                }
            }
            seen = true
        } finally {
            queuedCheck.compareAndSet(mine, null)
            mine.complete(seen)
            _state.update { it.copy(refreshing = false) }
        }
    }

    private suspend fun refreshLocked() {
        host.preparePlaces()
        val hasLocalCustody = host.keyring.hasCustody
        _state.update { it.copy(hasCustody = hasLocalCustody, hasRemoteExit = false) }
        if (hasLocalCustody) host.refreshWorkKeysAndNotify(force = false)
        refreshProfile()
        // Di un account in eliminazione il server dà solo il profilo: il resto sarebbero rifiuti scambiati per guasti.
        if (_state.value.deleting) return
        // Entrati col codice, la rete può essere caduta prima di aprire i dati: si finisce adesso.
        openRecovered()
        // «I tuoi dispositivi» e `chat.hello` contano gli altri dispositivi: solo con la persona attiva.
        if (host.people.exists) runCatching { host.people.updateDevices(api.get("/v1/devices")) }
        if (host.keyring.hasCustody) {
            try {
                doorAfterSigningInAgain()
            } catch (e: AccountServerException) {
                if (e.isSessionRevoked) throw e
                // Dopo cinque minuti ci vuole una conferma. Finché manca, i dati si dicono da confermare: così nessun'altra strada
                // guarda le chiavi prima, e la porta di prima, che non c'è più, non passa per una manomissione.
                needsDoor()
                return
            } catch (e: IOException) {
                needsDoor()
                throw e
            }
            reconcilePendingForgottenDoors()
            val beforeEpoch = runCatching { host.keyring.loadCustody()?.current }.getOrNull()
            val caught = custody.catchUp()
            if (beforeEpoch == null || caught.current != beforeEpoch) {
                host.refreshWorkKeysAndNotify(force = true)
            }
            _state.update { it.copy(needsDoor = false, tampered = false, hasCustody = true) }
            // Dopo un recupero finito a metà può mancare la porta di questo dispositivo: senza, le chiavi nuove non arrivano da sole.
            if (caught.deviceDoorId == null && host.signedIn()?.kind == SessionKind.FULL) runCatching { custody.ensureDeviceDoor() }
            host.syncPlaces()
            host.people.completePendingPersonaResetIfNeeded()
            if (!host.people.connected) {
                runCatching { host.people.restoreFromServerIfPresent() }
            } else {
                runCatching { host.people.syncCopies() }
            }
        }
    }

    suspend fun refreshProfile() {
        val account = host.signedIn() ?: return
        val profile = try {
            api.get("/v1/account")
        } catch (e: Exception) {
            // Un rifiuto del server è una risposta: «non raggiungibile» è solo la rete o un suo guasto.
            if (e is IOException && e !is AccountServerException || (e as? AccountServerException)?.let { it.status >= 500 } == true) {
                _state.update { it.copy(unreachable = true) }
            } else if ((e as? AccountServerException)?.code == "unauthorized" && host.signedIn()?.deviceId == account.deviceId) {
                sessionEnded()
            }
            throw e
        }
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
        val deleting = StoreAccountState(profile).deleting
        // Un altro dispositivo può averla annullata, o chiesta di nuovo: vale quello che dice il server adesso.
        if (!deleting) host.deletionMark.keep(null) else profile.number("deleteAfter")?.let { host.deletionMark.keep(it.toString()) }
        val deleteAfter = if (deleting) profile.number("deleteAfter") ?: host.deletionMark.read()?.toLongOrNull() else null
        val keyChangeDue = keyChangeDue(profile)
        // La passkey può essere arrivata al server e la risposta no: da lì in poi la sessione è normale, e lo diventa anche qui.
        if (host.signedIn()?.kind == SessionKind.RECOVERY && profile.obj("session")?.text("kind") == SessionKind.FULL.wire) promoted()
        _state.update {
            it.copy(
                profile = profile,
                deleteAfter = deleteAfter,
                deletionStarted = deleting && (it.deletionStarted || deleteAfter != null && deleteAfter <= host.client.serverNow()),
                keyChangeDue = keyChangeDue,
                keyChangeLost = keyChangeDue && lostMark(),
                persistedLeavingAt = host.persistedLeavingAt(),
                dataWaiting = host.usedCode.waiting && !hasLocalCustody,
                codeSpent = it.codeSpent && !recovery,
                unreachable = false,
                sessionEnded = false,
                hasCustody = hasLocalCustody,
                persistedRecovery = recovery,
                // L'elenco del profilo fa fede: una richiesta annullata da un altro dispositivo non resta appesa qui.
                wait = it.wait?.takeIf { waiting -> "pending" !in profile && waiting.executeAt > host.client.serverNow() },
                needsDoor = profile.obj("e2e")?.flag("enabled") == true && (!hasLocalCustody || it.needsDoor),
                encryptionOffer = profile.obj("e2e")?.flag("enabled") == false && !hasLocalCustody,
            )
        }
        updatePendingCode()
    }

    /** Le due cose insieme, mai la data da sola: la cancellazione vera può slittare di una notte, e intanto si è ancora dentro. */
    private fun sessionEnded() {
        val gone = host.deletionMark.read()?.toLongOrNull()?.let { it <= host.client.serverNow() } == true
        _state.update { it.copy(sessionEnded = true, deletionStarted = it.deletionStarted || gone, unreachable = false) }
    }

    suspend fun rowData(path: String): JsonObject {
        val asking = host.signedIn()?.deviceId
        try {
            return api.get(path)
        } catch (e: AccountServerException) {
            if (e.code == "unauthorized" && asking != null && host.signedIn()?.deviceId == asking) sessionEnded()
            throw e
        }
    }

    /** Falso, e nessuna richiesta parte, se chi scrive è troppo giovane ([AgeGate]). Al server arriva solo il sì, mai l'anno. */
    suspend fun register(
        name: String,
        birthYear: Int?,
        credentials: AccountCredentials,
        passkeyName: (FluidPasskeyResult) -> String? = { null },
    ): Boolean {
        val chosenName = personName(name).takeIf { it.isNotEmpty() && birthYear != null && host.ageGate.plausible(birthYear) }
            ?: throw StoreAccountInput(R.string.hub_registration_required)
        readableOrStop()
        if (!host.ageGate.allows(checkNotNull(birthYear))) return false
        plan(WorkStep.Prepare, WorkStep.MakePasskey, WorkStep.CreateAccount, WorkStep.Encrypt)
        val challenge = api.challenge("/v1/passkeys/register/options", buildJsonObject {
            put("displayName", chosenName)
            put("ageConfirmed", true)
        })
        reach(WorkStep.MakePasskey)
        val result = credentials.passkey(challenge.options, create = true)
        reach(WorkStep.CreateAccount)
        var prf = result.prfOutput()
        try {
            val response = try {
                api.publicPost("/v1/passkeys/register/verify", challenge.proof(result, device()))
            } catch (e: IOException) {
                // La passkey c'è, e forse anche l'account: riprovare da capo ne farebbe nascere due con lo stesso nome.
                if (e is UnknownHostException || e is ConnectException) throw e
                throw StoreAccountInput(R.string.acct_register_unsure)
            } catch (e: AccountServerException) {
                // Un guasto del server non dice a che punto era arrivato.
                throw if (e.status >= 500) StoreAccountInput(R.string.acct_register_unsure) else e
            }
            adopt(response, chosenName, notSaved = R.string.acct_register_unsure)
            _state.update { it.copy(encryptionOffer = true) }
            reach(WorkStep.Encrypt)
            // Q-36 punto 1 · Avvio automatico E2E isolato: la registrazione già conclusa (adopt) e afterSignIn()
            // non devono fallire se rete o Keystore interrompono la cifratura; pendingRecoveryCode() resta salvo.
            val opener = withDataValue(result, credentials)
            if (prf == null) prf = opener?.prfOutput()
            val value = prf
            val prfDoor = if (opener != null && value != null && opener.authenticatorData.backedUp) {
                DoorSecret.prf(opener.credentialId, value, synced = true)
            } else {
                null
            }
            tryAutoStartEncryption(credentials, prfDoor = prfDoor)
            afterSignInBestEffort()
            namePasskey(result.credentialId, passkeyName(result))
            return true
        } finally {
            prf?.fill(0)
        }
    }

    suspend fun login(credentials: AccountCredentials) {
        plan(WorkStep.Prepare, WorkStep.Confirm, WorkStep.SignIn, WorkStep.OpenData)
        // Dal codice di recupero si passa a una sessione normale. Il token di prima si legge subito: se intanto quella sessione è stata
        // chiusa, la pulizia finisce qui e questo diventa un ingresso normale. Più tardi porterebbe via la chiave del dispositivo, che
        // le due sessioni hanno in comune.
        val leaving = if (host.signedIn()?.kind != SessionKind.RECOVERY) null else try {
            session.storeToken()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val recovering = host.signedIn()?.kind == SessionKind.RECOVERY
        val challenge = api.challenge("/v1/passkeys/login/options")
        reach(WorkStep.Confirm)
        val result = credentials.passkey(challenge.options, create = false)
        reach(WorkStep.SignIn)
        val prf = result.prfOutput()
        try {
            val response = try {
                api.publicPost("/v1/passkeys/login/verify", challenge.proof(result, device()))
            } catch (e: AccountServerException) {
                // Qui vuol dire «passkey sconosciuta»; al rinnovo, lo stesso codice vuol dire che la sessione è finita.
                throw if (e.code == "unauthorized") StoreAccountInput(R.string.acct_passkey_unknown) else e
            }
            onlySameAccount(response)
            // I dati possono non essersi ancora aperti: il codice, legato al dispositivo di prima, da qui vale per tutte e due le sessioni
            // dell'account. Così regge anche uno Store chiuso a metà.
            val account = response.text("accountId")
            val kept = if ((recovering || host.sessionUnreadable) && !host.keyring.hasCustody) {
                runCatching { host.usedCode.read(account) }.getOrNull()
            } else {
                null
            }
            if (kept != null && account != null) host.usedCode.keepFor(account, null, kept)
            adopt(response, preserveUsedCode = kept != null)
            reach(WorkStep.OpenData)
            // Il server tiene due righe con la stessa chiave: quella di prima si chiude, o resterebbe fra i dispositivi.
            if (leaving != null) closeQuietly(leaving)
            if (host.keyring.hasCustody) {
                val settled = try {
                    if (recovering) custody.ensureDeviceDoor() else doorAfterSigningInAgain()
                    true
                } catch (e: AccountServerException) {
                    if (e.isSessionRevoked) throw e
                    false
                } catch (_: CustodyBehindException) {
                    false
                } catch (_: CustodyKeyLostException) {
                    // Con la chiave dell'accesso può essersi persa anche quella dei dati: li riapre la passkey, qui sotto.
                    false
                } catch (_: IOException) {
                    false
                }
                afterSignInBestEffort()
                if (recovering) codeMayBeSpent()
                if (settled) {
                    custodyReady()
                    return
                }
                // La chiave è cambiata mentre si era fuori, o la porta non è arrivata al server: ci riprova la passkey appena
                // usata, qui sotto, e poi il prossimo controllo. Fino ad allora i dati si dicono chiusi.
                needsDoor()
            } else {
                afterSignInBestEffort()
                if (recovering) codeMayBeSpent()
            }
            if (_state.value.needsDoor) {
                if (prf != null) {
                    val door = DoorSecret.prf(result.credentialId, prf, result.authenticatorData.backedUp)
                    try {
                        if (response.flag("prfDoor") || custody.keysView().door(door.doorId) != null) {
                            api.strong(reauth(credentials)) { openDoor(door) }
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
            // Se la passkey non li ha aperti, ci pensa il codice di prima; se li ha aperti, non serve più tenerlo.
            if (kept != null) openRecoveredBestEffort()
        } finally {
            prf?.fill(0)
        }
    }

    /** Il server di oggi consuma il codice entrando, quello nuovo no: lo dice il profilo. */
    private fun codeMayBeSpent() = _state.update { it.copy(codeSpent = !it.hasRecovery) }

    /** Chiude una sessione che non è (più) quella di qui. Non riuscirci lascia solo una riga in più fra i dispositivi. */
    private suspend fun closeQuietly(token: String) = withContext(NonCancellable) { runCatching { api.leave(token) } }

    suspend fun googleLogin(credentials: AccountCredentials) {
        val response = api.publicPost("/v1/google/login", googleProof(credentials, includeDevice = true))
        onlySameAccount(response)
        adopt(response)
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
        readableOrStop()
        val code = parsedRecovery(text)
        plan(WorkStep.CheckCode, WorkStep.SignIn, WorkStep.OpenData)
        val response = redeem(code)
        reach(WorkStep.SignIn)
        // Pulisce prima eventuale stato remoto precedente, poi salva il codice cifrato su disco PRIMA di pubblicare
        // la sessione così né adopt() né un'interruzione possono lasciare la sessione senza il codice già speso.
        clearRemoteState(hasRemoteExit = false)
        val accountId = response.text("accountId")
        val deviceId = response.text("deviceId")
        val prepared = accountId != null
        if (prepared) host.usedCode.keepFor(accountId, deviceId, code)
        try {
            adopt(
                JsonObject(response + ("kind" to kotlinx.serialization.json.JsonPrimitive(SessionKind.RECOVERY.wire))),
                nameLater = true,
                preserveUsedCode = prepared,
            )
        } catch (e: Throwable) {
            if (prepared && host.signedIn()?.accountId != accountId) host.usedCode.forget()
            throw e
        }
        if (!prepared) host.usedCode.keep(code) else host.usedCode.flushIfPending()
        response.number("deleteAfter")?.let { host.deletionMark.keep(it.toString()) }
        afterSignInBestEffort()
        // Le chiavi di un account in eliminazione sono chiuse: si aprono appena la persona la annulla.
        if (_state.value.deleting || response.text("status") == "deleting") return
        reach(WorkStep.OpenData)
        openRecoveredBestEffort()
    }

    /**
     * Se la risposta si perde, il codice sul server può essere già speso. Lo stesso dispositivo può ripetere per 24 ore, se firma la
     * richiesta con la sua chiave (nel Keystore da prima) e con l'ora del server: l'orologio del telefono può essere sbagliato. La
     * prova va sempre, perché a Store riaperto il primo tentativo può essere già una ripetizione. L'ora si chiede prima: se
     * manca la rete ci si ferma lì, e il codice è ancora intatto.
     */
    private suspend fun redeem(code: RecoveryCode): JsonObject {
        val body = buildJsonObject {
            put("auth", code.auth)
            put("device", device())
        }
        val keyId = host.deviceKeyId()
        var tries = 0
        var uncertainThisCall = false
        val priorUncertain = host.redeemMark.isUncertain(code.auth, keyId, System.currentTimeMillis())
        var corrected = false
        while (true) {
            var sent = false
            var clockBeforePost = host.client.serverClockOffsetMillis
            try {
                api.readServerTime()
                clockBeforePost = host.client.serverClockOffsetMillis
                sent = true
                val reply = api.publicPost(REDEEM_PATH, body, mapOf(AccountHeaders.DEVICE_PROOF to host.deviceProof(REDEEM_PATH, code.auth)))
                host.redeemMark.clear()
                return reply
            } catch (e: AccountServerException) {
                val isRepeat = uncertainThisCall || priorUncertain
                // Un rifiuto può essere della prova fatta con un'ora sbagliata: su una ripetizione (anche dopo riavvio)
                // oppure se il 401 stesso ha spostato l'ora del server oltre lo scarto, si rifà una volta sola.
                if (e.status == 401 && !corrected && (isRepeat || abs(host.client.serverClockOffsetMillis - clockBeforePost) > CLOCK_SLACK_MILLIS)) {
                    corrected = true
                    continue
                }
                // Scritto male o già usato, il server non lo dice: la frase vale per tutti e due. E riprovare non serve.
                // Non tocchiamo `redeemMark`: un 401 su un altro codice sbagliato non deve cancellare il segno di un invio incerto precedente.
                if (e.status == 401 || e.status == 404) {
                    throw StoreAccountInput(R.string.acct_code_refused)
                }
                // Troppi tentativi non dicono niente del codice. Se può essere già speso, conta di più sapere che c'è un giorno.
                if (e.status < 500) throw if (uncertainThisCall) StoreAccountInput(R.string.acct_code_maybe_used) else e
                uncertainThisCall = true
                host.redeemMark.markUncertain(code.auth, keyId, System.currentTimeMillis())
            } catch (e: IOException) {
                if (sent && e !is UnknownHostException && e !is ConnectException) {
                    uncertainThisCall = true
                    host.redeemMark.markUncertain(code.auth, keyId, System.currentTimeMillis())
                }
                // Mai arrivata al server in questo giro: manca solo la rete.
                if (!uncertainThisCall) throw e
            }
            if (++tries > REDEEM_RETRIES) throw StoreAccountInput(R.string.acct_code_maybe_used)
            delay(tries * 1_000L)
        }
    }

    /** È entrata comunque: i dati che non si aprono adesso si aprono al primo controllo, e la pagina lo dice ([StoreAccountState.dataWaiting]). */
    private suspend fun openRecoveredBestEffort() {
        try {
            openRecovered()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AccountServerException) {
            if (e.isSessionRevoked) throw e
        } catch (_: Exception) {
        }
        _state.update { it.copy(dataWaiting = host.usedCode.waiting && !host.keyring.hasCustody) }
    }

    private suspend fun openRecovered() {
        if (!host.usedCode.waiting) return
        try {
            val code = host.usedCode.read()
            val view = if (code == null || host.keyring.hasCustody) null else custody.keysView()
            if (code != null && view != null) {
                if (!view.started) {
                    when (serverE2eState()) {
                        true -> throw CustodyTamperedException("cifratura attiva nel profilo ma risposta /v1/keys con epoch 0")
                        null -> {
                            // Profilo non ancora arrivato (o privo di campo e2e): stato sconosciuto, non dimentichiamo il codice già speso.
                            _state.update { it.copy(dataWaiting = true) }
                            return
                        }
                        false -> Unit
                    }
                } else {
                    val doorInfo = view.door(DoorSecret.RECOVERY_DOOR)
                    // Tolta la porta del codice, o sostituita da un codice più nuovo su un altro dispositivo (verificato
                    // crittograficamente sulla chiave pubblica e strutturalmente su catena/sigilli): nessuna manomissione.
                    if (doorInfo != null && !isDifferentRecoveryDoor(view, code)) {
                        openDoor(DoorSecret.recovery(code))
                        custodyReady()
                    } else {
                        if (!isValidViewForAbsentOrReplacedRecovery(view, doorInfo)) {
                            throw CustodyTamperedException("risposta /v1/keys incoerente o corrotta")
                        }
                        needsDoor()
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: CustodyTamperedException) {
            // Risposta danneggiata/troncata, catena incompleta, sigillo invalido o verifica K8/K9 fallita:
            // conservare il codice già speso sul server e segnalare subito la manomissione.
            _state.update { it.copy(tampered = true, notice = R.string.hub_custody_tampered) }
            throw e
        } catch (e: Exception) {
            // La rete, un guasto del server, il telefono bloccato passano: il codice resta. Una porta che non torna non passa.
            if (e !is IOException && e !is AccountServerException && e !is CustodyLockedException) host.usedCode.forget()
            throw e
        }
        host.usedCode.forget()
        _state.update { it.copy(dataWaiting = false) }
    }

    /** Vero solo se il server espone una porta di recupero con sale/pubblica ben formati appartenenti a un codice diverso da [code]. */
    private fun isDifferentRecoveryDoor(view: KeysView, code: RecoveryCode): Boolean {
        val info = view.door(DoorSecret.RECOVERY_DOOR) ?: return false
        if (info.kind != DoorKind.RECOVERY) return false
        val secret = recoveryCodeBytes(code) ?: return false
        return try {
            isForeignDoor(info, secret)
        } finally {
            secret.fill(0)
        }
    }

    /** Sale e pubblica ben formati, ma di un altro segreto. Se sono malformati è falso: lo dirà la verifica completa. */
    private fun isForeignDoor(info: dev.antigravity.fluidengine.account.host.custody.DoorInfo, secret: ByteArray): Boolean {
        val salt = runCatching { PampaBase64.decode(info.salt) }.getOrNull()?.takeIf { it.size == RECOVERY_SALT_BYTES } ?: return false
        val serverPub = runCatching { PampaBase64.decode(info.pub) }.getOrNull()?.takeIf { it.size == PampaCrypto.KEY_BYTES } ?: return false
        return !PampaCrypto.equal(CustodyMath.doorKeys(secret, salt).publicKey, serverPub)
    }

    /** Verifica integrità strutturale di catena e porta sostitutiva prima di dimenticare il codice già speso. */
    private fun isValidViewForAbsentOrReplacedRecovery(view: KeysView, doorInfo: dev.antigravity.fluidengine.account.host.custody.DoorInfo?): Boolean {
        val sorted = view.epochs.sortedBy { it.epoch }
        if (sorted.isEmpty() || sorted.map { it.epoch }.toSet().size != sorted.size) return false
        val first = sorted.first()
        if (first.kind != EpochKind.FIRST && first.kind != EpochKind.RESET) return false
        if (first.link != null || view.root != first.epoch) return false
        if (sorted.last().epoch != view.epoch) return false
        for (i in 1 until sorted.size) {
            val e = sorted[i]
            if (e.epoch != sorted[i - 1].epoch + 1) return false
            if (e.kind != EpochKind.NORMAL && e.kind != EpochKind.LOST) return false
            val linkBytes = e.link?.let { runCatching { PampaBase64.decode(it) }.getOrNull() }
            if (linkBytes == null || linkBytes.size != PampaCrypto.KEY_BYTES) return false
        }
        val ref = (sorted.filter { it.kind != EpochKind.NORMAL }.maxOfOrNull { it.epoch } ?: first.epoch).coerceAtLeast(first.epoch)
        if (view.reference != ref) return false
        if (doorInfo != null) {
            if (doorInfo.kind != DoorKind.RECOVERY) return false
            if (runCatching { PampaBase64.decode(doorInfo.salt) }.getOrNull()?.size != RECOVERY_SALT_BYTES) return false
            if (runCatching { PampaBase64.decode(doorInfo.pub) }.getOrNull()?.size != PampaCrypto.KEY_BYTES) return false
            if (runCatching { PampaBase64.decode(doorInfo.tag) }.getOrNull()?.size != PampaCrypto.KEY_BYTES) return false
            if (doorInfo.tagEpoch !in ref..view.epoch) return false
            if (runCatching { PampaBase64.decode(doorInfo.check) }.getOrNull()?.size != PampaCrypto.KEY_BYTES) return false
            val expectedEpochs = sorted.map { it.epoch }.toSet()
            if (doorInfo.seals.size != expectedEpochs.size || doorInfo.seals.map { it.epoch }.toSet() != expectedEpochs) return false
            if (doorInfo.seals.any { seal ->
                    (runCatching { PampaBase64.decode(seal.sealed) }.getOrNull()?.size ?: 0) < MIN_SEAL_BYTES
                }) return false
        }
        return true
    }

    /** Estrae i 16 byte grezzi di [RecoveryCode] dal formato base32 RFC 4648 (`display`), senza modificare `engine/`. */
    private fun recoveryCodeBytes(code: RecoveryCode): ByteArray? {
        val clean = code.display.filter { it != '-' }
        if (clean.length != RecoveryCode.LENGTH) return null
        var buffer = 0L
        var bits = 0
        val out = ByteArray(RecoveryCode.BYTES)
        var n = 0
        for (c in clean) {
            val v = RECOVERY_BASE32.indexOf(c)
            if (v < 0) return null
            buffer = (buffer shl 5) or v.toLong()
            bits += 5
            if (bits >= 8) {
                bits -= 8
                if (n < out.size) out[n++] = ((buffer shr bits) and 0xff).toByte()
                buffer = buffer and ((1L shl bits) - 1)
            }
        }
        return if (n == out.size && buffer == 0L) out else null
    }

    suspend fun cancelDeletion(credentials: AccountCredentials) {
        try {
            change("POST", "/v1/account/restore", credentials, strong = true)
        } catch (e: AccountServerException) {
            if (e.reason != "delete_started") throw e
            _state.update { it.copy(deletionStarted = true) }
            throw StoreAccountInput(R.string.acct_delete_started)
        }
        refreshProfile()
        openRecoveredBestEffort()
    }

    suspend fun startEncryption(credentials: AccountCredentials, justSignedIn: Boolean = false): RecoveryCode {
        plan(WorkStep.Prepare, WorkStep.Confirm, WorkStep.Encrypt)
        val pending = readPendingRecoveryCodeSafely()
        if (!justSignedIn) confirmFirst(credentials)
        reach(WorkStep.Encrypt)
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
        plan(WorkStep.Prepare, WorkStep.Confirm, WorkStep.NewCode)
        val pending = custody.pendingRecoveryCode()
        if (pending != null) {
            // Dopo un riavvio il codice può essere già attivo, ancora in attesa, o da ritrasmettere.
            refreshProfile()
            if (_state.value.pending.any { it.action?.startsWith("recovery.") == true } || runsCurrentRecoveryDoor(pending)) {
                _state.update { it.copy(activeRecoveryCode = pending) }
                return pending
            }
        }
        confirmFirst(credentials)
        reach(WorkStep.NewCode)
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

    suspend fun addPasskey(name: String?, credentials: AccountCredentials, passkeyName: (FluidPasskeyResult) -> String? = { null }) {
        val wasRecovery = host.signedIn()?.kind == SessionKind.RECOVERY
        if (wasRecovery) plan(WorkStep.Prepare, WorkStep.MakePasskey, WorkStep.AddPasskey, WorkStep.Encrypt)
        else plan(WorkStep.Prepare, WorkStep.Confirm, WorkStep.MakePasskey, WorkStep.AddPasskey)
        // Prima i dati: a custodia chiusa la passkey farebbe entrare, ma sul prossimo telefono non li aprirebbe.
        openRecoveredBestEffort()
        val prove = reauth(credentials)
        val challenge = api.challenge("/v1/passkeys/add/options", authenticated = true, reauthenticate = prove)
        reach(WorkStep.MakePasskey)
        val result = credentials.passkey(challenge.options, create = true)
        reach(WorkStep.AddPasskey)
        var output = result.prfOutput()
        try {
            api.change("POST", "/v1/passkeys/add/verify", challenge.proof(result), reauthenticate = prove)
            promote(credentials)
            namePasskey(result.credentialId, name ?: passkeyName(result))
            reach(WorkStep.Encrypt)
            // Con i dati aperti, un accesso crea già la porta; con la cifratura ancora da avviare serve il suo valore.
            val opener = withDataValue(result, credentials)
            if (output == null) output = opener?.prfOutput()
            val value = output
            if (host.keyring.hasCustody && result.hasPrfOutput && value != null) {
                api.strong(prove) {
                    doorAfterSigningInAgain()
                    custody.addPrfDoor(result.credentialId, value, result.authenticatorData.backedUp)
                }
            } else if (wasRecovery && !host.keyring.hasCustody && !_state.value.needsDoor) {
                val prfDoor = if (opener != null && value != null && opener.authenticatorData.backedUp) {
                    DoorSecret.prf(opener.credentialId, value, synced = true)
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
            openRecoveredBestEffort()
        } finally {
            output?.fill(0)
        }
    }

    suspend fun openWithPasskey(credentials: AccountCredentials) {
        plan(WorkStep.Prepare, WorkStep.Confirm, WorkStep.OpenData)
        val result = reauthenticate(credentials)
        reach(WorkStep.OpenData)
        // Le chiavi possono essere ancora qui, e mancare solo la porta di questo dispositivo: la conferma l'ha appena rifatta.
        if (host.keyring.hasCustody && keysStillGood(result.hasPrfOutput)) custodyReady() else openWithPasskey(result, credentials)
    }

    /** Falso se serve una porta vera. Rete, server e manomissioni escono come sono: «questa passkey non apre i dati» le nasconderebbe. */
    private suspend fun keysStillGood(canOpen: Boolean): Boolean = try {
        doorAfterSigningInAgain()
        custody.catchUp()
        true
    } catch (_: CustodyBehindException) {
        false
    } catch (_: CustodyKeyLostException) {
        false
    } catch (e: CustodyTamperedException) {
        // Con il valore della passkey il controllo lo rifà la porta, che sa anche rimettere quella di questo dispositivo.
        if (canOpen) false else throw e
    }

    /**
     * Prima di aprire a mano. Un codice scritto male, uno già sostituito o una passkey che non ha mai avuto una porta sono casi di
     * tutti i giorni, non una manomissione: quella si dice solo se la porta è davvero di questo segreto e il resto non torna.
     */
    private suspend fun refuseForeignSecret(doorId: String, secret: ByteArray, @StringRes refusal: Int) {
        val view = custody.keysView()
        if (!view.started) return
        val info = view.door(doorId)
        if (info != null && !isForeignDoor(info, secret)) return
        if (!isValidViewForAbsentOrReplacedRecovery(view, info?.takeIf { it.kind == DoorKind.RECOVERY })) {
            throw CustodyTamperedException("risposta /v1/keys incoerente o corrotta")
        }
        throw StoreAccountInput(refusal)
    }

    /**
     * Riaprendo, l'engine tiene a mente anche le porte che questo dispositivo conosceva prima. Quelle che il server intanto ha tolto
     * (un «Ricomincia da zero» fatto altrove) si dimenticano qui: [giveDoor] le crederebbe al loro posto e non le rimetterebbe più.
     */
    private suspend fun openDoor(door: DoorSecret) {
        val before = runCatching { host.keyring.loadCustody()?.knownDoors }.getOrNull().orEmpty()
        custody.openWithDoor(door)
        if (before.isEmpty()) return
        try {
            val view = custody.keysView()
            val mine = host.keyring.loadCustody() ?: return
            val gone = mine.knownDoors.filter { view.door(it) == null }
            if (gone.isEmpty()) return
            gone.forEach(mine::forgetDoor)
            host.keyring.saveCustody(mine, host.workKeyGrants())
        } catch (e: CancellationException) {
            throw e
        } catch (e: AccountServerException) {
            if (e.isSessionRevoked) throw e
        } catch (_: Exception) {
            // I dati sono aperti: questo è solo un appunto da tenere in ordine.
        }
    }

    private suspend fun openWithPasskey(result: FluidPasskeyResult, credentials: AccountCredentials) {
        val prf = result.prfOutput() ?: throw StoreAccountInput(R.string.hub_passkey_no_door)
        try {
            refuseForeignSecret(prfDoorId(result.credentialId), prf, R.string.hub_passkey_no_door)
            val door = DoorSecret.prf(result.credentialId, prf, result.authenticatorData.backedUp)
            api.strong(reauth(credentials)) { openDoor(door) }
            custodyReady()
        } finally {
            prf.fill(0)
        }
    }

    suspend fun openWithRecovery(text: String, credentials: AccountCredentials) {
        val code = parsedRecovery(text)
        plan(WorkStep.CheckCode, WorkStep.OpenData)
        val secret = checkNotNull(recoveryCodeBytes(code))
        try {
            refuseForeignSecret(DoorSecret.RECOVERY_DOOR, secret, R.string.acct_open_code_wrong)
        } finally {
            secret.fill(0)
        }
        reach(WorkStep.OpenData)
        api.strong(reauth(credentials)) { openDoor(DoorSecret.recovery(code)) }
        custodyReady()
    }

    /** Il nome di una persona non si taglia di nascosto: troppo lungo è vuoto, e la pagina dice il limite. */
    private fun personName(name: String): String = if (name.trim().length > DeviceName.MaxLength) "" else DeviceName.clean(name)

    suspend fun updateDisplayName(name: String, credentials: AccountCredentials) {
        val trimmed = personName(name).takeIf(String::isNotEmpty)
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
        if (strong) {
            plan(WorkStep.Prepare, WorkStep.Confirm, WorkStep.Save)
            if (proofAge()?.let { it <= ProofMillis } == true) reach(WorkStep.Save)
        }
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

    suspend fun signOutOthers(credentials: AccountCredentials) =
        leaving { change("POST", "/v1/devices/sign-out-others", credentials, strong = true) }

    /**
     * Dei dispositivi escono, subito o fra 24 ore. Dopo va cambiata la chiave, anche se lo si era già fatto prima: la rotazione la
     * sigilla per ogni porta ancora registrata, quindi anche per un dispositivo che sta uscendo. Il promemoria resta sul telefono.
     */
    private suspend fun leaving(lost: Boolean = false, request: suspend () -> Unit) {
        try {
            request()
        } catch (e: AccountServerException) {
            if (e.isWaiting || e.status == 202) SecurityWait.from(e.body)?.let { wait ->
                host.leaveMark.keep("${wait.executeAt}|${wait.id}")
                _state.update { it.copy(persistedLeavingAt = wait.executeAt) }
            }
            throw e
        }
        val stillLost = lost || lostMark()
        host.keyMark.keep(keyNumber() + if (stillLost) LOST_MARK else "")
        _state.update { it.copy(keyChangeDue = true, keyChangeLost = stillLost) }
    }

    private fun lostMark(): Boolean = host.keyMark.read()?.endsWith(LOST_MARK) == true

    /** Il numero della chiave di adesso; «?» coi dati chiusi. */
    private fun keyNumber(): String = runCatching { host.keyring.loadCustody()?.current }.getOrNull()?.toString() ?: "?"

    /** Vero quando i dispositivi sono usciti. Una richiesta sparita prima del suo momento è stata annullata: non c'è più niente da fare. */
    private fun keyChangeDue(profile: JsonObject): Boolean {
        host.leaveMark.read()?.split('|', limit = 2)?.takeIf { it.size == 2 }?.let { (at, id) ->
            if (profile.rows("pending").mapNotNull(SecurityWait::from).none { it.id == id }) {
                host.leaveMark.keep(null)
                if ((at.toLongOrNull() ?: 0) <= host.client.serverNow()) host.keyMark.keep(keyNumber() + if (lostMark()) LOST_MARK else "")
            }
        }
        val had = host.keyMark.read()?.removeSuffix(LOST_MARK) ?: return false
        val now = keyNumber()
        if (had == now || had == "?" || now == "?") return true
        // Cambiata da un altro dispositivo, o con «Ricomincia»: quella che avevano non apre più niente di nuovo.
        host.keyMark.keep(null)
        return false
    }

    /** «Ricomincia» ha fatto una chiave nuova e porte nuove: chi è uscito, o uscirà, non ha più niente da leggere. */
    private fun freshKey() {
        host.leaveMark.keep(null)
        host.usedCode.forget()
        _state.update { it.copy(persistedLeavingAt = null) }
        keyChangeSettled()
    }

    fun keyChangeSettled() {
        host.keyMark.keep(null)
        _state.update { it.copy(keyChangeDue = false, keyChangeLost = false) }
    }

    suspend fun renameDevice(id: String, name: String, current: Boolean, credentials: AccountCredentials) {
        change("PATCH", "/v1/devices/${StoreAccountApi.segment(id)}", credentials, buildJsonObject { put("name", DeviceName.clean(name)) })
        if (current) host.deviceName.choose(name)
    }

    /** Vero se un codice nuovo stava aspettando: preparato con la chiave di prima, il server lo scarterebbe in silenzio, quindi si annulla. */
    suspend fun rotateLost(credentials: AccountCredentials): Boolean {
        val reauthHook = reauth(credentials)
        plan(WorkStep.Prepare, WorkStep.Confirm, WorkStep.NewKey)
        confirmFirst(credentials)
        reach(WorkStep.NewKey)
        // Assicura prima la porta di questo dispositivo: dopo una promozione interrotta evita di ruotare senza `device:<id>`.
        api.strong(reauthHook) {
            custody.ensureDeviceDoor()
            custody.rotate(EpochKind.LOST)
        }
        val waiting = _state.value.pending.firstOrNull(SecurityWait::isNewCode)
        if (waiting != null) try {
            cancelPending(waiting, credentials)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Annullato già dal server, o non raggiunto: quel codice non varrà comunque, e non va più mostrato.
            custody.recoveryCodeSeen()
            _state.update { it.copy(activeRecoveryCode = null) }
            refreshProfileBestEffort()
        }
        keyChangeSettled()
        custodyReady()
        return waiting != null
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
        plan(WorkStep.Prepare, WorkStep.Confirm, WorkStep.NewKey)
        val view = custody.keysView()
        if (!view.started) return startEncryption(credentials)
        val startGen = host.people.currentConsentSession()?.first
        val reauthPasskey = reauthenticate(credentials)
        reach(WorkStep.NewKey)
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
                        freshKey()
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
                freshKey()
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
        // Prima di caricare la rubrica si legge quella del server: una richiesta in più, e quindi più tempo.
        withTimeoutOrNull(6_000L) { runCatching { host.people.syncCopies() } }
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
        host.deletionMark.keep(change("DELETE", "/v1/account", credentials, strong = true).number("deleteAfter")?.toString())
        refreshProfile()
    }

    /** [lost]: perso o rubato. Il server lo segna, e da lì in poi pretende una chiave nuova. */
    suspend fun revokeDevice(deviceId: String, credentials: AccountCredentials, lost: Boolean = false) {
        if (host.signedIn()?.deviceId == deviceId) {
            session.signOut()
            return
        }
        val why = if (lost) buildJsonObject { put("reason", "lost") } else null
        leaving(lost) { change("DELETE", "/v1/devices/${StoreAccountApi.segment(deviceId)}", credentials, why, strong = true) }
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
            TransferConfirmation(qr, custody.transferInfo(qr).obj("device")?.text("name"))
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

    /**
     * Il riepilogo della pagina Account. Ogni parte fallisce da sola e resta nulla; il gettone è sempre quello dello Store,
     * mai di un'altra app, perché chiederne uno a nome suo cambierebbe la sua data d'uso sul server. Una parte che non arriva
     * lascia quella di prima; dopo ogni azione il riepilogo è da rifare.
     */
    suspend fun refreshOverview(force: Boolean = false) {
        val account = host.signedIn() ?: return
        if (_state.value.deleting) return
        val started = SystemClock.elapsedRealtime()
        if (!force && overviewAt != 0L && started - overviewAt < OVERVIEW_AGE_MILLIS) return
        overviewAt = started
        val fresh = withContext(Dispatchers.IO) { readOverview(full = account.kind == SessionKind.FULL) }
        if (host.signedIn()?.deviceId != account.deviceId) return
        // Rinominato da un altro dispositivo: il nome è uno solo dappertutto.
        fresh.devices?.firstOrNull(AccountDevice::current)?.name?.let(host.deviceName::choose)
        _overview.update {
            AccountOverview(fresh.apps ?: it.apps, fresh.devices ?: it.devices, fresh.backups ?: it.backups, fresh.sync ?: it.sync)
        }
    }

    /** «Aggiorna» dalla scheda Account: profilo e riepilogo insieme. */
    fun reload() {
        host.scope.launch {
            refreshNow()
            refreshOverview(force = true)
        }
    }

    /** Col codice di recupero ([full] falso) il server dà solo i dispositivi: il resto non si chiede nemmeno. */
    private suspend fun readOverview(full: Boolean): AccountOverview = coroutineScope {
        val apps = async { if (full) orNull { parseConnectedApps(api.get("/v1/apps"), host.policy) } else null }
        val devices = async { orNull { parseDevices(api.get("/v1/devices")) } }
        val token = if (full) orNull { backupToken() } else null
        val backups = async { token?.let { orNull { groupBackups(StoreBackupJob.list(host.client, it), host.policy) } } }
        val sync = async { token?.let { orNull { parseSyncUse(host.client.call("GET", "/v1/sync/usage", token = it)) } } }
        AccountOverview(apps.await(), devices.await(), backups.await(), sync.await())
    }

    private suspend fun <T> orNull(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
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
        serverE2eState() == true

    /** `true` se il profilo conferma E2E attivo, `false` se conferma spento, `null` se lo stato è sconosciuto. */
    private fun serverE2eState(): Boolean? {
        val raw = _state.value.profile?.obj("e2e")?.get("enabled") as? kotlinx.serialization.json.JsonPrimitive ?: return null
        return if (raw.isString) null else raw.content.toBooleanStrictOrNull()
    }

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
                startEncryption(credentials, justSignedIn = true)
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
                        notice = if (wait == null) R.string.hub_waiting_generic else R.string.acct_done_waiting,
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

    private suspend fun adopt(
        response: JsonObject,
        name: String = response.text("displayName").orEmpty(),
        nameLater: Boolean = false,
        preserveUsedCode: Boolean = false,
        @StringRes notSaved: Int = R.string.hub_operation_failed,
    ) {
        // Le risposte verify e redeem possono omettere il nome. Quello scritto da adopt è anche
        // il nome offline che il provider pubblica alle altre app.
        val profile = if (name.isBlank() && !nameLater) {
            try {
                api.profileBeforeAdoption(response)
            } catch (_: IOException) {
                null
            } catch (e: AccountServerException) {
                if (e.isSessionRevoked) throw e
                null
            }
        } else null
        clearRemoteState(hasRemoteExit = false, keepUsedCode = preserveUsedCode)
        try {
            session.adopt(response, profile?.text("displayName") ?: name, devicePackage)
        } catch (_: IOException) {
            // Il disco di qui, non la rete: l'accesso non si è salvato e si riprova. Quella del codice resta aperta, o il server non
            // lo riprenderebbe più.
            if (response.text("kind") != SessionKind.RECOVERY.wire) response.text("accessToken")?.let { closeQuietly(it) }
            throw StoreAccountInput(notSaved)
        }
        proved()
        // A5 · Ogni nuovo ingresso (anche sulla stessa coppia account/dispositivo) rinnova generazione, `signIn` e `g`.
        host.signedIn()?.let { adopted -> host.people.onNewSignIn(adopted.accountId, adopted.deviceId) }
        if (profile != null) publishProfile(profile)
        host.syncAppearanceLater()
    }

    /**
     * C'è già un accesso, che adesso non si legge. Un account nuovo ci finirebbe sopra; il codice di recupero si spenderebbe prima di
     * sapere se è di chi è già qui. Con la passkey invece si rientra ([onlySameAccount]).
     */
    private fun readableOrStop() {
        if (!host.rereadSession()) throw StoreAccountInput(R.string.acct_unreadable_title)
    }

    /**
     * Chi rientra ([StoreAccountState.sessionEnded], o un accesso che non si legge più) ha ancora qui chiavi e copie del suo account:
     * con la passkey di un altro si mescolerebbero. La sessione appena nata si chiude, e tutto resta com'era. Se non si sa di chi
     * sono, non passa nessuno: prima si esce.
     */
    private suspend fun onlySameAccount(response: JsonObject) {
        val unreadable = !host.rereadSession()
        val here = host.signedIn()
        if (here == null && !unreadable) return
        val owner = host.accountHere()
        if (owner != null && response.text("accountId") == owner) return
        response.text("accessToken")?.let { closeQuietly(it) }
        throw StoreAccountInput(
            when {
                owner == null -> R.string.acct_unreadable_unknown
                // A chi è entrato col codice non si consiglia di uscire: potrebbe non rientrare più.
                here?.kind == SessionKind.RECOVERY -> R.string.acct_other_pick
                else -> R.string.acct_again_other
            },
        )
    }

    /**
     * Rientrando questo dispositivo ha un numero nuovo, e la porta di prima il server l'ha tolta con quello vecchio. Va rifatta
     * **prima** di ogni verifica, che altrimenti direbbe manomesse delle chiavi a cui non è successo niente.
     */
    private suspend fun doorAfterSigningInAgain() {
        val here = host.signedIn()?.takeIf { it.kind == SessionKind.FULL } ?: return
        val before = host.keyring.loadCustody()?.deviceDoorId ?: return
        if (before != DoorSecret.deviceDoorId(here.deviceId)) custody.ensureDeviceDoor()
    }

    private fun promoted() {
        session.promote()
        proved()
        // Il token in memoria è nato col codice di recupero: il prossimo nasce dalla sessione normale.
        api.forgetTokens()
        _state.update { it.copy(codeSpent = true) }
    }

    private suspend fun promote(credentials: AccountCredentials) {
        if (host.signedIn()?.kind != SessionKind.RECOVERY) return
        promoted()
        if (host.keyring.hasCustody) api.strong(reauth(credentials)) { custody.ensureDeviceDoor() }
    }

    private fun proved() {
        val here = host.signedIn() ?: return
        runCatching { host.proofMark.keep("${here.deviceId}|${SystemClock.elapsedRealtime()}") }
    }

    /**
     * Da quanto questo dispositivo ha dato l'ultima conferma. Nullo se non si sa: mai segnata, di un altro ingresso, o il telefono si è
     * riacceso e l'orologio è ripartito. Se dopo il riavvio l'orologio ha già superato quel momento, il tempo vero è comunque di più.
     */
    private fun proofAge(): Long? {
        val (device, at) = host.proofMark.read()?.split('|')?.takeIf { it.size == 2 } ?: return null
        return (SystemClock.elapsedRealtime() - (at.toLongOrNull() ?: return null)).takeIf { it >= 0 && device == host.signedIn()?.deviceId }
    }

    /**
     * Chiede la conferma prima di cominciare, ma solo se è scaduta di sicuro: il primo giro di richieste sarebbe un rifiuto, e un'attesa in
     * più. Nel dubbio si comincia e decide il server ([StoreAccountApi.strong]): dopo un furto la passkey può non esserci più, e
     * pretenderla qui fermerebbe un cambio di chiave che lui accetterebbe ancora.
     */
    private suspend fun confirmFirst(credentials: AccountCredentials) {
        val age = proofAge() ?: return
        if (age > ProofMillis && host.signedIn()?.kind == SessionKind.FULL) reauthenticate(credentials)
    }

    private fun reauth(credentials: AccountCredentials): suspend () -> Unit = {
        reauthenticate(credentials)
    }

    private suspend fun reauthenticate(credentials: AccountCredentials, checkDoor: Boolean = false): FluidPasskeyResult {
        val before = host.signedIn() ?: throw StoreAccountInput(R.string.hub_signin_required)
        // A chi è entrato col codice il server non chiede mai un'altra conferma, e questa strada gli è chiusa.
        if (before.kind == SessionKind.RECOVERY) throw StoreAccountInput(R.string.hub_operation_failed)
        val challenge = api.challenge("/v1/reauth/options", authenticated = true)
        reach(WorkStep.Confirm)
        val result = credentials.passkey(challenge.options, create = false)
        confirmGiven()
        if (host.signedIn()?.deviceId != before.deviceId) throw StoreAccountInput(R.string.hub_signin_required)
        // Se la risposta si perde il server può averla presa lo stesso: da qui a quando arriva, il momento di prima non vale più.
        host.proofMark.keep(null)
        api.change("POST", "/v1/reauth/verify", challenge.proof(result), idempotent = false)
        proved()
        giveDoor(result, checkDoor)
        return result
    }

    /**
     * Una passkey che sa aprire i dati e non ha ancora la sua porta la riceve qui, con la conferma appena data. Succede se è nata coi
     * dati chiusi, se la rete è caduta a metà, o se il gestore dà il valore solo all'accesso. Senza, sul prossimo telefono farebbe
     * entrare e basta. Non riuscirci adesso non toglie niente a chi stava confermando altro. Una porta che questo dispositivo ha già
     * creato o aperto non si va a cercare ogni volta: sarebbe una richiesta in più a ogni conferma. [check] la cerca lo stesso.
     */
    private suspend fun giveDoor(result: FluidPasskeyResult, check: Boolean) {
        if (!host.keyring.hasCustody) return
        val prf = result.prfOutput()
        try {
            doorAfterSigningInAgain()
            val door = prfDoorId(result.credentialId)
            if (prf != null && (check || host.keyring.loadCustody()?.knownDoors?.contains(door) != true) && custody.keysView().door(door) == null) {
                custody.addPrfDoor(result.credentialId, prf, result.authenticatorData.backedUp)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        } finally {
            prf?.fill(0)
        }
    }

    /**
     * La passkey appena creata con il suo valore. Alcuni gestori lo danno solo all'accesso, e alla creazione non ne parlano nemmeno
     * (Samsung Pass, secondo misure di altri): si fa subito un accesso, o quella passkey non aprirà mai i dati. Solo un «no»
     * detto chiaro lo evita. Chi annulla va avanti senza.
     */
    private suspend fun withDataValue(created: FluidPasskeyResult, credentials: AccountCredentials): FluidPasskeyResult? {
        if (created.hasPrfOutput) return created
        if (created.prfEnabled == false) return null
        return try {
            reauthenticate(credentials).takeIf { it.hasPrfOutput }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AccountServerException) {
            if (e.isSessionRevoked) throw e
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun prfDoorId(credentialId: String) = "prf:$credentialId"

    /** «Fai aprire anche i dati»: la conferma con quella passkey crea la porta che manca ([giveDoor]). */
    suspend fun letPasskeyOpenData(credentialId: String, credentials: AccountCredentials) {
        val result = reauthenticate(credentials, checkDoor = true)
        if (result.credentialId != credentialId) throw StoreAccountInput(R.string.acct_passkey_other)
        if (!result.hasPrfOutput) throw StoreAccountInput(R.string.acct_passkey_cannot_open)
        if (custody.keysView().door(prfDoorId(credentialId)) == null) throw StoreAccountInput(R.string.hub_operation_failed)
    }

    suspend fun renamePasskey(id: String, name: String) {
        api.change("PATCH", "/v1/passkeys/${StoreAccountApi.segment(id)}", buildJsonObject { put("nickname", DeviceName.clean(name)) })
    }

    /** Il server non prende il nome insieme alla passkey: glielo si dà subito dopo, se si riesce. */
    private suspend fun namePasskey(credentialId: String, name: String?) {
        if (name.isNullOrBlank()) return
        try {
            renamePasskey(credentialId, name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AccountServerException) {
            if (e.isSessionRevoked) throw e
        } catch (_: Exception) {
        }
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

    private fun device() = session.deviceField(host.deviceName.current.value, devicePackage, Build.VERSION.SDK_INT, BuildConfig.VERSION_NAME)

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
