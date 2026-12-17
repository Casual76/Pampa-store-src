package com.pampa.store

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.FeatureInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.Channel
import com.pampa.store.data.LocalWatchCatalog
import com.pampa.store.data.PUBLIC_SIGNER
import com.pampa.store.data.StoreApp
import com.pampa.store.data.StoreReleaseChannels
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.currentWatchTrust
import com.pampa.store.data.watchFixture
import com.pampa.store.data.watchRelease
import com.pampa.store.platform.sha256Hex
import com.pampa.store.ui.awaitCatalogAppId
import com.pampa.store.wear.protocol.RepositoryRef
import com.pampa.store.wear.protocol.WatchProblem
import com.pampa.store.wear.protocol.WatchReleaseResult
import com.pampa.store.wear.protocol.WatchTrust
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchDebugTest {
    private val published = watchFixture()
    private val pkg = "dev.pampa.fluidify.e4"
    private val pc = "d7a409a3686ee645449d08741e8015af3f2fef436058167b0b86b6003e12497e"
    private val vm = "f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe"

    @Test
    fun ilLinkE4RaggiungeLaVocePubblicata() = runBlocking {
        fun target(name: String) = StoreDeepLinks.destination(Intent(Intent.ACTION_VIEW, Uri.parse("pampastore://watch/$name")))
        val destination = target(pkg)
        assertEquals(StoreDestination.App(published.packageName, pkg), destination)
        val catalog = flowOf(StoreUiState(apps = listOf(StoreApp(published)), isLoading = false))
        val app = destination as StoreDestination.App
        assertEquals("pampastore://watch/$pkg", StoreDeepLinks.uri(app).toString())
        assertEquals("fluidify", catalog.awaitCatalogAppId(app.packageName, app.watchPackageName))
        val wrong = StoreApp(published.copy(repository = RepositoryRef("other", "Fluidify")))
        for (apps in listOf(listOf(wrong), listOf(StoreApp(published), wrong))) {
            val invalid = flowOf(StoreUiState(apps = apps, isLoading = false))
            assertNull(invalid.awaitCatalogAppId(app.packageName, app.watchPackageName))
        }
        assertNull(target("$pkg/x"))
        for (invalid in listOf("dev.pampa.fluidify", "$pkg.dev", "dev.pampa.altra.debug")) {
            assertEquals(StoreDestination.UnknownWatch(invalid), target(invalid))
        }
    }

    @Test
    fun appEStorePubblicatiSonoVisibiliSoloInAnteprima() {
        val store = StoreReleaseChannels(wear = watchFixture("com.pampa.store").wear)
        for (result in listOf(published.watchRelease(Channel.STABLE), store.watchRelease(Channel.STABLE))) {
            assertEquals(WatchProblem.VARIANT, (result as WatchReleaseResult.DisplayOnly).reason)
            assertEquals(published.wear?.stable, result.release)
        }
    }

    @Test
    fun unaVarianteDiProvaRemotaNonSiInstalla() {
        assertTrue(watchFixture(pkg, pc).watchRelease(Channel.STABLE) is WatchReleaseResult.Invalid)
        for (suffix in listOf(".debug", ".dev", ".e4")) {
            assertEquals(published.packageName, currentWatchTrust.catalogPackageName(published.packageName + suffix))
        }
        assertFalse(currentWatchTrust.matches(published.packageName, listOf(PUBLIC_SIGNER)))
        assertFalse(currentWatchTrust.matches(pkg, listOf(vm)))
        assertFalse(currentWatchTrust.matches("dev.pampa.fluidify.dev", listOf(pc)))
        assertTrue(currentWatchTrust.matches("dev.pampa.fluidweather.debug", listOf(vm)))
        assertTrue(currentWatchTrust.matches("com.pampa.store.debug", listOf(pc)))
        assertFalse(currentWatchTrust.matches("com.pampa.store.debug", listOf(vm)))
        assertFalse(currentWatchTrust.matches("dev.pampa.pampai.debug", listOf(vm)))
        assertFalse(currentWatchTrust.matches("dev.antigravity.classevivaexpressive.debug", listOf(pc)))
        assertTrue(currentWatchTrust.matches("dev.antigravity.classevivaexpressive.debug", listOf(vm)))
        for (probe in listOf("dev.pampa.fluidweather.dev", "dev.antigravity.classevivaexpressive.dev")) {
            assertTrue(currentWatchTrust.matches(probe, listOf(pc)))
            assertFalse(currentWatchTrust.matches(probe, listOf(vm)))
        }
    }

    @Test
    fun soloManifestEApkLocaliPerLaVarianteEsatta() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = requireNotNull(context.getExternalFilesDir(null))
        val manifest = dir.resolve("watch-catalog.json")
        val catalog = CachedCatalog(listOf(published))
        val bundled = LocalWatchCatalog.load(context)
        assertEquals(setOf(pkg, "dev.pampa.fluidweather.debug", "dev.pampa.pampai.debug",
            "dev.antigravity.classevivaexpressive.debug", "com.pampa.store.debug"), bundled.packages)
        assertEquals(WatchReleaseResult.NotPublished, bundled.select(catalog, pkg, Channel.STABLE))
        val apk = dir.resolve("app-wear.apk").apply { writeText("prova") }
        val release = requireNotNull(published.wear?.stable).copy(sizeBytes = apk.length(), sha256 = sha256Hex(apk))
        val local = requireNotNull(watchFixture(pkg, pc).wear).copy(stable = release)
        fun select(name: String = pkg) = LocalWatchCatalog.load(context).select(catalog, name, Channel.STABLE)
        try {
            manifest.writeText(Json.encodeToString(listOf(local)))
            assertEquals(WatchReleaseResult.Valid(release), select())
            assertEquals(WatchReleaseResult.Invalid(WatchProblem.VARIANT), select(published.packageName))
            assertNull(LocalWatchCatalog.load(context).verifiedApk(catalog, pkg, Channel.STABLE))
            manifest.writeText(Json.encodeToString(listOf(local, local)))
            assertEquals(WatchReleaseResult.Invalid(WatchProblem.DUPLICATE), select())
            manifest.writeText(Json.encodeToString(listOf(local.copy(signers = listOf(PUBLIC_SIGNER)))))
            assertEquals(WatchReleaseResult.Invalid(WatchProblem.SIGNERS), select())
            manifest.writeText(Json.encodeToString(listOf(published.wear)))
            assertEquals(WatchReleaseResult.Invalid(WatchProblem.VARIANT), select(published.packageName))
            manifest.writeText("{")
            assertTrue(LocalWatchCatalog.load(context).packages.isEmpty())
        } finally {
            manifest.delete()
            apk.delete()
        }
    }

    @Test
    @Config(sdk = [26, 35])
    @Suppress("DEPRECATION")
    fun ilFileLocaleDeveAvereNomeFirmaEMarcatoriDellaVariante() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = requireNotNull(context.getExternalFilesDir(null))
        val manifest = dir.resolve("watch-catalog.json")
        val apk = dir.resolve("app-wear.apk").apply { writeText("prova") }
        val catalog = CachedCatalog(listOf(published))
        val hash = sha256Hex(apk)
        val trust = WatchTrust.testing(setOf(".e4"), mapOf(pkg to setOf(hash)))
        val release = requireNotNull(published.wear?.stable).copy(versionCode = 42, sizeBytes = apk.length(), sha256 = hash)
        val local = requireNotNull(watchFixture(pkg, hash).wear).copy(stable = release)
        val info = PackageInfo().apply {
            packageName = pkg
            versionCode = 42
            signatures = arrayOf(Signature(apk.readBytes()))
            reqFeatures = arrayOf(FeatureInfo().apply { name = PackageManager.FEATURE_WATCH })
            applicationInfo = ApplicationInfo().apply {
                metaData = Bundle().apply { putBoolean("com.pampa.store.WEAR_APK", true) }
            }
        }
        try {
            manifest.writeText(Json.encodeToString(listOf(local)))
            val source = LocalWatchCatalog.load(context, trust)
            fun verified(): java.io.File? {
                if (Build.VERSION.SDK_INT >= 28) {
                    info.signingInfo = SigningInfo().also { shadowOf(it).setSignatures(info.signatures) }
                }
                shadowOf(context.packageManager).setPackageArchiveInfo(apk.canonicalPath, info)
                return source.verifiedApk(catalog, pkg, Channel.STABLE)
            }
            assertEquals(apk.canonicalFile, verified())
            info.applicationInfo!!.metaData = null
            assertNull(verified())
            info.applicationInfo!!.metaData = Bundle().apply { putBoolean("com.pampa.store.WEAR_APK", true) }
            if (Build.VERSION.SDK_INT >= 28) info.longVersionCode = (1L shl 32) + 42 else info.versionCode = 43
            assertNull(verified())
            if (Build.VERSION.SDK_INT >= 28) info.longVersionCode = 42 else info.versionCode = 42
            apk.writeText("altro")
            assertNull(verified())
            apk.writeText("prova!")
            assertNull(verified())
            apk.writeText("prova")
            assertEquals(apk.canonicalFile, verified())
            info.packageName = published.packageName
            assertNull(verified())
            info.packageName = pkg
            info.signatures = arrayOf(Signature(byteArrayOf(1)))
            assertNull(verified())
            info.signatures = arrayOf(Signature(apk.readBytes()))
            info.reqFeatures = null
            assertNull(verified())
        } finally {
            manifest.delete()
            apk.delete()
        }
    }
}
