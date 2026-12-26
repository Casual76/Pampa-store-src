package com.pampa.store.account

import com.pampa.store.R
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.crypto.PampaCrypto
import dev.antigravity.fluidengine.account.crypto.PampaCryptoException
import dev.antigravity.fluidengine.account.crypto.PampaEnvelope
import dev.antigravity.fluidengine.account.crypto.PampaLabels
import dev.antigravity.fluidengine.account.host.AccountSession
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.TokenOutcome
import dev.antigravity.fluidengine.account.host.custody.AppKeySet
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyLostException
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyring
import dev.antigravity.fluidengine.account.host.custody.CustodyLockedException
import dev.antigravity.fluidengine.account.host.server.AccountHeaders
import dev.antigravity.fluidengine.account.host.server.AccountServerClient
import dev.antigravity.fluidengine.people.PeopleClient
import dev.antigravity.fluidengine.people.PersonaStore
import dev.antigravity.fluidengine.people.crypto.PersonCard
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Sincronizzazione delle copie cifrate della persona (`K_com(persona)`) e della rubrica (`K_com(rubrica)`) sulle
 * raccolte `/v1/sync/persona` e `/v1/sync/rubrica` dello Store canonico ([AppPolicy.STORE], ambito `sync.data`).
 *
 * - **R3 rispettato:** [pullPersona] legge solo se esiste già una copia remota; non crea mai una persona nuova.
 * - **Rientro e secondo dispositivo:** quando la custodia è aperta, [pullPersona] e [pullRubrica] ripristinano lo stesso
 *   codice `PMP-XXXX-XXXX`, la stessa radice, la stessa rubrica e gli stessi `pid` della Chat invece di creare una
 *   identità nuova.
 * - **Monotonia (R2 / M12):** `importSealed` e `importRubrica` fondono senza tornare mai indietro e rispettano le lapidi;
 *   su conflitto di versione il server rimanda la riga remota, la fondiamo e riproviamo una volta con `version + 1`.
 */
