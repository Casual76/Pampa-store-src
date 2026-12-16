package com.pampa.store.watch

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.*
import com.pampa.store.PampaStoreApplication
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.WearPaths
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*

internal class PlayWatchLink(private val context: Context) : WatchLink {
    private val nodes by lazy { Wearable.getNodeClient(context) }
    private val channels by lazy { Wearable.getChannelClient(context) }

    override suspend fun nodes(): List<WatchNode> {
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) {
            throw DeliveryFailure(Reason.UNAVAILABLE)
        }
        val capability = Wearable.getCapabilityClient(context)
            .getCapability(WearPaths.CAPABILITY, CapabilityClient.FILTER_ALL).resultOrThrow()
        val known = capability.nodes.mapTo(mutableSetOf()) { it.id }
        val online = nodes.connectedNodes.resultOrThrow().associateBy { it.id }
        return (online.values + capability.nodes).distinctBy { it.id }.map {
            WatchNode(it.id, it.displayName.orEmpty().ifBlank { it.id }, online[it.id]?.isNearby == true, it.id in known)
        }
    }

    override suspend fun nearby(node: String) = nodes.connectedNodes.resultOrThrow().any { it.id == node && it.isNearby }

    override suspend fun send(node: String, path: String, bytes: ByteArray) {
        Wearable.getMessageClient(context).sendMessage(node, path, bytes).resultOrThrow()
    }

    override suspend fun publish(path: String, bytes: ByteArray) {
        Wearable.getDataClient(context).putDataItem(PutDataRequest.create(path).setData(bytes)).resultOrThrow()
    }

    override suspend fun transfer(node: String, path: String, file: File, progress: (Float) -> Unit) {
        val finished = CompletableDeferred<Int>()
        val callback = object : ChannelClient.ChannelCallback() {
            override fun onOutputClosed(channel: ChannelClient.Channel, closeReason: Int, appSpecificErrorCode: Int) {
                finished.complete(closeReason)
            }

            override fun onChannelClosed(channel: ChannelClient.Channel, closeReason: Int, appSpecificErrorCode: Int) {
                finished.complete(closeReason)
            }
        }
        val channel = channels.openChannel(node, path).resultOrThrow { channels.close(it) }
        try {
            channels.registerChannelCallback(channel, callback).resultOrThrow()
            val output = channels.getOutputStream(channel).resultOrThrow { it.close() }
            val last = AtomicLong(SystemClock.elapsedRealtime())
            coroutineScope {
                val guard = launch {
                    while (true) {
                        delay(1_000)
                        if (SystemClock.elapsedRealtime() - last.get() >= 30_000) throw DeliveryFailure(Reason.STALLED)
                    }
                }
                try {
                    // La chiusura del canale sblocca anche una write nativa fuori dal controllo delle coroutine.
                    suspendCancellableCoroutine<Unit> { continuation ->
                        continuation.invokeOnCancellation { runCatching { channels.close(channel) } }
                        Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                            continuation.resumeWith(runCatching {
                                output.use { sink ->
                                    file.inputStream().use { input ->
                                        val size = input.channel.size()
                                        val buffer = ByteArray(64 * 1024)
                                        var sent = 0L
                                        while (continuation.isActive) {
                                            val n = input.read(buffer)
                                            if (n == -1) break
                                            sink.write(buffer, 0, n)
                                            sent += n
                                            last.set(SystemClock.elapsedRealtime())
                                            progress(sent.toFloat() / size)
                                        }
                                        if (sent != size) throw IOException()
                                    }
                                }
                            })
                        }
                    }
                    if (finished.await() != ChannelClient.ChannelCallback.CLOSE_REASON_NORMAL) throw IOException()
                } finally {
                    guard.cancel()
                }
            }
        } finally {
            withContext(NonCancellable) {
                val unregister = runCatching { channels.unregisterChannelCallback(channel, callback) }.getOrNull()
                val closing = runCatching { channels.close(channel) }.getOrNull()
                withTimeoutOrNull(3_000) {
                    runCatching { closing?.resultOrThrow() }
                    runCatching { unregister?.resultOrThrow() }
                }
            }
        }
    }
}

private suspend fun <T> Task<T>.resultOrThrow(discard: (T) -> Unit = {}): T =
    suspendCancellableCoroutine { continuation ->
        addOnCompleteListener { result ->
            if (result.isSuccessful) {
                continuation.resume(result.result) { _, value, _ -> runCatching { discard(value) } }
            } else continuation.resumeWithException(IOException(result.exception))
        }
    }

class PhoneWatchListener : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path.startsWith(WearPaths.PREFIX) && event.data.size <= 32 * 1024) {
            (application as PampaStoreApplication).watches.message(event.sourceNodeId, event.path, event.data)
        }
    }

    override fun onCapabilityChanged(info: CapabilityInfo) {
        if (info.name == WearPaths.CAPABILITY) (application as PampaStoreApplication).watches.refresh()
    }
}
