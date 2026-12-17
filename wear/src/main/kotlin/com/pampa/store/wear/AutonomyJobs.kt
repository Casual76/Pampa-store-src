package com.pampa.store.wear

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

private const val DOWNLOAD_JOB = 2
private const val COUNT_JOB = 3
private const val ROUND_JOB = 4
private const val PACKAGE = "package"

private fun jobs(context: Context): JobScheduler = checkNotNull(context.getSystemService(JobScheduler::class.java))

private fun builder(context: Context, id: Int, type: Class<out JobService>) =
    JobInfo.Builder(id, ComponentName(context, type)).setPersisted(true)

private fun JobScheduler.accepts(job: JobInfo.Builder): Boolean = runCatching { schedule(job.build()) }
    .onFailure { android.util.Log.w("PampaStore", "Lavoro non programmato (${it.javaClass.simpleName})") }
    .getOrDefault(JobScheduler.RESULT_FAILURE) == JobScheduler.RESULT_SUCCESS

/**
 * Il download chiesto con un gesto. Da Android 14 è un trasferimento dell'utente: parte subito, non consuma la quota dei
 * lavori e si ferma dal sistema. Prima, o se Android lo rifiuta perché l'app non è più visibile, è un lavoro urgente.
 */
internal fun scheduleDownload(context: Context, id: String, name: String, size: Long): Boolean {
    fun job() = builder(context, DOWNLOAD_JOB, DownloadJob::class.java)
        .setExtras(PersistableBundle().apply {
            putString(OPERATION, id)
            putString(PACKAGE, name)
        })
        .setRequiredNetwork(wifiRequest(free = false))
        .setEstimatedNetworkBytes(size, JobInfo.NETWORK_BYTES_UNKNOWN.toLong())
    val scheduler = jobs(context)
    if (Build.VERSION.SDK_INT >= 34 && scheduler.accepts(job().setUserInitiated(true))) return true
    return scheduler.accepts(job().setExpedited(true)) || scheduler.accepts(job())
}

internal fun downloadScheduled(context: Context, id: String): Boolean =
    jobs(context).getPendingJob(DOWNLOAD_JOB)?.extras?.getString(OPERATION) == id

internal fun cancelDownload(context: Context) = jobs(context).cancel(DOWNLOAD_JOB)

/** Conta il tempo senza telefono. Non accende niente: quando i 7 giorni ci sono prepara il giro. */
internal fun scheduleCount(context: Context) {
    val scheduler = jobs(context)
    if (scheduler.getPendingJob(COUNT_JOB) == null)
        scheduler.accepts(builder(context, COUNT_JOB, CountJob::class.java).setPeriodic(6 * 60 * 60_000L))
}

/** Senza vincolo di rete: JobScheduler aspetterebbe il Wi-Fi senza accenderlo. Lo chiede il giro, una volta partito. */
internal fun scheduleRound(context: Context) {
    val scheduler = jobs(context)
    if (scheduler.getPendingJob(ROUND_JOB) == null)
        scheduler.accepts(builder(context, ROUND_JOB, RoundJob::class.java).setRequiresCharging(true))
}

internal fun cancelRound(context: Context) = jobs(context).cancel(ROUND_JOB)

internal fun cancelRounds(context: Context) {
    cancelRound(context)
    jobs(context).cancel(COUNT_JOB)
}

internal class DownloadJob : SerialJob() {
    override fun work(params: JobParameters): (suspend WatchStore.() -> Unit)? {
        val id = params.extras.getString(OPERATION) ?: return null
        if (Build.VERSION.SDK_INT >= 34 && params.isUserInitiatedJob) {
            setNotification(params, DOWNLOAD_JOB, downloadNotification(this, params.extras.getString(PACKAGE).orEmpty()),
                JOB_END_NOTIFICATION_POLICY_REMOVE)
        }
        return { autonomy.runDownload(id) }
    }

    override fun stopped(params: JobParameters): Boolean {
        val id = params.extras.getString(OPERATION) ?: return false
        val lost = params.stopReason == JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY
        val user = params.stopReason == JobParameters.STOP_REASON_USER
        app.enqueue {
            if (user) app.store.cancel(id) else app.store.autonomy.downloadStopped(id, lost)
        }
        return !lost && !user
    }
}

internal class CountJob : SerialJob() {
    // Aggiornare lo stato aggiorna anche il conto, e prepara il giro se è ora.
    override fun work(params: JobParameters): (suspend WatchStore.() -> Unit) = { refresh() }
    override fun stopped(params: JobParameters) = false
}

internal class RoundJob : SerialJob() {
    override fun work(params: JobParameters): (suspend WatchStore.() -> Unit) = { autonomy.runRound() }

    override fun stopped(params: JobParameters): Boolean {
        val late = params.stopReason == JobParameters.STOP_REASON_TIMEOUT
        app.enqueue { app.store.autonomy.roundStopped(late) }
        return true
    }
}
