package com.pampa.store.data

import com.pampa.store.wear.protocol.WearIds

/** La release resta quella offerta, anche se il catalogo cambia durante l'invio. */
data class WatchJob(
    val watchInstallId: String,
    val appId: String,
    val release: WearRelease,
    val channel: Channel,
    val operationId: String = WearIds.newOperationId(),
) {
    init {
        require(WearIds.isValid(watchInstallId) && WearIds.isValid(operationId) && appId.isNotBlank())
    }
}

/**
 * Separata per tipo dalla coda telefono. Il coordinatore può avviare solo la testa di ciascun orologio.
 * Una ricevuta vecchia non rimuove un nuovo tentativo per la stessa app.
 */
class WatchQueue private constructor(private val jobs: List<WatchJob>) {
    constructor() : this(emptyList())

    fun enqueue(job: WatchJob): WatchQueue {
        if (jobs.any { it.watchInstallId == job.watchInstallId && (it.appId == job.appId || it.operationId == job.operationId) }) {
            return this
        }
        return WatchQueue(jobs + job)
    }

    fun head(watchInstallId: String): WatchJob? = jobs.firstOrNull { it.watchInstallId == watchInstallId }

    fun remove(watchInstallId: String, operationId: String): WatchQueue =
        WatchQueue(jobs.filterNot { it.watchInstallId == watchInstallId && it.operationId == operationId })
}
