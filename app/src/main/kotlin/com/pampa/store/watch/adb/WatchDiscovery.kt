package com.pampa.store.watch.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** La ricerca vive dalla preparazione completata alla verifica del dispositivo, anche fuori pagina. */
@Suppress("DEPRECATION")
internal fun watchDiscovery(context: Context, scope: CoroutineScope) = callbackFlow<List<WatchAdbFound>> {
    val manager = context.getSystemService(NsdManager::class.java)
    if (manager == null) {
        close()
        return@callbackFlow
    }
    val lock = runCatching {
        context.applicationContext.getSystemService(WifiManager::class.java)
            ?.createMulticastLock("pampa-watch-adb")?.apply { setReferenceCounted(false); acquire() }
    }.getOrNull()
    val services = mutableMapOf<String, NsdServiceInfo>()
    val results = mutableMapOf<String, WatchAdbFound>()
    val listeners = mutableListOf<NsdManager.DiscoveryListener>()

    // L'istanza del servizio distingue anche due annunci successivi con lo stesso nome.
    fun resolve(key: String, info: NsdServiceInfo, pairing: Boolean, attempt: Int) {
        if (synchronized(services) { services[key] !== info }) return
        runCatching {
            manager.resolveService(info, object : NsdManager.ResolveListener {
                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val host = resolved.host?.hostAddress ?: return
                    val port = resolved.port
                    if (WatchAdbRules.parseAddress(WatchAddress(host, port).toString()) == null) return
                    synchronized(services) {
                        if (services[key] !== info) return
                        results[key] = if (pairing) WatchAdbFound(pairingHost = host, pairingPort = port, serviceName = info.serviceName)
                            else WatchAdbFound(connectHost = host, connectPort = port, serviceName = info.serviceName)
                        trySend(results.values.toList())
                    }
                }
                override fun onResolveFailed(failed: NsdServiceInfo, errorCode: Int) {
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && attempt < 5) launch {
                        delay(400)
                        resolve(key, info, pairing, attempt + 1)
                    }
                }
            })
        }
    }

    fun discover(type: String, pairing: Boolean) {
        val listener = object : NsdManager.DiscoveryListener {
            fun key(info: NsdServiceInfo) =
                "$type/${if (Build.VERSION.SDK_INT >= 33) info.network else null}/${info.serviceName}"

            override fun onServiceFound(info: NsdServiceInfo) {
                val key = key(info)
                synchronized(services) {
                    if (services.size >= 64 && key !in services) return
                    services[key] = info
                    results.remove(key)
                    trySend(results.values.toList())
                }
                resolve(key, info, pairing, 0)
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                synchronized(services) {
                    services.remove(key(info))
                    results.remove(key(info))
                    trySend(results.values.toList())
                }
            }
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        runCatching { manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onSuccess { listeners.add(listener) }
    }
    discover("_adb-tls-pairing._tcp", true)
    discover("_adb-tls-connect._tcp", false)
    awaitClose {
        synchronized(services) { services.clear() }
        listeners.forEach { runCatching { manager.stopServiceDiscovery(it) } }
        runCatching { lock?.release() }
    }
}.stateIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), emptyList())
