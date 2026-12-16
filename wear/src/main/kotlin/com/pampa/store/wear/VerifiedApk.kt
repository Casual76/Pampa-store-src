package com.pampa.store.wear

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import com.pampa.store.wear.protocol.MAX_APK_BYTES
import com.pampa.store.wear.protocol.Offer
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.WatchTrust
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.coroutines.cancellation.CancellationException

internal data class Archive(
    val packageName: String, val signers: List<String>, val version: Long, val minSdk: Int, val targetSdk: Int,
    val abis: Set<String>, val watch: Boolean, val marked: Boolean, val split: Boolean,
) {
    fun problem(offer: Offer, trust: WatchTrust, sdk: Int, supported: Set<String>): Reason? = when {
        packageName != offer.packageName || split -> Reason.PACKAGE
        !trust.matches(packageName, signers) -> Reason.SIGNERS
        version != offer.versionCode -> Reason.VERSION
        !watch || !marked -> Reason.NOT_WEAR
        minSdk !in 33..sdk || targetSdk < 35 -> Reason.SDK
        abis.isNotEmpty() && (abis.any { it !in allowedAbis } ||
            abis.none { it == "arm64-v8a" || it == "x86_64" } || abis.none { it in supported }) -> Reason.ABI
        else -> null
    }

    private companion object {
        val allowedAbis = setOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
    }
}

internal class Rejected(val reason: Reason) : Exception()

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
internal fun Signature.sha256(): String = MessageDigest.getInstance("SHA-256").digest(toByteArray()).hex()

internal fun File.digest(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().hex()
}

internal fun writeChecked(input: InputStream, output: OutputStream, offer: Offer, active: () -> Boolean) {
    val digest = DigestOutputStream(output, MessageDigest.getInstance("SHA-256"))
    val buffer = ByteArray(64 * 1024)
    var count = 0L
    while (true) {
        if (!active()) throw CancellationException()
        val n = input.read(buffer)
        if (n < 0) break
        count += n
        if (count > offer.sizeBytes) throw Rejected(Reason.SIZE)
        digest.write(buffer, 0, n)
    }
    if (count != offer.sizeBytes) throw Rejected(Reason.SIZE)
    if (!digest.messageDigest.digest().hex().equals(offer.sha256, true)) throw Rejected(Reason.SHA256)
}

internal class VerifiedApk private constructor(
    val file: File,
    val offer: Offer,
    val signers: List<String>,
    val lineage: Set<String>,
    val version: String,
) {
    fun keep(target: File): VerifiedApk {
        Files.move(file.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return VerifiedApk(target, offer, signers, lineage, version)
    }

    companion object {
        fun verify(context: Context, file: File, offer: Offer, trust: WatchTrust): VerifiedApk {
            if (offer.sizeBytes !in 1..MAX_APK_BYTES || file.length() != offer.sizeBytes) throw Rejected(Reason.SIZE)
            if (!file.digest().equals(offer.sha256, true)) throw Rejected(Reason.SHA256)
            val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_CONFIGURATIONS or
                PackageManager.GET_META_DATA or PackageManager.GET_PERMISSIONS
            val info = context.packageManager.getPackageArchiveInfo(
                file.path, PackageManager.PackageInfoFlags.of(flags.toLong()),
            ) ?: throw Rejected(Reason.PACKAGE)
            val app = info.applicationInfo ?: throw Rejected(Reason.PACKAGE)
            val signers = info.signingInfo?.apkContentsSigners.orEmpty().map { it.sha256() }
            val abis = ZipFile(file).use { zip ->
                zip.entries().asSequence().map { it.name }
                    .filter { it.startsWith("lib/") && it.endsWith(".so") }
                    .map { it.substringAfter('/').substringBefore('/') }.toSet()
            }
            val archive = Archive(
                info.packageName, signers, info.longVersionCode, app.minSdkVersion, app.targetSdkVersion, abis,
                info.reqFeatures.orEmpty().any { it.name == PackageManager.FEATURE_WATCH },
                app.metaData?.getBoolean("com.pampa.store.WEAR_APK") == true,
                !info.splitNames.isNullOrEmpty() || !app.splitSourceDirs.isNullOrEmpty(),
            )
            archive.problem(offer, trust, Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.toSet())?.let { throw Rejected(it) }
            if (info.packageName != context.packageName &&
                android.Manifest.permission.REQUEST_INSTALL_PACKAGES in info.requestedPermissions.orEmpty()
            ) throw Rejected(Reason.POLICY)
            val lineage = info.signingInfo?.signingCertificateHistory.orEmpty().map { it.sha256() }.toSet()
            return VerifiedApk(file, offer, signers, lineage,
                info.versionName?.takeIf { it.isNotBlank() } ?: info.longVersionCode.toString())
        }
    }
}
