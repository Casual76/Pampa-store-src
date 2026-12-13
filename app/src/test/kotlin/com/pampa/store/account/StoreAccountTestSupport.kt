package com.pampa.store.account

import android.content.Context
import com.pampa.store.PampaStoreApplication
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.server.AccountHeaders
import dev.antigravity.fluidengine.account.host.server.AccountHttp
import dev.antigravity.fluidengine.account.host.server.ServerRequest
import dev.antigravity.fluidengine.account.host.server.ServerResponse
import dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault
import dev.antigravity.fluidengine.account.host.testing.SoftwareDeviceKey
import dev.antigravity.fluidengine.auth.FluidWebAuthnJson
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

internal const val FirstDevice = "dev_aaaaaaaaaaaaaaaaaaaaaaaaaa"
internal const val SecondDevice = "dev_bbbbbbbbbbbbbbbbbbbbbbbbbb"
internal const val TestAccount = "acc_aaaaaaaaaaaaaaaaaaaaaaaaaa"

class AccountTestApplication : PampaStoreApplication() {
    internal lateinit var testHost: StoreAccountHost
    internal override val accountHost get() = testHost
}

internal fun loginPayload(
    id: String = FirstDevice,
    kind: String = "full",
    expiresIn: Int = 900,
    accountId: String = TestAccount,
) = buildJsonObject {
    put("accountId", accountId)
    put("deviceId", id)
    put("displayName", "Test Person")
    put("kind", kind)
    put("accessToken", "test-access-$id")
    put("refreshToken", "test-refresh-$id")
    put("expiresIn", expiresIn)
    put("prfDoor", true)
}

internal class TestPhone(
    val context: Context,
    val root: File,
    val server: HubTestServer,
    private val scope: CoroutineScope,
    val custody: MemoryCustodyVault = MemoryCustodyVault(),
    val places: MemoryCustodyVault = MemoryCustodyVault(),
    val key: SoftwareDeviceKey = SoftwareDeviceKey(),
    val chatGrants: MemoryCustodyVault = MemoryCustodyVault(),
) {
    val notifications = CopyOnWriteArrayList<List<String>>()
    val schedule = CopyOnWriteArrayList<Boolean>()
    var host = openHost()
        private set

    fun restart() { host = openHost() }

    fun signIn(device: String = FirstDevice, expiresIn: Int = 900) =
        host.session.adopt(loginPayload(device, expiresIn = expiresIn), "Test Person", context.packageName)

    private fun openHost() = StoreAccountHost.forTesting(
        context, server, custody, places, key, root, AppPolicy(devBuild = true),
        notify = { notifications += it }, scheduleBackup = { schedule += it }, scope = scope,
        chatGrantsVault = chatGrants,
    )
}

internal class TestCredentials(private val prf: Boolean = true) : AccountCredentials {
    val first = PampaBase64.encode(ByteArray(32) { 0x3e })
    var googleCalls = 0
    var creations = 0
    var assertions = 0

    override suspend fun passkey(options: String, create: Boolean): dev.antigravity.fluidengine.auth.FluidPasskeyResult {
        check(Json.parseToJsonElement(options) is JsonObject)
        val data = PampaBase64.encode(ByteArray(37).also { it[32] = 0x1d })
        val extension = if (prf) ""","clientExtensionResults":{"prf":{"enabled":true,"results":{"first":"$first"}}}""" else ""
        val wire = """{"id":"dGVzdA","rawId":"dGVzdA","type":"public-key","response":{"clientDataJSON":"e30","authenticatorData":"$data","signature":"dGVzdA"}$extension}"""
        return if (create) {
            creations++
            FluidWebAuthnJson.readCreation(wire)
        } else {
            assertions++
            FluidWebAuthnJson.readAssertion(wire)
        }
    }

    override suspend fun google(webClientId: String, nonce: String): String {
        check(webClientId.isNotBlank() && nonce == "fake-nonce")
        googleCalls++
        return "fake-google-assertion"
    }

    override suspend fun saveRecovery(code: dev.antigravity.fluidengine.account.host.custody.RecoveryCode) = Unit
}

