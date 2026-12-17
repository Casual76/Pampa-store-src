package com.pampa.store.watch

import com.pampa.store.data.STORE_APP_ID
import com.pampa.store.wear.protocol.Phase
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.WearIds
import com.pampa.store.wear.protocol.problem

internal fun WatchOp.valid() = WearIds.isValid(watchId) && WearIds.isValid(operationId) &&
    appId.isNotBlank() && release.problem() == null

internal fun List<WatchOp>.head(id: String, manual: Boolean? = null) =
    firstOrNull { it.watchId == id && it.runnable && (manual == null || it.manual == manual) }

private const val RETRY_INTERVAL = 30 * 60_000L

private fun WatchOp.retryable(now: Long): Boolean =
    phase != Phase.CANCELLED && !cancelRequested && now - finishedAt >= RETRY_INTERVAL &&
        reason in setOf(Reason.BATTERY, Reason.BUSY, Reason.NETWORK, Reason.STALLED, Reason.EXPIRED,
            Reason.SPACE, Reason.PERMISSION, Reason.AUTO_UPDATE_OFF, Reason.UNAVAILABLE)

// Il registro è anche la coda. Non rimpiazzare una richiesta del polso, una conferma o un invio attivo.
internal fun WatchBook.enqueue(op: WatchOp, active: String?, now: Long): WatchBook? {
    if (!op.valid() || op.operationId in seenIds || operations.any { it.operationId == op.operationId }) return null
    val old = operations.firstOrNull { it.watchId == op.watchId && it.appId == op.appId }
    val sameVersion = old?.pkg == op.pkg && old.release.versionCode == op.release.versionCode
    if (old != null && old.pending) {
        val promotion = op.manual && !old.manual
        if (old.operationId == active || old.fromWatch || old.step != Step.QUEUED ||
            !promotion && (old === operations.head(op.watchId) || op.release.versionCode <= old.release.versionCode)) return null
    } else if (old != null && !op.manual && sameVersion && !old.retryable(now)) return null

    val ops = operations.filterNot { it == old }.toMutableList()
    val position = if (op.appId == STORE_APP_ID) ops.indexOfFirst {
        it.watchId == op.watchId && it.step == Step.QUEUED && it.operationId != active
    } else -1
    val next = if (old != null && sameVersion) op.copy(previousIds = old.ids(),
        replacedIds = if (op.manual) old.ids() else old.replacedIds) else op
    ops.add(if (position < 0) ops.size else position, next)
    return copy(operations = ops, seenIds = (seenIds + op.operationId).takeLast(256))
}
