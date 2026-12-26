package com.pampa.store

import android.app.Application
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.data.AppEntry
import com.pampa.store.data.CatalogClient
import com.pampa.store.data.DownloadState
import com.pampa.store.data.InstallEvent
import com.pampa.store.data.STORE_APP_ID
import com.pampa.store.data.StoreReleaseChannels
import com.pampa.store.data.VersionInfo
import com.pampa.store.engine.StoreEngine
import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.transfer.FluidTransferConfig
import dev.antigravity.fluidengine.transfer.FluidTransfers
import dev.antigravity.fluidengine.transfer.InMemoryFluidTransferStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Un'uscita di gruppo: sette app e lo Store, tutti insieme con «Aggiorna tutto». I download sono veri, da un server su questa macchina, con
 * dimensione e SHA-256 controllati; l'installazione è finta. Di serie i file sono piccoli: `PAMPA_GROUP_BYTES=vere` usa le dimensioni del 24/12/2026.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
class EightDownloadsTest {
    @get:Rule val folder = TemporaryFolder()
    private val context: Application = ApplicationProvider.getApplicationContext()

    private class Item(val id: String, val packageName: String, val bytes: Long) { lateinit var file: File; lateinit var sha: String }

    private val real = System.getenv("PAMPA_GROUP_BYTES") == "vere"
    private val group = listOf(
        Item("pampai", "dev.pampa.pampai", 15_021_560), Item("pampa-sounds", "dev.pampa.pampasounds", 3_275_071),
        Item("fluidweather", "dev.pampa.fluidweather", 25_033_536), Item("classeviva-expressive", "dev.antigravity.classevivaexpressive", 34_655_197),
        Item("fluidify", "dev.pampa.fluidify", 19_849_925), Item("fluid-transit", "dev.antigravity.fluidtransit", 28_087_936),
        Item("fluid-glass", "dev.antigravity.fluidglass", 3_361_360),
    )
    private val store = Item(STORE_APP_ID, context.packageName, 9_961_995)

    @Test
    fun sevenAppsAndTheStoreAllArriveWithTheStoreLast() = run(missing = null)

    /** Un APK non ancora caricato su GitHub: gli altri arrivano lo stesso, e si può riprovare. */
    @Test
    fun oneMissingApkDoesNotStopTheOthers() = run(missing = "fluidify")

    private fun run(missing: String?) = runBlocking {
        shadowOf(context.packageManager).setCanRequestPackageInstalls(true)
        val all = group + store
        for (item in all) {
            val size = if (real) item.bytes else 40_000 + item.bytes % 60_000
            item.file = folder.newFile(item.id + ".apk")
            val digest = MessageDigest.getInstance("SHA-256")
            val random = Random(item.id.hashCode())
            item.file.outputStream().buffered().use { out ->
                var left = size
                while (left > 0) {
                    val part = random.nextBytes(minOf(left, 65_536L).toInt())
                    digest.update(part); out.write(part); left -= part.size
                }
            }
            item.sha = digest.digest().joinToString("") { "%02x".format(it) }
        }
        var absent = missing
        val served = mutableListOf<String>()
        val records = InMemoryFluidTransferStore()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val id = request.path.orEmpty().trim('/')
                    if (id == absent) return MockResponse().setResponseCode(404)
                    synchronized(served) { served += id }
                    val item = all.first { it.id == id }
                    // Quello che Android leggerà nell'APK, pronto prima che il file arrivi.
                    val target = File(File(context.noBackupFilesDir, "downloads"), records.load().last { it.request.tag == id }.id + ".apk")
                    shadowOf(context.packageManager).setPackageArchiveInfo(
                        target.absolutePath, PackageInfo().apply { packageName = item.packageName; versionName = "4.0.0"; longVersionCode = 99L },
                    )
                    return MockResponse().setBody(Buffer().apply { item.file.inputStream().use(::readFrom) })
                }
            }
            start()
        }
        // Le sette app sono installate con la versione di prima: è un aggiornamento.
        for (item in group) shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = item.packageName; versionName = "1.0.0" })
        fun version(item: Item, name: String) = VersionInfo(name, releaseTag = "v$name", apkAsset = "${item.id}.apk", sizeBytes = item.file.length(), sha256 = item.sha)
        val index = """{"apps":[${group.joinToString { """{"id":"${it.id}","repoOwner":"Casual76","repoName":"${it.id}"}""" }}],"storeReleases":${Json.encodeToString(StoreReleaseChannels(stable = version(store, "99.0.0")))}}"""
        val catalog = CatalogClient(httpClient = HttpClient(MockEngine { request ->
            val url = request.url.toString()
            val item = group.firstOrNull { "/${it.id}/" in url }
            respond(if (item == null) index else """{"app":${Json.encodeToString(AppEntry(id = item.id, name = item.id, packageName = item.packageName, stable = version(item, "4.0.0")))}}""")
        }))
        val transfers = FluidTransfers(
            store = records, config = FluidTransferConfig(maxAutoRetries = 0, progressIntervalMillis = 50L),
            conditions = { FluidConditions() }, conditionChanges = null,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val installed = mutableListOf<String>()
        val engine = StoreEngine(
            context = context, scope = scope, catalogClient = catalog, transfers = transfers,
            releaseUrl = { _, version -> "http://127.0.0.1:${server.port}/${version.apkAsset.removeSuffix(".apk")}" },
            installApk = { _, pkg -> flow {
                installed += pkg
                shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = pkg; versionName = "4.0.0" })
                emit(InstallEvent.Success)
            } },
        )
        // In un telefono lo fa WorkManager: finché c'è qualcosa in fila, scarica.
        val worker = scope.launch {
            while (true) {
                transfers.runQueue()
                delay(20)
            }
        }
        try {
            withTimeout(20_000) { engine.uiState.first { !it.isLoading && !it.isRefreshing && it.updateCount == 7 && it.storeUpdate != null } }
            val before = System.nanoTime()
            assertEquals(8, engine.updateAll())
            withTimeout(300_000) { engine.uiState.first { state -> state.updateQueue.size == 8 && state.updateQueue.all { it.isFinished } } }
            val states = engine.uiState.value.updateQueue.associate { it.appId to it.state }
            println("GRUPPO ${all.sumOf { it.file.length() } / 1_000_000} MB in ${(System.nanoTime() - before) / 1_000_000} ms, ordine $installed")
            assertEquals(states.toString(), listOfNotNull(missing), states.filterValues { it !is DownloadState.Installed }.keys.toList())
            assertEquals(all.map { it.packageName }.filter { it != group.firstOrNull { item -> item.id == missing }?.packageName }.toSet(), installed.toSet())
            assertEquals("Lo Store per ultimo: installandosi chiude sé stesso", store.packageName, installed.last())
            assertEquals("Ogni APK una volta sola", served.size, served.toSet().size)
            if (missing != null) {
                absent = null
                assertTrue(engine.retryApp(missing))
                withTimeout(60_000) { engine.uiState.first { state -> state.updateQueue.single { it.appId == missing }.isDone } }
            }
        } finally {
            worker.cancel()
            scope.cancel()
            catalog.close()
            transfers.close()
            server.shutdown()
        }
    }
}
