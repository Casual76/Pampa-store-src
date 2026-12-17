package com.pampa.store.wear

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.wear.protocol.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LocalSourceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val home = checkNotNull(app.getExternalFilesDir(null))
    private val name = "dev.pampa.fluidweather.debug"
    private val signer = "f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe"
    private val source = releaseSource(app)
    private val nowhere: Connect = { error("la build di prova non usa la rete: $it") }

    private fun catalog(asset: String = "meteo.apk", signers: String = signer, copies: Int = 1) {
        val entry = """{"packageName":"$name","signers":["$signers"],"stable":{"version":"2","versionCode":2,"minSdk":33,
            "targetSdk":36,"releaseTag":"locale","apkAsset":"$asset","sizeBytes":4,"sha256":"${"a".repeat(64)}"}}"""
        home.resolve("watch-catalog.json").writeText(List(copies) { entry }.joinToString(",", "[", "]"))
    }
    private fun read() = source.read(setOf(name, "dev.pampa.fluidify.e4"), nowhere) {}
    private fun failure(block: () -> Unit) = assertThrows(OwnFailure::class.java) { block() }

    @Test fun leggeIDatiLocaliSenzaRete() {
        assertTrue(source is LocalSource)
        assertEquals(Trouble.UNREACHABLE, failure { read() }.trouble)
        catalog()
        val found = read()
        val release = found.getValue(name).release(ReleaseChannel.STABLE)
        assertEquals(2, release.versionCode)
        assertEquals(Trouble.NOT_PUBLISHED, failure { found.getValue("dev.pampa.fluidify.e4").release(ReleaseChannel.BETA) }.trouble)
        val target = File.createTempFile("prova", ".apk", app.cacheDir)
        assertEquals(Reason.UNAVAILABLE, assertThrows(DeliveryFailure::class.java) {
            source.download(name, found.getValue(name), release, target, nowhere) {}
        }.reason)
        home.resolve("meteo.apk").writeText("byte")
        source.download(name, found.getValue(name), release, target, nowhere) {}
        assertEquals("byte", target.readText())
    }

    @Test fun ilFileNonAggiungeFiducia() {
        catalog(signers = "b".repeat(64))
        assertEquals(Reason.SIGNERS, failure { read().getValue(name).release(ReleaseChannel.STABLE) }.reason)
        catalog(copies = 2)
        assertEquals(Trouble.MANIFEST, failure { read().getValue(name).release(ReleaseChannel.STABLE) }.trouble)
        catalog(asset = "../fuori.apk")
        assertEquals(Trouble.MANIFEST, failure { read().getValue(name).release(ReleaseChannel.STABLE) }.trouble)
        home.resolve("watch-catalog.json").writeText("{")
        assertEquals(Trouble.MANIFEST, failure { read() }.trouble)
    }
}
