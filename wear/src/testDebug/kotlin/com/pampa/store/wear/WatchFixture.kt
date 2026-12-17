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
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.robolectric.Shadows.shadowOf

internal const val OTHER = "dev.antigravity.classevivaexpressive.debug"

internal class FakePhone(var phone: String) : PhoneLink {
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

/** Una connessione ferma. Come su Android, e a differenza della JVM, chi la chiude interrompe la lettura. */
internal class StuckConnection(url: String) : java.net.HttpURLConnection(java.net.URL(url)) {
    val waiting = java.util.concurrent.CountDownLatch(1)
    private val closed = java.util.concurrent.CountDownLatch(1)
    override fun getResponseCode(): Int {
        waiting.countDown()
        closed.await()
        throw java.net.SocketException("Socket closed")
    }
    override fun disconnect() = closed.countDown()
    override fun connect() = Unit
    override fun usingProxy() = false
}

/** Un Wi-Fi che si accende, manca o cade a comando. Le pagine arrivano da un server locale. */
internal class FakeWifi : Wifi {
    var available = true
    /** Accendersi richiede tempo. Intanto può succedere altro. */
    var opening: suspend () -> Unit = {}
    val uses = mutableListOf<Boolean>()
    val urls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    var held = 0
    var stuck: StuckConnection? = null
    private var lost = CompletableDeferred<Unit>()
    private val started = lazy { MockWebServer().also { it.start() } }
    val server by started

    fun drop() = lost.complete(Unit)
    /** Non aspetta una risposta ancora rallentata: il suo filo finisce da solo. */
    fun close() { if (started.isInitialized()) runCatching { server.shutdown() } }

    override suspend fun <T> use(free: Boolean, work: suspend (Connect) -> T): T {
        uses += free
        opening()
        if (!available) {
            delay(20)
            throw OwnFailure(Trouble.NO_WIFI)
        }
        if (held == 0) lost = CompletableDeferred()
        held++
        try {
            return lost.before {
                work { url ->
                    urls += url
                    stuck ?: server.url(java.net.URI(url).path).toUrl().openConnection() as java.net.HttpURLConnection
                }
            }
        } finally {
            held--
        }
    }
}

/** L'elenco lo decide il test. Indirizzi, redirect, misure e tempi del download sono quelli veri. */
internal class FakeSource(private val trust: WatchTrust) : ReleaseSource {
    val apps = mutableMapOf<String, WearInfo>()
    val troubles = mutableMapOf<String, Trouble>()
    val reads = mutableListOf<Set<String>>()
    var failure: OwnFailure? = null
    var reading: (check: () -> Unit) -> Unit = {}
    var arriving: (name: String, release: WearRelease, target: File) -> Unit = { _, _, _ -> }
    /** Le app il cui download resta a metà finché qualcuno non lo ferma. */
    var half: (name: String) -> Boolean = { false }

    override fun read(packages: Set<String>, connect: Connect, check: () -> Unit): Map<String, Listing> {
        reads += packages
        reading(check)
        failure?.let { throw it }
        return packages.associateWith { name ->
            val repository = checkNotNull(trust.repository(name))
            Listing(repository, troubles[name]) { apps[name].select(name, repository, it, trust) }
        }
    }

