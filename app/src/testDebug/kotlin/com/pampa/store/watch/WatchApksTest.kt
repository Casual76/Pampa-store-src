package com.pampa.store.watch

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.data.*
import com.pampa.store.platform.sha256Hex
import com.pampa.store.watch.adb.StoreArchive
import com.pampa.store.wear.protocol.DeliveryFailure
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.WatchReleaseResult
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
    private val pkg = "dev.pampa.fluidweather.debug"
    private val entry = watchFixture(pkg)
    private val local = context.cacheDir.resolve("locale.apk").apply { writeText("x") }
    private val release = entry.wear!!.stable!!.copy(sha256 = sha256Hex(local))
    private val app = WatchApp(entry.id, entry.name, pkg, Channel.STABLE, WatchReleaseResult.Valid(release), null, null)
    private var archive = StoreArchive(pkg, listOf(WATCH_VM_SIGNER), release.versionCode, release.minSdk, release.targetSdk,
        release.abis.toSet(), true, true)
    private val apks = WatchApks(context) { archive }
    private val cache = context.cacheDir.resolve("watch-delivery")
    private val file = cache.resolve("$pkg-${release.sha256}.apk")
    private var reads = 0
    private val source = WatchReleases(CachedCatalog(listOf(entry)), currentWatchTrust, local = object : LocalReleases {
        override val packages = setOf(pkg)
        override fun select(catalog: CachedCatalog, pkg: String, channel: Channel) = WatchReleaseResult.Valid(release)
        override fun verifiedApk(catalog: CachedCatalog, pkg: String, channel: Channel): File {
            reads++
            return local
        }
    })

    private suspend fun failure(): Reason? =
        (runCatching { apks.prepare(source, app) {} }.exceptionOrNull() as? DeliveryFailure)?.reason

    @Test fun unaCopiaRovinataInCacheSiButtaESiRiscarica() = runTest {
        file.writeText("troppo lunga")
        apks.prepare(source, app) {}.use { assertEquals("x", it.file.readText()) }
        file.writeText("y")
        apks.prepare(source, app) {}.use { assertEquals("x", it.file.readText()) }
        assertEquals(2, reads)
    }

    @Test fun unByteSbagliatoHaIlSuoMotivo() = runTest {
        local.writeText("y")
        assertEquals(Reason.SHA256, failure())
        local.writeText("xy")
        assertEquals(Reason.SIZE, failure())
        assertFalse(file.exists())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun firmaDiversaSuiByteNuovi() = runTest {
        archive = archive.copy(signers = listOf(PUBLIC_SIGNER))
        assertEquals(Reason.SIGNERS, failure())
        assertFalse(file.exists())
    }

    @Test fun firmaRicontrollataAncheSuUnaCopiaIntegra() = runTest {
        apks.prepare(source, app) {}.close()
        archive = archive.copy(signers = listOf(PUBLIC_SIGNER))
        assertEquals(Reason.SIGNERS, failure())
        assertFalse(file.exists())
    }

    @Test fun laPuliziaSegueLaVerificaERispettaGliAltriPacchetti() = runTest {
        val old = cache.resolve("$pkg-${"1".repeat(64)}.apk").apply { writeText("1") }
        val other = cache.resolve("$pkg.altro-${"2".repeat(64)}.apk").apply { writeText("2") }
        local.writeText("y")
        assertEquals(Reason.SHA256, failure())
        assertTrue(old.exists())
        local.writeText("x")
        repeat(2) { apks.prepare(source, app) {}.close() }
        assertEquals(2, reads)
        assertFalse(old.exists())
        assertTrue(other.exists())
    }
}
