package com.pampa.store.wear.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

// Lettura dell'indice e della sezione `app.wear` dei manifest pubblicati. Vale per telefono e polso: un'altra
// copia di queste regole finirebbe per scegliere release diverse sui due lati.

const val STORE_INDEX_OWNER = "Casual76"
const val STORE_INDEX_REPOSITORY = "Pampa-store"
const val STORE_MANIFEST_PATH = "manifest.json"

@Serializable
data class RepositoryRef(
    val repoOwner: String = "",
    val repoName: String = "",
    val manifestPath: String = STORE_MANIFEST_PATH,
    val ref: String = "",
) {
    val branch: String get() = ref.ifBlank { "main" }
    val isConfigured: Boolean get() = repoOwner.isNotBlank() && repoName.isNotBlank()
}

@Serializable
data class StoreIndexEntry(
    val id: String = "",
    val repoOwner: String = "",
    val repoName: String = "",
    val manifestPath: String = STORE_MANIFEST_PATH,
    val ref: String = "",
) {
    /**
     * Un [ref] che è un commit ferma l'app a quella versione, ma solo per gli Store prima della 2.0.0, che leggono [ref] e basta: vedono
     * per primo l'aggiornamento dello Store, e le app dopo. Da qui in poi si legge sempre il ramo del repository.
     */
    fun repository(): RepositoryRef = RepositoryRef(repoOwner, repoName, manifestPath, if (Commit.matches(ref)) "HEAD" else ref)

    /** Da dove si scaricano le release: il repository dichiarato nel manifest, se c'è, altrimenti quello dell'indice. */
    fun distribution(declared: RepositoryRef): RepositoryRef = declared.takeIf { it.isConfigured } ?: repository()
}

private val Commit = Regex("[0-9a-f]{40}")

fun RepositoryRef.rawUrl(): String =
    "https://raw.githubusercontent.com/$repoOwner/$repoName/$branch/$manifestPath"

@Serializable
data class WearInfo(
    val packageName: String = "",
    val signers: List<String> = emptyList(),
    @Serializable(with = WearReleaseSerializer::class)
    val stable: WearRelease? = null,
    @Serializable(with = WearReleaseSerializer::class)
    val beta: WearRelease? = null,
    val history: List<@Serializable(with = WearReleaseSerializer::class) WearRelease> = emptyList(),
    /** Lo decide chi legge il catalogo con [duplicateWatchPackages]. Il manifest non può impostarlo né toglierlo. */
    @Transient val duplicatePackage: Boolean = false,
)

@Serializable
data class WearRelease(
    val version: String = "",
    val versionCode: Long = 0,
    val minSdk: Int = 0,
    val targetSdk: Int = 0,
    val abis: List<String> = emptyList(),
    val releaseTag: String = "",
    val apkAsset: String = "",
    val sizeBytes: Long = 0,
    val sha256: String = "",
    val changelog: String = "",
    val releaseDate: String = "",
)

/**
 * Consuma prima l'intera sezione. Un tipo inatteso non interrompe la lettura del telefono,
 * dell'indice o della cache. Solo una sezione assente o null diventa «non pubblicata».
 */
object WearInfoSerializer : KSerializer<WearInfo> by WearInfo.serializer() {
    override fun deserialize(decoder: Decoder): WearInfo {
        val input = decoder as JsonDecoder
        val element = input.decodeJsonElement()
        return try {
            input.json.decodeFromJsonElement<WearInfo>(element)
        } catch (_: IllegalArgumentException) {
            WearInfo()
        }
    }
}

/** Isola anche i canali fra loro. I numeri del manifest devono essere interi JSON. */
private object WearReleaseSerializer : KSerializer<WearRelease> by WearRelease.serializer() {
    override fun deserialize(decoder: Decoder): WearRelease {
        val input = decoder as JsonDecoder
        val obj = input.decodeJsonElement() as? JsonObject ?: return WearRelease()
        for (field in listOf("versionCode", "minSdk", "targetSdk", "sizeBytes")) {
            val value = obj[field] ?: continue
            if (value !is JsonPrimitive || value.isString || value.content.toLongOrNull() == null) return WearRelease()
        }
        return try {
            input.json.decodeFromJsonElement<WearRelease>(obj)
        } catch (_: IllegalArgumentException) {
            WearRelease()
        }
    }
}

sealed interface WatchReleaseResult {
    data class Valid(val release: WearRelease) : WatchReleaseResult
    data class DisplayOnly(val release: WearRelease) : WatchReleaseResult {
        val reason = WatchProblem.VARIANT
    }
    data object NotPublished : WatchReleaseResult
    data class Invalid(val reason: WatchProblem) : WatchReleaseResult
}

enum class WatchProblem {
    STRUCTURE, PACKAGE, REPOSITORY, DUPLICATE, SIGNERS, VARIANT, VERSION, VERSION_CODE,
    MIN_SDK, TARGET_SDK, ABI, TAG, ASSET, SIZE, SHA256, CONFLICT,
}

