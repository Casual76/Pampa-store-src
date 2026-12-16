package com.pampa.store.wear

import android.app.Application
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Phase as WirePhase
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WatchStoreTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val phone = "telefono"
    private val link = object : PhoneLink {
        var online = true
        val messages = mutableListOf<WearMessage>()
        override fun nearby(node: String) = online && node == phone
        override fun catalog(node: String): ByteArray? = null
        override fun send(node: String, path: String, bytes: ByteArray) {
            assertEquals(phone, node)
            synchronized(messages) { messages += (WearCodec.decode(path, bytes) as Decoded.Valid).message }
        }
    }
    private val entry = CatalogEntry("meteo", "dev.pampa.fluidweather.debug", "FluidWeather", "2", 2, 123)
    private val hello = HelloRequest(listOf(Capabilities.CATALOG, Capabilities.INVENTORY, Capabilities.INSTALL_REQUEST))
    private val catalog = Catalog(listOf(entry), "rev")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private fun store() = WatchStore(app, scope, link)
    private suspend fun WatchStore.send(message: WearMessage, node: String = phone) =
        this.message(node, message.endpoint.path, requireNotNull(WearCodec.encode(message)))
    private suspend inline fun <reified T : WearMessage> waitFor(crossinline matches: (T) -> Boolean = { true }): T {
        return withTimeout(5_000) {
            var value: T? = null
            while (value == null) {
                value = synchronized(link.messages) { link.messages.filterIsInstance<T>().find { matches(it) } }
                if (value == null) delay(5)
            }
            value
        }
    }

    @Test fun catalogoPersistenteRichiestaRispostaEAnnullamento() = runBlocking(scope.coroutineContext.minusKey(Job)) {
        try {
            shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
            shadowOf(checkNotNull(app.getSystemService(BatteryManager::class.java)))
                .setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 85)
            val first = store()
            first.start()
            first.send(hello)
            val id = waitFor<Hello>().watchInstallId
            assertEquals(id, waitFor<Inventory>().watchInstallId)
            first.data(phone, Endpoint.CATALOG.path, checkNotNull(WearCodec.encode(catalog)))
            val second = store()
            second.start()
            assertEquals(catalog, second.state.value.catalog)
            second.request(entry)
            val request = waitFor<InstallRequest>()
            assertEquals("rev", request.catalogRevision)
            val offer = Offer(id, request.operationId, entry.packageName, 2, "f".repeat(64), 123,
                System.currentTimeMillis() + 60_000, manual = true, catalogRevision = "rev")
            second.send(offer, "estraneo")
            second.send(offer)
            second.send(offer)
            assertEquals(WirePhase.ACCEPT, waitFor<Status>().phase)
            second.send(Cancel(id, request.operationId), "estraneo")
            assertEquals(offer, second.state.value.transfer?.offer)
            second.cancel(request.operationId)
            assertEquals(request.operationId, waitFor<Cancel>().operationId)
            waitFor<Status> { it.phase == WirePhase.CANCELLED }
            second.send(offer)
            assertNull(second.state.value.transfer)
            assertEquals(1, synchronized(link.messages) {
                link.messages.filterIsInstance<Status>().count { it.phase == WirePhase.ACCEPT }
            })
        } finally {
            scope.cancel()
        }
    }

    @Test fun senzaPermessoRifiutaPrimaDelCanale() = runBlocking(scope.coroutineContext.minusKey(Job)) {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        try {
            val store = store()
            store.start()
            store.send(hello)
            val id = waitFor<Hello>().watchInstallId
            store.send(Offer(id, WearIds.newOperationId(), entry.packageName, 2, "f".repeat(64), 123,
                System.currentTimeMillis() + 60_000, manual = true))
            val declined = waitFor<Status>()
            assertEquals(WirePhase.DECLINE, declined.phase)
            assertEquals(Reason.PERMISSION, declined.reason)
        } finally {
            scope.cancel()
        }
    }

    @Test fun ilCanaleCortoNonRestaSulDiscoEIlRiavvioNonRiaccettaLaStessaOfferta() = runBlocking(scope.coroutineContext.minusKey(Job)) {
        try {
            shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
            shadowOf(checkNotNull(app.getSystemService(BatteryManager::class.java)))
                .setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 85)
            val store = store()
            store.start()
            store.send(hello)
            val offer = Offer(waitFor<Hello>().watchInstallId, WearIds.newOperationId(), entry.packageName,
                2, "f".repeat(64), 123, System.currentTimeMillis() + 60_000, manual = true)
            store.send(offer)
            waitFor<Status> { it.phase == WirePhase.ACCEPT }
            val path = WearPaths.apk(offer.operationId)
            var closed = false
            store.channel("estraneo", path, { error("lettura dal nodo estraneo") }, { closed = true })
            assertTrue(closed)
            store.channel(phone, path, { ByteArray(9).inputStream() }, {})
            assertEquals(Reason.SIZE, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
            assertFalse(app.noBackupFilesDir.listFiles().orEmpty().any { it.name.endsWith("-part.apk") })
            val next = store()
            next.start()
            next.send(offer)
            assertNull(next.state.value.transfer)
        } finally {
            scope.cancel()
        }
    }

    @Test fun ilTelefonoPuoAnnullareAncheSeLaLetturaNonRitorna() = runBlocking(scope.coroutineContext.minusKey(Job)) {
        try {
            shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
            shadowOf(checkNotNull(app.getSystemService(BatteryManager::class.java)))
                .setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 85)
            val store = store()
            store.start()
            store.send(hello)
            val offer = Offer(waitFor<Hello>().watchInstallId, WearIds.newOperationId(), entry.packageName,
                2, "f".repeat(64), 123, System.currentTimeMillis() + 60_000, manual = true)
            store.send(offer)
            val closed = java.util.concurrent.CountDownLatch(1)
            val stream = object : java.io.InputStream() {
                override fun read(): Int {
                    closed.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    return -1
                }
            }
            store.channel(phone, WearPaths.apk(offer.operationId), { stream }, { closed.countDown() })
            waitFor<Status> { it.phase == WirePhase.RECEIVING }
            store.send(Cancel(offer.watchInstallId, offer.operationId))
            waitFor<Status> { it.phase == WirePhase.CANCELLED }
            assertTrue(closed.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertNull(store.state.value.transfer)
        } finally {
            scope.cancel()
        }
    }
}
