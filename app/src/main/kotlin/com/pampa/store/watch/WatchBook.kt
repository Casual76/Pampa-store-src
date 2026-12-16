package com.pampa.store.watch

import com.pampa.store.data.Channel
import com.pampa.store.data.WatchJob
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
) {
    val pending get() = step != Step.DONE
    fun job() = WatchJob.create(watchId, appId, release, channel, operationId)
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
) {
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
            val book = json.decodeFromString<WatchBook>(file.readText())
            return book.copy(operations = book.operations.mapNotNull { op ->
                when {
                    op.job() == null -> null
                    op.step == Step.CANCELLING -> op.copy(step = Step.DONE, phase = Phase.FAILED, reason = Reason.STALLED, awaitingReceipt = true)
                    op.step == Step.WAITING && op.phase == Phase.AWAITING_CONFIRMATION -> op
                    op.pending && op.step != Step.QUEUED -> op.copy(operationId = WearIds.newOperationId(),
                        step = Step.QUEUED, phase = null, progress = 0f)
                    else -> op
                }
            })
        }
    }
}
