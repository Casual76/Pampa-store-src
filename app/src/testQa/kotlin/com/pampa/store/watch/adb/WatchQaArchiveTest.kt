package com.pampa.store.watch.adb

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import androidx.test.core.app.ApplicationProvider
import com.android.apksig.ApkVerifier
import com.pampa.store.BuildConfig
import com.pampa.store.data.*
import com.pampa.store.platform.archivePackageInfo
import com.pampa.store.platform.sha256Hex
import com.pampa.store.wear.protocol.WatchReleaseResult
import com.pampa.store.wear.protocol.WatchTrust
import com.pampa.store.wear.protocol.WearInfo
import com.pampa.store.wear.protocol.WearRelease
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplicationPackageManager

// Robolectric 4.17 restituisce solo le firme inserite in ShadowSigningInfo. Il parser Android
// legge il manifest, apksig verifica ciascun file (anche la copia privata) e fornisce i certificati.
@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class WatchArchivePackageManager : ShadowApplicationPackageManager() {
    @Implementation
    override fun getPackageArchiveInfo(path: String, flags: Int): PackageInfo? {
        val signing = PackageManager.GET_SIGNING_CERTIFICATES
        val info = super.getPackageArchiveInfo(path, flags and signing.inv()) ?: return null
        if (flags and signing != 0) {
            val result = ApkVerifier.Builder(File(path)).build().verify()
            if (!result.isVerified) return null
            info.signingInfo = SigningInfo().also {
                shadowOf(it).setSignatures(result.signerCertificates.map { cert -> Signature(cert.encoded) }.toTypedArray())
            }
        }
        return info
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [WatchArchivePackageManager::class])
class WatchQaArchiveTest {
    @Test fun `QA accetta solo lo Store Wear locale firmato VM e ignora la pubblicazione`() = runBlocking {
        val pkg = "com.pampa.store.debug"
        val vm = "f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe"
        assertFalse(BuildConfig.DEBUG)
        assertEquals(pkg, BuildConfig.APPLICATION_ID)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = requireNotNull(app.getExternalFilesDir(null))
        val catalog = CachedCatalog(storeReleases = StoreReleaseChannels(wear = watchFixture(WatchTrust.STORE_PACKAGE).wear))
        val manifest = dir.resolve("watch-catalog.json")
        val apk = dir.resolve("store-wear.apk")
        try {
            File(requireNotNull(System.getProperty("pampa.watchTestApk"))).copyTo(apk, overwrite = true)
            val abis = ZipFile(apk).use { zip ->
                zip.entries().asSequence().map { it.name }.filter { it.startsWith("lib/") && it.endsWith(".so") }
                    .map { it.split('/')[1] }.distinct().toList()
            }
            val info = requireNotNull(app.packageManager.archivePackageInfo(apk.absolutePath))
            val attributes = requireNotNull(info.applicationInfo)
            val release = WearRelease(
                requireNotNull(info.versionName), info.longVersionCode, attributes.minSdkVersion, attributes.targetSdkVersion,
                abis, "qa", apk.name, apk.length(), sha256Hex(apk),
            )
            val local = WearInfo(pkg, listOf(vm), stable = release)
            assertTrue(catalog.storeReleases.watchRelease(Channel.STABLE) is WatchReleaseResult.DisplayOnly)
            for (bad in listOf(
                local.copy(packageName = WatchTrust.STORE_PACKAGE, signers = listOf(PUBLIC_SIGNER)),
                local.copy(packageName = "dev.pampa.fluidweather.debug"),
                local.copy(signers = listOf(PUBLIC_SIGNER)),
                local.copy(stable = release.copy(versionCode = release.versionCode + 1)),
                local.copy(stable = release.copy(sha256 = "0".repeat(64))),
            )) {
                manifest.writeText(Json.encodeToString(listOf(bad)))
                val result = runCatching { prepareStore(app, catalog, Channel.STABLE) }
                assertTrue(result.exceptionOrNull() is WatchFailure)
            }
            manifest.writeText(Json.encodeToString(listOf(local)))
            val checked = requireNotNull(app.packageManager.archivePackageInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES))
            assertEquals(pkg, checked.packageName)
            assertEquals(1, checked.signingInfo?.apkContentsSigners?.size)
            assertTrue(checked.reqFeatures.orEmpty().any { it.name == PackageManager.FEATURE_WATCH })
            assertTrue(checked.applicationInfo?.metaData?.getBoolean("com.pampa.store.WEAR_APK") == true)
            val prepared = prepareStore(app, catalog, Channel.STABLE)
            try {
                assertEquals(app.cacheDir.canonicalFile, prepared.file.canonicalFile.parentFile)
                assertEquals(release, prepared.release)
                prepared.file.inputStream().use { prepared.verify(it) }
            } finally {
                prepared.file.delete()
            }
        } finally {
            manifest.delete()
            apk.delete()
        }
        Unit
    }
}
