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

private const val CONFIRM_WINDOW = 86_400_000L
private val closing = setOf(Phase.DECLINE, Phase.INSTALLED, Phase.FAILED, Phase.CANCELLED)
internal const val OFFER_WINDOW = 30_000L
private val supported = listOf(Capabilities.INVENTORY, Capabilities.CATALOG, Capabilities.INSTALL_REQUEST)

private val Hello.common get() = Capabilities.negotiate(supported, capabilities)
private val WatchDevice.ready get() = connection == Connection.READY || connection == Connection.OLD

/** Il listener, il lavoro periodico e l'interfaccia condividono una sola istanza, anche a freddo.
 * Le sezioni sincronizzate aggiornano stato e registro su IO. Nessuna aspetta il Data Layer. */
internal class WatchDelivery(
    private val dir: File,
    internal val link: WatchLink,
    private val load: suspend () -> WatchReleases,
    internal val prepare: suspend (WatchApp, (Float) -> Unit) -> PreparedApk,
    private val schedule: (WatchOp) -> Unit,
    internal val now: () -> Long = System::currentTimeMillis,
) {
    internal var book = WatchBook.read(dir).recovered(now())
        private set
    private val mutable = MutableStateFlow(WatchState(operations = book.operations))
    val state = mutable.asStateFlow()
    internal val discovery = Mutex()
    private val publication = Mutex()
    internal lateinit var releases: WatchReleases
    internal val active = mutableMapOf<String, WatchAttempt>()
    internal val running = mutableSetOf<String>()
    private val automatic = mutableSetOf<String>()
    private val devices = linkedMapOf<String, WatchDevice>()

    internal fun save(next: WatchBook) {
        next.save(dir)
        book = next
        render()
    }

    private fun render() {
        mutable.value = mutable.value.copy(devices = devices.values.toList(), operations = book.operations)
    }

    @Synchronized internal fun next(id: String, manual: Boolean?) = book.operations.head(id, manual)

    internal fun device(id: String) = devices.values.singleOrNull { it.ready && it.hello?.watchInstallId == id }

    private fun resolve(device: WatchDevice): WatchDevice {
        val hello = device.hello ?: return device
        val apps = releases.apps(hello, device.inventory.orEmpty(), book.channels[hello.watchInstallId].orEmpty())
        return device.copy(apps = if (device.connection == Connection.OLD) apps.filter { it.id == STORE_APP_ID } else apps)
    }

    suspend fun refresh(auto: Boolean = false) = discovery.withLock {
        expire()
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
            automatic.clear()
            for (node in nodes.orEmpty()) {
                if (!node.nearby && !node.capable) continue
                val status = when {
                    !node.nearby -> Connection.FAR
                    !node.capable -> Connection.ABSENT
                    else -> Connection.CHECKING
                }
                if (auto && status == Connection.CHECKING) automatic += node.id
                val known = previous[node.id]?.takeIf {
                    it.hello != null && book.associations[node.id] == it.hello.watchInstallId &&
                        node.id !in book.pendingIdentity && status != Connection.ABSENT
                }
                devices[node.id] = known?.copy(node = node, connection = status, freshInventory = false)
                    ?: WatchDevice(node, status)
            }
            for ((node, saved) in previous) {
                if (node !in devices && saved.hello?.watchInstallId == book.associations[node] && node in book.associations) {
                    devices[node] = saved.copy(node = saved.node.copy(nearby = false), connection = Connection.FAR)
                }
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
                        it.connection == Connection.READY && !it.freshInventory }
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
        if (old.connection == Connection.CHECKING || old.connection == Connection.READY && !old.freshInventory) {
            automatic.remove(node)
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
        if (message is InstallRequest) {
            // Durante una ricerca l'inventario è vecchio e una richiesta valida verrebbe respinta.
            val rejected = discovery.withLock { synchronized(this) { request(node, message) } }
            if (rejected) cancelRemote(node, message.watchInstallId, message.operationId)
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
                    current.connection in setOf(Connection.READY, Connection.TIMEOUT, Connection.OLD) &&
                    book.associations[node] == message.watchInstallId && node !in book.pendingIdentity &&
                    Capabilities.INVENTORY in current.hello.common -> {
                    val updated = current.copy(inventory = message.apps, freshInventory = true)
                    devices[node] = when (current.connection) {
                        Connection.READY, Connection.TIMEOUT -> resolve(updated.copy(connection = Connection.READY))
                        else -> updated
                    }
                    val device = devices.getValue(node)
                    reconcile(device)
                    if (device.ready && automatic.remove(node) && device.hello?.autoUpdate == true) {
                        enqueueUpdates(device, manual = false)
                    }
                }
                else -> return
            }
            render()
        }
        if (message is Hello) repeatCancels(node, message.watchInstallId)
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
        if (old != id || confirmed || node in book.pendingIdentity) {
            devices.entries.removeAll { (key, saved) ->
                key != node && saved.connection == Connection.FAR && saved.hello?.watchInstallId == id
            }
            val bindings = book.associations.filterValues { it != id } + (node to id)
            save(book.copy(associations = bindings, pendingIdentity = book.pendingIdentity - node,
                confirmed = if (confirmed) book.confirmed + id else book.confirmed))
        }
        val status = if (Capabilities.INVENTORY !in hello.common || hello.versionCode <= 1) Connection.OLD else Connection.READY
        val inventory = current.inventory.takeIf { current.hello?.watchInstallId == id }
        val device = resolve(WatchDevice(current.node, status, hello, inventory = inventory,
            freshInventory = current.freshInventory && inventory != null))
        devices[node] = device
        reconcile(device, storeOnly = true)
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

    internal fun path(device: WatchDevice): String? {
        val hello = device.hello ?: return null
        if (!device.ready || Capabilities.CATALOG !in hello.common) return null
        return WearPaths.catalog(hello.watchInstallId)
    }

    private fun catalogs() = devices.values.mapNotNull { device ->
        path(device)?.let { it to compactCatalog(device.apps.mapNotNull(WatchApp::entry)) }
    }

    private suspend fun publish() = publication.withLock {
        val obsolete = synchronized(this) {
            book.revisions.keys - book.associations.values.filter(WearIds::isValid).map(WearPaths::catalog).toSet()
        }
        for (path in obsolete) {
            try {
                withTimeoutOrNull(6_000) { link.delete(path) } ?: continue
                synchronized(this) { save(book.copy(revisions = book.revisions - path)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Il percorso resta nel registro per il prossimo giro.
            }
        }
        for ((path, bytes) in synchronized(this) { catalogs() }) {
            val revision = bytes?.let {
                ((WearCodec.decode(Endpoint.CATALOG.path, it) as Decoded.Valid).message as Catalog).revision
            }
            val success = try {
                bytes != null && withTimeoutOrNull(6_000) { link.publish(path, bytes) } != null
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

    // Restituisce true solo quando dobbiamo liberare la richiesta su un nodo già identificato.
    private fun request(node: String, request: InstallRequest): Boolean {
        val id = request.watchInstallId
        if (book.associations[node] != id || node in book.pendingIdentity || request.operationId in book.seenIds ||
            book.operations.any { it.operationId == request.operationId }) return false
        val device = devices[node]
        val hello = device?.hello
        val path = device?.let(::path)
        if (hello?.watchInstallId == id && path != null && Capabilities.INSTALL_REQUEST in hello.common &&
            !device.catalogError && request.catalogRevision == book.revisions[path]) {
            val current = device.apps.catalog()
            if (current != null && request.catalogRevision == current.revision && current.apps.any { it.id == request.appId }) {
                val wanted = Channel.valueOf(request.channel.name)
                val choices = book.channels[id].orEmpty() + (request.appId to wanted)
                val app = releases.apps(hello, device.inventory.orEmpty(), choices).singleOrNull { it.id == request.appId }
                // Il canale mostrato può essere quello ereditato dal telefono: si fissa solo una scelta diversa.
                val inherited = device.apps.any { it.id == request.appId && it.channel == wanted }
                if (app != null && enqueue(device, app, manual = true, request, choices.takeUnless { inherited })) {
                    devices[node] = resolve(device)
                    render()
                    return false
                }
            }
        }
        save(book.copy(seenIds = (book.seenIds + request.operationId).takeLast(256)))
        return true
    }

    private fun List<WatchApp>.catalog(): Catalog? {
        val bytes = compactCatalog(mapNotNull(WatchApp::entry)) ?: return null
        return (WearCodec.decode(Endpoint.CATALOG.path, bytes) as Decoded.Valid).message as Catalog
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

    private fun enqueue(
        device: WatchDevice,
        app: WatchApp,
        manual: Boolean,
        request: InstallRequest? = null,
        choices: Map<String, Channel>? = null,
    ): Boolean {
        val hello = device.hello ?: return false
        if (!app.actionable || !hello.canRequestPackageInstalls ||
            device.connection == Connection.READY && !device.freshInventory) return false
        val id = hello.watchInstallId
        val release = app.available?.release ?: return false
        val revision = request?.catalogRevision ?: book.revisions[path(device)].orEmpty()
        val op = WatchOp(id, app.id, app.packageName, request?.operationId ?: WearIds.newOperationId(), app.channel,
            release, manual, revision, fromWatch = request != null)
        val old = book.operations.firstOrNull { it.watchId == id && it.appId == app.id }
        val queued = book.enqueue(op, active[id]?.op?.operationId, now()) ?: return false
        // Il gesto sostituisce un invio dall'esito incerto: il polso va liberato prima della nuova offerta.
        val next = if (manual && old?.awaitingReceipt == true) queued.remember(old.operationId, id) else queued
        save(if (choices == null) next else next.copy(channels = next.channels + (id to choices)))
        schedule(op)
        return true
    }

    @Synchronized private fun onReceipt(node: String, message: WearMessage) {
        val (id, operation) = when (message) {
            is Status -> message.watchInstallId to message.operationId
            is Cancel -> message.watchInstallId to message.operationId
            else -> return
        }
        if (book.associations[node] != id || node in book.pendingIdentity) return
        val cancelled = operation in book.cancels
        if (message is Status && message.phase in closing && cancelled) {
            save(book.copy(cancels = book.cancels - operation))
        }
        val op = book.operations.singleOrNull { it.watchId == id && it.operationId == operation }
        if (op == null) {
            if (message is Cancel) {
                if (operation !in book.seenIds) save(book.copy(seenIds = (book.seenIds + operation).takeLast(256)))
                // Il polso manda Cancel quando decide l'utente o scade la richiesta: vale anche se qui l'ID è già cambiato.
                val renewed = book.operations.singleOrNull { it.watchId == id && operation !in it.replacedIds &&
                    it.runnable && operation in it.previousIds } ?: return
                val running = active[id]?.takeIf { it.op.operationId == renewed.operationId }
                if (running == null) {
                    // L'offerta con l'ID nuovo può essere già arrivata.
                    if (renewed.offerExpires > 0) save(book.remember(renewed.operationId, id))
                    finish(renewed, Status(id, renewed.operationId, Phase.CANCELLED))
                } else {
                    cancelling(renewed)
                    running.cancel(true)
                }
            } else if (message is Status && message.phase == Phase.INSTALLED) {
                val previous = book.operations.singleOrNull { it.watchId == id && operation in it.previousIds } ?: return
                // Dopo un annullamento può essere un'app che intanto l'utente ha tolto: lo dice l'inventario. La ricevuta può
                // arrivare due volte, con il saluto e in risposta al cancel: da qui in poi quell'ID non conta più.
                if (cancelled) return replace(previous.copy(previousIds = previous.previousIds - operation))
                active[id]?.takeIf { it.op.operationId == previous.operationId }?.cancel(false)
                finish(previous, message)
            }
            return
        }
        val attempt = active[id]?.takeIf { it.node == node && it.op.operationId == operation }
        if (message is Status && message.phase == Phase.INSTALLED &&
            op.step in setOf(Step.SENDING, Step.WAITING, Step.CANCELLING, Step.DONE)) {
            attempt?.status(message)
            finish(op, message)
            return
        }
        if (message is Cancel) {
            if (op.pending && !op.cancelRequested) cancelling(op)
            attempt?.cancel(false)
            return
        }
        if (message !is Status || op.timeLimit) return
        if (attempt != null) {
            attempt.status(message)
            return
        }
        if (message.phase == Phase.AWAITING_CONFIRMATION && !op.cancelRequested) {
            if (op.step == Step.WAITING) progress(op, Step.WAITING, message.phase, message.progress)
            // Il lavoro del telefono è finito prima, ma sul polso la conferma resta valida un giorno.
            else if (op.awaitingReceipt) replace(op.copy(step = Step.WAITING, phase = message.phase, reason = null,
                awaitingReceipt = false, finishedAt = 0, dismissed = false, deadline = now() + CONFIRM_WINDOW))
            return
        }
        // Il polso può chiudere la sua richiesta anche se il suo Cancel si è perso.
        val cancelledRequest = op.fromWatch && !op.accepted && message.phase == Phase.CANCELLED
        if (message.phase in closing &&
            (op.awaitingReceipt || op.pending && (op.committed || cancelledRequest))) finish(op, op.answer(message))
    }

    private fun cancelling(op: WatchOp) {
        val freed = op.waiting?.let { book.remember(it, op.watchId) } ?: book
        save(freed.remember(op.operationId, op.watchId).replace(op.copy(step = Step.CANCELLING, awaitingReceipt = true,
            cancelRequested = true, deadline = now() + 15_000)))
    }

    suspend fun cancel(id: String, appId: String) {
        val op = synchronized(this) {
            val current = book.operations.singleOrNull { it.watchId == id && it.appId == appId && it.pending } ?: return
            if (current.step == Step.CANCELLING) return
            val attempt = active[id]
            if (attempt != null && attempt.op.operationId == current.operationId) {
                cancelling(current)
                attempt.cancel(true)
                // L'invio in corso annulla da sé il proprio ID, non quello della richiesta.
                return@synchronized current.waiting?.let { current.copy(operationId = it, requestId = null) } ?: return
            }
            if (!current.committed && !current.fromWatch && current.step in setOf(Step.QUEUED, Step.DOWNLOAD)) {
                // Fra due tentativi l'offerta può essere già arrivata.
                if (current.offerExpires > 0) save(book.remember(current.operationId, id))
                finish(current, Status(id, current.operationId, Phase.CANCELLED))
                return
            }
            cancelling(current)
            current
        }
        cancelRemote(op)
    }

    internal suspend fun cancelRemote(op: WatchOp) {
        val node = synchronized(this) { book.associations.entries.singleOrNull { it.value == op.watchId }?.key } ?: return
        cancelRemote(node, op.watchId, op.operationId)
        // Chi rinuncia prima di accept deve liberare anche la richiesta, che sul polso aspetta con il suo ID.
        op.waiting?.let { cancelRemote(node, op.watchId, it) }
    }

    private suspend fun cancelRemote(node: String, id: String, operation: String): Boolean {
        synchronized(this) {
            if (book.associations[node] != id || node in book.pendingIdentity) return false
            if (operation !in book.cancels) save(book.remember(operation, id))
        }
        return try {
            link.message(node, Cancel(id, operation))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Si ripete al prossimo saluto.
            false
        }
    }

    internal suspend fun freeWatch(id: String) {
        val node = synchronized(this) { book.associations.entries.singleOrNull { it.value == id }?.key } ?: return
        repeatCancels(node, id)
    }

    // Il polso risponde sempre a un annullamento, quindi la ripetizione finisce con la prima risposta.
    private suspend fun repeatCancels(node: String, id: String) {
        val operations = synchronized(this) { book.cancels.filterValues { it == id }.keys }
        // Se l'orologio non risponde è inutile aspettare anche gli altri: ogni invio può durare sei secondi.
        for (operation in operations) if (!cancelRemote(node, id, operation)) return
    }

    @Synchronized fun expire() {
        for (op in book.operations) {
            if (op.pending && op.deadline > 0 && now() >= op.deadline) {
                finish(op, Status(op.watchId, op.operationId, Phase.FAILED, Reason.EXPIRED), awaitingReceipt = true)
            }
        }
    }

    @Synchronized fun dismiss(watch: String, app: String) {
        val op = book.operations.singleOrNull { it.watchId == watch && it.appId == app && !it.pending } ?: return
        replace(op.copy(dismissed = true))
    }

    private fun reconcile(device: WatchDevice, storeOnly: Boolean = false) {
        for (op in book.operations) {
            if (op.watchId != device.hello?.watchInstallId || op.phase == Phase.INSTALLED ||
                storeOnly && op.appId != STORE_APP_ID) continue
            val app = device.apps.singleOrNull { it.packageName == op.pkg && it.problem != Reason.SIGNERS } ?: continue
            if ((app.installed ?: 0L) < op.release.versionCode) continue
            active[op.watchId]?.takeIf { it.op.operationId == op.operationId }?.cancel(false)
            finish(op, Status(op.watchId, op.operationId, Phase.INSTALLED))
        }
    }

    internal fun replace(op: WatchOp, persist: Boolean = true) {
        val next = book.replace(op)
        if (persist) save(next) else {
            book = next
            render()
        }
    }

    @Synchronized internal fun progress(op: WatchOp, step: Step, phase: Phase?, fraction: Float) {
        val old = book.operations.firstOrNull { it.watchId == op.watchId && it.operationId == op.operationId } ?: return
        if (!old.pending || old.step == Step.CANCELLING || old.committed && step == Step.SENDING) return
        val changed = step != old.step || phase != old.phase
        val value = if (old.step == step) maxOf(old.progress, fraction) else fraction
        if (changed || (value * 100).toInt() > (old.progress * 100).toInt()) {
            val deadline = when {
                step == Step.CANCELLING -> now() + 15_000
                phase == Phase.AWAITING_CONFIRMATION && old.phase != phase -> now() + CONFIRM_WINDOW
                phase == Phase.INSTALLING && old.phase != phase -> now() + 180_000
                else -> old.deadline
            }
            replace(old.copy(step = step, phase = phase, progress = value, deadline = deadline,
                offerExpires = if (step == Step.OFFER && changed) now() + OFFER_WINDOW else old.offerExpires,
                cancelRequested = step == Step.CANCELLING), persist = changed)
        }
    }

    internal fun finish(op: WatchOp, status: Status, awaitingReceipt: Boolean = false) {
        if (status.phase == Phase.INSTALLED) {
            device(op.watchId)?.let { watch ->
                devices[watch.node.id] = watch.copy(apps = watch.apps.map {
                    if (it.packageName == op.pkg) it.copy(installed = maxOf(op.release.versionCode, it.installed ?: 0)) else it
                })
            }
        }
        replace(op.copy(step = Step.DONE, phase = status.phase, reason = status.reason, awaitingReceipt = awaitingReceipt,
            progress = if (status.phase == Phase.INSTALLED) 1f else 0f, finishedAt = now(), deadline = 0,
            timeLimit = op.timeLimit && status.phase == Phase.FAILED,
            dismissed = op.dismissed && status.phase == Phase.CANCELLED))
    }
}
