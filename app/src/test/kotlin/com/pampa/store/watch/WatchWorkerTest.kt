package com.pampa.store.watch

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import com.pampa.store.platform.StoreNotifications
import com.pampa.store.platform.StoreNotifyChannels
import com.pampa.store.wear.protocol.*
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
