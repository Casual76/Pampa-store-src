package com.pampa.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.data.Channel
import com.pampa.store.data.DownloadState
import com.pampa.store.data.QueueEntry
import com.pampa.store.data.StoreManifest
import com.pampa.store.data.StorePersistence
import com.pampa.store.platform.sha256Hex
import dev.antigravity.fluidengine.transfer.InMemoryFluidTransferStore
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Un'app tolta dal catalogo mentre qualcosa la nomina ancora: la categoria scelta, un download in pausa, la copia salvata. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class ShorterCatalogTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val apk = "apk-di-prova".toByteArray()
    private val sha = File.createTempFile("corto", ".apk", app.cacheDir).run { writeBytes(apk); sha256Hex(this).also { delete() } }
    private val stays = fixtureApp("resta", sizeBytes = apk.size.toLong(), sha256 = sha).copy(category = "Strumenti")
    private val leaves = fixtureApp("esce", sizeBytes = apk.size.toLong(), sha256 = sha).copy(category = "Giochi")
    private val full = Json.encodeToString(StoreManifest(listOf(stays, leaves)))
    private val short = Json.encodeToString(StoreManifest(listOf(stays)))

    @After
    fun cleanUp() = runBlocking { StorePersistence(app).writePendingApkInstalls(emptyList()) }

    @Test
    fun theChosenCategoryAndThePausedDownloadSurvive() = withServer { url ->
        var now = full
        StoreEngineFixture(app, emptyList(), url, catalogNow = { now }).use { fixture ->
            fixture.catalogReady()
            fixture.engine.setCategory("Giochi")
            val file = fixture.pause()

            now = short
            fixture.engine.refreshCatalog()
            withTimeout(10_000) { fixture.engine.uiState.first { state -> state.apps.map { it.entry.id } == listOf("resta") && !state.isRefreshing } }
            val state = fixture.engine.uiState.value
            assertNull(state.selectedCategory)
            assertNull(state.error)
            assertNull(state.warning)
            assertNull(fixture.engine.app("esce"))
            assertTrue(state.updateQueue.single().state is DownloadState.Paused)

            fixture.finish(file)
        }
    }

    @Test
    fun aDownloadLeftPausedFinishesEvenAfterARestart() = withServer { url ->
        val records = InMemoryFluidTransferStore()
        val file = StoreEngineFixture(app, emptyList(), url, records = records, catalogNow = { full }).use { fixture ->
            fixture.catalogReady()
            fixture.pause()
        }
        StoreEngineFixture(app, emptyList(), url, records = records, catalogNow = { short }).use { fixture ->
            fixture.catalogReady()
            withTimeout(10_000) { fixture.engine.uiState.first { state -> state.updateQueue.map(QueueEntry::appId) == listOf("esce") } }
            assertEquals(listOf("resta"), fixture.engine.uiState.value.apps.map { it.entry.id })
            fixture.finish(file)
        }
    }

    private suspend fun StoreEngineFixture.pause(): File {
        engine.installApp("esce", Channel.STABLE)
        val request = waitForDownload("esce").request
        engine.pauseTransfer(request.id)
        waitForState("esce") { it is DownloadState.Paused }
        return request.file
    }

    private suspend fun StoreEngineFixture.finish(file: File) {
        registerArchive(file, leaves.packageName, leaves.stable!!.version)
        engine.resumeTransfer(records.load().single().request.id)
        transfers.settle()
        transfers.runQueue()
        waitForState("esce") { it is DownloadState.Installed }
    }

    private fun withServer(block: suspend (String) -> Unit) = runBlocking<Unit> {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setBody(Buffer().write(apk))
            }
            server.start()
            block(server.url("/apk").toString())
        }
    }
}
