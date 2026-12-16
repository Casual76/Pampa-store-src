package com.pampa.store.wear

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Phase as WirePhase
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.robolectric.Shadows.shadowOf

internal const val OTHER = "dev.antigravity.classevivaexpressive.debug"

internal class FakePhone(private val phone: String) : PhoneLink {
    var online = true
    var checkNearby: () -> Unit = {}
    var loseStatus = false
    val messages = mutableListOf<WearMessage>()
    val catalogs = mutableMapOf<String, Catalog>()
    val reads = mutableListOf<String>()
    override fun nearby(node: String): Boolean {
        checkNearby()
        return online && node == phone
    }
    override fun catalog(node: String, path: String): ByteArray? {
        assertEquals(phone, node)
        reads += path
        return catalogs[path]?.let(WearCodec::encode)
    }
    override fun send(node: String, path: String, bytes: ByteArray) {
        assertEquals(phone, node)
        if (loseStatus && path == Endpoint.STATUS.path) throw java.io.IOException()
        synchronized(messages) { messages += (WearCodec.decode(path, bytes) as Decoded.Valid).message }
    }
}

/** Il polso vero, con un telefono finto e un orologio regolabile. */
internal abstract class WatchFixture {
    protected val app = ApplicationProvider.getApplicationContext<Application>()
    protected val phone = "telefono"
    protected val link = FakePhone(phone)
    protected val entry = CatalogEntry("meteo", "dev.pampa.fluidweather.debug", "FluidWeather", "2", 2, 123)
    protected val hello = HelloRequest(listOf(Capabilities.CATALOG, Capabilities.INVENTORY, Capabilities.INSTALL_REQUEST))
    protected val catalog = Catalog(listOf(entry), "rev")
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    protected fun ready() {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        shadowOf(checkNotNull(app.getSystemService(BatteryManager::class.java)))
            .setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 85)
    }

    protected var now: Long? = null
    private var whileWriting: (() -> Unit)? = null
    protected fun store(): WatchStore {
        lateinit var store: WatchStore
        store = WatchStore(app, scope, link, trust) {
            if (whileWriting != null && store.installer.sessions.values.any { it.phase == Phase.WRITING })
                whileWriting.also { whileWriting = null }?.invoke()
            now ?: System.currentTimeMillis()
        }
        return store
    }
    /** WRITING dura pochi millisecondi e StateFlow può saltarlo. Qui si entra dal controllo prima del commit. */
    protected suspend fun WatchStore.runInstall(id: String, whileWriting: () -> Unit) {
        this@WatchFixture.whileWriting = whileWriting
        runInstall(id)
        assertNull("la scrittura non è mai iniziata", this@WatchFixture.whileWriting)
    }
    protected suspend fun WatchStore.send(message: WearMessage, node: String = phone) =
        this.message(node, message.endpoint.path, requireNotNull(WearCodec.encode(message)))
    protected suspend inline fun <reified T : WearMessage> waitFor(crossinline matches: (T) -> Boolean = { true }): T {
        return withTimeout(5_000) {
            var value: T? = null
            while (value == null) {
                value = synchronized(link.messages) { link.messages.filterIsInstance<T>().find { matches(it) } }
                if (value == null) delay(5)
            }
            value
        }
    }

    protected fun scenario(check: suspend WatchStore.(Offer) -> Unit) = runBlocking(scope.coroutineContext.minusKey(Job)) {
        try {
            ready()
            val store = store()
            store.start()
            link.catalogs[WearPaths.catalog(store.saved.watch)] = catalog
            store.send(hello)
            val id = waitFor<Hello>().watchInstallId
            withTimeout(60_000) {
                store.check(Offer(id, WearIds.newOperationId(), entry.packageName, 2, "f".repeat(64), 123,
                    System.currentTimeMillis() + 60_000, manual = true, catalogRevision = catalog.revision))
            }
        } finally {
            scope.cancel()
        }
    }

    protected val signature = Signature(byteArrayOf(8))
    protected val trust = WatchTrust.testing(setOf(".debug"),
        listOf(entry.packageName, OTHER).associateWith { setOf(signature.sha256()) })
    protected val source by lazy {
        File(app.cacheDir, "telefono.apk").apply {
            writeWatchApk()
        }
    }

    protected fun Offer.complete() = copy(sizeBytes = source.length(), sha256 = source.digest())
    protected fun Offer.partial() = File(app.noBackupFilesDir, "${operationId}-part.apk")
    protected fun Offer.copied() = File(app.noBackupFilesDir, "verified-$operationId.apk")
    protected suspend fun WatchStore.receive(offer: Offer) {
        shadowOf(app.packageManager).setPackageArchiveInfo(offer.copied().path,
            watchPackageInfo(offer.packageName, 2, signature))
        channel(phone, WearPaths.apk(offer.operationId), { source.copyTo(it, overwrite = true) }, {})
        assertEquals(WirePhase.RECEIVING, state.value.transfer?.status?.phase)
    }

    protected fun sleep(seconds: Long) =
        org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofSeconds(seconds))
    protected val notifications get() = checkNotNull(app.getSystemService(android.app.NotificationManager::class.java))
    protected fun statuses() = synchronized(link.messages) { link.messages.filterIsInstance<Status>() }
    protected suspend fun WatchStore.committed(original: Offer): InstallSession {
        val offer = original.complete()
        send(offer)
        receive(offer)
        inputClosed(phone, WearPaths.apk(offer.operationId), true)
        runInstall(offer.operationId)
        return state.value.sessions.single()
    }
    /** Robolectric non sigilla la sessione al commit, Android sì. */
    protected fun InstallSession.seal() = org.robolectric.util.ReflectionHelpers.setField(
        checkNotNull(app.packageManager.packageInstaller.getSessionInfo(sessionId)), "sealed", true)
    protected fun WatchStore.result(session: InstallSession, status: Int, confirm: Boolean = false) =
        installer.onResult(session.sessionId, Intent().putExtra(PackageInstaller.EXTRA_STATUS, status).apply {
            if (confirm) putExtra(Intent.EXTRA_INTENT, Intent(CONFIRM_ACTION))
        })
}
