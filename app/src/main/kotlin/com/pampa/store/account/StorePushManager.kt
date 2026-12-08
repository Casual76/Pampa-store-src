package com.pampa.store.account

import android.content.Context
import com.pampa.store.BuildConfig
import dev.antigravity.fluidengine.account.chat.ChatPushState
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.people.chat.ChatPush
import dev.antigravity.fluidengine.push.PampaPush
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Le quattro coordinate del progetto Firebase dell'Account Pampa (D4, R8). Arrivano da `local.properties` o
 * dall'ambiente (`pampa.fcm.*` / `PAMPA_FCM_*`) tramite `BuildConfig`: nel repository non ce n'è nessuna. Basta un valore
 * vuoto e il campanello FCM resta spento: lo Store ritira con il controllo ogni 15 minuti.
 */
internal data class StoreFcmConfig(
    val appId: String,
    val apiKey: String,
    val projectId: String,
    val senderId: String,
) {
    val complete: Boolean get() = listOf(appId, apiKey, projectId, senderId).all(String::isNotBlank)

    /** Mai le coordinate nei registri. */
    override fun toString(): String = "StoreFcmConfig(complete=$complete)"

    companion object {
        fun fromBuildConfig() = StoreFcmConfig(
            BuildConfig.FCM_APP_ID.trim(),
            BuildConfig.FCM_API_KEY.trim(),
            BuildConfig.FCM_PROJECT_ID.trim(),
            BuildConfig.FCM_SENDER_ID.trim(),
        )
    }
}

/** Il campanello vero o finto: le prove contano le accensioni senza toccare Firebase. */
internal interface StorePushBackend {
    fun enable(config: StoreFcmConfig)
    suspend fun token(): String?
    suspend fun disable()
}

/** Il campanello vero: `engine-push-fcm`. Firebase nasce solo qui, dopo l'accesso (R9). */
internal class FirebasePushBackend(private val context: Context) : StorePushBackend {
    override fun enable(config: StoreFcmConfig) {
        PampaPush.enable(context, PampaPush.options(config.appId, config.apiKey, config.projectId, config.senderId))
    }

    override suspend fun token(): String? = PampaPush.token(context)

    override suspend fun disable() = PampaPush.disable(context)
}

/** Il controllo di ripiego ogni 15 minuti ([PeoplePollWorker]). */
internal interface StorePollScheduler {
    fun schedule()
    fun cancel()
}

internal class WorkManagerPollScheduler(private val context: Context) : StorePollScheduler {
    override fun schedule() = PeoplePollWorker.schedule(context)
    override fun cancel() = PeoplePollWorker.cancel(context)
}

/**
 * Il campanello dello Store (`engine-push-fcm`, `d\server-e-chiavi.md` § 6) e il suo ripiego.
 *
 * - **Zero rete prima dell'accesso**: senza un account dentro non si accende niente, e con una coordinata FCM vuota
 *   Firebase non nasce mai ([StoreFcmConfig.complete]).
 * - **All'accesso** (e quando lo Store riparte con una sessione): `PampaPush.enable`, il gettone, e la registrazione con
 *   `PUT /v1/devices/{id}/push`. Riuscita: `fcm`. Un gettone che non arriva (Play services assente, niente rete) o una
 *   registrazione rifiutata: `degraded` col motivo, e il controllo di ripiego ogni 15 minuti.
 * - **Senza coordinate**: `polling`, solo il controllo di ripiego.
 * - **All'uscita** (anche da remoto): `PampaPush.disable`, il controllo di ripiego tolto, `off`.
 *
 * Lo stato va a Pampa Mail in `chat.hello` (`PeopleChatHost.push`) e alla pagina «Chat e permessi».
 */
internal class StorePushManager(
    private val config: StoreFcmConfig,
    private val backend: StorePushBackend,
    private val poll: StorePollScheduler,
    private val signedIn: () -> HostSession.SignedIn?,
    private val register: suspend (deviceId: String, token: String) -> Unit,
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(ChatPush(ChatPushState.OFF))
    val state: StateFlow<ChatPush> = _state.asStateFlow()

    /** Le accensioni di Firebase fatte da questo Store (per le prove: zero prima dell'accesso). */
    @Volatile var enabled: Boolean = false
        private set

    /** Il dispositivo per cui il gettone è registrato adesso (un ingresso nuovo lo rifà). */
    private var registeredFor: String? = null

    /**
     * Mette il campanello d'accordo con la sessione di adesso: acceso con qualcuno dentro, spento senza. Ripetibile e
     * indifferente all'ordine (all'accesso, alla ripresa di una sessione salvata, al rientro in primo piano, all'uscita):
     * decide sotto la serratura, sulla sessione letta lì.
     */
    suspend fun sync() = mutex.withLock {
        val account = signedIn() ?: return@withLock stopLocked()
        if (!config.complete) {
            // Coordinate assenti: Firebase non nasce, e ritira il controllo ogni 15 minuti.
            poll.schedule()
            _state.value = ChatPush(ChatPushState.POLLING)
            return@withLock
        }
        if (_state.value.state == ChatPushState.FCM && registeredFor == account.deviceId) return@withLock
        val token = try {
            backend.enable(config)
            enabled = true
            backend.token()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Play services assente o da aggiornare, niente rete: «riprova», non «spento».
            null
        }
        if (token.isNullOrBlank()) return@withLock degraded(WHY_TOKEN)
        registerLocked(account, token)
    }

    /** Un gettone nuovo da Firebase (`onNewToken`): si registra solo con qualcuno dentro. */
    suspend fun onNewToken(token: String) = mutex.withLock {
        val account = signedIn() ?: return@withLock
        if (!config.complete || !enabled || token.isBlank()) return@withLock
        registerLocked(account, token)
    }

    private suspend fun stopLocked() {
        poll.cancel()
        if (enabled) {
            runCatching { backend.disable() }
            enabled = false
        }
        registeredFor = null
        _state.value = ChatPush(ChatPushState.OFF)
    }

    private suspend fun registerLocked(account: HostSession.SignedIn, token: String) {
        try {
            register(account.deviceId, token)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return degraded(WHY_REGISTER)
        }
        // L'account può essere cambiato mentre la registrazione viaggiava: lo stato resta di chi è dentro adesso.
        if (signedIn()?.deviceId != account.deviceId) return
        registeredFor = account.deviceId
        poll.cancel()
        _state.value = ChatPush(ChatPushState.FCM)
    }

    private fun degraded(why: String) {
        poll.schedule()
        _state.value = ChatPush(ChatPushState.DEGRADED, why)
    }

    companion object {
        const val WHY_TOKEN = "no_token"
        const val WHY_REGISTER = "register_failed"
    }
}
