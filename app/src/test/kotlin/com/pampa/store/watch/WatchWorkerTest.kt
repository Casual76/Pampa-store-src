package com.pampa.store.watch

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.*
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.pampa.store.MainActivity
import com.pampa.store.R
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.Channel
import com.pampa.store.wear.protocol.RepositoryRef
import com.pampa.store.data.watchFixture
import com.pampa.store.platform.StoreNotifications
import com.pampa.store.platform.StoreNotifyChannels
import com.pampa.store.wear.protocol.*
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyConfig
import dev.antigravity.fluidengine.notify.testing.FluidNotifyTesting
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
internal class WatchWorkerTest : WatchPhoneFixture() {
    @Test fun ilLavoroRiceveNodoEByteEntroIlLimite() = runTest {
        assertNull(requestWork("a", ByteArray(Endpoint.INSTALL_REQUEST.maxBytes + 1)))
        start()
        val request = wish()
        val bytes = WearCodec.encode(request)!!
        val work = requireNotNull(requestWork("a", bytes))
        phone.processRequest(work.workSpec.input)
        assertEquals(request.operationId, last().operationId)
        assertEquals(listOf(id), scheduled)
    }

    @Test fun soloGliAutomaticiRichiedonoReteNonAMisura() {
        assertEquals(NetworkType.UNMETERED, deliveryWork(id, manual = false).workSpec.constraints.requiredNetworkType)
        assertEquals(NetworkType.NOT_REQUIRED, deliveryWork(id, manual = true).workSpec.constraints.requiredNetworkType)
    }

