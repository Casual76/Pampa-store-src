package com.pampa.store.data

import com.pampa.store.wear.protocol.WearIds

class WatchJob private constructor(
    val watchInstallId: String,
    val appId: String,
    val release: WearRelease,
    val channel: Channel,
    val operationId: String,
) {
    companion object {
        fun create(
            watchInstallId: String,
            appId: String,
            release: WearRelease,
            channel: Channel,
            operationId: String = WearIds.newOperationId(),
        ): WatchJob? {
            if (!WearIds.isValid(watchInstallId) || !WearIds.isValid(operationId) ||
                appId.isBlank() || release.problem() != null
            ) return null
            return WatchJob(watchInstallId, appId, release, channel, operationId)
        }
    }
}

enum class EnqueueOutcome { ADDED, REPLACED, ACTIVE, ALREADY_QUEUED, DUPLICATE_OPERATION }
data class WatchEnqueueResult(val queue: WatchQueue, val outcome: EnqueueOutcome)

/** La testa di ogni orologio è riservata al coordinatore e resta immutabile fino alla ricevuta. */
class WatchQueue private constructor(private val jobs: List<WatchJob>) {
    constructor() : this(emptyList())

    fun enqueue(job: WatchJob): WatchEnqueueResult {
        if (jobs.any { it.watchInstallId == job.watchInstallId && it.operationId == job.operationId }) {
            return WatchEnqueueResult(this, EnqueueOutcome.DUPLICATE_OPERATION)
        }
        val index = jobs.indexOfFirst { it.watchInstallId == job.watchInstallId && it.appId == job.appId }
        if (index < 0) return WatchEnqueueResult(WatchQueue(jobs + job), EnqueueOutcome.ADDED)
        val old = jobs[index]
        if (old === head(job.watchInstallId)) return WatchEnqueueResult(this, EnqueueOutcome.ACTIVE)
        if (job.release.versionCode <= old.release.versionCode) return WatchEnqueueResult(this, EnqueueOutcome.ALREADY_QUEUED)
        val updated = jobs.toMutableList().apply { set(index, job) }
        return WatchEnqueueResult(WatchQueue(updated), EnqueueOutcome.REPLACED)
    }

    fun head(watchInstallId: String): WatchJob? = jobs.firstOrNull { it.watchInstallId == watchInstallId }

    fun remove(watchInstallId: String, operationId: String): WatchQueue =
        WatchQueue(jobs.filterNot { it.watchInstallId == watchInstallId && it.operationId == operationId })
}
