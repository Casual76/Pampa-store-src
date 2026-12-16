package com.pampa.store.watch

import android.content.Context
import androidx.work.*
import com.pampa.store.PampaStoreApplication
import com.pampa.store.data.*
import com.pampa.store.platform.AndroidAppService
import com.pampa.store.platform.StoreNotifications
import com.pampa.store.ui.watchMessage
import com.pampa.store.wear.protocol.Endpoint
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyMessage
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel as Mailbox
import kotlinx.coroutines.flow.*

internal class PhoneWatches(private val context: Context, private val scope: CoroutineScope) {
    private val persistence = StorePersistence(context)
    private val worker get() = WorkManager.getInstance(context)
    private val inbox = Mailbox<Triple<String, String, ByteArray>>(128)
    private val mutable = MutableStateFlow(WatchState(checking = true))
    val state = mutable.asStateFlow()
    private val delivery = scope.async(start = CoroutineStart.LAZY) {
        val apks = WatchApks(context)
        WatchDelivery(context.noBackupFilesDir, PlayWatchLink(context), ::source,
            { app, progress -> apks.prepare(source(), app, progress) }, { schedule(it.watchId) })
    }

    init {
        dispatch {
            for (id in state.value.operations.filter { it.pending }.map { it.watchId }.distinct()) {
                schedule(id, ExistingWorkPolicy.KEEP)
            }
            state.collect { next ->
                mutable.value = next
            }
        }
        dispatch {
            for ((node, path, bytes) in inbox) {
                val unknown = path == Endpoint.HELLO.path && state.value.devices.none {
                    it.node.id == node && it.node.nearby && it.node.capable
                }
                receive(node, path, bytes)
                if (unknown && !state.value.checking) this@PhoneWatches.refresh()
            }
        }
    }

    private suspend fun source(): WatchReleases {
        val catalog = persistence.readCachedCatalog() ?: CachedCatalog()
        val preferences = persistence.preferences.first()
        val default = enumOrDefault(preferences.defaultChannel, Channel.STABLE)
        val service = AndroidAppService(context)
        val inherited = resolveStoreApps(catalog.apps, service::installedVersion).associate {
            it.entry.id to (it.installedChannel ?: default)
        } + (STORE_APP_ID to enumOrDefault(preferences.storeUpdateChannel, Channel.STABLE))
        return WatchReleases(catalog, currentWatchTrust, inherited, localReleases(context))
    }

    private fun dispatch(action: suspend WatchDelivery.() -> Unit) {
        scope.launch {
            try {
                delivery.await().action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.update { it.copy(checking = false, unavailable = true) }
            }
        }
    }

    fun refresh(auto: Boolean = false) = dispatch { refresh(auto) }
    fun associate(node: String, watch: String) = dispatch { confirm(node, watch) }
    fun installApp(watch: String, app: String) = dispatch { install(watch, app) }
    fun installUpdates(watch: String) = dispatch { updateAll(watch) }
    fun cancelApp(watch: String, app: String) = dispatch { cancel(watch, app) }
    fun choose(watch: String, app: String, channel: Channel) = dispatch { channel(watch, app, channel) }

    fun message(node: String, path: String, bytes: ByteArray) {
        if (path == Endpoint.INSTALL_REQUEST.path) {
            if (bytes.size > Endpoint.INSTALL_REQUEST.maxBytes) return
            worker.enqueue(OneTimeWorkRequestBuilder<WatchWorker>()
                .setInputData(workDataOf("node" to node, "request" to bytes)).build())
        } else inbox.trySend(Triple(node, path, bytes))
    }

    private fun schedule(watch: String, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
        worker.enqueueUniqueWork("watch-delivery-$watch", policy,
            OneTimeWorkRequestBuilder<WatchWorker>().setInputData(workDataOf("watch" to watch)).build())
    }

    suspend fun process(data: Data) {
        val phone = delivery.await()
        val watch = data.getString("watch")
        if (watch == null) {
            phone.refresh(auto = data.getBoolean("auto", false))
            val node = data.getString("node") ?: return
            phone.receive(node, Endpoint.INSTALL_REQUEST.path, data.getByteArray("request") ?: return)
            return
        }
        phone.refresh()
        coroutineScope {
            val monitoring = launch {
                phone.state.map { current ->
                    current.operations.firstOrNull { it.watchId == watch && it.pending }
                }.filterNotNull().distinctUntilChangedBy { it.operationId to (it.step to it.phase) }.collect {
                    runCatching { notify(phone.state.value, it) }
                }
            }
            try {
                phone.runNext(watch)
            } finally {
                monitoring.cancelAndJoin()
                runCatching { FluidNotify.get(context).cancel("watch-$watch") }
            }
        }
    }

    private fun notify(snapshot: WatchState, op: WatchOp) {
        val device = snapshot.devices.firstOrNull { it.hello?.watchInstallId == op.watchId } ?: return
        val name = device.apps.firstOrNull { it.id == op.appId }?.name ?: op.pkg
        FluidNotify.get(context).post(FluidNotifyMessage(
            id = "watch-${op.watchId}", channel = StoreNotifications.ChannelId,
            title = "${device.node.name} · $name", text = context.getString(op.watchMessage()),
            open = "pampastore://watch", onlyAlertOnce = true,
        ))
    }
}

// Lavori ordinari e limitati nel tempo. Nessun avvio di un servizio dataSync da un listener o dal riavvio.
class WatchWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            (applicationContext as PampaStoreApplication).watches.process(inputData)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.failure()
        }
    }

    companion object {
        internal fun catalogChanged(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("watch-refresh", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<WatchWorker>().setInputData(workDataOf("auto" to true)).build())
        }
    }
}
