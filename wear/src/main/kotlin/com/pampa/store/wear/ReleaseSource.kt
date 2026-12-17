package com.pampa.store.wear

import com.pampa.store.wear.protocol.*
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Perché un lavoro senza telefono non è riuscito. Resta sull'orologio: i motivi del protocollo parlano del telefono e
 * un valore nuovo lì romperebbe i telefoni già in giro. [reason] è il motivo del protocollo più vicino.
 */
@Serializable
internal enum class Trouble(val reason: Reason) {
    /** Né telefono né Wi-Fi. */
    NO_WIFI(Reason.NETWORK),
    LOST(Reason.NETWORK),
    /** Indice o manifest irraggiungibili. */
    UNREACHABLE(Reason.NETWORK),
    /** Manifest illeggibile o con una sezione wear non valida. */
    MANIFEST(Reason.UNAVAILABLE),
    NOT_PUBLISHED(Reason.UNAVAILABLE),
    /** La versione mostrata, o il suo APK, non c'è più. */
    WITHDRAWN(Reason.UNAVAILABLE),
    STALLED(Reason.STALLED),
    /** Interrotto dal sistema, dal server o dalla rete: il catalogo aveva risposto. */
    STOPPED(Reason.INSTALLER),
}

internal class OwnFailure(val reason: Reason, val trouble: Trouble? = null) : Exception(reason.name) {
    constructor(trouble: Trouble) : this(trouble.reason, trouble)
}

/** Ciò che la fonte dice di un'app. [trouble] riguarda solo lei e non ferma le altre. */
internal class Listing(
    val repository: RepositoryRef = RepositoryRef(),
    private val trouble: Trouble? = null,
    private val choose: (ReleaseChannel) -> WatchReleaseResult = { WatchReleaseResult.NotPublished },
) {
    fun release(channel: ReleaseChannel): WearRelease {
        trouble?.let { throw OwnFailure(it) }
        return when (val result = choose(channel)) {
            is WatchReleaseResult.Valid -> result.release
            is WatchReleaseResult.DisplayOnly -> throw OwnFailure(Reason.POLICY)
            WatchReleaseResult.NotPublished -> throw OwnFailure(Trouble.NOT_PUBLISHED)
            is WatchReleaseResult.Invalid -> throw if (result.reason == WatchProblem.SIGNERS) OwnFailure(Reason.SIGNERS)
                else OwnFailure(Trouble.MANIFEST)
        }
    }
}

/** Da dove il polso legge e scarica da solo. La variante ne sceglie una: in release solo quella pubblicata. */
internal interface ReleaseSource {
    /** Un controllo solo per tutte le app. Blocca, e lancia [OwnFailure] solo se l'indice non si legge. */
    fun read(packages: Set<String>, connect: Connect, check: () -> Unit): Map<String, Listing>

    /** Blocca. L'APK passa poi dalla copia privata e da [VerifiedApk], come quelli del telefono. */
    fun download(name: String, listing: Listing, release: WearRelease, target: File, connect: Connect, check: () -> Unit)
}

private const val MAX_TEXT = 1024 * 1024

/**
 * L'indice e i manifest pubblici, gli stessi del telefono. Di tutto l'indice si leggono solo i manifest dei repository
 * registrati in [WatchTrust] per le app chieste: gli altri non potrebbero comunque dare un APK installabile.
 */
internal class PublishedSource(private val trust: WatchTrust, private val timeout: Int = 30_000) : ReleaseSource {
    @Serializable
    private data class StoreSection(
        val repository: RepositoryRef = RepositoryRef(STORE_INDEX_OWNER, STORE_INDEX_REPOSITORY),
        @Serializable(with = WearInfoSerializer::class) val wear: WearInfo? = null,
    )

    @Serializable
    private data class Entry(
        val packageName: String = "",
        val repository: RepositoryRef = RepositoryRef(),
        @Serializable(with = WearInfoSerializer::class) val wear: WearInfo? = null,
    )

    private inline fun <T> readable(block: () -> T): T? = try {
        block()
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: StackOverflowError) {
        null
    }

    private infix fun StoreIndexEntry.isIn(repository: RepositoryRef?) =
        repository != null && repoOwner == repository.repoOwner && repoName == repository.repoName