    @Test fun notificaSeparataPerAppAnchePerLaConfermaELesito() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        start()
        phone.install(id, app.id)
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        phone.runNext(id)
        val waiting = watchNotification(context, phone.state.value, last())
        assertNotEquals(StoreNotifications.ChannelId, waiting.channel)
        assertTrue(StoreNotifyChannels.all(context).any { it.id == waiting.channel && !it.digestible })
        answer(offers.single(), Phase.INSTALLED)
        val done = watchNotification(context, phone.state.value, last())
        assertEquals(waiting.id, done.id)
        assertNotEquals(waiting.text, done.text)
        assertTrue(done.title.contains(app.name))
    }

    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private fun manager(): WorkManager {
        WorkManagerTestInitHelper.initializeTestWorkManager(context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        return WorkManager.getInstance(context)
    }
    private fun op(manual: Boolean, step: Step = Step.QUEUED, phase: Phase? = null, deadline: Long = 0) =
        WatchOp(id, app.id, app.packageName, WearIds.newOperationId(), Channel.STABLE, app.wear!!.stable!!, manual, "r",
            step, phase, deadline = deadline)
    private fun WorkManager.works(manual: Boolean) =
        getWorkInfosForUniqueWork(deliveryName(id, manual)).get().filter { !it.state.isFinished }

    @Test fun ilRinvioNonPerdeIlLavoroEUnErroreSiRiprova() = runTest {
        assertEquals(ListenableWorker.Result.success(), workResult(0) { true })
        assertEquals(ListenableWorker.Result.retry(), workResult(0) { false })
        assertEquals(ListenableWorker.Result.retry(), workResult(9) { false })
        assertEquals(ListenableWorker.Result.retry(), workResult(0) { throw IOException() })
        assertEquals(ListenableWorker.Result.failure(), workResult(3) { throw IOException() })
        assertTrue(runCatching { workResult(0) { throw CancellationException() } }.exceptionOrNull() is CancellationException)
    }

    private fun WorkManager.delayed(): UUID {
        val work = OneTimeWorkRequestBuilder<WatchWorker>().setInitialDelay(7, TimeUnit.MINUTES).build()
        enqueueUniqueWork(deliveryName(id, true), ExistingWorkPolicy.KEEP, work).result.get()
        return work.id
    }
    private suspend fun WorkManager.running(): UUID {
        val work = OneTimeWorkRequestBuilder<EndlessWorker>().build()
        enqueueUniqueWork(deliveryName(id, true), ExistingWorkPolicy.KEEP, work).result.get()
        withContext(Dispatchers.Default) {
            withTimeout(10_000) { getWorkInfoByIdFlow(work.id).first { it?.state == WorkInfo.State.RUNNING } }
        }
        return work.id
    }
    class EndlessWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
        // Con awaitCancellation() nessuno tiene vivo il lavoro: se passa il garbage collector, WorkManager lo dà per fallito.
        override suspend fun doWork(): Result {
            delay(3_600_000)
            return Result.success()
        }
    }

    @Test fun ilGestoCheAspettavaParteAppenaLAutomaticoLasciaIlPosto() = runTest {
        for (finished in listOf(true, false)) {
            val manager = manager()
            val waiting = manager.delayed()
            manager.continueQueue(UUID.randomUUID(), ranManual = false, finished) { if (it) op(true) else null }
            val ready = manager.works(true).single()
            assertNotEquals(waiting, ready.id)
            assertEquals(0, ready.initialDelayMillis)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun unAutomaticoFermatoDaAndroidSvegliaIlGesto() = runTest {
        val manager = manager()
        val meteo = watchFixture("dev.pampa.fluidweather").copy(repository = RepositoryRef("Casual76", "FluidWeather"))
        data = WatchReleases(CachedCatalog(listOf(app, meteo)), WatchTrust.published)
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        onSend = { awaitCancellation() }
        start(true)
        val automatic = launch { manager.deliverNext(phone, UUID.randomUUID(), id, manual = false, WORK_LIMIT_MS) }
        runCurrent()
        assertEquals(1, offers.size)
        phone.install(id, meteo.id)
        val waiting = manager.delayed()
        automatic.cancelAndJoin()
        assertNotEquals("l'orologio è libero", waiting, manager.works(true).single().id)
    }

    @Test fun unGestoGiaPartitoNonSiFerma() = runTest {
        val manager = manager()
        val running = manager.running()
        manager.continueQueue(UUID.randomUUID(), ranManual = false, finished = true) { if (it) op(true) else null }
        assertEquals(running, manager.works(true).single().id)
    }

    @Test fun ilLavoroCheFinisceNonContaComeSeguito() = runTest {
        val manager = manager()
        val self = manager.running()
        manager.continueQueue(self, ranManual = true, finished = true) { if (it) op(true) else null }
        assertEquals(2, manager.works(true).size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun finitaUnAppLaCodaContinua() = runTest {
        val manager = manager()
        val others = op(true).copy(appId = "dev.pampa.fluidweather", pkg = "dev.pampa.fluidweather")
        WatchBook(associations = mapOf("a" to id), operations = listOf(op(true), others)).save(context.noBackupFilesDir)
        val watches = PhoneWatches(context, backgroundScope)
        runCurrent()
        manager.cancelAllWork().result.get()
        assertTrue(manager.works(true).isEmpty())
        assertTrue(watches.process(UUID.randomUUID(), workDataOf("watch" to id, "manual" to true)))
        assertEquals(1, manager.works(true).size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun laConfermaSpostaLaScadenza() = runTest {
        val manager = manager()
        val waiting = op(true, Step.WAITING, Phase.INSTALLING, System.currentTimeMillis() + 100_000)
        WatchBook(associations = mapOf("a" to id), operations = listOf(waiting)).save(context.noBackupFilesDir)
        val watches = PhoneWatches(context, backgroundScope)
        runCurrent()
        watches.message("a", Endpoint.STATUS.path,
            WearCodec.encode(Status(id, waiting.operationId, Phase.AWAITING_CONFIRMATION))!!)
        runCurrent()
        val expiry = manager.getWorkInfosForUniqueWork("watch-expire-${waiting.operationId}").get().single { !it.state.isFinished }
        assertTrue("${expiry.initialDelayMillis}", expiry.initialDelayMillis > TimeUnit.HOURS.toMillis(23))
    }

    @Test fun laCodaRimastaHaSempreUnLavoroEMaiDue() = runTest {
        val manager = manager()
        val next = { manual: Boolean -> op(manual) }
        val self = UUID.randomUUID()
        repeat(2) {
            manager.continueQueue(self, ranManual = true, finished = true, next)
            assertEquals(1, manager.works(true).size)
            assertEquals(1, manager.works(false).size)
        }
        manager.cancelAllWork().result.get()
        manager.continueQueue(self, ranManual = true, finished = false, next)
        assertTrue("il lavoro rinviato riprova da sé", manager.works(true).isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun alRiavvioLaScadenzaSiPianificaELaNotificaNonTorna() = runTest {
        val manager = manager()
        val waiting = op(true, Step.WAITING, Phase.AWAITING_CONFIRMATION, System.currentTimeMillis() + 80_000_000)
        WatchBook(associations = mapOf("a" to id), operations = listOf(waiting)).save(context.noBackupFilesDir)
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        FluidNotify.install(context, FluidNotifyConfig(channels = StoreNotifyChannels.all(context),
            smallIcon = R.drawable.ic_stat_update, launchActivity = MainActivity::class.java))
        val notifications = context.getSystemService(android.app.NotificationManager::class.java)
        val watches = PhoneWatches(context, backgroundScope)
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(waiting), watches.state.value.operations)
        assertEquals(1, manager.getWorkInfosForUniqueWork("watch-expire-${waiting.operationId}").get().size)
        assertEquals(0, notifications.activeNotifications.size)
        watches.message("a", Endpoint.STATUS.path, WearCodec.encode(Status(id, waiting.operationId, Phase.INSTALLED, progress = 1f))!!)
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, notifications.activeNotifications.size)
    }

    @After fun restoreNotify() = FluidNotifyTesting.reset()

    @Test fun suonaSoloLaConfermaSulPolso() {
        val quiet = watchNotification(context, WatchState(), op(true, Step.DOWNLOAD))
        val confirm = watchNotification(context, WatchState(), op(true, Step.WAITING, Phase.AWAITING_CONFIRMATION))
        assertTrue(quiet.onlyAlertOnce)
        assertFalse(confirm.onlyAlertOnce)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun dopoUnErroreSuDiscoContinuaALeggereLaPosta() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val dir = context.noBackupFilesDir
        WatchBook(associations = mapOf("a" to id)).save(dir)
        val watches = PhoneWatches(context, backgroundScope)
        runCurrent()
        val obstacle = dir.resolve("watch-queue.tmp")
        assertTrue(obstacle.mkdir())
        watches.message("a", Endpoint.CANCEL.path, WearCodec.encode(Cancel(id, other))!!)
        runCurrent()
        assertTrue(watches.state.value.unavailable)
        assertTrue(obstacle.delete())
        val next = WearIds.newOperationId()
        watches.message("a", Endpoint.CANCEL.path, WearCodec.encode(Cancel(id, next))!!)
        runCurrent()
        assertEquals(listOf(next), WatchBook.read(dir).seenIds)
    }
}
