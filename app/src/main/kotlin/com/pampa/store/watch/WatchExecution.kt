package com.pampa.store.watch

import com.pampa.store.data.STORE_APP_ID
import com.pampa.store.wear.protocol.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal const val WORK_LIMIT_MS = 570_000L
private const val BUSY_WAIT_MS = 10_000L
private const val BUSY_WAITS = 18

// Il chiamante restituisce retry se un lavoro con vincoli diversi occupa già questo orologio.
internal suspend fun WatchDelivery.runNext(id: String, manual: Boolean? = null, budget: Long = WORK_LIMIT_MS): Boolean {
    val free = synchronized(this) { (manual != false || next(id, true) == null) && running.add(id) }
    if (!free) return false
    var started: WatchOp? = null
    try {
        expire()
        val head = next(id, manual) ?: return true
        started = head
        val complete = withTimeoutOrNull(budget) {
            deliver(head)
            true
        }
        if (complete == null) {
            val op = synchronized(this) {
                val current = book.operations.singleOrNull { it.watchId == id && it.appId == head.appId } ?: return true
                if (!current.runnable) return true
                finish(current.copy(timeLimit = true), current.failure(Reason.EXPIRED), awaitingReceipt = current.accepted)
                current
            }
            if (op.fromWatch || op.step == Step.OFFER || op.accepted) cancelRemote(op)
        }
        return true
    } catch (e: CancellationException) {
        started?.let { interrupted(it) }
        throw e
    } finally {
        synchronized(this) {
            active.remove(id)
            running.remove(id)
        }
    }
}

private fun WatchDelivery.interrupted(head: WatchOp) = synchronized(this) {
    // L'ID può essere cambiato durante il lavoro.
    val op = book.operations.singleOrNull { it.watchId == head.watchId && it.appId == head.appId && it.runnable }
        ?: return@synchronized
    save(book.interrupted(op, now()))
}

private fun WatchOp.failure(reason: Reason) = Status(watchId, operationId, Phase.FAILED, reason)

private fun WatchDelivery.current(op: WatchOp) =
    book.operations.singleOrNull { it.watchId == op.watchId && it.operationId == op.operationId && it.runnable }

private suspend fun WatchDelivery.restart(op: WatchOp, retries: Int, closed: Boolean = false): WatchOp? {
    val (old, next) = synchronized(this) {
        val old = current(op)?.copy(retries = retries) ?: return null
        if (active[op.watchId]?.cancelled == true) return null
        active.remove(op.watchId)
        save(book.requeue(old, now(), closed))
        old to book.operations.single { it.watchId == op.watchId && it.appId == op.appId }
    }
    // L'ID è già cambiato: la risposta a questo annullamento non tocca il nuovo tentativo.
    if (old.operationId in book.cancels) cancelRemote(old)
    return next
}

private suspend fun WatchDelivery.deliver(head: WatchOp) {
    // Un altro lavoro può essersi fermato dopo l'ultimo saluto: i suoi annullamenti passano prima della nuova offerta.
    freeWatch(head.watchId)
    var op = if (head.step == Step.QUEUED && !head.needsNewId(now())) head else restart(head, head.retries) ?: return
    var waits = 0
    while (true) {
        // La ricerca mantiene le righe visibili. Il nuovo invio attende dati freschi.
        val next = discovery.withLock {
            synchronized(this) {
                val current = current(op) ?: return
                begin(current)
            }
        }
        if (next == null) {
            if (op.fromWatch) cancelRemote(op)
            return
        }
        val (attempt, app) = next
        val wasVerifying = verifying(op.watchId)
        val result = attempt.run { progress -> prepare(app, progress) }
        // Il polso sta ancora finendo un'app di cui manca la ricevuta: si aspetta, senza consumare il tentativo.
        val busy = result.reason == Reason.BUSY && waits < BUSY_WAITS && (wasVerifying || verifying(op.watchId))
        val retry = busy || op.retries < 1 && when (result.reason) {
            Reason.NETWORK, Reason.STALLED -> true
            // Il polso può aver accettato la prima copia dell'offerta e averla già chiusa.
            Reason.EXPIRED -> attempt.received && !attempt.hasAccepted
            else -> false
        }
        val old = synchronized(this) {
            val last = book.operations.singleOrNull { it.watchId == op.watchId && it.operationId == op.operationId }
                ?: return
            if (!last.pending) return
            if (result.phase == Phase.AWAITING_CONFIRMATION) return
            val uncertain = attempt.sent && !attempt.received
            if (attempt.cancelled || attempt.committed || uncertain || !retry) {
                finish(last, if (attempt.received) last.answer(result) else result, awaitingReceipt = !attempt.received &&
                    (attempt.committed || attempt.cancelled || attempt.sent))
                null
            } else last
        }
        if (old == null) {
            if (!attempt.cancelled && !attempt.hasAccepted && (op.fromWatch || attempt.offered)) cancelRemote(op)
            return
        }
        op = restart(old, if (busy) op.retries else op.retries + 1, closed = attempt.received) ?: return
        if (busy) waits++
        delay(if (busy) BUSY_WAIT_MS else 1_500)
    }
}

private fun WatchDelivery.verifying(id: String) = book.operations.any {
    it.watchId == id && it.awaitingReceipt && now() - it.finishedAt < BUSY_WAITS * BUSY_WAIT_MS
}

private fun WatchDelivery.begin(op: WatchOp): Pair<WatchAttempt, WatchApp>? {
    val watch = device(op.watchId)
    val hello = watch?.hello
    val item = if (hello == null) null else releases.apps(hello, watch.inventory.orEmpty(),
        mapOf(op.appId to op.channel)).singleOrNull { it.id == op.appId && it.packageName == op.pkg }
    val problem = when {
        watch == null || hello == null -> Reason.NETWORK
        watch.connection == Connection.OLD && op.appId != STORE_APP_ID -> Reason.UNAVAILABLE
        !hello.canRequestPackageInstalls -> Reason.PERMISSION
        !op.manual && !hello.autoUpdate -> Reason.AUTO_UPDATE_OFF
        !op.manual && item?.installed == null -> Reason.POLICY
        item == null || item.available?.release != op.release -> Reason.UNAVAILABLE
        !item.actionable -> item.problem ?: Reason.ALREADY_INSTALLED
        else -> null
    }
    if (problem != null) {
        finish(op, op.failure(problem))
        return null
    }
    val device = requireNotNull(watch)
    val selected = if (op.fromWatch) op else op.copy(revision = book.revisions[path(device)].orEmpty())
    val attempt = WatchAttempt(device.node.id, selected, link, now) { step, phase, fraction ->
        progress(selected, step, phase, fraction)
    }
    active[op.watchId] = attempt
    return attempt to requireNotNull(item)
}
