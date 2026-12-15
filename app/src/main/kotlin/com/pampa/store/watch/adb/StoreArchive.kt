package com.pampa.store.watch.adb

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.pampa.store.BuildConfig
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.Channel
import com.pampa.store.data.WatchReleaseResult
import com.pampa.store.data.WearRelease
import com.pampa.store.data.currentWatchTrust
import com.pampa.store.platform.archivePackageInfo
import com.pampa.store.platform.verifyApkFileMetadata
import com.pampa.store.wear.protocol.MAX_APK_BYTES
import com.pampa.store.wear.protocol.WatchTrust
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class StoreArchive(
    val packageName: String, val signers: List<String>, val version: Long, val minSdk: Int, val targetSdk: Int,
    val abis: Set<String>, val watch: Boolean, val marked: Boolean,
) {
    fun matches(expected: String, release: WearRelease, trust: WatchTrust): Boolean =
        expected == packageName && trust.catalogPackageName(expected) == WatchTrust.STORE_PACKAGE &&
            trust.matches(expected, signers) && version == release.versionCode &&
            minSdk >= 33 && minSdk == release.minSdk && targetSdk >= 35 && targetSdk == release.targetSdk &&
            abis == release.abis.toSet() && watch && marked
}

internal fun WatchReleaseResult.requireStoreRelease() = when (this) {
    is WatchReleaseResult.Valid -> release
    WatchReleaseResult.NotPublished -> throw WatchFailure(WatchAdbFailure.NoRelease)
    else -> throw WatchFailure(WatchAdbFailure.InvalidApk)
}

/** Il source set sceglie l'unica origine consentita. Si ispeziona sempre la copia nel deposito privato. */
internal suspend fun prepareStore(context: Context, catalog: CachedCatalog, channel: Channel): StoreApk {
    val file = File.createTempFile("watch-store-", ".apk", context.cacheDir)
    try {
        val release = obtainStore(context, catalog, channel, file)
        currentCoroutineContext().ensureActive()
        val valid = runCatching {
            release.sizeBytes in 1..MAX_APK_BYTES && verifyApkFileMetadata(file, release.sizeBytes, release.sha256) &&
                inspect(context, file).matches(BuildConfig.APPLICATION_ID, release, currentWatchTrust)
        }.getOrDefault(false)
        if (!valid) throw WatchFailure(WatchAdbFailure.InvalidApk)
        return StoreApk(file, release)
    } catch (error: Throwable) {
        file.delete()
        throw error
    }
}

@Suppress("DEPRECATION")
private fun inspect(context: Context, file: File): StoreArchive {
    val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    val flags = if (modern) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val info = requireNotNull(context.packageManager.archivePackageInfo(file.path, flags))
    val app = requireNotNull(info.applicationInfo)
    require(info.splitNames.isNullOrEmpty())
    val signatures = if (modern) info.signingInfo?.apkContentsSigners else info.signatures
    val abis = ZipFile(file).use { zip ->
        zip.entries().asSequence().map { it.name }
            .filter { it.startsWith("lib/") && it.endsWith(".so") }
            .map { it.substringAfter('/').substringBefore('/') }.toSet()
    }
    return StoreArchive(
        info.packageName,
        signatures.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() },
        if (modern) info.longVersionCode else info.versionCode.toLong(),
        app.minSdkVersion, app.targetSdkVersion, abis,
        info.reqFeatures.orEmpty().any { it.name == PackageManager.FEATURE_WATCH },
        app.metaData?.getBoolean("com.pampa.store.WEAR_APK") == true,
    )
}

internal fun StoreApk.verify(input: FileInputStream) {
    val digest = MessageDigest.getInstance("SHA-256")
    if (release.sizeBytes !in 1..MAX_APK_BYTES || input.channel.size() != release.sizeBytes) {
        throw WatchFailure(WatchAdbFailure.InvalidApk)
    }
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buffer)
        if (n == -1) break
        digest.update(buffer, 0, n)
    }
    if (!digest.digest().hex().equals(release.sha256, true)) throw WatchFailure(WatchAdbFailure.InvalidApk)
    input.channel.position(0)
}

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
