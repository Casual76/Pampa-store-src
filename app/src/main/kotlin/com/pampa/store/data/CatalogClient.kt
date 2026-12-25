package com.pampa.store.data

import com.pampa.store.wear.protocol.RepositoryRef
import com.pampa.store.wear.protocol.STORE_INDEX_OWNER
import com.pampa.store.wear.protocol.STORE_INDEX_REPOSITORY
import com.pampa.store.wear.protocol.StoreIndexEntry
import com.pampa.store.wear.protocol.rawUrl
import dev.antigravity.fluidengine.foundation.EngineFlag
import dev.antigravity.fluidengine.foundation.EngineManifestParser
import dev.antigravity.fluidengine.foundation.resolveEngineConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

data class CatalogFetchResult(
    val apps: List<AppEntry>,
    val storeReleases: StoreReleaseChannels,
    val warnings: List<String>,
    val accountOpen: Boolean = false,
)

/**
 * L'interruttore dell'Account Pampa, uno solo per tutti: `engine.flags.accountOpen` nell'indice del catalogo, che lo Store legge già.
 * Chiuso finché l'indice non dice il contrario, quindi anche senza rete e dopo un aggiornamento.
 */
internal val AccountOpen = EngineFlag(key = "accountOpen", default = false)

internal fun accountOpen(index: String): Boolean = runCatching {
    resolveEngineConfig(EngineManifestParser.parse(index), STORE_PACKAGE, fetchedAtEpochMillis = null).isEnabled(AccountOpen)
}.getOrDefault(AccountOpen.default)

private const val STORE_PACKAGE = "com.pampa.store"

class CatalogClient(
    private val storeRepository: RepositoryRef = RepositoryRef(
        repoOwner = STORE_INDEX_OWNER,
        repoName = STORE_INDEX_REPOSITORY,
    ),
    private val httpClient: HttpClient = defaultHttpClient(),
) : AutoCloseable {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun fetchCatalog(): CatalogFetchResult {
        val rootText = fetchText(storeRepository.rawUrl())
        val root = json.parseToJsonElement(rootText).jsonObject
        val appsNode = root["apps"] as? JsonArray ?: JsonArray(emptyList())
        val isIndex = appsNode.firstOrNull()
            ?.let { it as? JsonObject }
            ?.containsKey("repoOwner") == true || root.containsKey("storeReleases")

        val result = if (isIndex) fetchIndexedCatalog(root) else fetchLegacyCatalog(rootText)
        val checked = CachedCatalog(result.apps, result.storeReleases).checkWatchPackages()
        return result.copy(apps = checked.apps, storeReleases = checked.storeReleases, accountOpen = accountOpen(rootText))
    }

    private suspend fun fetchIndexedCatalog(root: JsonObject): CatalogFetchResult = coroutineScope {
        val index = json.decodeFromJsonElement<StoreIndexManifest>(root)
        val warnings = mutableListOf<String>()
        val apps = index.apps.map { indexEntry ->
            async {
                runCatching { fetchApp(indexEntry) }
                    .onFailure { warnings += "${indexEntry.id}: ${it.message ?: "manifest non disponibile"}" }
                    .getOrNull()
            }
        }.awaitAll().filterNotNull()

        CatalogFetchResult(
            apps = apps,
            storeReleases = index.storeReleases,
            warnings = warnings,
        )
    }

    private suspend fun fetchLegacyCatalog(text: String): CatalogFetchResult {
        val manifest = json.decodeFromString<StoreManifest>(text)
        return CatalogFetchResult(
            apps = manifest.apps.map { app ->
                if (app.repository.isConfigured) app else app.copy(repository = storeRepository)
            },
            storeReleases = StoreReleaseChannels(),
            warnings = manifest.warnings,
        )
    }

    private suspend fun fetchApp(indexEntry: StoreIndexEntry): AppEntry {
        val repository = indexEntry.repository()
        val text = fetchText(repository.rawUrl())
        val root = json.parseToJsonElement(text).jsonObject
        val decoded = root["app"]?.let { json.decodeFromJsonElement<AppEntry>(it) }
            ?: json.decodeFromJsonElement<AppEntry>(root)
        require(decoded.id.isNotBlank()) { "id app mancante" }
        // L'indice è la sorgente canonica dell'identificatore. Alcuni manifest storici usano il
        // nome visuale o una diversa capitalizzazione: normalizzarli evita di perdere app sane.
        return decoded.withIndexIdentity(indexEntry)
    }

    private suspend fun fetchText(url: String): String {
        val response = httpClient.get(url) {
            header(HttpHeaders.UserAgent, "PampaStore/${BuildVersion.name}")
        }
        check(response.status.isSuccess()) { "HTTP ${response.status.value}" }
        return response.bodyAsText()
    }

    override fun close() {
        httpClient.close()
    }

    companion object {
        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            expectSuccess = false
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }
    }
}

internal fun AppEntry.withIndexIdentity(indexEntry: StoreIndexEntry): AppEntry =
    copy(id = indexEntry.id, repository = indexEntry.distribution(repository))

object BuildVersion {
    var name: String = "dev"
}
