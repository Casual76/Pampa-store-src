package com.pampa.store.account

import android.content.Context
import com.pampa.store.BuildConfig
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
import java.nio.file.Files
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

open class AccountTestApplication : PampaStoreApplication() {
    internal lateinit var testHost: StoreAccountHost
    internal override val accountHost get() = testHost
}

/** Quante volte è nato Firebase. Nella build che si pubblica la sua classe non c'è nemmeno. */
internal fun firebaseApps(context: Context): Int {
    val type = runCatching { Class.forName("com.google.firebase.FirebaseApp") }.getOrNull()
    check((type != null) == BuildConfig.GOOGLE_LIBRARIES) { "Firebase e GOOGLE_LIBRARIES non vanno d'accordo" }
    return (type?.getMethod("getApps", Context::class.java)?.invoke(null, context) as List<*>?)?.size ?: 0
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

/**
 * Il percorso c'è ma risponde con un errore che non è «non esiste», come un disco che per un attimo non legge: un collegamento
 * che punta a se stesso. Vale anche per chi prova da amministratore, a cui togliere i permessi non basta.
 */
internal inline fun File.whileUnreadable(block: () -> Unit) {
    val real = File(parentFile, "$name.vero")
    check(renameTo(real))
    Files.createSymbolicLink(toPath(), toPath())
    try {
        block()
    } finally {
        Files.deleteIfExists(toPath())
        check(real.renameTo(this))
    }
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

/** Senza [prf] il gestore dice «no» alla creazione. Con [prfAtCreation] falso lì non ne parla nemmeno, e dà il valore al primo accesso. */
internal class TestCredentials(
    private val prf: Boolean = true,
    private val prfAtCreation: Boolean = true,
    private val id: String = "dGVzdA",
    /** Il gestore ne ha già una di questo account: come `InvalidStateError`, non ne crea un'altra. */
    private val exists: Boolean = false,
) : AccountCredentials {
    val first = PampaBase64.encode(ByteArray(32) { 0x3e })
    var googleCalls = 0
    var creations = 0
    var assertions = 0

    override suspend fun passkey(options: String, create: Boolean): dev.antigravity.fluidengine.auth.FluidPasskeyResult {
        check(Json.parseToJsonElement(options) is JsonObject)
        if (create && exists) throw CredentialStopped("Ce n'è già una", exists = true)
        val data = PampaBase64.encode(ByteArray(37).also { it[32] = 0x1d })
        val extension = when {
            !prf -> if (create) ""","clientExtensionResults":{"prf":{"enabled":false}}""" else ""
            create && !prfAtCreation -> ""
            else -> ""","clientExtensionResults":{"prf":{"enabled":true,"results":{"first":"$first"}}}"""
        }
        val wire = """{"id":"$id","rawId":"$id","type":"public-key","response":{"clientDataJSON":"e30","authenticatorData":"$data","signature":"dGVzdA"}$extension}"""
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
    var waitUntil = 86_400_000L
    /** Come sul server: il codice di recupero vale una volta, e chi ci è entrato non ha altre conferme da dare e fa uscire gli altri solo dopo 24 ore. */
    private val spentCodes = mutableSetOf<String>()
    /** Codice, chiave e nome del dispositivo entrato: la stessa coppia può ripetere finché [repeatOpen] e la sessione è di recupero. */
    private var redeemed: Triple<String, String, String>? = null
    /** Quanto l'orologio del server è avanti su quello del telefono. */
    var clockAheadMillis = 0L
    /** Le risposte al profilo senza `Date`: l'ora si scopre solo da quelle a `redeem`. */
    var hidesTheTime = false
    /** Le passkey registrate, nella forma di `GET /v1/methods`. Alla creazione dell'account il nome non c'è. */
    val passkeys = mutableListOf<JsonObject>()
    /** La riga di questo dispositivo non c'è più, come dopo il ripristino da una copia: non è una revoca. */
    var forgotten = false
    var nextAccount = TestAccount
    /** Con la chiave del dispositivo il rinnovo si controlla davvero, ora compresa. */
    var refreshKey: JsonObject? = null
    /** Il server nuovo: il codice vale finché non si aggiunge una passkey. Entrare con una che c'è già non lo consuma. */
    var codeOutlivesSignIn = false
    /** Un token che il server non accetta più, anche se per il telefono vale ancora. */
    var staleToken: String? = null
    var repeatOpen = true
    var failOnce: Pair<String, Int>? = null
    private var recoverySession = false
    /** In eliminazione fino a quando: intanto il server apre solo il profilo, l'uscita e l'annullamento. */
    var deletingUntil: Long? = null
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
    /** Risposte decise dalla prova: vincono su quelle del server finto. */
    var extraRoutes: Map<String, JsonObject> = emptyMap()
    var offline = false
    /** Chiamata prima di rispondere, fuori dal blocco del server: serve a fermare una richiesta a metà. */
    @Volatile var before: suspend (String) -> Unit = {}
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

    override suspend fun execute(baseUrl: String, request: ServerRequest): ServerResponse {
        before("${request.method} ${request.path.substringBefore('?')}")
        return answer(baseUrl, request)
    }

    private fun now() = System.currentTimeMillis() + clockAheadMillis

    private fun answer(baseUrl: String, request: ServerRequest): ServerResponse = synchronized(this) {
        showTime = !hidesTheTime || request.path != "/v1/account"
        requests += request
        if (offline) throw IOException("Synthetic offline")
        val path = request.path.substringBefore('?')
        val operation = "${request.method} $path"
        val body = request.body?.decodeToString()?.let {
            if (request.contentType == "application/octet-stream") null else Json.parseToJsonElement(it) as JsonObject
        } ?: StoreAccountApi.Empty
        if (secretIn(body)) return@synchronized error(400, "bad_request", "secret_in_request")
        // I nomi come li controlla il server: da 1 a 40, niente a capo. Un campo col nome sbagliato non viene letto.
        val named = when {
            operation.startsWith("PATCH /v1/passkeys/") -> listOf(body.text("nickname"))
            operation.startsWith("PATCH /v1/devices/") -> listOf(body.text("name"))
            path == "/v1/passkeys/register/options" || operation == "PATCH /v1/account" -> listOf(body.text("displayName"))
            else -> listOfNotNull(body.obj("device")?.let { it.text("name").orEmpty() })
        }
        if (named.any { it == null || it.trim().length !in 1..40 || it.any(Char::isISOControl) }) return@synchronized error(400, "bad_request")
        if (operation == strongRoute) {
            strongRoute = null
            return@synchronized error(403, "reauth_required")
        }
        if (operation == waitRoute) {
            val action = if (operation == "DELETE /v1/recovery") "recovery.remove" else if (path.startsWith("/v1/devices")) "devices.sign_out_others" else "recovery.replace"
            return@synchronized response(202, buildJsonObject {
                put("pendingId", "pnd_test")
                put("executeAt", waitUntil)
                put("action", action)
            })
        }
        if (logoutRevokedReason != null && operation == "POST /v1/session/logout") {
            return@synchronized error(401, "session_revoked", logoutRevokedReason)
        }
        if (revoked && (path == "/v1/session/refresh" || path == "/v1/account")) {
            return@synchronized error(401, "session_revoked", "remote")
        }
        if (staleToken?.let { request.headers["authorization"]?.endsWith(it) } == true) return@synchronized error(401, "unauthorized")
        if (path == "/v1/session/refresh" && refreshKey?.let {
                !deviceProofHolds(request.headers[AccountHeaders.DEVICE_PROOF], baseUrl.trimEnd('/') + path, it, body.text("refreshToken").orEmpty(), now())
            } == true
        ) return@synchronized error(401, "unauthorized")
        // Chi rientra riceve un numero nuovo ([nextDevice]) e da lì in poi è riconosciuto.
        if (forgotten && (path == "/v1/session/refresh" || request.headers["authorization"]?.endsWith(nextDevice) == false)) {
            return@synchronized error(401, "unauthorized")
        }
        if (path == "/v1/account" && "authorization" !in request.headers) return@synchronized error(401, "unauthorized")
        if (path == "/v1/account/restore" && deletingUntil?.let { it <= now() } == true) return@synchronized error(409, "conflict", "delete_started")
        if (deletingUntil != null && !path.startsWith("/v1/reauth/") && !path.startsWith("/v1/session/") && path != "/v1/account" &&
            path != "/v1/account/restore" && path != "/v1/recovery/redeem"
        ) return@synchronized error(403, "forbidden")
        if (recoverySession && path.startsWith("/v1/reauth/")) return@synchronized error(403, "forbidden")
        if (recoverySession && operation == "POST /v1/devices/sign-out-others") return@synchronized response(202, buildJsonObject {
            put("pendingId", "pnd_others")
            put("executeAt", System.currentTimeMillis() + 86_400_000L)
            put("action", "devices.sign_out_others")
        })
        failOnce?.takeIf { it.first == operation }?.let {
            failOnce = null
            return@synchronized error(it.second, "unavailable")
        }
        if (path == "/v1/recovery/redeem") {
            val auth = body.text("auth").orEmpty()
            val key = body.obj("device")?.get("deviceKey").toString()
            val again = recoverySession && repeatOpen && redeemed?.let { it.first == auth && it.second == key } == true &&
                deviceProofHolds(request.headers[AccountHeaders.DEVICE_PROOF], baseUrl.trimEnd('/') + path, body.obj("device")?.obj("deviceKey"), auth, now())
            if (!again) {
                if (!spentCodes.add(auth) && !codeOutlivesSignIn) return@synchronized error(401, "unauthorized")
                redeemed = Triple(auth, key, nextDevice)
                recoverySession = true
                if (!codeOutlivesSignIn) recoveryAuthorized = false
            }
        }
        if (path == "/v1/passkeys/add/verify" || path == "/v1/passkeys/login/verify" || operation == "POST /v1/google/link") recoverySession = false
        if (path == "/v1/passkeys/add/verify" && codeOutlivesSignIn) recoveryAuthorized = false
        if (path == "/v1/passkeys/add/verify" || path == "/v1/passkeys/register/verify") passkeys += buildJsonObject {
            put("id", checkNotNull(body.obj("credential")?.text("id")))
            put("nickname", JsonNull)
            put("provider", JsonNull)
            put("synced", true)
            put("createdAt", now())
            put("lastUsedDay", JsonNull)
        }
        val value = when {
            operation in extraRoutes -> extraRoutes.getValue(operation)
            path.endsWith("/options") -> value("""{"challengeId":"chl_test","options":{"challenge":"dGVzdA"}}""")
            operation == "GET /v1/methods" -> buildJsonObject {
                put("recovery", recoveryAuthorized)
                put("passkeys", JsonArray(passkeys.map { JsonObject(it + ("prfDoor" to JsonPrimitive("prf:${it.text("id")}" in doors))) }))
            }
            operation.startsWith("PATCH /v1/passkeys/") -> StoreAccountApi.Empty.also {
                val id = path.substringAfterLast('/')
                passkeys.replaceAll { if (it.text("id") == id) JsonObject(it + ("nickname" to JsonPrimitive(checkNotNull(body.text("nickname"))))) else it }
            }
            path == "/v1/passkeys/register/verify" || path == "/v1/passkeys/login/verify" ->
                JsonObject(loginPayload(nextDevice, accountId = nextAccount) - "displayName")
            operation == "POST /v1/devices/sign-out-others" -> StoreAccountApi.Empty.also {
                extraRoutes["GET /v1/devices"]?.let { list ->
                    extraRoutes = extraRoutes + ("GET /v1/devices" to buildJsonObject { put("devices", JsonArray(list.rows("devices").filter { it.flag("current") })) })
                }
            }
            path == "/v1/google/login" -> JsonObject(loginPayload(nextDevice) - "displayName").also { google = true }
            path == "/v1/google/nonce" -> value("""{"nonce":"fake-nonce","nonceId":"chl_google"}""")
            operation == "POST /v1/google/link" -> StoreAccountApi.Empty.also { google = true }
            path == "/v1/recovery/redeem" -> JsonObject(
                loginPayload(redeemed?.third ?: nextDevice, kind = "recovery") - "displayName" + buildJsonObject {
                    put("status", if (deletingUntil == null) "active" else "deleting")
                    deletingUntil?.let { put("deleteAfter", it) }
                },
            )
            operation == "POST /v1/account/restore" -> StoreAccountApi.Empty.also { deletingUntil = null }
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
                put("status", if (deletingUntil == null) "active" else "deleting")
                deletingUntil?.let { put("deleteAfter", it) }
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
                    path.endsWith("/info") -> value("""{"transferId":"$id","state":"waiting","device":{"id":"$SecondDevice","name":"New phone","createdAt":1},"expiresAt":2}""")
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
            else -> StoreAccountApi.Empty
        }
        if (dropAfter == operation) {
            dropAfter = null
            throw IOException("Synthetic network interruption")
        }
        response(200, value)
    }

    private var showTime = true
    private fun response(status: Int, json: JsonObject) = ServerResponse(status, json.toString().encodeToByteArray(), if (showTime) now() else null)
    private fun error(status: Int, code: String, reason: String? = null) = response(status, buildJsonObject {
        put("error", code)
        if (reason != null) put("reason", reason)
    })

    private fun value(raw: String) = Json.parseToJsonElement(raw) as JsonObject

    /** Quello che non deve mai partire dal telefono: il server lo rifiuta a qualunque profondità. */
    private fun secretIn(element: kotlinx.serialization.json.JsonElement?): Boolean = when (element) {
        is JsonObject -> element.keys.any { it in setOf("code", "recoveryCode", "seed", "doorSeed", "prfOutput") } ||
            element.obj("prf")?.containsKey("results") == true || element.values.any(::secretIn)
        is JsonArray -> element.any(::secretIn)
        is JsonPrimitive -> element.isString && element.content.replace("-", "").replace(" ", "").matches(Regex("[A-Z2-7]{26}"))
        else -> false
    }

    private companion object {
        val PUSH_TOKEN_PATTERN = Regex("^[A-Za-z0-9:_.\\-]+$")
    }
}

/** La prova del dispositivo come la controlla il server: firma della chiave dichiarata, indirizzo, ora (± 5 minuti) e codice. */
internal fun deviceProofHolds(proof: String?, url: String, key: JsonObject?, bound: String, now: Long): Boolean {
    val parts = proof?.split('.')?.takeIf { it.size == 3 } ?: return false
    fun number(name: String) = java.math.BigInteger(1, PampaBase64.decode(checkNotNull(key?.text(name))))
    val curve = java.security.AlgorithmParameters.getInstance("EC").run {
        init(java.security.spec.ECGenParameterSpec("secp256r1"))
        getParameterSpec(java.security.spec.ECParameterSpec::class.java)
    }
    val public = java.security.KeyFactory.getInstance("EC")
        .generatePublic(java.security.spec.ECPublicKeySpec(java.security.spec.ECPoint(number("x"), number("y")), curve))
    val signed = java.security.Signature.getInstance("SHA256withECDSAinP1363Format").run {
        initVerify(public)
        update("${parts[0]}.${parts[1]}".encodeToByteArray())
        verify(PampaBase64.decode(parts[2]))
    }
    val claims = Json.parseToJsonElement(PampaBase64.decode(parts[1]).decodeToString()) as JsonObject
    val hash = PampaBase64.encode(java.security.MessageDigest.getInstance("SHA-256").digest(bound.encodeToByteArray()))
    return signed && claims.text("htm") == "POST" && claims.text("htu") == url && claims.text("rth") == hash &&
        kotlin.math.abs(checkNotNull(claims.number("iat")) * 1000 - now) <= 300_000
}
