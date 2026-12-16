package com.pampa.store.watch

import com.pampa.store.data.*
import com.pampa.store.wear.protocol.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val supported = listOf(Capabilities.INVENTORY, Capabilities.CATALOG, Capabilities.INSTALL_REQUEST,
    WatchCatalogPath.CAPABILITY)

private val Hello.common get() = Capabilities.negotiate(supported, capabilities)
private val WatchDevice.ready get() = connection == Connection.READY || connection == Connection.OLD

/** Il listener, il lavoro periodico e l'interfaccia condividono una sola istanza, anche a freddo.
 * Le sezioni sincronizzate aggiornano stato e registro su IO. Nessuna aspetta il Data Layer. */
internal class WatchDelivery(
    private val dir: File,
    private val link: WatchLink,
    private val load: suspend () -> WatchReleases,
    private val prepare: suspend (WatchApp, (Float) -> Unit) -> File,
    private val schedule: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var book = WatchBook.read(dir)
    private val mutable = MutableStateFlow(WatchState(operations = book.operations))
    val state = mutable.asStateFlow()
    private val discovery = Mutex()
    private val publication = Mutex()
    private lateinit var releases: WatchReleases
    private val active = mutableMapOf<String, WatchAttempt>()
    private val running = mutableSetOf<String>()
    private val automatic = mutableSetOf<String>()
    private val devices = linkedMapOf<String, WatchDevice>()

    private fun save(next: WatchBook) {
        next.save(dir)
        book = next
        render()
    }

    private fun render() {
        mutable.value = mutable.value.copy(devices = devices.values.toList(), operations = book.operations)
    }

    private fun device(id: String) = devices.values.singleOrNull { it.ready && it.hello?.watchInstallId == id }

    private fun resolve(device: WatchDevice): WatchDevice {
        val hello = device.hello ?: return device
        val apps = releases.apps(hello, device.inventory.orEmpty(), book.channels[hello.watchInstallId].orEmpty())
        return device.copy(apps = if (device.connection == Connection.OLD) apps.filter { it.id == STORE_APP_ID } else apps)
    }

    suspend fun refresh(auto: Boolean = false) = discovery.withLock {
        val source = load()
        val nodes = try {
            withTimeoutOrNull(8_000) { link.nodes() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        synchronized(this) {
            releases = source
            val previous = devices.toMap()
            devices.clear()
            for (node in nodes.orEmpty()) {
                val status = when {
                    !node.nearby -> Connection.FAR
                    !node.capable -> Connection.ABSENT
                    else -> Connection.CHECKING
                }
                if (auto && status == Connection.CHECKING) automatic += node.id
                devices[node.id] = WatchDevice(node, status)
            }
            for ((node, saved) in previous) {
                if (node !in devices && node in book.associations) devices[node] = saved.copy(connection = Connection.FAR)
            }
            mutable.value = WatchState(devices.values.toList(), book.operations, nodes == null, true)
        }
        val reachable = nodes.orEmpty().filter { it.capable && it.nearby }
        try {
            coroutineScope {
                for (peer in reachable) launch {
                    try {
                        link.message(peer.id, HelloRequest(supported))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        timeout(peer.id)
                    }
                }
            }
            withTimeoutOrNull(8_000) {
                state.first { snapshot ->
                    snapshot.devices.none { it.connection == Connection.CHECKING ||
                        it.connection == Connection.READY && it.inventory == null }
                }
            }
        } finally {
            synchronized(this) {
                for (peer in reachable) timeout(peer.id)
                mutable.value = mutable.value.copy(checking = false)
            }
        }
        publish()
    }

    @Synchronized private fun timeout(node: String) {
        val old = devices[node] ?: return
        if (old.connection == Connection.CHECKING || old.connection == Connection.READY && old.inventory == null) {
            devices[node] = old.copy(connection = Connection.TIMEOUT)
            render()
        }
    }

    suspend fun receive(node: String, path: String, bytes: ByteArray) {
        val decoded = WearCodec.decode(path, bytes)
        val message = (decoded as? Decoded.Valid)?.message
        if (message is Status || message is Cancel) {
            onReceipt(node, message)
            return
        }
        synchronized(this) {
            val current = devices[node]
            if (current == null || !current.node.nearby || !current.node.capable) {
                // Il primo saluto può svegliare il processo. Conservare solo la richiesta di conferma,
                // senza associare il nodo prima di averne verificato la capability.
                if (message is Hello && message.identityRegenerated && message.watchInstallId !in book.confirmed) {
                    save(book.copy(pendingIdentity = book.pendingIdentity + (node to message.watchInstallId)))
                }
                return
            }
            when {
                decoded is Decoded.FutureVersion && path.endsWith("/hello") -> {
                    devices[node] = WatchDevice(current.node, Connection.FUTURE)
                }
                message is Hello -> associate(current, message)
                message is Inventory && current.hello?.watchInstallId == message.watchInstallId &&
                    Capabilities.INVENTORY in current.hello.common -> {
                    val updated = current.copy(inventory = message.apps)
                    devices[node] = when (current.connection) {
                        Connection.READY, Connection.TIMEOUT -> resolve(updated.copy(connection = Connection.READY))
                        else -> updated
                    }
                    val device = devices.getValue(node)
                    if (device.ready && automatic.remove(node) && device.hello?.autoUpdate == true) {
                        enqueueUpdates(device, manual = false)
                    }
                }
                message is InstallRequest -> {
                    request(current, message)
                    return
                }
                else -> return
            }
            render()
        }
        if (!state.value.checking) publish()
    }

    private fun associate(current: WatchDevice, hello: Hello, confirmed: Boolean = false) {
        val node = current.node.id
        val id = hello.watchInstallId
        val old = book.associations[node]
        val another = devices.values.any { it.node.id != node && it.ready && it.hello?.watchInstallId == id }
        val needsConfirmation = another || !confirmed && (
            old != null && old != id || hello.identityRegenerated && id !in book.confirmed ||
                book.pendingIdentity[node] == id)
        if (needsConfirmation) {
            if (book.pendingIdentity[node] != id) save(book.copy(pendingIdentity = book.pendingIdentity + (node to id)))
            active[old]?.cancel(false)
            devices[node] = WatchDevice(current.node, Connection.CONFIRM, hello)
            return
        }
        if (old != id || confirmed) {
            devices.entries.removeAll { (key, saved) ->
                key != node && saved.connection == Connection.FAR && saved.hello?.watchInstallId == id
            }
            val bindings = book.associations.filterValues { it != id } + (node to id)
            save(book.copy(associations = bindings, pendingIdentity = book.pendingIdentity - node,
                confirmed = if (confirmed) book.confirmed + id else book.confirmed))
        }
        val status = if (Capabilities.INVENTORY !in hello.common || hello.versionCode <= 1) Connection.OLD else Connection.READY
        val inventory = current.inventory.takeIf { current.hello?.watchInstallId == id }
        val device = resolve(WatchDevice(current.node, status, hello, inventory = inventory))
        devices[node] = device
        if (status == Connection.OLD && automatic.remove(node) && hello.autoUpdate) {
            enqueueUpdates(device, manual = false)
        }
    }

    suspend fun confirm(node: String, id: String) {
        synchronized(this) {
            val device = devices[node] ?: return
            val hello = device.hello ?: return
            if (device.connection != Connection.CONFIRM || id != hello.watchInstallId) return
            associate(device, hello, confirmed = true)
            render()
        }
        refresh()
    }

    private fun path(device: WatchDevice): String? {
        val hello = device.hello ?: return null
        if (!device.ready || Capabilities.CATALOG !in hello.common) return null
        return WatchCatalogPath.forWatch(hello.watchInstallId, hello.common)
    }

    private fun entries(device: WatchDevice) = device.apps.mapNotNull { it.entry() }

    private fun catalogs() = devices.values.groupBy { path(it) }.mapNotNull { (path, group) ->
        if (path == null) return@mapNotNull null
        // I client v1 senza estensione condividono il DataItem. Offrire solo le build comuni.
        val entries = group.map(::entries).reduce { a, b -> a.filter { it in b } }
        path to compactCatalog(entries)
    }

    private suspend fun publish() = publication.withLock {
        for ((path, bytes) in synchronized(this) { catalogs() }) {
            val revision = bytes?.let {
                ((WearCodec.decode(Endpoint.CATALOG.path, it) as Decoded.Valid).message as Catalog).revision
            }
            val success = try {
                bytes != null && (synchronized(this) { book.revisions[path] } == revision ||
                    withTimeoutOrNull(6_000) { link.publish(path, bytes) } != null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            synchronized(this) {
                devices.replaceAll { _, device -> if (path(device) == path) device.copy(catalogError = !success) else device }
                if (success && revision != null && book.revisions[path] != revision) {
                    save(book.copy(revisions = book.revisions + (path to revision)))
                } else render()
            }
        }
    }

    private fun request(device: WatchDevice, request: InstallRequest) {
        val hello = device.hello ?: return
        val path = path(device) ?: return
        if (request.watchInstallId != hello.watchInstallId || request.operationId in book.seenIds ||
            Capabilities.INSTALL_REQUEST !in hello.common || device.catalogError ||
            request.catalogRevision != book.revisions[path]) return
        val bytes = catalogs().toMap()[path] ?: return
        val current = (WearCodec.decode(Endpoint.CATALOG.path, bytes) as Decoded.Valid).message as Catalog
        if (request.catalogRevision != current.revision || current.apps.none { it.id == request.appId }) return
        val choices = book.channels[hello.watchInstallId].orEmpty() + (request.appId to Channel.valueOf(request.channel.name))
        val app = releases.apps(hello, device.inventory.orEmpty(), choices).singleOrNull { it.id == request.appId } ?: return
        enqueue(device, app, manual = true, request)
    }

    suspend fun channel(id: String, appId: String, channel: Channel) {
        synchronized(this) {
            val device = device(id) ?: return
            if (device.apps.none { it.id == appId }) return
            save(book.copy(channels = book.channels + (id to (book.channels[id].orEmpty() + (appId to channel)))))
            devices[device.node.id] = resolve(device)
            render()
        }
        publish()
    }

    @Synchronized fun install(id: String, appId: String) {
        val device = device(id) ?: return
        val app = device.apps.singleOrNull { it.id == appId } ?: return
        enqueue(device, app, true)
    }

    @Synchronized fun updateAll(id: String) {
        device(id)?.let { enqueueUpdates(it, manual = true) }
    }

    private fun enqueueUpdates(device: WatchDevice, manual: Boolean) {
        for (app in device.apps.filter { it.update }) enqueue(device, app, manual)
    }

    private fun queue() = book.operations.filter { it.pending }.fold(WatchQueue()) { queue, op ->
        queue.enqueue(checkNotNull(op.job())).queue
    }

    private fun enqueue(device: WatchDevice, app: WatchApp, manual: Boolean, request: InstallRequest? = null) {
        val hello = device.hello ?: return
        if (!app.actionable || !hello.canRequestPackageInstalls || device.connection == Connection.READY && device.inventory == null) return
        val id = hello.watchInstallId
        val release = app.available?.release ?: return
        val old = book.operations.singleOrNull { it.watchId == id && it.appId == app.id }
        if (!manual && old?.release?.versionCode == release.versionCode) return
        val op = WatchOp(id, app.id, app.packageName, request?.operationId ?: WearIds.newOperationId(), app.channel,
            release, manual, request?.catalogRevision ?: book.revisions[path(device)].orEmpty(), fromWatch = request != null)
        val result = queue().enqueue(op.job() ?: return)
        if (result.outcome != EnqueueOutcome.ADDED && result.outcome != EnqueueOutcome.REPLACED) return
        val ops = book.operations.filterNot { it == old }.toMutableList()
        val position = if (app.id == STORE_APP_ID) ops.indexOfFirst {
            it.watchId == id && it.step == Step.QUEUED && it.operationId != active[id]?.op?.operationId
        } else -1
        ops.add(if (position < 0) ops.size else position, op)
        save(book.copy(operations = ops, seenIds = (book.seenIds + op.operationId).takeLast(256)))
        schedule(id)
    }

    @Synchronized private fun onReceipt(node: String, message: WearMessage) {
        val (id, operation) = when (message) {
            is Status -> message.watchInstallId to message.operationId
            is Cancel -> message.watchInstallId to message.operationId
            else -> return
        }
        if (book.associations[node] != id || devices[node]?.connection == Connection.CONFIRM) return
        val attempt = active[id]
        if (attempt != null && attempt.node == node && attempt.op.operationId == operation) {
            if (message is Status) attempt.status(message) else attempt.cancel(false)
            return
        }
        val waiting = book.operations.singleOrNull { it.operationId == operation && it.watchId == id } ?: return
        if (message is Cancel && waiting.pending && waiting.fromWatch) {
            replace(waiting.copy(step = Step.CANCELLING, awaitingReceipt = true))
        } else if (message is Status && message.phase in setOf(Phase.INSTALLED, Phase.CANCELLED, Phase.FAILED)) {
            if (waiting.awaitingReceipt || waiting.pending && (waiting.committed ||
                    waiting.fromWatch && message.phase == Phase.CANCELLED)) {
                finish(waiting, message)
            }
        }
    }

    suspend fun cancel(id: String, appId: String) {
        val (node, current) = synchronized(this) {
            val op = book.operations.singleOrNull { it.watchId == id && it.appId == appId && it.pending } ?: return
            val attempt = active[id]
            if (attempt != null && attempt.op.operationId == op.operationId) {
                attempt.cancel(true)
                return
            }
            if (op.step == Step.CANCELLING) return
            if (!op.committed && !op.fromWatch) {
                replace(op.copy(step = Step.DONE, phase = Phase.CANCELLED))
                return
            }
            val watch = device(id) ?: return
            replace(op.copy(step = Step.CANCELLING, awaitingReceipt = true))
            watch.node.id to op
        }
        try {
            link.message(node, Cancel(id, current.operationId))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Anche se il messaggio non arriva, l'esito del commit può ancora tornare dal polso.
        }
    }

    private fun replace(op: WatchOp, persist: Boolean = true) {
        val next = book.copy(
            operations = book.operations.map { if (it.watchId == op.watchId && it.appId == op.appId) op else it },
            seenIds = if (op.operationId in book.seenIds) book.seenIds else (book.seenIds + op.operationId).takeLast(256),
        )
        if (persist) save(next) else {
            book = next
            render()
        }
    }

    @Synchronized private fun progress(op: WatchOp, step: Step, phase: Phase?, fraction: Float) {
        val old = book.operations.firstOrNull { it.watchId == op.watchId && it.operationId == op.operationId } ?: return
        if (!old.pending) return
        val changed = step != old.step || phase != old.phase
        val value = if (old.step == step) maxOf(old.progress, fraction) else fraction
        if (changed || (value * 100).toInt() > (old.progress * 100).toInt()) {
            replace(old.copy(step = step, phase = phase, progress = value), persist = changed)
        }
    }

    private fun finish(op: WatchOp, status: Status, awaitingReceipt: Boolean = false) {
        if (status.phase == Phase.INSTALLED) {
            device(op.watchId)?.let { watch ->
                devices[watch.node.id] = watch.copy(apps = watch.apps.map {
                    if (it.packageName == op.pkg) it.copy(installed = maxOf(op.release.versionCode, it.installed ?: 0)) else it
                })
            }
        }
        replace(op.copy(step = Step.DONE, phase = status.phase, reason = status.reason, awaitingReceipt = awaitingReceipt,
            progress = if (status.phase == Phase.INSTALLED) 1f else 0f))
    }

    suspend fun runNext(id: String) {
        if (!synchronized(this) { running.add(id) }) return
        try {
            val started = System.nanoTime()
            var op = synchronized(this) {
                val job = queue().head(id) ?: return
                val head = book.operations.single { it.watchId == id && it.operationId == job.operationId }
                head.resume().also { if (it != head) replace(it) }
            }
            if (op.committed || op.step == Step.CANCELLING) {
                withTimeoutOrNull(if (op.step == Step.CANCELLING) 15_000 else 180_000) {
                    state.first { s -> s.operations.none { it.operationId == op.operationId && it.pending } }
                }
                synchronized(this) {
                    if (book.operations.any { it.operationId == op.operationId && it.pending }) {
                        finish(op, Status(id, op.operationId, Phase.FAILED, Reason.EXPIRED), awaitingReceipt = true)
                    }
                }
                return
            }
            while (true) {
                val (attempt, app) = synchronized(this) {
                    val current = device(id)
                    val hello = current?.hello
                    val item = if (hello == null) null else releases.apps(hello, current.inventory.orEmpty(),
                        mapOf(op.appId to op.channel)).singleOrNull { it.id == op.appId && it.packageName == op.pkg }
                    if (book.operations.none { it.watchId == id && it.operationId == op.operationId && it.pending }) return
                    val problem = when {
                        current == null || hello == null -> Reason.UNAVAILABLE
                        op.fromWatch && (current.catalogError || book.revisions[path(current)] != op.revision) -> Reason.UNAVAILABLE
                        current.connection == Connection.OLD && op.appId != STORE_APP_ID -> Reason.UNAVAILABLE
                        !hello.canRequestPackageInstalls -> Reason.PERMISSION
                        !op.manual && !hello.autoUpdate -> Reason.AUTO_UPDATE_OFF
                        !op.manual && item?.installed == null -> Reason.POLICY
                        item == null || item.available?.release != op.release -> Reason.UNAVAILABLE
                        !item.actionable -> item.problem ?: Reason.ALREADY_INSTALLED
                        else -> null
                    }
                    if (problem != null) {
                        finish(op, Status(id, op.operationId, Phase.FAILED, problem))
                        return
                    }
                    val watch = requireNotNull(current)
                    if (!op.fromWatch) op = op.copy(revision = book.revisions[path(watch)].orEmpty())
                    val currentOp = op
                    val next = WatchAttempt(watch.node.id, op, link, now) { step, phase, fraction ->
                        progress(currentOp, step, phase, fraction)
                    }
                    active[id] = next
                    next to requireNotNull(item)
                }
                val remaining = 480_000L - (System.nanoTime() - started) / 1_000_000L
                val result = withTimeoutOrNull(remaining) { attempt.run { progress -> prepare(app, progress) } }
                synchronized(this) {
                    active.remove(id)
                    if (result == null) {
                        finish(op, Status(id, op.operationId, Phase.FAILED, Reason.STALLED), awaitingReceipt = true)
                        return
                    }
                    if (attempt.cancelled || attempt.committed || op.retries >= 1 ||
                        result.reason != Reason.NETWORK && result.reason != Reason.STALLED) {
                        finish(op, result, awaitingReceipt = !attempt.received && (attempt.committed || attempt.cancelled))
                        return
                    }
                    op = op.copy(operationId = WearIds.newOperationId(), retries = op.retries + 1,
                        phase = null, step = Step.QUEUED, progress = 0f)
                    replace(op)
                }
                delay(1_500)
            }
        } finally {
            synchronized(this) {
                active.remove(id)
                running.remove(id)
            }
        }
    }
}
