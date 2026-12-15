package com.pampa.store.watch.adb

import android.app.Application
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import androidx.test.core.app.ApplicationProvider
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
        discovery.onServiceLost(service)
        resolver.onServiceResolved(service)
        runCurrent()
        assertTrue(flow.value.isEmpty())
        listener.cancel()
        runCurrent()
        assertEquals(initial, wifi.activeLockCount)
        assertTrue(manager.getDiscoveryListeners(pairing).orEmpty().isEmpty())
        assertTrue(manager.getDiscoveryListeners(connect).orEmpty().isEmpty())
    }
}
