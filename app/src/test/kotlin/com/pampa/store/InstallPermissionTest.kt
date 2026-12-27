package com.pampa.store

import android.app.Application
import android.content.pm.PackageInfo
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.data.BlockedInstall
import com.pampa.store.data.BlockedInstalls
import com.pampa.store.data.Channel
import com.pampa.store.data.DownloadState
import com.pampa.store.data.STORE_APP_ID
import com.pampa.store.data.StoreIndexEntry
import com.pampa.store.data.StoreIndexManifest
import com.pampa.store.data.StorePersistence
import com.pampa.store.data.StoreReleaseChannels
import com.pampa.store.data.storeDataStore
import com.pampa.store.engine.StoreEngine
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Senza il permesso di Android di installare app: chi tocca lo sa subito, da qualunque pagina, e al ritorno col permesso dato quello che aveva
 * chiesto riparte da solo. Da Android 11 il sistema può chiudere lo Store proprio mentre lo concede.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "it", application = Application::class)
class InstallPermissionTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val installed = fixtureApp("meteo")
    private val missing = fixtureApp("note")
    private val catalog: String = run {
        val apps = Json.parseToJsonElement(Json.encodeToString(com.pampa.store.data.StoreManifest(listOf(installed, missing)))).jsonObject
        val store = Json { encodeDefaults = false }.encodeToString(StoreIndexManifest(emptyList<StoreIndexEntry>(), StoreReleaseChannels(stable = fixtureApp(version = "99.0.0").stable)))
        JsonObject(apps + mapOf<String, JsonElement>("storeReleases" to Json.parseToJsonElement(store).jsonObject.getValue("storeReleases"))).toString()
    }

    private fun allow(yes: Boolean) = shadowOf(app.packageManager).setCanRequestPackageInstalls(yes)

    @Before
    fun setUp() {
        runBlocking { app.storeDataStore.edit { it.clear() } }
        allow(false)
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = installed.packageName; versionName = "1.0.0" })
    }

    @After
    fun cleanUp() { runBlocking { app.storeDataStore.edit { it.clear() } } }

    private fun <T> store(block: suspend (StoreEngineFixture) -> T): T = runBlocking {
        StoreEngineFixture(app, emptyList(), catalogJson = catalog).use { fixture ->
            fixture.catalogReady()
            withTimeout(10_000) { fixture.engine.uiState.first { it.storeUpdate != null } }
            block(fixture)
        }
    }

    private suspend fun StoreEngineFixture.isBlocked(id: String) = waitForState(id) { (it as? DownloadState.Error)?.code == "permission" }

    /** Tocca e aspetta l'avviso. Nullo se nessuno dice niente. */
    private suspend fun StoreEngine.told(tap: StoreEngine.() -> Unit) = kotlinx.coroutines.coroutineScope {
        val notice = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(5_000) { events.first { it.id == "install-permission" } } }
        tap()
        notice.await()
    }

    @Test
    fun everyWayToInstallSaysThatThePermissionIsMissing() = store { fixture ->
        val ways = linkedMapOf<String, Pair<String, StoreEngine.() -> Unit>>(
            "lo Store, dalle impostazioni" to (STORE_APP_ID to { installStoreUpdate() }),
            "installa" to (missing.id to { installApp(missing.id, null) }),
            "aggiorna" to (installed.id to { updateOne(installed.id) }),
            "aggiorna le scelte" to (installed.id to { updateSelected(setOf(installed.id)) }),
            "aggiorna tutto" to (installed.id to { updateAll() }),
            "dalla cronologia" to (installed.id to { installVersion(installed.id, installed.stable!!) }),
            "le app di un altro telefono" to (missing.id to { enqueueRestoredApps(setOf(missing.packageName)) }),
            "riprova" to (missing.id to { retryApp(missing.id) }),
            "riprova i falliti" to (missing.id to { retryFailed() }),
        )
        val silent = ways.filter { (_, way) ->
            val (id, tap) = way
            val notice = fixture.engine.told(tap)
            fixture.isBlocked(id)
            notice == null
        }.keys
        assertEquals(emptySet<String>(), silent)
    }

    private suspend fun StoreEngineFixture.goAndComeBack(allowed: Boolean) {
        engine.openInstallSettings()
        val page = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, page.action)
        assertEquals("package:${app.packageName}", page.dataString)
        delay(300)
        allow(allowed)
        engine.refreshInstalledApps()
    }

    @Test
    fun comingBackWithThePermissionStartsWhatWasAsked() = store { fixture ->
        fixture.engine.installStoreUpdate()
        fixture.isBlocked(STORE_APP_ID)
        fixture.goAndComeBack(allowed = true)
        assertNotNull(fixture.waitForDownload(STORE_APP_ID))
    }

    @Test
    fun itStartsEvenIfAndroidClosedTheStoreWhileGrantingIt() {
        store { fixture ->
            fixture.engine.updateOne(installed.id)
            fixture.isBlocked(installed.id)
            fixture.engine.openInstallSettings()
            delay(300)
        }
        allow(true)
        store { fixture -> assertNotNull(fixture.waitForDownload(installed.id)) }
    }

    @Test
    fun whoComesBackWithoutThePermissionCanGoAgain() = store { fixture ->
        fixture.engine.updateOne(installed.id)
        fixture.isBlocked(installed.id)
        fixture.goAndComeBack(allowed = false)
        delay(300)
        fixture.isBlocked(installed.id)
        fixture.goAndComeBack(allowed = true)
        assertNotNull(fixture.waitForDownload(installed.id))
    }

    /** Chiesto ieri, permesso dato oggi per un altro motivo: niente parte da solo, e la richiesta vecchia non resta in agguato. */
    @Test
    fun anOldRequestIsForgotten() {
        val asked = BlockedInstall(installed.id, installed.name, Channel.STABLE, installed.stable!!.version)
        runBlocking { StorePersistence(app).writeBlockedInstalls(BlockedInstalls(System.currentTimeMillis() - 24 * 60 * 60_000L, listOf(asked))) }
        allow(true)
        store { fixture ->
            fixture.engine.refreshInstalledApps()
            delay(500)
            assertTrue(fixture.records.load().isEmpty())
            assertTrue(fixture.engine.uiState.value.updateQueue.isEmpty())
            assertNull(StorePersistence(app).takeBlockedInstalls())
        }
    }

    @Test
    fun withoutGoingToGrantItNothingStartsByItself() = store { fixture ->
        fixture.engine.updateOne(installed.id)
        fixture.isBlocked(installed.id)
        allow(true)
        fixture.engine.refreshInstalledApps()
        delay(500)
        assertTrue(fixture.records.load().isEmpty())
        assertEquals("permission", (fixture.engine.uiState.value.updateQueue.single().state as DownloadState.Error).code)
    }
}
