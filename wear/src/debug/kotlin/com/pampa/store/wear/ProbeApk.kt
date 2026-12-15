package com.pampa.store.wear

import android.content.Context
import android.content.pm.PackageManager
import java.io.File

internal const val PROBE = "com.pampa.store.wearprobe"

internal data class ProbeFile(val name: String, val versionCode: Long? = null, val error: String? = null)

/** In O1 la sola destinazione consentita è la sonda firmata con la chiave dello Store debug. */
internal fun Context.readProbe(file: File, name: String): WearApk {
    val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_CONFIGURATIONS or PackageManager.GET_META_DATA
    val info = requireNotNull(packageManager.getPackageArchiveInfo(file.path, PackageManager.PackageInfoFlags.of(flags.toLong()))) {
        "APK illeggibile"
    }
    require(info.packageName == PROBE && info.longVersionCode in 1L..2L) { "Sonda non riconosciuta" }
    require(info.reqFeatures?.any { it.name == PackageManager.FEATURE_WATCH } == true &&
        info.applicationInfo?.metaData?.getBoolean("com.pampa.store.WEAR_APK") == true
    ) { "APK non per orologio" }
    val signer = requireNotNull(info.signingInfo?.apkContentsSigners?.singleOrNull()) { "Firma mancante o multipla" }
    require(packageManager.hasSigningCertificate(packageName, signer.toByteArray(), PackageManager.CERT_INPUT_RAW_X509)) {
        "Firma diversa dallo Store"
    }
    return WearApk(name, info.packageName, info.longVersionCode, signer.sha256())
}
