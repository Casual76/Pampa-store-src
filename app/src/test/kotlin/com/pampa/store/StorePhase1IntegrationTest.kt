package com.pampa.store

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.pampa.store.data.CatalogClient
import com.pampa.store.data.Channel
import com.pampa.store.data.DownloadState
import com.pampa.store.data.InstallEvent
import com.pampa.store.data.PendingUpdate
import com.pampa.store.data.STORE_APP_ID
import com.pampa.store.data.StoreApp
import com.pampa.store.data.StoreIndexManifest
import com.pampa.store.data.StorePersistence
import com.pampa.store.data.StoreReleaseChannels
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.VersionInfo
import com.pampa.store.platform.AndroidAppService
import com.pampa.store.platform.StoreNotifications
import com.pampa.store.platform.sha256Hex
import com.pampa.store.ui.awaitCatalogAppId
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistClientConfig
import io.ktor.client.engine.mock.respond
import dev.antigravity.fluidengine.foundation.FluidConditionReason
import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferFailure
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferState
import dev.antigravity.fluidengine.net.EngineConditions
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.testing.FluidNotifyTesting
import dev.antigravity.fluidengine.transfer.FluidTransferHost
import dev.antigravity.fluidengine.transfer.FluidTransferWork
import dev.antigravity.fluidengine.transfer.FluidTransfers
import dev.antigravity.fluidengine.transfer.InMemoryFluidTransferStore
import dev.antigravity.fluidengine.transfer.LiveTransferNotifications
import dev.antigravity.fluidengine.transfer.SqliteFluidTransferStore
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StorePhase1IntegrationTest {
    private val app: PampaStoreApplication = ApplicationProvider.getApplicationContext()
    private val manager: NotificationManager get() = app.getSystemService(NotificationManager::class.java)
    private var appTransfers: FluidTransfers? = null

    @After
    fun cleanUp() {
        appTransfers?.close()
        runBlocking { StorePersistence(app).writePendingApkInstalls(emptyList()) }
        EngineConditions.uninstall()
        FluidDeviceConditions.reset()
        FluidNotifyTesting.reset()
    }

    @Test
    fun applicationInstallsStoreChannelsAndHostsTheWorkerQueue() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(application is FluidTransferHost)
        val transfers = app.fluidTransfers.also { appTransfers = it }
        assertSame(transfers, FluidTransfers.from(app))
        assertTrue(transfers.notifications is LiveTransferNotifications)
        // Quelli dell'account nascono quando lo Store lo offre.
        assertNull(manager.getNotificationChannel("people"))
        com.pampa.store.platform.StoreNotifyChannels.offer(app, account = true)
        val channels = manager.notificationChannels.associateBy { it.id }
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channels.getValue("updates").importance)
        assertEquals(app.getString(R.string.notify_channel_updates_name), channels.getValue("updates").name)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channels.getValue("people").importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channels.getValue("account").importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channels.getValue("chat_reserve").importance)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channels.getValue("chat_reserve_silent").importance)
    }

    @Test
    fun storePostsAndCancelsUpdatesThroughFluidNotify() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notifications = StoreNotifications(app)
        val notify = FluidNotify.get(app)
        val postsBefore = FluidNotifyTesting.postCount(notify)
        assertTrue(notifications.canPost())

        notifications.notifyUpdates(listOf(PendingUpdate("pampai", "PampAI", "1.3.0", "1.4.0")))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(postsBefore + 1, FluidNotifyTesting.postCount(notify))
        val notification = manager.activeNotifications.single { it.notification.channelId == "updates" }.notification
        assertEquals(Notification.CATEGORY_RECOMMENDATION, notification.category)
        assertEquals("1 aggiornamento pronto", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(StoreDeepLinks.UPDATES, shadowOf(notification.contentIntent).savedIntent.dataString)

        notifications.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(manager.activeNotifications.any { it.notification.channelId == "updates" })
    }

    @Test
    @Config(sdk = [32])
    fun storeReattachesToPausedTransferAndResumesWithRangeAndSha256() = runBlocking {
        allowApkInstallation()
        val payload = ByteArray(2 * 1024 * 1024) { (it % 239).toByte() }
        val version = fixtureApp(sizeBytes = payload.size.toLong(), sha256 = " sha256:${hash(payload).uppercase()} ")
        val store = InMemoryFluidTransferStore()
        MockWebServer().use { server ->
            server.dispatcher = rangeServer(payload)
            server.start()
            val url = server.url("/apk").toString()
            val request = StoreEngineFixture(app, listOf(version), url, records = store).use { fixture ->
                fixture.catalogReady()
                fixture.engine.installApp(version.id, Channel.STABLE)
                val request = fixture.waitForDownload(version.id).request
                val work = async { fixture.transfers.runQueue() }
                fixture.waitForState(version.id) { it is DownloadState.Downloading && it.downloaded > 0 }
                fixture.engine.pauseTransfer(request.id)
                val paused = fixture.waitForState(version.id) { it is DownloadState.Paused } as DownloadState.Paused
                assertTrue(paused.downloaded in 1L until payload.size.toLong())
                work.await()
                request
            }

            val partial = FluidTransfers.partFile(request)
            assertTrue(partial.length() in 1L until payload.size.toLong())
            // La destinazione preesistente appartiene ancora alla richiesta in pausa.
            request.file.writeText("vecchio APK da sostituire alla ripresa")
            val orphan = File(request.file.parentFile, "orfano.apk").apply { writeText("orfano") }
            val legacyPart = File(request.file.parentFile, "vecchio.apk.part").apply { writeText("parziale") }
            val installed = CompletableDeferred<ByteArray>()
            StoreEngineFixture(app, listOf(version), url, records = store, installApk = { file, pkg ->
                flow {
                    assertEquals(version.packageName, pkg)
                    installed.complete(file.readBytes())
                    emit(InstallEvent.Success)
                }
            }).use { fixture ->
                val restoredPaused = fixture.waitForState(version.id) { it is DownloadState.Paused } as DownloadState.Paused
                assertEquals(request.id, restoredPaused.transferId)
                assertTrue(request.file.isFile)
                assertTrue(partial.isFile)
                assertFalse(orphan.exists())
                assertFalse(legacyPart.exists())
                fixture.registerArchive(request.file, version.packageName, "v${version.stable!!.version}")
                fixture.engine.resumeTransfer(request.id)
                fixture.transfers.settle()
                fixture.transfers.runQueue()
                fixture.waitForState(version.id) { it is DownloadState.Installed }
                assertArrayEquals(payload, installed.await())
                assertEquals(FluidTransferState.Completed, fixture.transfers.item(request.id)?.state)
                assertFalse(partial.exists())
                assertFalse(request.file.exists())
            }
            assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            val resumed = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertTrue(resumed.getHeader("Range")!!.matches(Regex("bytes=[1-9][0-9]*-")))
            assertEquals("\"apk-v1\"", resumed.getHeader("If-Range"))
        }
    }

    @Test
    fun incorrectSha256StopsStoreBeforePackageInstaller() = runBlocking {
        allowApkInstallation()
        val version = fixtureApp(sizeBytes = 3L, sha256 = "0".repeat(64))
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abc"))
            server.start()
            StoreEngineFixture(app, listOf(version), server.url("/apk").toString(), installApk = { _, _ ->
                error("PackageInstaller non deve ricevere un APK con impronta errata")
            }).use { fixture ->
                fixture.catalogReady()
                fixture.engine.installApp(version.id, Channel.STABLE)
                val request = fixture.waitForDownload(version.id).request
                fixture.transfers.runQueue()
                val status = fixture.waitForState(version.id) { it is DownloadState.Error } as DownloadState.Error
                assertTrue(status.message.contains("SHA-256"))
                val transfer = fixture.transfers.item(request.id)!!
                assertEquals(FluidTransferState.Failed, transfer.state)
                assertEquals(FluidTransferFailure.Integrity, transfer.failure?.kind)
                assertFalse(request.file.exists())
            }
        }
    }

    @Test
    @Config(sdk = [32])
    fun workManagerRunsStoreSelfUpdateForActualPackage() = runBlocking {
        allowApkInstallation()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        val transfers = app.fluidTransfers.also { appTransfers = it }
        FluidDeviceConditions.simulate { FluidConditions() }
        val catalog = StoreIndexManifest(storeReleases = StoreReleaseChannels(stable = fixtureApp(version = "99.0.0").stable))
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abc"))
            server.start()
            StoreEngineFixture(
                context = app,
                apps = emptyList(),
                releaseUrl = server.url("/store.apk").toString(),
                transfers = transfers,
                readTransfers = { SqliteFluidTransferStore(app).use { it.load() } },
                catalogJson = Json.encodeToString(catalog),
                installApk = { _, packageName ->
                    flow {
                        assertEquals(BuildConfig.APPLICATION_ID, packageName)
                        emit(InstallEvent.Success)
                    }
                },
            ).use { fixture ->
                fixture.catalogReady()
                fixture.engine.installStoreUpdate()
                val transfer = withTimeout(10_000) { transfers.items.first { it.isNotEmpty() }.single() }
                val record = SqliteFluidTransferStore(app).use { it.load().single() }
                fixture.registerArchive(record.request.file, app.packageName, "99.0.0", versionCode = 99L)
                transfers.settle()
                val info = WorkManager.getInstance(app).getWorkInfosForUniqueWork(FluidTransferWork.UniqueName)
                    .get(5, TimeUnit.SECONDS).single { it.state == WorkInfo.State.ENQUEUED }
                WorkManagerTestInitHelper.getTestDriver(app)!!.setAllConstraintsMet(info.id)
                fixture.waitForState(STORE_APP_ID) { it is DownloadState.Installed }
                assertEquals(FluidTransferState.Completed, transfers.item(transfer.id)?.state)
            }
        }
    }

    @Test
    fun storeOpenActivityForwardsPackageUpdatesAndFallbackToMainActivity() {
        val sections = mapOf("app" to "pampastore://app/dev.pampa.pampai", "updates" to StoreDeepLinks.UPDATES, "unknown" to "pampastore://home")
        sections.forEach { (section, expected) ->
            val incoming = Intent(AiAssistClientConfig.StoreActionOpen)
                .setPackage(app.packageName)
                .putExtra(AiAssistClientConfig.StoreExtraSection, section)
                .putExtra(AiAssistClientConfig.StoreExtraApp, "dev.pampa.pampai")
            val resolved = app.packageManager.resolveActivity(incoming, PackageManager.MATCH_DEFAULT_ONLY)!!.activityInfo
            assertEquals(StoreOpenActivity::class.java.name, resolved.name)
            assertEquals(ActivityInfo.LAUNCH_MULTIPLE, resolved.launchMode)

            Robolectric.buildActivity(StoreOpenActivity::class.java, incoming).use { controller ->
                val gateway = controller.create().get()
                val forwarded = shadowOf(gateway).nextStartedActivity
                assertEquals(ComponentName(app, MainActivity::class.java), forwarded.component)
                assertEquals(Intent.ACTION_VIEW, forwarded.action)
                assertEquals(expected, forwarded.dataString)
                assertTrue(gateway.isFinishing)
            }
        }
    }

    @Test
    fun mainActivityReadsUpdatesOnCreateAndAppOnNewIntent() {
        val updates = Intent(Intent.ACTION_VIEW, Uri.parse(StoreDeepLinks.UPDATES)).setPackage(app.packageName)
        val appDetail = Intent(Intent.ACTION_VIEW, Uri.parse("pampastore://app/dev.pampa.pampai"))
        val resolved = app.packageManager.resolveActivity(updates, PackageManager.MATCH_DEFAULT_ONLY)!!.activityInfo
        assertEquals(MainActivity::class.java.name, resolved.name)

        Robolectric.buildActivity(MainActivity::class.java, updates).use { controller ->
            assertEquals(StoreDestination.Tab.Updates, controller.create().get().pendingRoute)
            controller.newIntent(appDetail)
            assertEquals(StoreDestination.App("dev.pampa.pampai"), controller.get().pendingRoute)
            controller.newIntent(Intent().putExtra(StoreNotifications.ExtraRoute, StoreNotifications.RouteUpdates))
            assertEquals(StoreDestination.Tab.Updates, controller.get().pendingRoute)
        }
    }

    @Test
    @Config(sdk = [32])
    fun pausingOneAppUnblocksNextAppInQueueAndClearQueueCancelsPausedTransfer() = runBlocking<Unit> {
        allowApkInstallation()
        val bigPayload = ByteArray(2 * 1024 * 1024) { (it % 199).toByte() }
        val smallPayload = "ok".toByteArray()
        val appA = fixtureApp("alpha", sizeBytes = bigPayload.size.toLong(), sha256 = hash(bigPayload))
        val appB = fixtureApp("beta", sizeBytes = smallPayload.size.toLong(), sha256 = hash(smallPayload))
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/alpha" -> rangeServer(bigPayload).dispatch(request)
                    "/beta" -> MockResponse().setBody(Buffer().write(smallPayload))
                    else -> MockResponse().setResponseCode(404)
                }
            }
            server.start()
            val records = InMemoryFluidTransferStore()
            val transfers = FluidTransfers(
                store = records,
                config = dev.antigravity.fluidengine.transfer.FluidTransferConfig(maxAutoRetries = 0, progressIntervalMillis = 20L),
                conditions = { FluidConditions() },
                conditionChanges = null,
            )
            val catalog = CatalogClient(httpClient = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine {
                respond(Json.encodeToString(com.pampa.store.data.StoreManifest(listOf(appA, appB))))
            }))
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
            val engine = com.pampa.store.engine.StoreEngine(
                context = app,
                transfers = transfers,
                catalogClient = catalog,
                scope = scope,
                releaseUrl = { _, version ->
                    if (version.sizeBytes == bigPayload.size.toLong()) server.url("/alpha").toString()
                    else server.url("/beta").toString()
                },
                installApk = { _, _ -> flow { emit(InstallEvent.Success) } },
            )
            try {
                withTimeout(10_000) { engine.uiState.first { !it.isLoading && !it.isRefreshing } }
                engine.installApp(appA.id, Channel.STABLE)
                engine.installApp(appB.id, Channel.STABLE)
                val reqA = withTimeout(10_000) {
                    transfers.items.first { records.load().any { r -> r.request.tag == appA.id } }
                    records.load().single { it.request.tag == appA.id }.request
                }
                val firstRun = async { transfers.runQueue() }
                withTimeout(10_000) {
                    engine.uiState.first { state ->
                        val s = state.updateQueue.firstOrNull { it.appId == appA.id }?.state
                        s is DownloadState.Downloading && s.downloaded > 0
                    }
                }
                engine.pauseTransfer(reqA.id)
                val pausedA = withTimeout(10_000) {
                    engine.uiState.first { state ->
                        state.updateQueue.firstOrNull { it.appId == appA.id }?.state is DownloadState.Paused
                    }.updateQueue.single { it.appId == appA.id }.state as DownloadState.Paused
                }
                assertEquals(reqA.id, pausedA.transferId)
                firstRun.await()

                // App B NON resta bloccata dietro ad App A in pausa!
                val reqB = withTimeout(10_000) {
                    transfers.items.first { records.load().any { r -> r.request.tag == appB.id } }
                    records.load().single { it.request.tag == appB.id }.request
                }
                shadowOf(app.packageManager).setPackageArchiveInfo(reqB.file.absolutePath, android.content.pm.PackageInfo().apply {
                    packageName = appB.packageName
                    versionName = appB.stable!!.version
                })
                transfers.runQueue()
                withTimeout(10_000) {
                    engine.uiState.first { state ->
                        state.updateQueue.firstOrNull { it.appId == appB.id }?.state is DownloadState.Installed
                    }
                }
                // App A è ancora in pausa e `clearQueue()` riesce a rimuoverla e annullare il trasferimento.
                assertTrue(engine.uiState.value.updateQueue.single { it.appId == appA.id }.state is DownloadState.Paused)
                engine.clearQueue()
                transfers.settle()
                assertTrue(engine.uiState.value.updateQueue.isEmpty())
                assertEquals(FluidTransferState.Cancelled, transfers.item(reqA.id)?.state)
            } finally {
                scope.cancel()
                catalog.close()
                transfers.close()
            }
        }
    }

    @Test
    @Config(sdk = [32])
    fun downloadProceedsOnMeteredMobileNetworkAndPowerSave() = runBlocking<Unit> {
        allowApkInstallation()
        val payload = "mobile-apk".toByteArray()
        val version = fixtureApp("mobile", sizeBytes = payload.size.toLong(), sha256 = hash(payload))
        val records = InMemoryFluidTransferStore()
        val mobileTransfers = FluidTransfers(
            store = records,
            config = dev.antigravity.fluidengine.transfer.FluidTransferConfig(maxAutoRetries = 0, progressIntervalMillis = 20L),
            conditions = { FluidConditions(online = true, connected = true, metered = true, powerSave = true) },
            conditionChanges = null,
        )
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(Buffer().write(payload)))
            server.start()
            StoreEngineFixture(
                context = app,
                apps = listOf(version),
                releaseUrl = server.url("/apk").toString(),
                records = records,
                transfers = mobileTransfers,
            ).use { fixture ->
                fixture.catalogReady()
                fixture.engine.installApp(version.id, Channel.STABLE)
                val req = fixture.waitForDownload(version.id).request
                fixture.registerArchive(req.file, version.packageName, version.stable!!.version)
                fixture.transfers.runQueue()
                fixture.waitForState(version.id) { it is DownloadState.Installed }
            }
        }
    }

    @Test
    @Config(sdk = [32], qualifiers = "it")
    fun ilRisparmioDatiAspettaFincheNonScelgoDiScaricare() =
        checkWaiting(FluidConditions(metered = true, dataSaver = true), FluidConditionReason.DataSaver, "risparmio dati")

    @Test
    @Config(sdk = [32], qualifiers = "en")
    fun ilRoamingDaSoloAspettaFincheNonScelgoDiScaricare() =
        checkWaiting(FluidConditions(roaming = true), FluidConditionReason.Roaming, "roaming")

    private fun checkWaiting(network: FluidConditions, reason: FluidConditionReason, text: String) = runBlocking<Unit> {
        allowApkInstallation()
        val entry = fixtureApp()
        val records = InMemoryFluidTransferStore()
        val transfers = FluidTransfers(records, conditions = { network }, conditionChanges = null)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abc"))
            server.start()
            StoreEngineFixture(app, listOf(entry), server.url("/apk").toString(), records = records, transfers = transfers).use { fixture ->
                fixture.catalogReady()
                fixture.engine.updateOne(entry.id)
                val request = fixture.waitForDownload(entry.id).request
                fixture.registerArchive(request.file, entry.packageName, entry.stable!!.version)
                transfers.runQueue()
                val waiting = fixture.waitForState(entry.id) { it is DownloadState.Waiting } as DownloadState.Waiting
                assertTrue(waiting.canForce)
                assertTrue(waiting.reason.contains(text, ignoreCase = true))
                assertEquals(listOf(reason), transfers.item(request.id)?.waitingFor)
                fixture.engine.updateOne(entry.id)
                transfers.settle()
                assertEquals(FluidTransferState.Waiting, transfers.item(request.id)?.state)
                assertEquals(0, server.requestCount)
                fixture.engine.forceTransfer(request.id)
                transfers.settle()
                transfers.runQueue()
                fixture.waitForState(entry.id) { it is DownloadState.Installed }
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    @Config(sdk = [32])
    fun svuotareLaCodaDimenticaAncheIlSiGiaDato() = runBlocking<Unit> {
        allowApkInstallation()
        val entry = fixtureApp()
        val records = InMemoryFluidTransferStore()
        val transfers = FluidTransfers(
            records,
            config = dev.antigravity.fluidengine.transfer.FluidTransferConfig(maxAutoRetries = 0),
            conditions = { FluidConditions(roaming = true) },
            conditionChanges = null,
        )
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            server.start()
            StoreEngineFixture(app, listOf(entry), server.url("/apk").toString(), records = records, transfers = transfers).use { fixture ->
                fixture.catalogReady()
                val engine = fixture.engine
                engine.installApp(entry.id, Channel.STABLE)
                val id = fixture.waitForDownload(entry.id).request.id
                transfers.runQueue()
                fixture.waitForState(entry.id) { it is DownloadState.Waiting }
                engine.forceTransfer(id)
                transfers.settle()
                transfers.runQueue()
                fixture.waitForState(entry.id) { it is DownloadState.Error }

                engine.clearQueue()
                engine.installApp(entry.id, Channel.STABLE)
                withTimeout(10_000) {
                    while (engine.uiState.value.updateQueue.none { it.state is DownloadState.Waiting }) {
                        transfers.settle()
                        transfers.runQueue()
                        kotlinx.coroutines.delay(20)
                    }
                }
                assertEquals("In roaming si chiede di nuovo", 1, server.requestCount)
            }
        }
    }

    @Test
    @Config(sdk = [32])
    fun scaricaComunqueTutteValePerLaCodaDiAdessoENonPerChiSiAccodaDopo() = runBlocking<Unit> {
        allowApkInstallation()
        val entries = listOf("alpha", "bravo", "charlie", "delta").map { fixtureApp(it) }
        entries.forEach { entry ->
            shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply {
                packageName = entry.packageName
                versionName = "1.0"
            })
        }
        val records = InMemoryFluidTransferStore()
        val transfers = FluidTransfers(records, conditions = { FluidConditions(roaming = true) }, conditionChanges = null)
        MockWebServer().use { server ->
            repeat(entries.size) { server.enqueue(MockResponse().setBody("abc")) }
            server.start()
            StoreEngineFixture(app, entries, server.url("/apk").toString(), records = records, transfers = transfers).use { fixture ->
                fixture.catalogReady()
                val engine = fixture.engine
                val group = entries.take(3)
                assertEquals(3, engine.updateSelected(group.map { it.id }.toSet()))
                for (entry in group.take(2)) {
                    val request = fixture.waitForDownload(entry.id).request
                    fixture.registerArchive(request.file, entry.packageName, entry.stable!!.version)
                    transfers.runQueue()
                    fixture.waitForState(entry.id) { it is DownloadState.Waiting }
                }
                engine.forceQueue()
                val last = fixture.waitForDownload(group.last().id).request
                fixture.registerArchive(last.file, group.last().packageName, group.last().stable!!.version)
                // Come WorkManager, esegui anche il giro richiesto quando la terza app arriva in attesa.
                withTimeout(10_000) {
                    while (engine.uiState.value.updateQueue.any { !it.isFinished }) {
                        transfers.settle()
                        transfers.runQueue()
                        kotlinx.coroutines.delay(20)
                    }
                }
                assertTrue(engine.uiState.value.updateQueue.all { it.isDone })
                engine.updateOne(entries.last().id)
                fixture.waitForDownload(entries.last().id)
                transfers.runQueue()
                fixture.waitForState(entries.last().id) { it is DownloadState.Waiting }
                assertEquals(3, server.requestCount)
            }
        }
    }

    @Test
    fun mainActivityDoesNotReplayRouteOnRecreationAndSurvivesMalformedExtras() {
        val updates = Intent(Intent.ACTION_VIEW, Uri.parse(StoreDeepLinks.UPDATES)).setPackage(app.packageName)
        Robolectric.buildActivity(MainActivity::class.java, updates).use { controller ->
            val savedState = Bundle().apply { putBoolean("recreated", true) }
            val activity = controller.create(savedState).get()
            assertEquals(null, activity.pendingRoute)
        }
        val badIntent = Intent(AiAssistClientConfig.StoreActionOpen)
            .putExtra(AiAssistClientConfig.StoreExtraSection, 12345)
        assertEquals(null, StoreDeepLinks.destination(badIntent))
    }

    @Test
    fun detailLinkWaitsForCatalogThenResolvesPackageOrFallsBack() = runBlocking {
        val loading = MutableStateFlow(StoreUiState())
        val result = async(start = CoroutineStart.UNDISPATCHED) { loading.awaitCatalogAppId("dev.pampa.pampai") }
        val missing = async(start = CoroutineStart.UNDISPATCHED) { loading.awaitCatalogAppId("dev.pampa.missing") }
        yield()
        assertFalse(result.isCompleted)
        assertFalse(missing.isCompleted)
        loading.value = StoreUiState(apps = listOf(StoreApp(fixtureApp())), isLoading = false)
        assertEquals("pampai", result.await())
        assertEquals(null, missing.await())
    }

    @Test
    fun mergedManifestHasWorkManagerDataSyncUpdatePermissionAndNoStoreInstallService() {
        val pkg = app.packageManager.getPackageInfo(
            app.packageName,
            PackageManager.GET_SERVICES or PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES,
        )
        val services = pkg.services.orEmpty()
        assertFalse(services.any { it.name.endsWith(".StoreInstallService") })
        val foreground = services.single { it.name == "androidx.work.impl.foreground.SystemForegroundService" }
        assertTrue(foreground.foregroundServiceType and android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC != 0)
        assertTrue(pkg.requestedPermissions.orEmpty().contains("android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION"))
        val openActivity = pkg.activities.orEmpty().single { it.name == StoreOpenActivity::class.java.name }
        assertTrue(openActivity.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
        assertTrue(openActivity.flags and ActivityInfo.FLAG_NO_HISTORY != 0)
    }

    @Test
    @Config(sdk = [32])
    fun storeSelfUpdateWaitsBehindPausedAppAndResetsDisappearedCategory() = runBlocking<Unit> {
        allowApkInstallation()
        val bigPayload = ByteArray(2 * 1024 * 1024) { (it % 197).toByte() }
        val storePayload = "store-apk".toByteArray()
        val appA = fixtureApp("alpha", sizeBytes = bigPayload.size.toLong(), sha256 = hash(bigPayload))
            .copy(category = "Utility")
        val storeVer = VersionInfo(
            version = "99.0.0",
            releaseTag = "v99.0.0",
            apkAsset = "store.apk",
            sizeBytes = storePayload.size.toLong(),
            sha256 = hash(storePayload),
        )
        // Indice con storeReleases + appA
        val index = StoreIndexManifest(
            apps = listOf(com.pampa.store.wear.protocol.StoreIndexEntry(id = appA.id, repoOwner = "Casual76", repoName = "Alpha")),
            storeReleases = StoreReleaseChannels(stable = storeVer),
        )
        var appFetchCount = 0
        val records = InMemoryFluidTransferStore()
        val transfers = FluidTransfers(
            store = records,
            config = dev.antigravity.fluidengine.transfer.FluidTransferConfig(maxAutoRetries = 0, progressIntervalMillis = 20L),
            conditions = { FluidConditions() },
            conditionChanges = null,
        )
        val catalog = CatalogClient(httpClient = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine { request ->
            if (request.url.toString().contains("Pampa-store")) {
                respond(Json.encodeToString(index))
            } else {
                appFetchCount += 1
                val entry = if (appFetchCount == 1) appA else appA.copy(category = "Strumenti")
                respond(Json.encodeToString(com.pampa.store.data.AppManifest(entry)))
            }
        }))
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val installedOrder = mutableListOf<String>()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/alpha" -> rangeServer(bigPayload).dispatch(request)
                    "/store" -> MockResponse().setBody(Buffer().write(storePayload))
                    else -> MockResponse().setResponseCode(404)
                }
            }
            server.start()
            val engine = com.pampa.store.engine.StoreEngine(
                context = app,
                transfers = transfers,
                catalogClient = catalog,
                scope = scope,
                releaseUrl = { _, version ->
                    if (version.version == "99.0.0") server.url("/store").toString()
                    else server.url("/alpha").toString()
                },
                installApk = { _, pkg ->
                    flow {
                        installedOrder += pkg
                        emit(InstallEvent.Success)
                    }
                },
            )
            try {
                withTimeout(10_000) { engine.uiState.first { !it.isLoading && !it.isRefreshing && it.storeUpdate != null } }
                // 1) Verifica azzeramento categoria scomparsa dopo refresh
                engine.setCategory("Utility")
                assertEquals("Utility", engine.uiState.value.selectedCategory)
                engine.refreshCatalog(initial = false)
                withTimeout(10_000) {
                    engine.uiState.first { !it.isRefreshing && it.apps.first().entry.category == "Strumenti" }
                }
                assertEquals(null, engine.uiState.value.selectedCategory)

                // 2) Accoda appA + Store: metti in pausa appA e verifica che lo Store NON parta prima di appA!
                engine.installApp(appA.id, Channel.STABLE)
                engine.installStoreUpdate()
                val reqA = withTimeout(10_000) {
                    transfers.items.first { records.load().any { r -> r.request.tag == appA.id } }
                    records.load().single { it.request.tag == appA.id }.request
                }
                val run1 = async { transfers.runQueue() }
                withTimeout(10_000) {
                    engine.uiState.first { st ->
                        val s = st.updateQueue.firstOrNull { it.appId == appA.id }?.state
                        s is DownloadState.Downloading && s.downloaded > 0
                    }
                }
                engine.pauseTransfer(reqA.id)
                withTimeout(10_000) {
                    engine.uiState.first { st ->
                        st.updateQueue.firstOrNull { it.appId == appA.id }?.state is DownloadState.Paused
                    }
                }
                run1.await()
                // Lo Store deve restare in coda (non ancora scaricato né installato) mentre appA è in pausa!
                assertFalse(records.load().any { it.request.tag == STORE_APP_ID })
                assertTrue(installedOrder.isEmpty())

                // Riprende appA → si installa appA, poi parte e si installa lo Store per ultimo!
                shadowOf(app.packageManager).setPackageArchiveInfo(reqA.file.absolutePath, android.content.pm.PackageInfo().apply {
                    packageName = appA.packageName
                    versionName = appA.stable!!.version
                })
                engine.resumeTransfer(reqA.id)
                transfers.settle()
                transfers.runQueue()
                withTimeout(10_000) {
                    engine.uiState.first { st ->
                        st.updateQueue.firstOrNull { it.appId == appA.id }?.state is DownloadState.Installed
                    }
                }
                val reqStore = withTimeout(10_000) {
                    transfers.items.first { records.load().any { r -> r.request.tag == STORE_APP_ID } }
                    records.load().single { it.request.tag == STORE_APP_ID }.request
                }
                shadowOf(app.packageManager).setPackageArchiveInfo(reqStore.file.absolutePath, android.content.pm.PackageInfo().apply {
                    packageName = app.packageName
                    versionName = storeVer.version
                    longVersionCode = 99L
                })
                transfers.runQueue()
                withTimeout(10_000) {
                    engine.uiState.first { st ->
                        st.updateQueue.firstOrNull { it.appId == STORE_APP_ID }?.state is DownloadState.Installed
                    }
                }
                assertEquals(listOf(appA.packageName, app.packageName), installedOrder)
            } finally {
                scope.cancel()
                catalog.close()
                transfers.close()
            }
        }
    }

    private fun allowApkInstallation() {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
    }

    private fun hash(payload: ByteArray): String {
        val file = File.createTempFile("pampa-hash", ".apk", app.cacheDir).apply { writeBytes(payload) }
        return try {
            sha256Hex(file)
        } finally {
            file.delete()
        }
    }

    private fun rangeServer(payload: ByteArray) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val offset = request.getHeader("Range")?.removePrefix("bytes=")?.substringBefore("-")?.toInt()
            val response = MockResponse().setHeader("ETag", "\"apk-v1\"").setHeader("Accept-Ranges", "bytes")
            return if (offset == null) {
                response.setBody(Buffer().write(payload)).throttleBody(16L * 1024, 25, TimeUnit.MILLISECONDS)
            } else {
                response.setResponseCode(206)
                    .setHeader("Content-Range", "bytes $offset-${payload.lastIndex}/${payload.size}")
                    .setBody(Buffer().write(payload.copyOfRange(offset, payload.size)))
            }
        }
    }

    @Test
    @Config(sdk = [32])
    fun ilRifiutoPrimaDellaSessioneConservaIlCodiceWatchApk() = runBlocking<Unit> {
        allowApkInstallation()
        val entry = fixtureApp()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abc"))
            server.start()
            StoreEngineFixture(app, listOf(entry), server.url("/apk").toString()).use { fixture ->
                fixture.catalogReady()
                fixture.engine.installApp(entry.id, Channel.STABLE)
                val file = fixture.waitForDownload(entry.id).request.file
                shadowOf(app.packageManager).setPackageArchiveInfo(file.absolutePath, android.content.pm.PackageInfo().apply {
                    packageName = entry.packageName
                    reqFeatures = arrayOf(android.content.pm.FeatureInfo().apply { name = PackageManager.FEATURE_WATCH })
                })
                fixture.transfers.runQueue()
                val status = fixture.waitForState(entry.id) { it is DownloadState.Error } as DownloadState.Error
                assertEquals("watch_apk", status.code)
                assertFalse(file.exists())
            }
        }
    }
}
