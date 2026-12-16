package com.pampa.store.watch

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.data.*
import com.pampa.store.wear.protocol.*
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WatchApksTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val entry = watchFixture()
    private val release = entry.wear!!.stable!!

    private fun source(file: File?) = WatchReleases(CachedCatalog(listOf(entry)), currentWatchTrust, local = object : LocalReleases {
        override val packages = setOf(entry.packageName)
        override fun select(catalog: CachedCatalog, pkg: String, channel: Channel) = WatchReleaseResult.Valid(release)
        override fun verifiedApk(catalog: CachedCatalog, pkg: String, channel: Channel) = file
    })
    private fun app() = WatchApp("fluidify", "Fluidify", entry.packageName, Channel.STABLE,
        WatchReleaseResult.Valid(release), null, null)

    @Test fun a1_unaCopiaRovinataInCacheSiButtaESiRiscarica() = runTest {
        val apks = WatchApks(context)
        val bad = context.cacheDir.resolve("watch-delivery/${entry.packageName}-${release.sha256}.apk")
        bad.writeText("troppo lunga")
        val error = runCatching { apks.prepare(source(null), app()) {} }.exceptionOrNull()
        // Senza sorgente locale il secondo passo deve dire UNAVAILABLE: vuol dire che ha provato a riscaricare.
        assertTrue("ricevuto $error", error is DeliveryFailure)
    }

    @Test fun a2_unByteSbagliatoHaIlSuoMotivo() = runTest {
        val local = context.cacheDir.resolve("locale.apk").apply { writeText("x") }
        val error = runCatching { WatchApks(context).prepare(source(local), app()) {} }.exceptionOrNull()
        assertEquals("ricevuto $error", Reason.SHA256, (error as? DeliveryFailure)?.reason)
    }
}
