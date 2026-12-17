package com.pampa.store.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.pampa.store.platform.archivePackageInfo
import com.pampa.store.platform.verifyApkFileMetadata
import com.pampa.store.wear.protocol.WatchProblem
import com.pampa.store.wear.protocol.WatchReleaseResult
import com.pampa.store.wear.protocol.WatchTrust
import com.pampa.store.wear.protocol.WearInfo
import com.pampa.store.wear.protocol.select
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.json.Json

/** La chiave debug del PC: è lì che si compilano le build dello Store per i dispositivi. */
internal const val WATCH_PC_SIGNER = "d7a409a3686ee645449d08741e8015af3f2fef436058167b0b86b6003e12497e"

/** Solo debug e collaudo, su un thread di I/O. Il manifest locale può scegliere una build, mai aggiungere fiducia. */
internal class LocalWatchCatalog private constructor(
    private val context: Context,
    private val directory: File?,
    private val entries: List<WearInfo>,
    private val trust: WatchTrust,
) {
    val packages: Set<String> get() = entries.mapTo(mutableSetOf()) { it.packageName }

    fun select(catalog: CachedCatalog, packageName: String, channel: Channel): WatchReleaseResult {
        val base = trust.catalogPackageName(packageName)
            ?: return WatchReleaseResult.Invalid(WatchProblem.VARIANT)
        if (base == packageName) return WatchReleaseResult.Invalid(WatchProblem.VARIANT)
        val variants = entries.filter { it.packageName == packageName }
        val apps = catalog.apps.filter { it.packageName == base }
        if (variants.size > 1 || apps.size > 1 || (base == WatchTrust.STORE_PACKAGE && apps.isNotEmpty())) {
            return WatchReleaseResult.Invalid(WatchProblem.DUPLICATE)
        }
        val repository = if (base == WatchTrust.STORE_PACKAGE) catalog.storeReleases.repository
            else apps.singleOrNull()?.repository ?: return WatchReleaseResult.Invalid(WatchProblem.PACKAGE)
        return variants.singleOrNull().select(packageName, repository, channel.watch, trust)
    }

    /** Nessun URL remoto. Il polso deve comunque riverificare i byte scritti nella sessione. */
    @Suppress("DEPRECATION")
    fun verifiedApk(catalog: CachedCatalog, packageName: String, channel: Channel): File? {
        val release = (select(catalog, packageName, channel) as? WatchReleaseResult.Valid)?.release ?: return null
        val dir = directory ?: return null
        return runCatching {
            val file = dir.resolve(release.apkAsset).canonicalFile
            require(file.parentFile == dir.canonicalFile)
            require(verifyApkFileMetadata(file, release.sizeBytes, release.sha256))
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else PackageManager.GET_SIGNATURES
            val info = requireNotNull(context.packageManager.archivePackageInfo(file.path, flags))
            require(info.packageName == packageName)
            require(info.reqFeatures.orEmpty().any { it.name == PackageManager.FEATURE_WATCH })
            require(info.applicationInfo?.metaData?.getBoolean("com.pampa.store.WEAR_APK") == true)
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                require(info.longVersionCode == release.versionCode)
                info.signingInfo?.apkContentsSigners
            } else {
                require(info.versionCode.toLong() == release.versionCode)
                info.signatures
            }
            val signers = signatures.orEmpty().map { signature ->
                MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
            }
            require(trust.matches(packageName, signers))
            file
        }.getOrNull()
    }

    companion object {
        private const val NAME = "watch-catalog.json"
        private val json = Json { ignoreUnknownKeys = true }

        fun load(context: Context, trust: WatchTrust = currentWatchTrust): LocalWatchCatalog {
            val directory = context.getExternalFilesDir(null)
            val override = directory?.resolve(NAME)
            val entries = try {
                val text = if (directory != null && override != null && override.exists()) {
                    require(override.isFile && override.length() <= 1024 * 1024 && override.canonicalFile.parentFile == directory.canonicalFile)
                    override.readText()
                } else {
                    context.assets.open(NAME).bufferedReader().use { it.readText() }
                }
                json.decodeFromString<List<WearInfo>>(text)
            } catch (_: IOException) {
                emptyList()
            } catch (_: IllegalArgumentException) {
                emptyList()
            }
            return LocalWatchCatalog(context.applicationContext, directory, entries, trust)
        }
    }
}
