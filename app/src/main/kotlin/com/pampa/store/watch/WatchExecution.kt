package com.pampa.store.watch

import com.pampa.store.data.STORE_APP_ID
import com.pampa.store.wear.protocol.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal const val WORK_LIMIT_MS = 570_000L

// Il chiamante restituisce retry se un lavoro con vincoli diversi occupa già questo orologio.
internal suspend fun WatchDelivery.runNext(id: String, manual: Boolean? = null, budget: Long = WORK_LIMIT_MS): Boolean {
    val free = synchronized(this) { (manual != false || next(id, true) == null) && running.add(id) }
    if (!free) return false
    try {
        expire()
        val head = next(id, manual) ?: return true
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
        interrupted(id)
        throw e
    } finally {
        synchronized(this) {
            active.remove(id)
            running.remove(id)
        }
    }
}

/** Android ha fermato il lavoro, per esempio perché è caduto il Wi-Fi. La barra non deve restare a metà. */
private fun WatchDelivery.interrupted(id: String) = synchronized(this) {
    val op = active[id]?.op?.let(::current) ?: return@synchronized
    when (op.step) {
        Step.QUEUED -> Unit
        // I byte sono arrivati tutti: decide ancora il polso.
        Step.WAITING -> finish(op, op.failure(Reason.STALLED), awaitingReceipt = true)
        else -> save(book.requeue(op, now()))
    }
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
    var op = if (head.step == Step.QUEUED && !head.needsNewId(now())) head else restart(head, head.retries) ?: return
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
        val result = attempt.run { progress -> prepare(app, progress) }
        val old = synchronized(this) {
            val last = book.operations.singleOrNull { it.watchId == op.watchId && it.operationId == op.operationId }
                ?: return
            if (!last.pending) return
            if (result.phase == Phase.AWAITING_CONFIRMATION) return
            val uncertain = attempt.sent && !attempt.received
            if (attempt.cancelled || attempt.committed || uncertain || op.retries >= 1 ||
                result.reason != Reason.NETWORK && result.reason != Reason.STALLED) {
                finish(last, if (attempt.received) last.answer(result) else result, awaitingReceipt = !attempt.received &&
                    (attempt.committed || attempt.cancelled || attempt.sent))
                null
            } else last
        }
        if (old == null) {
            if (!attempt.cancelled && !attempt.hasAccepted && (op.fromWatch || attempt.offered)) cancelRemote(op)
            return
        }
        op = restart(old, op.retries + 1, closed = attempt.received) ?: return
        delay(1_500)
    }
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