internal class HubTestServer : AccountHttp {
    val requests = CopyOnWriteArrayList<ServerRequest>()
    var nextDevice = FirstDevice
    var dropAfter: String? = null
    var strongRoute: String? = null
    var waitRoute: String? = null
    var lastRecoveryAuth: String? = null
    var recoveryAuthorized = false
    var revoked = false
    var logoutRevokedReason: String? = null
    var tamperKeys = false
    var displayName = "Test Person"
    var remotePrefs: JsonArray = JsonArray(emptyList())
    val volumes = sortedMapOf<Long, ByteArray>()
    val pushTokens = LinkedHashMap<String, String?>()
    val issuedAppTokens = LinkedHashMap<String, Pair<String, Set<String>>>()
    var extraRoutes: Map<String, JsonObject> = emptyMap()
    private val idempotentResults = LinkedHashMap<String, JsonObject>()
    private val syncCollections = LinkedHashMap<String, LinkedHashMap<String, JsonObject>>()
    private val epochRows = mutableListOf<JsonObject>()
    private var appTokenSeq = 0
    private var syncSeq = 0L
    private var epoch = 0
    private var rootEpoch = 0
    private var referenceEpoch = 0
    private var google = false
    val doors = LinkedHashMap<String, JsonObject>()
    private val offers = LinkedHashMap<String, JsonObject>()

