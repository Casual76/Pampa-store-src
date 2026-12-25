package com.pampa.store.account

import android.net.Uri
import dev.antigravity.fluidengine.account.host.AccountSession
import dev.antigravity.fluidengine.account.host.server.AccountHeaders
import dev.antigravity.fluidengine.account.host.server.AccountServerClient
import dev.antigravity.fluidengine.account.host.server.AccountServerException
import dev.antigravity.fluidengine.auth.FluidPasskeyResult
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal fun JsonObject.text(name: String): String? =
    (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.obj(name: String): JsonObject? = get(name) as? JsonObject
internal fun JsonObject.rows(name: String): List<JsonObject> = (get(name) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
internal fun JsonObject.flag(name: String): Boolean = (get(name) as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.number(name: String): Long? = (get(name) as? JsonPrimitive)?.longOrNull

internal data class SecurityWait(val id: String, val executeAt: Long, val action: String? = null) {
    val isNewCode: Boolean
        get() = action?.let { it.startsWith("recovery.") && !it.startsWith("recovery.remove") && !it.startsWith("recovery.delete") } == true

    companion object {
        fun from(body: JsonObject?): SecurityWait? {
            body ?: return null
            val id = body.text("pendingId") ?: body.text("id") ?: return null
            return SecurityWait(id, body.number("executeAt") ?: return null, body.text("action"))
        }
    }
}

internal data class PasskeyChallenge(val id: String, val options: String) {
    fun proof(result: FluidPasskeyResult, device: JsonObject? = null) = buildJsonObject {
        put("challengeId", id)
        put("credential", checkNotNull(dev.antigravity.fluidengine.account.AccountProtocol.parse(result.responseJson)))
        if (device != null) put("device", device)
    }
}

internal class StoreAccountApi(
    private val client: AccountServerClient,
    private val session: AccountSession,
    val forgetTokens: () -> Unit = {},
    /** Per parlare di una sessione che non è quella di qui: un suo `session_revoked` non deve cancellare niente. */
    private val apart: AccountServerClient = client,
) {
    suspend fun publicPost(path: String, body: JsonObject = Empty, headers: Map<String, String> = emptyMap()): JsonObject =
        client.call("POST", path, body, headers = headers)

    /** Una domanda qualunque, per la sola intestazione `Date`: anche un rifiuto dice che ore sono sul server. */
    suspend fun readServerTime() {
        try {
            client.call("GET", "/v1/account")
        } catch (_: AccountServerException) {
        }
    }

    /**
     * Un secondo tentativo col token rinnovato, prima di credere che la sessione sia finita: quello in memoria può essere superato, e
     * con l'orologio del telefono sbagliato il primo rinnovo è rifiutato ma porta l'ora del server.
     */
    suspend fun get(path: String): JsonObject = try {
        client.call("GET", path, token = session.storeToken())
    } catch (e: AccountServerException) {
        if (e.code != "unauthorized") throw e
        forgetTokens()
        client.call("GET", path, token = session.storeToken())
    }

    /** Chiude sul server una sessione che qui non si usa, o non si usa più. */
    suspend fun leave(token: String) {
        apart.call("POST", "/v1/session/logout", Empty, token = token)
    }

    suspend fun profileBeforeAdoption(response: JsonObject): JsonObject? =
        response.text("accessToken")?.let { client.call("GET", "/v1/account", token = it) }

    suspend fun change(
        method: String,
        path: String,
        body: JsonObject? = if (method == "DELETE") null else Empty,
        idempotent: Boolean = true,
        reauthenticate: (suspend () -> Unit)? = null,
    ): JsonObject {
        val headers = if (idempotent) mapOf(AccountHeaders.IDEMPOTENCY_KEY to UUID.randomUUID().toString()) else emptyMap()
        return strong(reauthenticate) { client.call(method, path, body, session.storeToken(), headers) }
    }

    suspend fun challenge(
        path: String,
        body: JsonObject = Empty,
        authenticated: Boolean = false,
        reauthenticate: (suspend () -> Unit)? = null,
    ): PasskeyChallenge {
        val response = if (authenticated) change("POST", path, body, false, reauthenticate) else publicPost(path, body)
        return PasskeyChallenge(checkNotNull(response.text("challengeId")), checkNotNull(response.obj("options")).toString())
    }

    suspend fun <T> strong(reauthenticate: (suspend () -> Unit)?, operation: suspend () -> T): T {
        try {
            return operation()
        } catch (e: AccountServerException) {
            if (e.code != "reauth_required" || reauthenticate == null) throw e
            reauthenticate()
        }
        return operation()
    }

    companion object {
        val Empty = JsonObject(emptyMap())
        fun segment(id: String): String = Uri.encode(id)
    }
}
