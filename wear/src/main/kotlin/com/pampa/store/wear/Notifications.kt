package com.pampa.store.wear

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager

internal const val OPEN_OPERATION = "com.pampa.store.wear.OPEN_OPERATION"
private const val CHANNEL = "installations"

internal fun notifyInstall(context: Context, session: InstallSession) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    val id = session.sessionId
    val title = when (session.phase) {
        Phase.CONFIRM, Phase.RESUMABLE -> R.string.confirmation
        Phase.INSTALLED -> R.string.installed
        Phase.FAILED, Phase.INTERRUPTED, Phase.SUPERSEDED -> R.string.failed
        else -> null
    }
    if (title == null || (!session.phase.active && context.getSystemService(PowerManager::class.java)?.isInteractive == true)) {
        manager.cancel(id)
        return
    }
    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val intent = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(OPEN_OPERATION, session.offer.operationId)
    val open = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.installations),
        NotificationManager.IMPORTANCE_DEFAULT))
    val label = context.getString(R.string.app_version, appName(session.offer.packageName), session.version)
    val notification = Notification.Builder(context, CHANNEL)
        .setContentTitle(context.getString(title))
        .setContentText(label)
        .setSmallIcon(R.drawable.ic_launcher_foreground)
        .setContentIntent(open)
        .setOnlyAlertOnce(true)
        .setLocalOnly(true)
        .setAutoCancel(true)
        .build()
    manager.notify(id, notification)
}
