package com.pampa.store.wear

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal class WearApplication : Application() {
    private val errors = CoroutineExceptionHandler { _, error ->
        android.util.Log.w("PampaStore", error.javaClass.name)
    }
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1) + errors)
    val store by lazy { WatchStore(this, io, PlayLink(this)) }
    val installer get() = store.installer

    override fun onCreate() {
        super.onCreate()
        enqueue { store.start() }
    }

    fun enqueue(done: () -> Unit = {}, work: suspend () -> Unit): Job = io.launch {
        try {
            work()
        } finally {
            done()
        }
    }
}

internal class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = sessionId(intent) ?: return
        val app = context.applicationContext as WearApplication
        val pending = goAsync()
        app.enqueue(done = pending::finish) {
            app.installer.onResult(id, intent)
            app.store.flush()
        }
    }

    companion object {
        private const val ACTION = "com.pampa.store.wear.INSTALL_RESULT"
        private const val ID = "com.pampa.store.wear.SESSION"

        fun callback(context: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
            context, id,
            Intent(context, InstallResultReceiver::class.java).setAction(ACTION).putExtra(ID, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )

        fun sessionId(intent: Intent): Int? {
            val id = intent.getIntExtra(ID, -1)
            return id.takeIf {
                it >= 0 && intent.action == ACTION && intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, id) == id
            }
        }
    }
}
