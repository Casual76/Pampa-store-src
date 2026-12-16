package com.pampa.store.wear

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import kotlinx.coroutines.Job

private const val INSTALL_JOB = 1
private const val OPERATION = "operationId"

internal fun scheduleInstall(context: Context, id: String): Boolean {
    val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
    if (scheduler.getPendingJob(INSTALL_JOB)?.extras?.getString(OPERATION) == id) return true
    val job = JobInfo.Builder(INSTALL_JOB, ComponentName(context, InstallJob::class.java))
        .setExtras(PersistableBundle().apply { putString(OPERATION, id) })
        .setPersisted(true)
    if (scheduler.schedule(job.setExpedited(true).build()) == JobScheduler.RESULT_SUCCESS) return true
    return scheduler.schedule(job.setExpedited(false).setOverrideDeadline(0).build()) == JobScheduler.RESULT_SUCCESS
}

/** Una sola consegna alla volta. Android mantiene il wake lock fino al termine o a onStopJob. */
internal class InstallJob : JobService() {
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.extras.getString(OPERATION) ?: return false
        val app = application as WearApplication
        val task = app.enqueue {
            app.store.runInstall(id)
            app.store.flush()
        }
        running = task
        task.invokeOnCompletion {
            mainExecutor.execute {
                if (running === task) {
                    running = null
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        running = null
        return true
    }
}
