package com.pampa.store.wear

import android.app.Notification
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.Intent
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.Looper
import android.os.PersistableBundle
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowJobService
import org.robolectric.util.ReflectionHelpers

/** Robolectric ignora la notifica di un lavoro. Qui si ricorda. */
@Implements(JobService::class)
internal class JobWithNotification : ShadowJobService() {
    var shown: Notification? = null

    @Implementation(minSdk = 34)
    override fun setNotification(params: JobParameters, id: Int, notification: Notification, policy: Int) {
        shown = notification
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = WearApplication::class, sdk = [33, 34, 35, 36], shadows = [JobWithNotification::class])
internal class AutonomyJobsTest {
    private val app = ApplicationProvider.getApplicationContext<WearApplication>()
    private val scheduler = checkNotNull(app.getSystemService(JobScheduler::class.java))
    private val sdk = android.os.Build.VERSION.SDK_INT

    /** L'avvio dell'app gira a parte e, senza consenso, toglie i lavori del giro. */
    @Before fun started() = runBlocking { app.enqueue { }.join() }

    @Test fun ilGestoELoScaricamentoDellUtenteDovEsiste() {
        assertTrue(scheduleDownload(app, "a", "dev.pampa.fluidify"))
        val job = scheduler.allPendingJobs.single()
        // Col telefono di nuovo vicino la rete di serie è il Bluetooth: un vincolo sul Wi-Fi terrebbe fermo il lavoro.
        assertFalse(checkNotNull(job.requiredNetwork).hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        assertEquals(JobInfo.NETWORK_TYPE_ANY, job.networkType)
        assertEquals(JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), job.estimatedNetworkDownloadBytes)
        assertTrue(job.isPersisted)
        assertEquals(sdk < 34, job.isExpedited)
        if (sdk >= 34) assertTrue(job.isUserInitiated)
        assertTrue(downloadScheduled(app, "a"))
        assertFalse(downloadScheduled(app, "b"))
        cancelDownload(app)
        assertFalse(downloadScheduled(app, "a"))
    }

    @Test fun seAndroidNonVuoleNessunLavoroNonSiPrometteNiente() {
        shadowOf(scheduler).failOnJob(2)
        assertFalse(scheduleDownload(app, "a", "dev.pampa.fluidify"))
    }

    @Test fun ilGiroAspettaLaRicaricaENonIlWifiCheNonAccenderebbe() {
        scheduleCount(app)
        scheduleRound(app)
        scheduleCount(app)
        scheduleRound(app)
        val (count, round) = scheduler.allPendingJobs.sortedBy { it.id }
        assertTrue(count.isPeriodic)
        assertEquals(6 * 60 * 60_000L, count.intervalMillis)
        assertFalse(count.isRequireCharging)
        assertNull(count.requiredNetwork)
        assertTrue(round.isRequireCharging)
        assertFalse(round.isPeriodic)
        assertNull(round.requiredNetwork)
        assertTrue(listOf(count, round).all(JobInfo::isPersisted))
        cancelRounds(app)
        assertTrue(scheduler.allPendingJobs.isEmpty())
    }

    @Test fun ogniLavoroEDichiaratoNelManifestESoloPerAndroid() {
        for (type in listOf(InstallJob::class, DownloadJob::class, CountJob::class, RoundJob::class)) {
            val service = app.packageManager.getServiceInfo(android.content.ComponentName(app, type.java),
                android.content.pm.PackageManager.ComponentInfoFlags.of(0))
            assertFalse(service.exported)
            assertEquals("android.permission.BIND_JOB_SERVICE", service.permission)
        }
        val info = app.packageManager.getPackageInfo(app.packageName,
            android.content.pm.PackageManager.PackageInfoFlags.of(android.content.pm.PackageManager.GET_PERMISSIONS.toLong()))
        assertTrue("android.permission.RUN_USER_INITIATED_JOBS" in info.requestedPermissions.orEmpty())
    }

    private fun params(userInitiated: Boolean, stop: Int = 0): JobParameters {
        val type = Class.forName("android.app.job.IJobCallback")
        val local = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            if (method.returnType == Boolean::class.javaPrimitiveType) true else null
        }
        val binder = Proxy.newProxyInstance(type.classLoader, arrayOf(IBinder::class.java)) { _, method, _ ->
            if (method.name == "queryLocalInterface") local else null
        }
        return Shadow.newInstanceOf(JobParameters::class.java).also {
            ReflectionHelpers.setField(it, "callback", binder)
            ReflectionHelpers.setField(it, "extras", PersistableBundle().apply {
                putString("operationId", "inesistente")
                putString("package", "dev.pampa.fluidify")
            })
            ReflectionHelpers.setField(it, "mStopReason", stop)
            if (sdk >= 34) ReflectionHelpers.setField(it, "mIsUserInitiated", userInitiated)
        }
    }
    private fun idle(until: () -> Boolean) {
        repeat(100) {
            shadowOf(Looper.getMainLooper()).idle()
            if (until()) return
            Thread.sleep(20)
        }
    }

    @Test fun loScaricamentoDellUtenteHaSubitoLaSuaNotifica() {
        val job = Robolectric.buildService(DownloadJob::class.java, Intent()).create().bind().get()
        assertTrue(job.onStartJob(params(userInitiated = sdk >= 34)))
        val shown = (shadowOf(job) as JobWithNotification).shown
        if (sdk < 34) assertNull(shown) else {
            assertEquals("Fluidify", checkNotNull(shown).extras.getString(Notification.EXTRA_TITLE))
            assertEquals("downloads", shown.channelId)
        }
        idle { shadowOf(job).isJobFinished }
        assertTrue(shadowOf(job).isJobFinished)
    }

    @Test fun ilSistemaRipetoLoScaricamentoSoloSeNonECadutaLaReteENonLHaFermatoLUtente() {
        for ((reason, again) in listOf(JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY to false,
            JobParameters.STOP_REASON_USER to false, JobParameters.STOP_REASON_QUOTA to true,
            JobParameters.STOP_REASON_TIMEOUT to true)) {
            val job = Robolectric.buildService(DownloadJob::class.java, Intent()).create().bind().get()
            val params = params(userInitiated = false, stop = reason)
            assertTrue(job.onStartJob(params))
            assertEquals(again, job.onStopJob(params))
        }
        val round = Robolectric.buildService(RoundJob::class.java, Intent()).create().bind().get()
        val params = params(userInitiated = false, stop = JobParameters.STOP_REASON_CONSTRAINT_CHARGING)
        assertTrue(round.onStartJob(params))
        assertTrue(round.onStopJob(params))
        runBlocking { app.enqueue { }.join() }
    }
}
