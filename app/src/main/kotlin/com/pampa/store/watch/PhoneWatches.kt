package com.pampa.store.watch

import android.content.Context
import androidx.work.*
import com.pampa.store.PampaStoreApplication
import com.pampa.store.R
import com.pampa.store.data.*
import com.pampa.store.platform.AndroidAppService
import com.pampa.store.platform.StoreNotifyChannels
import com.pampa.store.ui.watchMessage
import com.pampa.store.wear.protocol.Endpoint
import com.pampa.store.wear.protocol.Phase
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyMessage
import java.util.UUID
import java.util.concurrent.TimeUnit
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
            { app, progress -> apks.prepare(source(), app, progress) }, { schedule(it) })
    }

    init {
        dispatch {
            val restored = state.value.operations
            for (op in restored.filter { it.runnable }.distinctBy { it.watchId to it.manual }) {
                schedule(op, ExistingWorkPolicy.KEEP)
            }
            restored.filter { it.deadline > 0 }.forEach { scheduleExpiry(it) }
            // Ciò che l'utente ha già visto, o tolto, non si notifica di nuovo a ogni avvio del processo.
            var previous = restored
            expire()
            state.collect { next ->
                mutable.value = next
                for (op in next.operations) {
                    val old = previous.firstOrNull { it.operationId == op.operationId }
                    if (op.deadline > 0 && op.deadline != old?.deadline) scheduleExpiry(op)
                    if (op.step != old?.step || op.phase != old?.phase) {
                        runCatching {
                            StoreNotifyChannels.offer(context, watch = true)
                            FluidNotify.get(context).post(watchNotification(context, next, op))
                        }
                    }
                }
                previous = next.operations
            }
        }
        dispatch {
            for ((node, path, bytes) in inbox) {
                try {
                    val unknown = path == Endpoint.HELLO.path && state.value.devices.none {
                        it.node.id == node && it.node.nearby && it.node.capable
                    }
                    receive(node, path, bytes)
                    if (unknown && !state.value.checking) this@PhoneWatches.refresh()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    mutable.update { it.copy(unavailable = true) }
                }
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
    fun dismissResult(watch: String, app: String) = dispatch { dismiss(watch, app) }
    fun cancelApp(watch: String, app: String) = dispatch { cancel(watch, app) }
    fun choose(watch: String, app: String, channel: Channel) = dispatch { channel(watch, app, channel) }

    fun message(node: String, path: String, bytes: ByteArray) {
        if (path == Endpoint.INSTALL_REQUEST.path) {
            requestWork(node, bytes)?.let { worker.enqueue(it) }
        } else inbox.trySend(Triple(node, path, bytes))
    }

    private fun scheduleExpiry(op: WatchOp) {
        val delay = (op.deadline - System.currentTimeMillis()).coerceAtLeast(0)
        worker.enqueueUniqueWork("watch-expire-${op.operationId}", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<WatchWorker>().setInputData(workDataOf("expire" to true))
                .setInitialDelay(delay, TimeUnit.MILLISECONDS).build())
    }

    private fun schedule(op: WatchOp, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
        worker.deliver(op, policy)
    }

    suspend fun process(self: UUID, data: Data): Boolean {
        val started = System.nanoTime()
        val phone = delivery.await()
        if (data.getBoolean("expire", false)) {
            phone.expire()
            return true
        }
        phone.refresh(auto = data.getBoolean("auto", false))
        val watch = data.getString("watch")
        if (watch == null) {
            phone.processRequest(data)
            return true
        }
        val remaining = WORK_LIMIT_MS - (System.nanoTime() - started) / 1_000_000L
        return worker.deliverNext(phone, self, watch, data.getBoolean("manual", true), remaining)
    }
}

internal fun requestWork(node: String, bytes: ByteArray): OneTimeWorkRequest? {
    if (bytes.size > Endpoint.INSTALL_REQUEST.maxBytes) return null
    return OneTimeWorkRequestBuilder<WatchWorker>()
        .setInputData(workDataOf("node" to node, "request" to bytes)).build()
}

internal suspend fun WatchDelivery.processRequest(data: Data) {
    val node = data.getString("node") ?: return
    receive(node, Endpoint.INSTALL_REQUEST.path, data.getByteArray("request") ?: return)
}

internal fun deliveryName(watch: String, manual: Boolean) = "watch-delivery-$watch-$manual"

private fun WorkManager.deliver(op: WatchOp, policy: ExistingWorkPolicy) =
    enqueueUniqueWork(deliveryName(op.watchId, op.manual), policy, deliveryWork(op.watchId, op.manual))

/** Anche un lavoro fermato da Android o finito in errore libera l'orologio: chi aspettava non deve accorgersene dopo minuti. */
internal suspend fun WorkManager.deliverNext(phone: WatchDelivery, self: UUID, watch: String, manual: Boolean, budget: Long): Boolean {
    var finished = false
    try {
        finished = phone.runNext(watch, manual, budget)
        return finished
    } finally {
        withContext(NonCancellable) { continueQueue(self, manual, finished) { phone.next(watch, it) } }
    }
}

/** Un lavoro consegna una sola app. Prima di chiudere controlla che il resto della coda abbia chi la porta avanti. */
internal suspend fun WorkManager.continueQueue(self: UUID, ranManual: Boolean, finished: Boolean, next: (Boolean) -> WatchOp?) {
    for (manual in listOf(true, false)) {
        if (!finished && manual == ranManual) continue
        val op = next(manual) ?: continue
        val others = getWorkInfosForUniqueWorkFlow(deliveryName(op.watchId, manual)).first()
            .filter { it.id != self && !it.state.isFinished }
        when {
            others.isEmpty() -> deliver(op, ExistingWorkPolicy.APPEND_OR_REPLACE)
            // Il gesto ha trovato l'orologio occupato e aspetta il rinvio di WorkManager, che cresce fino a minuti.
            manual && !ranManual && others.none { it.state == WorkInfo.State.RUNNING } ->
                deliver(op, ExistingWorkPolicy.REPLACE)
        }
    }
}

internal suspend fun workResult(attempt: Int, run: suspend () -> Boolean): ListenableWorker.Result = try {
    if (run()) ListenableWorker.Result.success() else ListenableWorker.Result.retry()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    // Un fallimento fa cadere anche i lavori in fila dopo questo.
    if (attempt < 3) ListenableWorker.Result.retry() else ListenableWorker.Result.failure()
}

internal fun deliveryWork(watch: String, manual: Boolean): OneTimeWorkRequest {
    val work = OneTimeWorkRequestBuilder<WatchWorker>().setInputData(workDataOf("watch" to watch, "manual" to manual))
    if (!manual) work.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
    return work.build()
}

internal fun watchNotification(context: Context, snapshot: WatchState, op: WatchOp): FluidNotifyMessage {
    val device = snapshot.devices.firstOrNull { it.hello?.watchInstallId == op.watchId }
    val name = device?.apps?.firstOrNull { it.id == op.appId }?.name ?: op.pkg
    val watch = device?.node?.name ?: context.getString(R.string.wrist_title)
    return FluidNotifyMessage(
        id = "watch-${op.watchId}-${op.appId}", channel = StoreNotifyChannels.WATCH,
        title = "$watch · $name", text = context.getString(op.watchMessage()),
        open = "pampastore://watch", onlyAlertOnce = op.phase != Phase.AWAITING_CONFIRMATION,
    )
}

// Lavori ordinari e limitati nel tempo. Nessun avvio di un servizio dataSync da un listener o dal riavvio.
class WatchWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        workResult(runAttemptCount) { (applicationContext as PampaStoreApplication).watches.process(id, inputData) }
    }

    companion object {
        internal fun catalogChanged(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("watch-refresh", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<WatchWorker>().setInputData(workDataOf("auto" to true)).build())
        }
    }
}

// La scheda non inizializza il coordinatore, non chiede saluti e non pianifica lavori.
internal suspend fun detailWatchVersions(context: Context, entry: AppEntry): Map<Channel, String> = withContext(Dispatchers.IO) {
    if (com.pampa.store.wear.protocol.WatchTrust.published.catalogPackageName(entry.packageName) == null) {
        return@withContext emptyMap()
    }
    try {
        val builds = entry.watchVersions(localReleases(context))
        if (builds.isEmpty() || WatchBook.read(context.noBackupFilesDir).associations.isNotEmpty()) return@withContext builds
        val connected = withTimeoutOrNull(6_000) { PlayWatchLink(context).nodes().any { it.nearby } }
        if (connected == true) builds else emptyMap()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyMap()
    }
}