    override fun download(name: String, listing: Listing, release: WearRelease, target: File, connect: Connect,
        check: () -> Unit) {
        arriving(name, release, target)
        val home = "https://github.com/${listing.repository.repoOwner}/${listing.repository.repoName}/releases/download"
        val url = "$home/${release.releaseTag}/${release.apkAsset}"
        if (half(name)) {
            connect(url)
            target.writeBytes(ByteArray((release.sizeBytes / 2).toInt()))
            while (true) {
                check()
                Thread.sleep(5)
            }
        }
        downloadApk(url, target, release.sizeBytes, connect, 1_500, check)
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
    /** Dall'accensione. Un riavvio lo riporta verso zero. */
    protected var uptime: Long? = null
    protected val wifi = FakeWifi()
    protected val published by lazy { FakeSource(trust).also { it.arriving = ::arrived } }
    private fun arrived(name: String, release: WearRelease, target: File) {
        val copy = File(app.noBackupFilesDir, "verified-${target.name.removeSuffix("-part.apk")}.apk")
        shadowOf(app.packageManager).setPackageArchiveInfo(copy.path, watchPackageInfo(name, release.versionCode, signature))
    }
    protected var whileWriting: (() -> Unit)? = null
    protected fun store(): WatchStore {
        lateinit var store: WatchStore
        // Ogni processo ha la sua coda: chiuderlo non tocca quello dopo.
        val process = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
        store = WatchStore(app, process, link, trust, published, wifi,
            { uptime ?: android.os.SystemClock.elapsedRealtime() }) {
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
            wifi.close()
        }
    }

    protected val signature = Signature(byteArrayOf(8))
    protected val trust = WatchTrust.testing(setOf(".debug"),
        listOf(entry.packageName, OTHER, app.packageName).associateWith { setOf(signature.sha256()) })
    protected val source by lazy {
        File(app.cacheDir, "telefono.apk").apply {
            writeWatchApk()
        }
    }

    protected fun File.heavier(bytes: Int) {
        val light = File(app.cacheDir, "leggero.apk").also { copyTo(it, overwrite = true) }
        java.util.zip.ZipFile(light).use { archive ->
            java.util.zip.ZipOutputStream(outputStream()).use { zip ->
                zip.setLevel(0)
                for (old in archive.entries()) {
                    zip.putNextEntry(java.util.zip.ZipEntry(old.name))
                    archive.getInputStream(old).use { it.copyTo(zip) }
                }
                zip.putNextEntry(java.util.zip.ZipEntry("assets/peso"))
                zip.write(ByteArray(bytes))
            }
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

    /** Il processo muore: niente di ciò che stava facendo continua e nessuno mette in ordine. */
    protected suspend fun WatchStore.kill() = scope.coroutineContext.job.cancelAndJoin()
    protected suspend fun WatchStore.reborn(): WatchStore {
        kill()
        return store().also { it.start() }
    }
    protected fun later(milliseconds: Long) {
        uptime = checkNotNull(uptime) + milliseconds
    }

    protected fun charging(value: Boolean = true) =
        shadowOf(checkNotNull(app.getSystemService(BatteryManager::class.java))).setIsCharging(value)

    protected fun release(version: Long = 2) = WearRelease("$version.0", version, 33, 36, emptyList(), "v$version",
        "app-$version.apk", source.length(), source.digest(), "Novità $version")

    /** Pubblica [release] e la serve. [change] la altera per fingere una fonte sbagliata. */
    protected fun publish(name: String, version: Long = 2, change: WearRelease.() -> WearRelease = { this }) {
        published.apps[name] = WearInfo(name, listOf(signature.sha256()), stable = release(version).change())
    }

    protected fun serve(answer: (RecordedRequest) -> MockResponse = { apk() }) {
        wifi.server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
    }
    protected fun apk() = MockResponse().setBody(okio.Buffer().write(source.readBytes()))

    /** Esegue [work] nel processo del polso e torna quando un download è a metà. */
    protected suspend fun WatchStore.halfway(only: (String) -> Boolean = { true }, work: suspend WatchStore.() -> Unit): Job {
        published.half = only
        val job = scope.launch { work() }
        until { state.value.transfer?.offer?.let { only(it.packageName) && it.partial().length() > 0 } == true }
        // Vale solo per questo: il prossimo arriva intero.
        published.half = { false }
        return job
    }

    protected fun install(name: String, version: Long = 1, managed: Boolean = true) {
        val packages = shadowOf(app.packageManager)
        packages.installPackage(watchPackageInfo(name, version, signature))
        if (managed) packages.setInstallSourceInfo(name, app.packageName, null, null, app.packageName, null,
            PackageInstaller.PACKAGE_SOURCE_STORE)
    }

    /** Android applica la sessione e lo dice. */
    protected fun WatchStore.applied(session: InstallSession) {
        install(session.offer.packageName, session.offer.versionCode, managed = false)
        result(session, PackageInstaller.STATUS_SUCCESS)
    }

    protected suspend fun WatchStore.forget() {
        flush()
        synchronized(link.messages) { link.messages.clear() }
    }
    protected fun sent() = synchronized(link.messages) { link.messages.toList() }
    protected fun jobs() = checkNotNull(app.getSystemService(android.app.job.JobScheduler::class.java)).allPendingJobs
    protected fun partials() = app.noBackupFilesDir.listFiles().orEmpty().filter { it.extension == "apk" }.map { it.name }
    protected suspend fun until(condition: () -> Boolean) = withTimeout(5_000) { while (!condition()) delay(5) }
}
