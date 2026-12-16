package com.pampa.store.watch

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.*
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.pampa.store.MainActivity
import com.pampa.store.R
import com.pampa.store.data.Channel
import com.pampa.store.platform.StoreNotifications
import com.pampa.store.platform.StoreNotifyChannels
import com.pampa.store.wear.protocol.*
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyConfig
import dev.antigravity.fluidengine.notify.testing.FluidNotifyTesting
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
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

    @Test fun ilGestoCheAspettavaParteAppenaFinisceLAutomatico() = runTest {
        val manager = manager()
        val waiting = OneTimeWorkRequestBuilder<WatchWorker>().setInitialDelay(7, java.util.concurrent.TimeUnit.MINUTES).build()
        manager.enqueueUniqueWork(deliveryName(id, true), ExistingWorkPolicy.KEEP, waiting).result.get()
        val next = { manual: Boolean -> if (manual) op(true) else null }
        manager.continueQueue(UUID.randomUUID(), ranManual = false, finished = false, next)
        assertEquals(waiting.id, manager.works(true).single().id)
        manager.continueQueue(UUID.randomUUID(), ranManual = false, finished = true, next)
        val ready = manager.works(true).single()
        assertNotEquals(waiting.id, ready.id)
        assertEquals(0, ready.initialDelayMillis)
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

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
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

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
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
