package com.pampa.store.watch

import com.pampa.store.wear.protocol.*
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select

internal data class WatchNode(val id: String, val name: String, val nearby: Boolean, val capable: Boolean)

internal interface WatchLink {
    suspend fun nodes(): List<WatchNode>
    suspend fun nearby(node: String): Boolean
    suspend fun send(node: String, path: String, bytes: ByteArray)
    suspend fun publish(path: String, bytes: ByteArray)
    suspend fun transfer(node: String, path: String, file: File, progress: (Float) -> Unit)
}

internal suspend fun WatchLink.message(node: String, message: WearMessage) {
    val bytes = WearCodec.encode(message) ?: throw DeliveryFailure(Reason.POLICY)
    withTimeoutOrNull(6_000) { send(node, message.endpoint.path, bytes) } ?: throw DeliveryFailure(Reason.NETWORK)
}

internal enum class Step { QUEUED, DOWNLOAD, OFFER, SENDING, WAITING, CANCELLING, DONE }

/** Un solo tentativo. I duplicati non risvegliano le attese e non ne spostano la scadenza. */
internal class WatchAttempt(
    val node: String,
    val op: WatchOp,
    private val link: WatchLink,
    private val now: () -> Long,
    private val update: (Step, Phase?, Float) -> Unit,
) {
    private val accepted = CompletableDeferred<Unit>()
    private val final = CompletableDeferred<Status>()
    private val stop = CompletableDeferred<Boolean>()
    @Volatile private var expires = 0L
    @Volatile private var phase: Phase? = null
    @Volatile private var sending = false
    val received get() = final.isCompleted
    val cancelled get() = stop.isCompleted
    val committed get() = phase == Phase.INSTALLING || phase == Phase.AWAITING_CONFIRMATION

    fun cancel(local: Boolean) { stop.complete(local) }

    @Synchronized fun status(status: Status) {
        if (final.isCompleted || expires == 0L && !(op.fromWatch && cancelled)) return
        when (val next = status.phase) {
            Phase.ACCEPT -> if (!accepted.isCompleted) {
                phase = next
                accepted.complete(Unit)
            }
            Phase.DECLINE -> if (!accepted.isCompleted) final.complete(status)
            Phase.CANCELLED, Phase.FAILED -> final.complete(status)
            Phase.INSTALLED -> if (sending || cancelled) final.complete(status)
            else -> if (sending && !cancelled && (phase?.ordinal ?: -1) <= next.ordinal) {
                phase = next
                update(if (next == Phase.RECEIVING) Step.SENDING else Step.WAITING, next, status.progress)
            }
        }
    }

    private fun outcome(phase: Phase, reason: Reason? = null) = Status(op.watchId, op.operationId, phase, reason)

    private suspend fun nearby() {
        val found = withTimeoutOrNull(6_000) {
            while (!link.nearby(node)) delay(300)
            true
        }
        if (found != true) throw DeliveryFailure(Reason.NETWORK)
    }

    suspend fun run(prepare: suspend ((Float) -> Unit) -> PreparedApk): Status = supervisorScope {
        val task = async {
            nearby()
            update(Step.DOWNLOAD, null, 0f)
            prepare { update(Step.DOWNLOAD, null, it) }.use { apk ->
                nearby()
                currentCoroutineContext().ensureActive()
                update(Step.OFFER, null, 0f)
                expires = now() + 30_000
                val release = op.release
                link.message(node, Offer(op.watchId, op.operationId, op.pkg, release.versionCode,
                    release.sha256, release.sizeBytes, expires, ReleaseChannel.valueOf(op.channel.name),
                    op.manual, release.changelog, release.version.short(128), op.revision))
                if (withTimeoutOrNull(25_000) { accepted.await() } == null) throw DeliveryFailure(Reason.EXPIRED)
                nearby()
                if (expires <= now()) throw DeliveryFailure(Reason.EXPIRED)
                currentCoroutineContext().ensureActive()
                if (cancelled || final.isCompleted) return@async
                sending = true
                update(Step.SENDING, Phase.ACCEPT, 0f)
                withTimeoutOrNull(150_000) {
                    link.transfer(node, WearPaths.apk(op.operationId), apk.file) {
                        if (phase == Phase.ACCEPT || phase == Phase.RECEIVING) update(Step.SENDING, phase, it)
                    }
                } ?: throw DeliveryFailure(Reason.STALLED)
                if (phase == Phase.ACCEPT || phase == Phase.RECEIVING) update(Step.WAITING, phase, 1f)
            }
        }
        try {
            select<Unit> {
                final.onAwait { }
                stop.onAwait { }
                task.onAwait { }
            }
            if (!final.isCompleted && !cancelled) {
                withTimeoutOrNull(180_000) {
                    select<Unit> {
                        final.onAwait { }
                        stop.onAwait { }
                    }
                }
            }
            when {
                final.isCompleted -> final.await()
                cancelled -> {
                    task.cancel()
                    update(Step.CANCELLING, phase, 0f)
                    if (expires == 0L && !op.fromWatch) outcome(Phase.CANCELLED) else {
                        if (stop.await()) link.message(node, Cancel(op.watchId, op.operationId))
                        withTimeoutOrNull(15_000) { final.await() } ?: outcome(Phase.FAILED, Reason.STALLED)
                    }
                }
                else -> outcome(Phase.FAILED, if (committed) Reason.EXPIRED else Reason.STALLED)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = when (e) {
                is DeliveryFailure -> e.reason
                is IOException -> Reason.NETWORK
                else -> Reason.UNAVAILABLE
            }
            if (final.isCompleted) final.await() else outcome(Phase.FAILED, reason)
        } finally {
            task.cancel()
        }
    }
}
