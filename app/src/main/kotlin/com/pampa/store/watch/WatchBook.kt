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
    /** L'ID con cui è nata la richiesta del polso, se qui è già cambiato. */
    val requestId: String? = null,
    /** Gli ID che un gesto nuovo ha sostituito: un loro annullo arrivato tardi non lo riguarda. */
    val replacedIds: List<String> = emptyList(),
) {
    val pending get() = step != Step.DONE
    val runnable get() = pending && step != Step.CANCELLING && !committed
    val committed get() = phase == Phase.INSTALLING || phase == Phase.AWAITING_CONFIRMATION
    val accepted get() = phase == Phase.ACCEPT || step == Step.SENDING || step == Step.WAITING
    /** La richiesta che sul polso aspetta ancora. Dopo accept l'ha sostituita l'offerta. */
    val waiting get() = requestId?.takeUnless { accepted }

    fun ids() = (previousIds + operationId).takeLast(256)

    // Prima di accept l'ID resta lo stesso, ma solo finché il polso può ancora accettare quell'offerta.
    fun needsNewId(now: Long) = accepted || offerExpires in 1..now

    /** Chi ha annullato non deve leggere «connessione interrotta» perché il polso ha visto chiudere il canale. */
    fun answer(status: Status) = if (cancelRequested && !committed && status.phase == Phase.FAILED &&
        status.reason == Reason.NETWORK) status.copy(phase = Phase.CANCELLED, reason = null) else status

    fun restart(newId: Boolean) = copy(
        operationId = if (newId) WearIds.newOperationId() else operationId,
        previousIds = if (newId) ids() else previousIds, step = Step.QUEUED, phase = null, progress = 0f,
        offerExpires = if (newId) 0 else offerExpires,
        requestId = waiting ?: operationId.takeIf { newId && fromWatch && !accepted },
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
    fun requeue(op: WatchOp, now: Long, closed: Boolean = false, stopped: Boolean = false): WatchBook {
        // Il polso tiene per 30 secondi anche un'offerta a cui non si è vista la risposta, e un lavoro fermato riparte quando vuole Android.
        val renew = op.needsNewId(now) || stopped && !op.fromWatch && op.offerExpires > 0
        // Prima di accept la richiesta nata sul polso vive con questo ID: la sostituisce la nuova offerta, non un annullamento.
        val base = if (op.accepted || renew && !op.fromWatch) remember(op.operationId, op.watchId) else this
        return base.replace(op.restart(closed || renew))
    }

    /** Il lavoro si è fermato, per mano di Android o perché il processo è morto. La barra non deve restare a metà. */
    fun interrupted(op: WatchOp, now: Long) = when {
        // I byte sono arrivati tutti: decide ancora il polso, e forse l'utente ha già la conferma davanti.
        op.step == Step.WAITING -> replace(op.copy(step = Step.DONE, phase = Phase.FAILED, reason = Reason.STALLED,
            progress = 0f, awaitingReceipt = true, finishedAt = now, deadline = 0, dismissed = false))
        op.step == Step.QUEUED && op.offerExpires == 0L -> this
        else -> requeue(op, now, stopped = true)
    }

    fun recovered(now: Long) = operations.filter { it.runnable }.fold(this) { book, op -> book.interrupted(op, now) }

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
