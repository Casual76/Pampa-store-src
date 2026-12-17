package com.pampa.store.watch

import com.pampa.store.data.Channel
import com.pampa.store.data.WearRelease
import com.pampa.store.wear.protocol.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class Connection { CHECKING, READY, FAR, ABSENT, OLD, FUTURE, TIMEOUT, CONFIRM }

internal data class WatchDevice(
    val node: WatchNode,
    val connection: Connection,
    val hello: Hello? = null,
    val apps: List<WatchApp> = emptyList(),
    val inventory: List<InventoryEntry>? = null,
    val catalogError: Boolean = false,
    val freshInventory: Boolean = inventory != null,
)

internal data class WatchState(
    val devices: List<WatchDevice> = emptyList(),
    val operations: List<WatchOp> = emptyList(),
    val unavailable: Boolean = false,
    val checking: Boolean = false,
)

@Serializable
internal data class WatchOp(
    val watchId: String,
    val appId: String,
    val pkg: String,
    val operationId: String,
    val channel: Channel,
    val release: WearRelease,
    val manual: Boolean,
    val revision: String,
    val step: Step = Step.QUEUED,
    val phase: Phase? = null,
    val reason: Reason? = null,
    val progress: Float = 0f,
    val retries: Int = 0,
    val fromWatch: Boolean = false,
    val awaitingReceipt: Boolean = false,
    val previousIds: List<String> = emptyList(),
    val deadline: Long = 0,
    val finishedAt: Long = 0,
    val cancelRequested: Boolean = false,
    val timeLimit: Boolean = false,
    val dismissed: Boolean = false,
    val offerExpires: Long = 0,
) {
    val pending get() = step != Step.DONE
    val runnable get() = pending && step != Step.CANCELLING && !committed
    val committed get() = phase == Phase.INSTALLING || phase == Phase.AWAITING_CONFIRMATION
    val accepted get() = phase == Phase.ACCEPT || step == Step.SENDING || step == Step.WAITING

    fun ids() = (previousIds + operationId).takeLast(256)

    // Prima di accept l'ID resta lo stesso, ma solo finché il polso può ancora accettare quell'offerta.
    fun needsNewId(now: Long) = accepted || offerExpires in 1..now

    // Prima di accept la richiesta nata sul polso vive con questo ID: la sostituisce la nuova offerta, non un annullamento.
    fun leavesOffer(now: Long) = accepted || !fromWatch && needsNewId(now)

    /** Chi ha annullato non deve leggere «connessione interrotta» perché il polso ha visto chiudere il canale. */
    fun answer(status: Status) = if (cancelRequested && !committed && status.phase == Phase.FAILED &&
        status.reason == Reason.NETWORK) status.copy(phase = Phase.CANCELLED, reason = null) else status

    fun restart(newId: Boolean) = copy(
        operationId = if (newId) WearIds.newOperationId() else operationId,
        previousIds = if (newId) ids() else previousIds, step = Step.QUEUED, phase = null, progress = 0f,
        offerExpires = if (newId) 0 else offerExpires,
    )
}

@Serializable
internal data class WatchBook(
    val associations: Map<String, String> = emptyMap(),
    val pendingIdentity: Map<String, String> = emptyMap(),
    val confirmed: Set<String> = emptySet(),
    val channels: Map<String, Map<String, Channel>> = emptyMap(),
    val seenIds: List<String> = emptyList(),
    val operations: List<WatchOp> = emptyList(),
    val revisions: Map<String, String> = emptyMap(),
    /** Annullamenti senza risposta, da operazione a orologio. Si ripetono a ogni saluto finché il polso dice com'è finita. */
    val cancels: Map<String, String> = emptyMap(),
) {
    fun replace(op: WatchOp) = copy(
        operations = operations.map { if (it.watchId == op.watchId && it.appId == op.appId) op else it },
        seenIds = if (op.operationId in seenIds) seenIds else (seenIds + op.operationId).takeLast(256),
    )

    fun remember(operation: String, watch: String) = if (operation in cancels) this else
        copy(cancels = cancels.entries.toList().takeLast(63).associate { it.toPair() } + (operation to watch))

    /** Rimette in coda un invio lasciato a metà. Se il polso ha già chiuso quell'ID ne serve comunque uno nuovo. */
    fun requeue(op: WatchOp, now: Long, closed: Boolean = false): WatchBook {
        val base = if (op.leavesOffer(now)) remember(op.operationId, op.watchId) else this
        return base.replace(op.restart(closed || op.needsNewId(now)))
    }

    /** Un processo nuovo non ha invii in corso. Senza questo la barra resta ferma finché non riparte il lavoro. */
    fun recovered(now: Long) = operations.filter { it.runnable && it.step != Step.QUEUED }
        .fold(this) { book, op -> book.requeue(op, now) }

    fun save(dir: File) {
        val temp = dir.resolve("watch-queue.tmp")
        temp.outputStream().use {
            it.write(json.encodeToString(this).encodeToByteArray())
            it.fd.sync()
        }
        Files.move(temp.toPath(), dir.resolve(NAME).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        private const val NAME = "watch-queue-v1.json"
        private val json = Json { ignoreUnknownKeys = true }

        fun read(dir: File): WatchBook {
            val file = dir.resolve(NAME)
            if (!file.isFile) return WatchBook()
            val book = try {
                json.decodeFromString<WatchBook>(file.readText())
            } catch (_: IllegalArgumentException) {
                file.renameTo(dir.resolve("$NAME.invalid"))
                return WatchBook()
            }
            return book.copy(operations = book.operations.filter { it.valid() }.distinctBy { it.watchId to it.appId })
        }
    }
}
