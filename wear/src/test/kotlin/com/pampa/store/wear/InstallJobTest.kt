package com.pampa.store.wear

import android.app.job.JobParameters
import android.content.Intent
import android.os.IBinder
import android.os.Looper
import android.os.PersistableBundle
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = WearApplication::class, sdk = [35])
class InstallJobTest {
    private val app = ApplicationProvider.getApplicationContext<WearApplication>()
    private val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
    private fun params(id: String): JobParameters {
        val type = Class.forName("android.app.job.IJobCallback")
        val local = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            calls += method.name + args.orEmpty().drop(1).joinToString(prefix = "(", postfix = ")")
            if (method.returnType == Boolean::class.javaPrimitiveType) true else null
        }
        val binder = Proxy.newProxyInstance(type.classLoader, arrayOf(IBinder::class.java)) { _, method, _ ->
            if (method.name == "queryLocalInterface") local else null
        }
        return Shadow.newInstanceOf(JobParameters::class.java).also {
            ReflectionHelpers.setField(it, "callback", binder)
            ReflectionHelpers.setField(it, "extras", PersistableBundle().apply { putString("operationId", id) })
        }
    }
    private fun service() = Robolectric.buildService(InstallJob::class.java, Intent()).create().bind().get()
    private fun idle(until: () -> Boolean) {
        repeat(100) {
            shadowOf(Looper.getMainLooper()).idle()
            if (until()) return
            Thread.sleep(20)
        }
    }

    @Test fun finisceUnaVoltaSola() {
        val job = service()
        assertTrue(job.onStartJob(params("inesistente")))
        idle { shadowOf(job).isJobFinished }
        assertTrue(shadowOf(job).isJobFinished)
        assertFalse(shadowOf(job).isRescheduleNeeded)
    }

    @Test fun fermatoChiedeDiRipartireENonDichiaraLaFine() {
        val gate = CountDownLatch(1)
        app.enqueue { gate.await(5, TimeUnit.SECONDS) }
        val job = service()
        val params = params("inesistente")
        assertTrue(job.onStartJob(params))
        assertTrue(job.onStopJob(params))
        gate.countDown()
        runBlocking { app.enqueue { }.join() }
        idle { false }
        assertFalse(shadowOf(job).isJobFinished)
    }
}