internal class StorePeopleSync(
    private val client: AccountServerClient,
    private val session: AccountSession,
    private val keyring: CustodyKeyring,
    private val versionsFile: File,
) {
    private val mutex = Mutex()

    private data class RemoteRecord(val recordId: String, val version: Long, val deleted: Boolean, val field: String?)

    /** Che cosa ha trovato [findPersona]. */
    enum class PersonaCopy { Restored, None, Locked }

    /** Ripristina (o fonde) la copia cifrata della persona dal server; `true` se sul server c'era una copia valida. */
    suspend fun pullPersona(accountId: String, persona: PersonaStore): Boolean = mutex.withLock {
        if (sharedKeys(PampaLabels.SHARED_PERSONA) == null) return@withLock false
        val token = syncToken() ?: return@withLock false
        restorePersona(accountId, persona, token) == PersonaCopy.Restored
    }

    /**
     * Come [pullPersona], ma per chi sta per creare una persona nuova: una copia che c'è e non si può aprire si dice
     * ([PersonaCopy.Locked]), e un guasto è un'eccezione. «Non lo so» non deve mai sembrare «non c'è».
     */
    suspend fun findPersona(accountId: String, persona: PersonaStore): PersonaCopy = mutex.withLock {
        restorePersona(accountId, persona, syncToken() ?: throw StoreAccountInput(R.string.hub_operation_failed))
    }

    private suspend fun restorePersona(accountId: String, persona: PersonaStore, token: String): PersonaCopy {
        val remote = fetchRecord(COLLECTION_PERSONA, RECORD_PERSONA, token) ?: return PersonaCopy.None
        if (remote.deleted) return PersonaCopy.None
        val field = remote.field ?: throw IOException("la copia della persona è arrivata a metà")
        val keys = sharedKeys(PampaLabels.SHARED_PERSONA) ?: return PersonaCopy.Locked
        persona.importSealed(accountId, field, remote.version) { epoch -> keys.keys[epoch] }
        writeVersion(COLLECTION_PERSONA, remote.version)
        return PersonaCopy.Restored
    }

    /**
     * Carica la copia cifrata della persona su `/v1/sync/persona`, gestendo un eventuale conflitto tramite merge. [live] è un'eccezione se
     * intanto la sessione è cambiata.
     */
    suspend fun pushPersona(accountId: String, persona: PersonaStore, live: () -> Unit): Boolean = mutex.withLock {
        if (!persona.exists) return@withLock false
        val keys = sharedKeys(PampaLabels.SHARED_PERSONA) ?: return@withLock false
        val currentKey = keys.keys[keys.current] ?: return@withLock false
        val token = syncToken() ?: return@withLock false
        var baseVersion = readVersion(COLLECTION_PERSONA)
        for (attempt in 0 until 2) {
            val nextVersion = baseVersion + 1
            val field = persona.exportSealed(accountId, keys.current, currentKey, nextVersion)
            live()
            when (val outcome = pushRecord(COLLECTION_PERSONA, RECORD_PERSONA, baseVersion, keys.current, field, token)) {
                is PushOutcome.Accepted -> {
                    writeVersion(COLLECTION_PERSONA, outcome.version)
                    return@withLock true
                }
                is PushOutcome.Conflict -> {
                    val conflict = outcome.remote
                    if (!conflict.deleted) {
                        // A metà non si sa che cosa ci fosse dentro: passarci sopra può togliere una chiave più nuova.
                        val copy = conflict.field ?: return@withLock false
                        persona.importSealed(accountId, copy, conflict.version) { epoch -> keys.keys[epoch] }
                    }
                    baseVersion = conflict.version
                    writeVersion(COLLECTION_PERSONA, baseVersion)
                }
                PushOutcome.Ignored -> return@withLock false
            }
        }
        false
    }

    /** Ripristina (o fonde) la copia cifrata della rubrica dal server; `true` se sul server c'era una copia valida. */
    suspend fun pullRubrica(accountId: String, people: PeopleClient): Boolean = mutex.withLock {
        if (!people.persona.exists) return@withLock false
        val keys = sharedKeys(PampaLabels.SHARED_RUBRICA) ?: return@withLock false
        val token = syncToken() ?: return@withLock false
        val remote = fetchRecord(COLLECTION_RUBRICA, RECORD_RUBRICA, token) ?: return@withLock false
        if (remote.deleted || remote.field == null) return@withLock false
        people.importRubrica(accountId, remote.field, remote.version) { epoch -> keys.keys[epoch] }
        writeVersion(COLLECTION_RUBRICA, remote.version)
        true
    }

    /**
     * Carica la copia cifrata della rubrica su `/v1/sync/rubrica`.
     *
     * Un elenco ripartito da vuoto non deve prendere il posto di quello buono. Prima si legge la copia del server; se in quello che si
     * sta per mandare manca qualcuno ([losesPeople]) le due si uniscono, e se manca ancora non si manda niente: non inviare è sempre
     * meglio che inviare male.
     *
     * Quando il file era rovinato l'engine lo sa ([PeopleClient.rubricaRestarted]) e non esporta: prima si riprende la copia. Il segno
     * si toglie da qui solo se il server ha risposto per intero e una copia non ce l'ha: non c'è niente da coprire.
     */
    suspend fun pushRubrica(accountId: String, people: PeopleClient, live: () -> Unit): Boolean = mutex.withLock {
        if (!people.persona.exists) return@withLock false
        val keys = sharedKeys(PampaLabels.SHARED_RUBRICA) ?: return@withLock false
        val currentKey = keys.keys[keys.current] ?: return@withLock false
        val token = syncToken() ?: return@withLock false
        var seen = readVersion(COLLECTION_RUBRICA)
        var merged: Long? = null
        for (attempt in 0 until 4) {
            val remote = fetchRecord(COLLECTION_RUBRICA, RECORD_RUBRICA, token)
            val baseVersion = remote?.version ?: 0L
            val copy = remote?.takeIf { !it.deleted }?.let { it.field ?: throw IOException("la copia della rubrica è arrivata a metà") }
            val restarted = people.rubricaRestarted
            if (restarted && copy == null) {
                live()
                people.acceptRestartedRubrica()
            }
            val field = if (restarted && copy != null) null else people.exportRubrica(accountId, keys.current, currentKey, baseVersion + 1)
            if (copy != null) {
                val loses = field == null ||
                    losesPeople(openRubrica(accountId, field, baseVersion + 1, keys), openRubrica(accountId, copy, baseVersion, keys))
                if (loses && merged == baseVersion) return@withLock false
                if (loses || seen != baseVersion) {
                    people.importRubrica(accountId, copy, baseVersion) { epoch -> keys.keys[epoch] }
                    live()
                    writeVersion(COLLECTION_RUBRICA, baseVersion)
                    seen = baseVersion
                    merged = baseVersion
                    continue
                }
            }
            if (field == null) return@withLock false
            live()
            when (val outcome = pushRecord(COLLECTION_RUBRICA, RECORD_RUBRICA, baseVersion, keys.current, field, token)) {
                is PushOutcome.Accepted -> {
                    live()
                    writeVersion(COLLECTION_RUBRICA, outcome.version)
                    return@withLock true
                }
                is PushOutcome.Conflict -> Unit // Intanto ha scritto un altro dispositivo: si rilegge da capo.
                PushOutcome.Ignored -> return@withLock false
            }
        }
        false
    }

    private fun openRubrica(accountId: String, field: String, version: Long, keys: AppKeySet): JsonObject {
        val envelope = PampaEnvelope.parseField(field)
        val key = keys.keys[envelope.epoch] ?: throw PampaCryptoException("manca K_com(rubrica) dell'epoca ${envelope.epoch}")
        val aad = PampaLabels.recordAad(accountId, AppPolicy.STORE, COLLECTION_RUBRICA, RECORD_RUBRICA, version)
        return Json.parseToJsonElement(envelope.open(key, aad).decodeToString()) as JsonObject
    }

    /** Vero se in [mine] manca un contatto di [theirs] che non è stato tolto da qui: chi toglie lascia una lapide più nuova di quella del server. */
    private fun losesPeople(mine: JsonObject, theirs: JsonObject): Boolean {
        fun codes(list: JsonObject) = list.rows("contacts")
            .mapTo(mutableSetOf()) { PersonCard.verify(it.text("card").orEmpty(), it.text("sig").orEmpty()).code }
        fun removedAt(list: JsonObject, code: String) = list.obj("removed")?.number(code) ?: -1L
        return (codes(theirs) - codes(mine)).any { code -> removedAt(mine, code) <= removedAt(theirs, code) }
    }

    fun clearVersions() {
        runCatching { versionsFile.delete() }
        runCatching { File(versionsFile.parentFile, versionsFile.name + ".tmp").delete() }
    }

    private fun sharedKeys(name: String): AppKeySet? = try {
        keyring.sharedKeys(name)
    } catch (_: CustodyLockedException) {
        null
    } catch (_: CustodyKeyLostException) {
        null
    }

    private suspend fun syncToken(): String? = when (val outcome = session.appToken(AppPolicy.STORE, "sync", setOf("sync.data"))) {
        is TokenOutcome.Ok -> outcome.token
        TokenOutcome.Offline -> throw IOException("offline")
        else -> null
    }

    private suspend fun fetchRecord(collection: String, recordId: String, token: String): RemoteRecord? {
        val response = client.call("GET", "/v1/sync/$collection?since=0&limit=50&rescan=1", token = token)
        // Una risposta a metà non è «non c'è niente».
        val records = response["records"] as? JsonArray ?: throw IOException("risposta senza elenco")
        return records.map { parseRecord(it) ?: throw IOException("risposta con una riga a metà") }
            .filter { it.recordId == recordId }
            .maxByOrNull { it.version }
    }

    private sealed interface PushOutcome {
        data class Accepted(val version: Long) : PushOutcome
        data class Conflict(val remote: RemoteRecord) : PushOutcome
        data object Ignored : PushOutcome
    }

    private suspend fun pushRecord(
        collection: String,
        recordId: String,
        baseVersion: Long,
        epoch: Int,
        field: String,
        token: String,
    ): PushOutcome {
        val body = buildJsonObject {
            putJsonArray("changes") {
                addJsonObject {
                    put("recordId", recordId)
                    put("baseVersion", baseVersion)
                    put("deleted", false)
                    put("keyVersion", epoch)
                    put("ciphertext", PampaBase64.encode(field.toByteArray(Charsets.UTF_8)))
                }
            }
        }
        val key = PampaBase64.encode(PampaCrypto.random(18))
        val response = client.call(
            "POST",
            "/v1/sync/$collection",
            body,
            token,
            mapOf(AccountHeaders.IDEMPOTENCY_KEY to key),
        )
        val accepted = ((response["accepted"] as? JsonArray).orEmpty() + (response["applied"] as? JsonArray).orEmpty())
            .mapNotNull { it as? JsonObject }
            .firstOrNull { (it["recordId"] as? JsonPrimitive)?.content == recordId }
        if (accepted != null) {
            val version = (accepted["version"] as? JsonPrimitive)?.longOrNull ?: (baseVersion + 1)
            return PushOutcome.Accepted(version)
        }
        val conflict = (response["conflicts"] as? JsonArray).orEmpty()
            .mapNotNull(::parseRecord)
            .firstOrNull { it.recordId == recordId }
        return if (conflict != null) PushOutcome.Conflict(conflict) else PushOutcome.Ignored
    }

    private fun parseRecord(element: kotlinx.serialization.json.JsonElement): RemoteRecord? {
        val row = element as? JsonObject ?: return null
        val id = (row["recordId"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val version = (row["version"] as? JsonPrimitive)?.longOrNull ?: return null
        val deleted = (row["deleted"] as? JsonPrimitive)?.booleanOrNull ?: false
        val ciphertext = row["ciphertext"]?.takeUnless { it is JsonNull } as? JsonPrimitive
        val field = ciphertext?.takeIf { it.isString }?.content?.let {
            runCatching { PampaBase64.decode(it).decodeToString() }.getOrNull()
        }
        return RemoteRecord(id, version, deleted, field)
    }

    private fun readVersion(collection: String): Long = runCatching {
        if (!versionsFile.exists()) return 0L
        val root = Json.parseToJsonElement(versionsFile.readText()) as? JsonObject ?: return 0L
        (root[collection] as? JsonPrimitive)?.longOrNull ?: 0L
    }.getOrDefault(0L)

    private fun writeVersion(collection: String, version: Long) {
        try {
            val current = runCatching {
                if (versionsFile.exists()) Json.parseToJsonElement(versionsFile.readText()) as? JsonObject else null
            }.getOrNull().orEmpty().toMutableMap()
            current[collection] = JsonPrimitive(version)
            versionsFile.parentFile?.mkdirs()
            val tmp = File(versionsFile.parentFile, versionsFile.name + ".tmp")
            tmp.writeText(JsonObject(current).toString())
            if (!tmp.renameTo(versionsFile)) {
                versionsFile.writeText(JsonObject(current).toString())
                tmp.delete()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    companion object {
        const val COLLECTION_PERSONA = "persona"
        const val RECORD_PERSONA = "chiavi"
        const val COLLECTION_RUBRICA = "rubrica"
        const val RECORD_RUBRICA = "contatti"
    }
}
