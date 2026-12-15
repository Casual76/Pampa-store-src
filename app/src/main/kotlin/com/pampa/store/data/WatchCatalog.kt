package com.pampa.store.data

import com.pampa.store.BuildConfig
import com.pampa.store.wear.protocol.MAX_APK_BYTES
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

@Serializable
data class WearInfo(
    val packageName: String = "",
    val signers: List<String> = emptyList(),
    @Serializable(with = WearReleaseSerializer::class)
    val stable: WearRelease? = null,
    @Serializable(with = WearReleaseSerializer::class)
    val beta: WearRelease? = null,
    val history: List<WearRelease> = emptyList(),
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
internal object WearInfoSerializer : KSerializer<WearInfo> by WearInfo.serializer() {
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
    data object NotPublished : WatchReleaseResult
    data class Invalid(val reason: WatchProblem) : WatchReleaseResult
}

enum class WatchProblem {
    STRUCTURE, PACKAGE, SIGNERS, VERSION, VERSION_CODE, MIN_SDK, TARGET_SDK, TAG, ASSET, SIZE, SHA256, CONFLICT,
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

fun AppEntry.watchRelease(channel: Channel): WatchReleaseResult = wear.select(packageName, channel)

fun StoreReleaseChannels.watchRelease(channel: Channel): WatchReleaseResult =
    wear.select(BuildConfig.APPLICATION_ID, channel)

private val digest = Regex("[0-9a-fA-F]{64}")
private val safeSegment = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,254}")

private fun WearRelease.problem(): WatchProblem? = when {
    this == WearRelease() -> WatchProblem.STRUCTURE
    version.isBlank() -> WatchProblem.VERSION
    versionCode <= 0 -> WatchProblem.VERSION_CODE
    minSdk < 33 -> WatchProblem.MIN_SDK
    targetSdk < 35 -> WatchProblem.TARGET_SDK
    !safeSegment.matches(releaseTag) || ".." in releaseTag -> WatchProblem.TAG
    !safeSegment.matches(apkAsset) || ".." in apkAsset || !apkAsset.endsWith(".apk") -> WatchProblem.ASSET
    sizeBytes !in 1..MAX_APK_BYTES -> WatchProblem.SIZE
    !digest.matches(sha256) -> WatchProblem.SHA256
    else -> null
}

private fun WearInfo?.select(expectedPackage: String, channel: Channel): WatchReleaseResult {
    if (this == null) return WatchReleaseResult.NotPublished
    if (this == WearInfo()) return WatchReleaseResult.Invalid(WatchProblem.STRUCTURE)
    if (packageName.isBlank() || packageName != expectedPackage) return WatchReleaseResult.Invalid(WatchProblem.PACKAGE)
    if (!WatchTrust.current.matches(packageName, signers)) return WatchReleaseResult.Invalid(WatchProblem.SIGNERS)

    // L'identità dei byte per uno stesso codice vale anche fra canali e nello storico.
    val seen = mutableMapOf<Long, String>()
    for (release in sequenceOf(stable, beta).filterNotNull() + history.asSequence()) {
        if (release.versionCode <= 0 || !digest.matches(release.sha256)) continue
        val previous = seen.put(release.versionCode, release.sha256)
        if (previous != null && !previous.equals(release.sha256, ignoreCase = true)) {
            return WatchReleaseResult.Invalid(WatchProblem.CONFLICT)
        }
    }

    val candidates = if (channel == Channel.STABLE) listOfNotNull(stable) else listOfNotNull(stable, beta)
    val best = candidates.filter { it.problem() == null }.maxByOrNull { it.versionCode }
    if (best != null) return WatchReleaseResult.Valid(best.copy(sha256 = best.sha256.lowercase()))
    val problem = candidates.firstNotNullOfOrNull { it.problem() } ?: return WatchReleaseResult.NotPublished
    return WatchReleaseResult.Invalid(problem)
}
