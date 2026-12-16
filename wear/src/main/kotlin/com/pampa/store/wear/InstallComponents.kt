package com.pampa.store.wear

import android.app.Activity
import android.app.ActivityOptions
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.IntentCompat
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

/** Il ricevitore conserva l'intent di sistema. Solo il gesto nella schermata visibile lo apre. */
internal class InstallConfirmationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as WearApplication
        val id = intent.getIntExtra(ID, -1)
        val confirmation = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
        if (savedInstanceState == null) {
            try {
                check(confirmation?.validConfirmation(this) == true)
                startActivity(confirmation)
            } catch (error: RuntimeException) {
                app.enqueue { app.installer.confirmationFailed(id, error) }
            }
        }
        finish()
    }

    companion object {
        private const val ID = "sessionId"
        private var lastOpen: Long = -1000

        private fun intent(context: Context, id: Int) =
            Intent(context, InstallConfirmationActivity::class.java).putExtra(ID, id)

        fun save(context: Context, id: Int, confirmation: Intent): PendingIntent = PendingIntent.getActivity(
            context, id, intent(context, id).putExtra(Intent.EXTRA_INTENT, confirmation),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun find(context: Context, id: Int): PendingIntent? = PendingIntent.getActivity(
            context, id, intent(context, id), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )

        @Suppress("DEPRECATION")
        internal fun launchOptions(): ActivityOptions {
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= 36) {
                options.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE,
                )
            } else if (Build.VERSION.SDK_INT >= 34) {
                options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            }
            return options
        }

        fun open(activity: Activity, id: Int) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastOpen < 1000) return
            lastOpen = now
            val app = activity.application as WearApplication
            try {
                val token = checkNotNull(find(activity, id)) { "Conferma non più disponibile" }
                activity.startIntentSender(token.intentSender, null, 0, 0, 0, launchOptions().toBundle())
            } catch (error: Exception) {
                app.enqueue { app.installer.confirmationFailed(id, error) }
            }
        }
    }
}
