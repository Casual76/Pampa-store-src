package com.pampa.store.wear

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33, 36])
class AndroidWifiTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = shadowOf(checkNotNull(app.getSystemService(ConnectivityManager::class.java)))
    private val network: Network = ShadowNetwork.newInstance(7)
    private suspend fun callback(): ConnectivityManager.NetworkCallback = withTimeout(5_000) {
        while (manager.networkCallbacks.isEmpty()) delay(5)
        manager.networkCallbacks.single()
    }
    private fun failure(block: suspend CoroutineScope.() -> Unit): Trouble? = runBlocking(Dispatchers.Default) {
        runCatching { block() }.exceptionOrNull().let { it as OwnFailure }.trouble
    }

    @Test fun chiedeDavveroIlWifi() {
        for (free in listOf(true, false)) {
            val request = wifiRequest(free)
            assertTrue(request.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
            assertTrue(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
            assertEquals(free, request.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        }
    }

    @Test fun ilPermessoPerChiedereLaReteENelManifest() {
        val info = app.packageManager.getPackageInfo(app.packageName,
            android.content.pm.PackageManager.PackageInfoFlags.of(android.content.pm.PackageManager.GET_PERMISSIONS.toLong()))
        assertTrue(android.Manifest.permission.CHANGE_NETWORK_STATE in info.requestedPermissions.orEmpty())
    }

    @Test fun rilasciaLaReteDopoIlLavoroEDopoUnErrore() = runBlocking(Dispatchers.Default) {
        for (broken in listOf(false, true)) {
            val task = async { runCatching { AndroidWifi(app).use(free = true) { if (broken) error("rotto") else "fatto" } } }
            callback().onAvailable(network)
            assertEquals(if (broken) null else "fatto", task.await().getOrNull())
            assertTrue(manager.networkCallbacks.isEmpty())
        }
    }

    @Test fun senzaReteSmetteDiAspettareELaRilascia() {
        assertEquals(Trouble.NO_WIFI, failure { AndroidWifi(app, patience = 50).use(free = false) { fail() } })
        assertTrue(manager.networkCallbacks.isEmpty())
    }

    @Test fun laReteCheCadeFermaIlLavoro() {
        var stopped = false
        assertEquals(Trouble.LOST, failure {
            launch {
                val callback = callback()
                callback.onAvailable(network)
                delay(50)
                callback.onLost(ShadowNetwork.newInstance(8))
                delay(50)
                assertFalse(stopped)
                callback.onLost(network)
            }
            AndroidWifi(app).use(free = true) { try { awaitCancellation() } finally { stopped = true } }
        })
        assertTrue(stopped)
        assertTrue(manager.networkCallbacks.isEmpty())
    }

    @Test fun chiAnnullaRilasciaSubito() = runBlocking(Dispatchers.Default) {
        val task = launch { AndroidWifi(app).use(free = false) { awaitCancellation() } }
        callback()
        task.cancelAndJoin()
        assertTrue(manager.networkCallbacks.isEmpty())
    }
}
