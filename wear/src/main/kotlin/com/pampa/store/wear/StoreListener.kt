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
import com.pampa.store.wear.protocol.WearPaths
import java.util.concurrent.TimeUnit

internal interface PhoneLink {
    fun nearby(node: String): Boolean
    fun catalog(node: String): ByteArray?
    fun send(node: String, path: String, bytes: ByteArray)
}

private fun <T> Task<T>.resultWithinLimit(): T = Tasks.await(this, 5, TimeUnit.SECONDS)

internal class PlayLink(private val context: Context) : PhoneLink {
    override fun nearby(node: String) = Wearable.getNodeClient(context).connectedNodes.resultWithinLimit()
        .any { it.id == node && it.isNearby }

    override fun catalog(node: String): ByteArray? {
        val uri = Uri.Builder().scheme("wear").authority(node).path(Endpoint.CATALOG.path).build()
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
        if (bytes.size in 1..endpoint.maxBytes) app.enqueue { app.store.message(node, path, bytes) }
    }

    override fun onDataChanged(events: DataEventBuffer) {
        for (event in events) {
            if (event.type != DataEvent.TYPE_CHANGED) continue
            val item = event.dataItem
            val path = item.uri.path ?: continue
            val sender = item.uri.host ?: continue
            if (path == Endpoint.CATALOG.path) app.enqueue { app.store.fetchCatalog(sender) }
        }
    }

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        val client = Wearable.getChannelClient(applicationContext)
        app.enqueue {
            app.store.channel(channel.nodeId, channel.path,
                open = { client.getInputStream(channel).resultWithinLimit() },
                close = { client.close(channel) })
        }
    }
}

internal class StoreReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext as WearApplication
        val pending = goAsync()
        app.enqueue(done = pending::finish) {
            app.store.refresh()
            app.store.flush()
        }
    }
}