    override suspend fun execute(baseUrl: String, request: ServerRequest): ServerResponse = synchronized(this) {
        requests += request
        val path = request.path.substringBefore('?')
        val operation = "${request.method} $path"
        val body = request.body?.decodeToString()?.let {
            if (request.contentType == "application/octet-stream") null else Json.parseToJsonElement(it) as JsonObject
        } ?: StoreAccountApi.Empty
        if (operation == strongRoute) {
            strongRoute = null
            return@synchronized error(403, "reauth_required")
        }
        if (operation == waitRoute) {
            val action = if (path == "/v1/recovery") "recovery.remove" else "recovery.replace"
            return@synchronized response(202, buildJsonObject {
                put("pendingId", "pnd_test")
                put("executeAt", 86_400_000L)
                put("action", action)
            })
        }
        if (logoutRevokedReason != null && operation == "POST /v1/session/logout") {
            return@synchronized error(401, "session_revoked", logoutRevokedReason)
        }
        if (revoked && (path == "/v1/session/refresh" || path == "/v1/account")) {
            return@synchronized error(401, "session_revoked", "remote")
        }
        val value = when {
            path.endsWith("/options") -> value("""{"challengeId":"chl_test","options":{"challenge":"dGVzdA"}}""")
            path == "/v1/passkeys/register/verify" || path == "/v1/passkeys/login/verify" ->
                JsonObject(loginPayload(nextDevice) - "displayName")
            path == "/v1/google/login" -> JsonObject(loginPayload(nextDevice) - "displayName").also { google = true }
            path == "/v1/google/nonce" -> value("""{"nonce":"fake-nonce","nonceId":"chl_google"}""")
            operation == "POST /v1/google/link" -> StoreAccountApi.Empty.also { google = true }
            path == "/v1/recovery/redeem" -> JsonObject(loginPayload(nextDevice, kind = "recovery") - "displayName")
            operation == "PATCH /v1/account" -> {
                body.text("displayName")?.let { displayName = it }
                buildJsonObject {
                    put("displayName", displayName)
                    put("status", "active")
                    put("methods", buildJsonObject { put("recovery", recoveryAuthorized); put("google", google) })
                    put("e2e", buildJsonObject { put("enabled", epoch > 0) })
                }
            }
            path == "/v1/account" -> buildJsonObject {
                put("displayName", displayName)
                put("status", "active")
                put("methods", buildJsonObject { put("recovery", recoveryAuthorized); put("google", google) })
                put("e2e", buildJsonObject { put("enabled", epoch > 0) })
            }
            path.endsWith("/token") -> {
                val pkg = android.net.Uri.decode(path.removePrefix("/v1/apps/").removeSuffix("/token"))
                val scopes = (body["scopes"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.toSet()
                val issued = "test-app-access-${++appTokenSeq}"
                issuedAppTokens[issued] = pkg to scopes
                buildJsonObject {
                    put("token", issued)
                    put("expiresIn", 900)
                }
            }
            path == "/v1/session/refresh" -> value("""{"accessToken":"test-refreshed","expiresIn":900}""")
            path == "/v1/keys" -> buildJsonObject {
                val effectiveEpoch = if (tamperKeys) epoch + 1 else epoch
                put("epoch", effectiveEpoch)
                put("root", rootEpoch)
                put("reference", referenceEpoch)
                put("epochs", if (epochRows.isEmpty()) JsonArray(emptyList()) else JsonArray(epochRows.mapIndexed { idx, row ->
                    if (tamperKeys && idx == epochRows.lastIndex) {
                        JsonObject(row + ("epoch" to JsonPrimitive(epoch + 99)))
                    } else row
                }))
                put("doors", JsonArray(doors.values.toList()))
            }
            operation == "POST /v1/recovery" -> {
                recoveryAuthorized = true
                lastRecoveryAuth = body.text("auth")
                body.obj("door")?.let { doors["recovery"] = it }
                StoreAccountApi.Empty
            }
            operation == "DELETE /v1/recovery" -> {
                recoveryAuthorized = false
                lastRecoveryAuth = null
                doors.remove("recovery")
                StoreAccountApi.Empty
            }
            operation.startsWith("DELETE /v1/passkeys/") -> {
                val id = android.net.Uri.decode(path.removePrefix("/v1/passkeys/"))
                // Il server Pampa-account rimuove passkey e porta prf:<credId> nello stesso batch atomico.
                doors.remove("prf:$id")
                doors.keys.filter { it.startsWith("prf:") }.takeIf { it.size == 1 }?.forEach { doors.remove(it) }
                StoreAccountApi.Empty
            }
            operation.startsWith("DELETE /v1/keys/doors/") -> {
                val doorId = android.net.Uri.decode(path.removePrefix("/v1/keys/doors/"))
                doors.remove(doorId)
                StoreAccountApi.Empty
            }
            operation == "POST /v1/keys/epochs" -> StoreAccountApi.Empty.also {
                val next = body.number("epoch")?.toInt() ?: (epoch + 1)
                val kind = body.text("kind") ?: if (next == 1) "first" else "normal"
                val link = body["link"] ?: JsonNull
                epoch = next
                if (kind == "first") {
                    rootEpoch = next
                    referenceEpoch = next
                    epochRows.clear()
                } else if (kind == "lost") {
                    referenceEpoch = next
                }
                epochRows += buildJsonObject {
                    put("epoch", next)
                    put("kind", kind)
                    put("link", link)
                }
                for (sealRow in body.rows("seals")) {
                    val doorId = sealRow.text("doorId") ?: continue
                    val sealed = sealRow.text("sealed") ?: continue
                    val existing = doors[doorId] ?: continue
                    val oldSeals = existing.rows("seals").filter { it.number("epoch")?.toInt() != next }
                    val updatedSeals = oldSeals + buildJsonObject {
                        put("epoch", next)
                        put("sealed", sealed)
                    }
                    doors[doorId] = JsonObject(existing + ("seals" to JsonArray(updatedSeals)))
                }
                for (tagRow in body.rows("tags")) {
                    val doorId = tagRow.text("doorId") ?: continue
                    val tag = tagRow.text("tag") ?: continue
                    val existing = doors[doorId] ?: continue
                    doors[doorId] = JsonObject(existing + mapOf(
                        "tag" to JsonPrimitive(tag),
                        "tagEpoch" to JsonPrimitive(next),
                    ))
                }
            }
            operation == "POST /v1/keys/reset" -> {
                val idemKey = request.headers[AccountHeaders.IDEMPOTENCY_KEY]?.let { "$operation|$it" }
                if (idemKey != null && idemKey in idempotentResults) {
                    idempotentResults.getValue(idemKey)
                } else {
                    check(body.text("confirm") == "ricomincia")
                    val nextEpoch = checkNotNull(body.number("epoch")).toInt()
                    check(nextEpoch == epoch + 1)
                    val incomingDoors = body.rows("doors")
                    if (incomingDoors.any { it.text("kind") == "recovery" } && !recoveryAuthorized) {
                        return@synchronized error(409, "conflict", "no_recovery_code")
                    }
                    epoch = nextEpoch
                    rootEpoch = nextEpoch
                    referenceEpoch = nextEpoch
                    epochRows.clear()
                    epochRows += buildJsonObject {
                        put("epoch", nextEpoch)
                        put("kind", "reset")
                        put("link", JsonNull)
                    }
                    doors.clear()
                    syncCollections.clear()
                    incomingDoors.forEach { d -> doors[checkNotNull(d.text("doorId"))] = d }
                    StoreAccountApi.Empty.also { if (idemKey != null) idempotentResults[idemKey] = it }
                }
            }
            operation.startsWith("PUT /v1/keys/doors/") -> {
                doors[checkNotNull(body.text("doorId"))] = body
                StoreAccountApi.Empty
            }
            operation == "POST /v1/keys/transfers" -> {
                val id = "offer-${UUID.randomUUID()}"
                offers[id] = value("""{"state":"waiting"}""")
                buildJsonObject { put("transferId", id); put("expiresIn", 600) }
            }
            path.startsWith("/v1/keys/transfers/") -> {
                val id = path.split('/')[4]
                when {
                    path.endsWith("/info") -> value("""{"deviceName":"New phone"}""")
                    path.endsWith("/seal") -> StoreAccountApi.Empty.also {
                        offers[id] = JsonObject(body + ("state" to JsonPrimitive("sealed")))
                    }
                    path.endsWith("/refuse") -> StoreAccountApi.Empty.let {
                        offers[id] = value("""{"state":"refused"}""")
                        buildJsonObject { put("device", SecondDevice) }
                    }
                    path.endsWith("/received") -> StoreAccountApi.Empty.also { offers[id] = value("""{"state":"taken"}""") }
                    else -> offers.getValue(id)
                }
            }
            operation.startsWith("PUT /v1/devices/") && path.endsWith("/push") -> {
                val deviceId = path.removePrefix("/v1/devices/").removeSuffix("/push")
                check("token" in body) { "PUT /v1/devices/{id}/push deve contenere il campo token" }
                val tokenElem = body["token"]
                val token = when {
                    tokenElem == null || tokenElem is JsonNull -> null
                    tokenElem is JsonPrimitive && tokenElem.isString -> {
                        val value = tokenElem.content
                        check(value.length in 1..4096 && PUSH_TOKEN_PATTERN.matches(value)) { "token push non valido: $value" }
                        value
                    }
                    else -> error("campo token non valido")
                }
                pushTokens[deviceId] = token
                buildJsonObject { put("push", token != null) }
            }
            operation.startsWith("GET /v1/sync/") -> {
                val collection = path.removePrefix("/v1/sync/").substringBefore('/')
                val rows = syncCollections[collection]?.values?.toList().orEmpty()
                buildJsonObject {
                    put("records", JsonArray(rows))
                    put("checkpoint", syncSeq)
                }
            }
            operation.startsWith("POST /v1/sync/") -> {
                val collection = path.removePrefix("/v1/sync/").substringBefore('/')
                val store = syncCollections.getOrPut(collection) { LinkedHashMap() }
                val accepted = mutableListOf<JsonObject>()
                val conflicts = mutableListOf<JsonObject>()
                for (change in body.rows("changes")) {
                    val recordId = checkNotNull(change.text("recordId"))
                    val baseVersion = (change["baseVersion"] as? JsonPrimitive)?.longOrNull ?: 0L
                    val existing = store[recordId]
                    val currentVersion = (existing?.get("version") as? JsonPrimitive)?.longOrNull ?: 0L
                    if (existing != null && currentVersion != baseVersion) {
                        conflicts += existing
                    } else {
                        val nextVersion = currentVersion + 1
                        syncSeq++
                        val stored = buildJsonObject {
                            put("recordId", recordId)
                            put("version", nextVersion)
                            put("deleted", change.flag("deleted"))
                            put("keyVersion", (change["keyVersion"] as? JsonPrimitive)?.longOrNull ?: epoch.toLong().coerceAtLeast(1L))
                            change.text("ciphertext")?.let { put("ciphertext", it) }
                            put("seq", syncSeq)
                        }
                        store[recordId] = stored
                        accepted += buildJsonObject {
                            put("recordId", recordId)
                            put("version", nextVersion)
                        }
                    }
                }
                buildJsonObject {
                    put("seq", syncSeq)
                    put("accepted", JsonArray(accepted))
                    put("applied", JsonArray(emptyList()))
                    put("conflicts", JsonArray(conflicts))
                }
            }
            operation == "GET /v1/prefs" -> buildJsonObject {
                put("prefs", remotePrefs)
                put("seq", 1)
            }
            path == "/v1/backups" -> buildJsonObject {
                put("backups", JsonArray(volumes.map { (id, bytes) -> buildJsonObject {
                    put("package", AppPolicy.STORE); put("n", id); put("size", bytes.size); put("epoch", 1); put("createdAt", 123L)
                } }))
            }
            operation.startsWith("PUT /v1/backups/") -> StoreAccountApi.Empty.also {
                volumes[path.substringAfterLast('/').toLong()] = checkNotNull(request.body)
            }
            operation.startsWith("GET /v1/backups/") -> {
                return@synchronized ServerResponse(200, volumes.getValue(path.substringAfterLast('/').toLong()), null)
            }
            operation in extraRoutes -> extraRoutes.getValue(operation)
            else -> StoreAccountApi.Empty
        }
        if (dropAfter == operation) {
            dropAfter = null
            throw IOException("Synthetic network interruption")
        }
        response(200, value)
    }

    private fun response(status: Int, json: JsonObject) = ServerResponse(status, json.toString().encodeToByteArray(), null)
    private fun error(status: Int, code: String, reason: String? = null) = response(status, buildJsonObject {
        put("error", code)
        if (reason != null) put("reason", reason)
    })

    private fun value(raw: String) = Json.parseToJsonElement(raw) as JsonObject

    private companion object {
        val PUSH_TOKEN_PATTERN = Regex("^[A-Za-z0-9:_.\\-]+$")
    }
}
