package com.pampa.store.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.pampa.store.wear.protocol.Endpoint
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit

internal interface PhoneLink {
    fun nearby(node: String): Boolean
    fun catalog(node: String, path: String): ByteArray?
    fun send(node: String, path: String, bytes: ByteArray)
}

private fun <T> Task<T>.resultWithinLimit(): T = Tasks.await(this, 5, TimeUnit.SECONDS)

internal class PlayLink(private val context: Context) : PhoneLink {
    override fun nearby(node: String) = Wearable.getNodeClient(context).connectedNodes.resultWithinLimit()
        .any { it.id == node && it.isNearby }

    override fun catalog(node: String, path: String): ByteArray? {
        val uri = Uri.Builder().scheme("wear").authority(node).path(path).build()
        return Wearable.getDataClient(context).getDataItem(uri).resultWithinLimit()?.data
    }

    override fun send(node: String, path: String, bytes: ByteArray) {
        Wearable.getMessageClient(context).sendMessage(node, path, bytes).resultWithinLimit()
    }
}

internal class StoreListener : WearableListenerService() {
    private val app get() = application as WearApplication

    override fun onMessageReceived(event: MessageEvent) {
        val path = event.path
        val node = event.sourceNodeId
        val bytes = event.data
        val endpoint = Endpoint.entries.firstOrNull { it.path == path } ?: return
        if (bytes.size in 1..endpoint.maxBytes) handOff {
            app.store.message(node, path, bytes)
            app.store.flush()
        }
    }

    override fun onDataChanged(events: DataEventBuffer) {
        for (event in events) {
            if (event.type != DataEvent.TYPE_CHANGED) continue
            val item = event.dataItem
            val path = item.uri.path ?: continue
            val sender = item.uri.host ?: continue
            app.enqueue { app.store.catalogChanged(sender, path) }
        }
    }

    // Il listener usa un thread dedicato. Resta associato fino al passaggio a Play Services o a JobScheduler.
    private fun handOff(work: suspend () -> Unit) = runBlocking { app.enqueue(work = work).join() }

    override fun onChannelOpened(channel: ChannelClient.Channel) = handOff {
        val client = Wearable.getChannelClient(applicationContext)
        app.store.channel(channel.nodeId, channel.path,
            receive = { file ->
                client.receiveFile(channel, Uri.fromFile(file), false).addOnFailureListener {
                    app.enqueue { app.store.inputClosed(channel.nodeId, channel.path, false, channel) }
                }
            },
            close = { client.close(channel) }, key = channel)
    }

    override fun onInputClosed(channel: ChannelClient.Channel, closeReason: Int, appSpecificErrorCode: Int) = handOff {
        app.store.inputClosed(channel.nodeId, channel.path,
            closeReason == ChannelClient.ChannelCallback.CLOSE_REASON_NORMAL, channel) {
            Wearable.getChannelClient(applicationContext).close(channel)
        }
    }

    override fun onChannelClosed(channel: ChannelClient.Channel, closeReason: Int, appSpecificErrorCode: Int) {
        if (closeReason != ChannelClient.ChannelCallback.CLOSE_REASON_NORMAL) handOff {
            app.store.inputClosed(channel.nodeId, channel.path, false, channel)
        }
    }
}

internal class StoreReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext as WearApplication
        val pending = goAsync()
        app.enqueue(done = pending::finish) {
            app.store.replaced()
            app.store.flush()
        }
    }
}
