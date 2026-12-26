package com.pampa.store

import android.app.Application
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.data.DownloadState
import com.pampa.store.data.StoreEventTone
import com.pampa.store.data.StorePersistence
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
class QueuedVersionTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @After
    fun cleanUp() = runBlocking { StorePersistence(app).writePendingApkInstalls(emptyList()) }

    @Test
    fun stessoNomeBloccaIlCodicePrecedenteMaLasciaReinstallareQuelloInUso() = runBlocking {
        val entry = fixtureApp()
        val current = entry.stable!!.copy(versionCode = 7)
        shadowOf(app.packageManager).apply {
            setCanRequestPackageInstalls(true)
            installPackage(PackageInfo().apply {
                packageName = entry.packageName
                versionName = current.version
                longVersionCode = 7
            })
        }
        StoreEngineFixture(app, listOf(entry)).use { fixture ->
            fixture.catalogReady()
            val engine = fixture.engine
            engine.installVersion(entry.id, current.copy(versionCode = 6))
            assertTrue(engine.uiState.value.updateQueue.isEmpty())
            engine.installVersion(entry.id, current)
            assertEquals(current, engine.uiState.value.updateQueue.single().explicitVersion)
            assertNull(engine.uiState.value.pendingReinstall)
            assertNull(shadowOf(app).nextStartedActivity)
        }
    }

    @Test
    fun aggiornareNonRiprendeIlVecchioFileInPausaConLoStessoNome() = runBlocking {
        val entry = fixtureApp()
        val latest = entry.stable!!.copy(versionCode = 8)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        StoreEngineFixture(app, listOf(entry.copy(stable = latest))).use { fixture ->
            fixture.catalogReady()
            val engine = fixture.engine
            engine.installVersion(entry.id, latest.copy(versionCode = 7, sha256 = "0".repeat(64)))
            val old = fixture.waitForDownload(entry.id).request
            engine.pauseTransfer(old.id)
            fixture.waitForState(entry.id) { it is DownloadState.Paused }
            engine.updateOne(entry.id)
            fixture.transfers.settle()
            assertEquals(FluidTransferState.Cancelled, fixture.transfers.item(old.id)?.state)
            withTimeout(10_000) { fixture.transfers.items.first { items -> items.any { it.id != old.id } } }
            assertEquals(8L, StorePersistence(app).readPendingApkInstalls().single().version.versionCode)
        }
    }

    /** Un download in pausa cominciato quando il catalogo non diceva ancora il codice: è lo stesso file, e si riprende. */
    @Test
    fun ilFileInPausaRestaBuonoQuandoIlCatalogoNeDiceIlCodice() = runBlocking {
        val entry = fixtureApp()
        val latest = entry.stable!!.copy(versionCode = 8)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        StoreEngineFixture(app, listOf(entry.copy(stable = latest))).use { fixture ->
            fixture.catalogReady()
            val engine = fixture.engine
            engine.installVersion(entry.id, latest.copy(versionCode = null))
            val old = fixture.waitForDownload(entry.id).request
            engine.pauseTransfer(old.id)
            fixture.waitForState(entry.id) { it is DownloadState.Paused }
            engine.updateOne(entry.id)
            fixture.transfers.settle()
            assertEquals(old.id, fixture.transfers.items.first().single().id)
            assertEquals(FluidTransferState.Queued, fixture.transfers.item(old.id)?.state)
        }
    }

    @Test
    fun laCronologiaNonDisinstallaConUnAggiornamentoInCoda() = runBlocking {
        val b = fixtureApp("seconda", version = "3.0")
        shadowOf(app.packageManager).apply {
            setCanRequestPackageInstalls(true)
            installPackage(PackageInfo().apply { packageName = b.packageName; versionName = "2.0" })
        }
        StoreEngineFixture(app, listOf(fixtureApp("prima"), b)).use { fixture ->
            val engine = fixture.engine
            fixture.catalogReady()
            // Il primo download non parte finché la prova non avvia i trasferimenti.
            engine.updateOne("prima")
            fixture.waitForDownload("prima")
            engine.updateOne(b.id)
            val queued = engine.uiState.value.updateQueue.single { it.appId == b.id }
            assertTrue(queued.isWaiting)
            val notice = async(Dispatchers.Unconfined) { engine.events.first() }
            engine.installVersion(b.id, fixtureApp(version = "1.0").stable!!)

            assertNull(shadowOf(app).nextStartedActivity)
            assertNull(engine.uiState.value.pendingReinstall)
            assertEquals(queued, engine.uiState.value.updateQueue.single { it.appId == b.id })
            assertTrue(notice.isCompleted)
            assertEquals(StoreEventTone.Warning, notice.await().tone)
            assertTrue(b.name in notice.await().message)
        }
    }
}
