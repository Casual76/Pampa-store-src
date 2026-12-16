package com.pampa.store.watch.adb

import android.app.Application
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.Channel
import java.net.InetAddress
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class WatchDiscoveryTest {
    @Test @Config(sdk = [30], application = com.pampa.store.PampaStoreApplication::class)
    fun `sia preparazione sia factory bloccano prima di creare la chiave su Android 11`() = runTest {
        val app = ApplicationProvider.getApplicationContext<com.pampa.store.PampaStoreApplication>()
        val error = runCatching { prepareStore(app, CachedCatalog(), Channel.STABLE) }.exceptionOrNull()
        assertEquals(WatchAdbFailure.PhoneSdk, (error as WatchFailure).failure)
        val installer = app.watchInstaller
        val factory = installer.javaClass.getDeclaredField("factory").apply { isAccessible = true }
            .get(installer) as Function0<*>
        assertEquals(WatchAdbFailure.PhoneSdk, assertThrows(WatchFailure::class.java) { factory() }.failure)
    }

    @Test fun `nuova preparazione pulisce solo le copie APK orfane`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val stale = app.cacheDir.resolve("watch-store-123.apk").apply { writeText("residuo") }
        val other = app.cacheDir.resolve("other.apk").apply { writeText("altro") }
        val log = app.cacheDir.resolve("watch-store-prova.txt").apply { writeText("altro") }
        try {
            val result = runCatching { prepareStore(app, CachedCatalog(), Channel.STABLE) }
            assertTrue(result.exceptionOrNull() is WatchFailure)
            assertFalse(stale.exists())
            assertTrue(other.exists() && log.exists())
        } finally {
            listOf(stale, other, log).forEach { it.delete() }
        }
    }

    @Suppress("DEPRECATION")
    @Test fun `multicast solo su richiesta, entrambe le ricerche e nessuna porta stantia`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val wifi = shadowOf(requireNotNull(app.getSystemService(WifiManager::class.java)))
        val manager = shadowOf(requireNotNull(app.getSystemService(NsdManager::class.java)))
        val pairing = "_adb-tls-pairing._tcp"
        val connect = "_adb-tls-connect._tcp"
        val flow = watchDiscovery(app, backgroundScope)
        runCurrent()
        assertTrue(manager.getDiscoveryListeners(pairing).orEmpty().isEmpty())
        val initial = wifi.activeLockCount
        val listener = backgroundScope.launch { flow.collect {} }
        runCurrent()
        assertEquals(initial + 1, wifi.activeLockCount)
        val discovery = manager.getDiscoveryListeners(connect).orEmpty().single()
        assertEquals(1, manager.getDiscoveryListeners(pairing).orEmpty().size)
        val service = NsdServiceInfo().apply {
            serviceName = "watch"
            serviceType = connect
            host = InetAddress.getByName("192.168.1.40")
            port = 4242
        }
        discovery.onServiceFound(service)
        val resolver = manager.getResolveListeners(service).orEmpty().single()
        resolver.onServiceResolved(service)
        runCurrent()
        assertEquals(4242, flow.value.single().connectPort)
        val serviceName = flow.value.single().serviceName
        discovery.onServiceLost(service)
        resolver.onServiceResolved(service)
        runCurrent()
        assertTrue(flow.value.isEmpty())
        listener.cancel()
        runCurrent()
        assertEquals(initial, wifi.activeLockCount)
        assertEquals("watch", serviceName)
        assertTrue(manager.getDiscoveryListeners(pairing).orEmpty().isEmpty())
        assertTrue(manager.getDiscoveryListeners(connect).orEmpty().isEmpty())
    }
}