    override fun read(packages: Set<String>, connect: Connect, check: () -> Unit): Map<String, Listing> {
        // Un testo che arriva a gocce non fa mai scattare il limite di una lettura: ce n'è uno per tutto l'elenco.
        val end = System.nanoTime() + 4L * timeout * 1_000_000
        val inTime = {
            check()
            if (System.nanoTime() - end > 0) throw SocketTimeoutException()
        }
        val index = try {
            text(RepositoryRef(STORE_INDEX_OWNER, STORE_INDEX_REPOSITORY).rawUrl(), connect, inTime)
        } catch (_: IOException) {
            throw OwnFailure(Trouble.UNREACHABLE)
        } ?: throw OwnFailure(Trouble.MANIFEST)
        val root = readable { diskJson.parseToJsonElement(index) as? JsonObject } ?: throw OwnFailure(Trouble.MANIFEST)
        // Una voce sbagliata dell'indice non toglie le altre.
        val entries = (root["apps"] as? JsonArray).orEmpty()
            .mapNotNull { readable { diskJson.decodeFromJsonElement<StoreIndexEntry>(it) } }
        val store = if ("storeReleases" !in root) StoreSection()
            else readable { diskJson.decodeFromJsonElement<StoreSection>(root.getValue("storeReleases")) }
        val homes = packages.associateWith(trust::repository)

        val apps = entries.filter { entry -> homes.values.any { entry isIn it } }.map { entry ->
            entry to try {
                val text = text(entry.repository().rawUrl(), connect, inTime)
                text?.let(::app)?.let { Result.success(it) } ?: Result.failure(OwnFailure(Trouble.MANIFEST))
            } catch (_: IOException) {
                Result.failure(OwnFailure(Trouble.UNREACHABLE))
            }
        }
        val names = apps.mapNotNull { (_, app) -> app.getOrNull()?.packageName }
        val duplicates = duplicateWatchPackages(names + if (store?.wear != null) listOf(WatchTrust.STORE_PACKAGE) else emptyList())

        fun listing(name: String, repository: RepositoryRef, wear: WearInfo?) = Listing(repository) { channel ->
            wear?.copy(duplicatePackage = name in duplicates).publishedRelease(name, repository, channel, trust)
        }
        return packages.associateWith { name ->
            val mine = apps.filter { (entry) -> entry isIn homes[name] }
            val found = mine.firstOrNull { (_, app) -> app.getOrNull()?.packageName == name }
            when {
                name == WatchTrust.STORE_PACKAGE -> if (store == null) Listing(trouble = Trouble.MANIFEST)
                    else listing(name, store.repository, store.wear)
                found != null -> found.second.getOrThrow().let { listing(name, found.first.distribution(it.repository), it.wear) }
                mine.isEmpty() -> Listing(trouble = Trouble.NOT_PUBLISHED)
                else -> Listing(trouble = mine.firstNotNullOfOrNull { (it.second.exceptionOrNull() as? OwnFailure)?.trouble }
                    ?: Trouble.MANIFEST)
            }
        }
    }

    private fun app(text: String): Entry? = readable {
        val root = diskJson.parseToJsonElement(text)
        diskJson.decodeFromJsonElement<Entry>((root as? JsonObject)?.get("app") ?: root)
    }

    /** Null se il testo non è accettabile, IOException se non si raggiunge. Qui non si segue nessun redirect. */
    private fun text(url: String, connect: Connect, check: () -> Unit): String? {
        val address = readable { URI.create(url) } ?: return null
        if (address.scheme != "https" || address.host != "raw.githubusercontent.com" || ".." in address.path) return null
        check()
        val connection = open(url, connect)
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10_000
            connection.readTimeout = timeout
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            val bytes = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            connection.inputStream.use { input ->
                while (true) {
                    check()
                    val n = input.read(buffer)
                    if (n < 0) break
                    bytes.write(buffer, 0, n)
                    if (bytes.size() > MAX_TEXT) return null
                }
            }
            return bytes.toByteArray().decodeToString()
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String, connect: Connect) =
        connect(url).apply { setRequestProperty("User-Agent", "PampaStore/${BuildConfig.VERSION_NAME}") }

    override fun download(name: String, listing: Listing, release: WearRelease, target: File, connect: Connect,
        check: () -> Unit) = downloadApk(apkUrl(name, listing.repository, release), target, release.sizeBytes,
        open = { open(it, connect) }, readTimeout = timeout, check = check)
}
