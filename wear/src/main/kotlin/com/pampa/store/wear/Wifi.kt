package com.pampa.store.wear

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull

/** Apre un indirizzo sulla rete ottenuta, mai su quella di serie dell'orologio. */
internal typealias Connect = (String) -> HttpURLConnection

internal interface Wifi {
    /**
     * Accende il Wi-Fi, esegue [work] e lo rilascia in ogni caso. Con [free] solo reti non a consumo.
     * Lancia [OwnFailure] con [Trouble.NO_WIFI] se non arriva e con [Trouble.LOST] se cade, dopo aver fermato [work].
     */
    suspend fun <T> use(free: Boolean, work: suspend (Connect) -> T): T
}

/** Il risultato di [work], o [Trouble.LOST] se questo segnale arriva prima. [work] è già finito quando si esce. */
internal suspend fun <T> Deferred<Unit>.before(work: suspend () -> T): T = supervisorScope {
    val task = async { work() }
    select {
        task.onAwait { it }
        onAwait {
            task.cancel()
            throw OwnFailure(Trouble.LOST)
        }
    }
}

internal fun wifiRequest(free: Boolean): NetworkRequest = NetworkRequest.Builder()
    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    .apply { if (free) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
    .build()

/**
 * Wear OS passa dal telefono via Bluetooth finché può e tiene spento il Wi-Fi: va chiesto. La rete può non arrivare mai,
 * senza che il sistema lo dica, quindi l'attesa ha un limite nostro.
 */
internal class AndroidWifi(private val context: Context, private val patience: Long = 30_000) : Wifi {
    override suspend fun <T> use(free: Boolean, work: suspend (Connect) -> T): T {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: throw OwnFailure(Trouble.NO_WIFI)
        val found = CompletableDeferred<Network>()
        val lost = CompletableDeferred<Unit>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            @Volatile private var held: Network? = null

            override fun onAvailable(network: Network) {
                if (found.complete(network)) held = network
            }

            // Anche una rete che diventa a consumo smette di soddisfare la richiesta e arriva qui.
            override fun onLost(network: Network) {
                if (network == held) lost.complete(Unit)
            }
        }
        try {
            manager.requestNetwork(wifiRequest(free), callback)
        } catch (error: RuntimeException) {
            android.util.Log.w("PampaStore", "Wi-Fi non richiesto (${error.javaClass.simpleName})")
            throw OwnFailure(Trouble.NO_WIFI)
        }
        try {
            val network = withTimeoutOrNull(patience) { found.await() } ?: throw OwnFailure(Trouble.NO_WIFI)
            return lost.before { work { url -> network.openConnection(URL(url)) as HttpURLConnection } }
        } finally {
            manager.unregisterNetworkCallback(callback)
        }
    }
}