enum class WatchVerdict { UNKNOWN, WATCH_AHEAD, UP_TO_DATE, UPDATE_AVAILABLE }

object WatchVersions {
    fun verdict(installedVersionCode: Long?, release: WearRelease?): WatchVerdict = when {
        installedVersionCode == null || installedVersionCode <= 0 || release == null || release.versionCode <= 0 ->
            WatchVerdict.UNKNOWN
        installedVersionCode > release.versionCode -> WatchVerdict.WATCH_AHEAD
        installedVersionCode < release.versionCode -> WatchVerdict.UPDATE_AVAILABLE
        else -> WatchVerdict.UP_TO_DATE
    }
}

/** I pacchetti Pampa dichiarati più di una volta fra app e Store: nessuna delle loro sezioni wear è affidabile. */
fun duplicateWatchPackages(packages: List<String>): Set<String> = packages.groupingBy { it }.eachCount()
    .filter { (pkg, count) -> count > 1 && WatchTrust.published.catalogPackageName(pkg) != null }.keys

private val native64 = setOf("arm64-v8a", "x86_64")
private val supportedAbis = native64 + setOf("armeabi-v7a", "x86")
private val digest = Regex("[0-9a-fA-F]{64}")
private val safeSegment = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,254}")

fun WearRelease.problem(): WatchProblem? = when {
    this == WearRelease() -> WatchProblem.STRUCTURE
    version.isBlank() -> WatchProblem.VERSION
    versionCode <= 0 -> WatchProblem.VERSION_CODE
    minSdk < 33 -> WatchProblem.MIN_SDK
    targetSdk < 35 -> WatchProblem.TARGET_SDK
    abis.isNotEmpty() && (abis.any { it !in supportedAbis } || abis.none { it in native64 }) -> WatchProblem.ABI
    !safeSegment.matches(releaseTag) || ".." in releaseTag -> WatchProblem.TAG
    !safeSegment.matches(apkAsset) || ".." in apkAsset || !apkAsset.endsWith(".apk") -> WatchProblem.ASSET
    sizeBytes !in 1..MAX_APK_BYTES -> WatchProblem.SIZE
    !digest.matches(sha256) -> WatchProblem.SHA256
    else -> null
}

/** Che cosa impedisce a un orologio di usare una release valida. Si guarda prima di scaricare. */
fun WearRelease.problemOn(sdk: Int, abis: Collection<String>): Reason? = when {
    sdk < minSdk -> Reason.SDK
    this.abis.isNotEmpty() && this.abis.none { it in abis } -> Reason.ABI
    else -> null
}

fun WearInfo?.select(
    expectedPackage: String,
    repository: RepositoryRef,
    channel: ReleaseChannel,
    trust: WatchTrust,
): WatchReleaseResult {
    if (this == null) return WatchReleaseResult.NotPublished
    if (this == WearInfo()) return WatchReleaseResult.Invalid(WatchProblem.STRUCTURE)
    if (packageName.isBlank() || packageName != expectedPackage) return WatchReleaseResult.Invalid(WatchProblem.PACKAGE)
    if (duplicatePackage) return WatchReleaseResult.Invalid(WatchProblem.DUPLICATE)
    if (!trust.matchesRepository(packageName, repository.repoOwner, repository.repoName)) {
        return WatchReleaseResult.Invalid(WatchProblem.REPOSITORY)
    }
    if (!trust.matches(packageName, signers)) return WatchReleaseResult.Invalid(WatchProblem.SIGNERS)

    // L'identità dei byte per uno stesso codice vale anche fra canali e nello storico.
    val seen = mutableMapOf<Long, String>()
    for (release in listOfNotNull(stable, beta) + history) {
        if (release.versionCode <= 0 || !digest.matches(release.sha256)) continue
        val previous = seen.put(release.versionCode, release.sha256)
        if (previous != null && !previous.equals(release.sha256, ignoreCase = true)) {
            return WatchReleaseResult.Invalid(WatchProblem.CONFLICT)
        }
    }

    val candidates = if (channel == ReleaseChannel.STABLE) listOfNotNull(stable) else listOfNotNull(stable, beta)
    val best = candidates.filter { it.problem() == null }.maxByOrNull { it.versionCode }
    if (best != null) return WatchReleaseResult.Valid(best.copy(sha256 = best.sha256.lowercase()))
    val problem = candidates.firstNotNullOfOrNull { it.problem() } ?: return WatchReleaseResult.NotPublished
    return WatchReleaseResult.Invalid(problem)
}

/** Nessuna variante locale è installabile da un manifest remoto, neppure con la firma di prova giusta. */
fun WearInfo?.publishedRelease(
    expectedPackage: String,
    repository: RepositoryRef,
    channel: ReleaseChannel,
    trust: WatchTrust,
): WatchReleaseResult {
    val result = select(expectedPackage, repository, channel, WatchTrust.published)
    return if (result is WatchReleaseResult.Valid && trust !== WatchTrust.published) {
        WatchReleaseResult.DisplayOnly(result.release)
    } else result
}
