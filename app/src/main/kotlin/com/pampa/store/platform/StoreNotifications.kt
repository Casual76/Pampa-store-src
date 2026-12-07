package com.pampa.store.platform

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.pampa.store.StoreDeepLinks
import com.pampa.store.data.PendingUpdate
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyChannel
import dev.antigravity.fluidengine.notify.FluidNotifyImportance
import dev.antigravity.fluidengine.notify.FluidNotifyMessage

internal object StoreNotifyChannels {
    val updates = FluidNotifyChannel(
        id = StoreNotifications.ChannelId,
        name = "Aggiornamenti disponibili",
        description = "Avvisa quando è disponibile una nuova versione delle app installate o di Pampa Store.",
        importance = FluidNotifyImportance.Normal,
        summary = { if (it == 1) "1 aggiornamento pronto" else "$it aggiornamenti pronti" },
        category = NotificationCompat.CATEGORY_RECOMMENDATION,
    )

    val all = listOf(
        updates,
        FluidNotifyChannel(
            id = "people",
            name = "Persone e condivisioni",
            description = "Richieste di contatto e contenuti condivisi con te",
            importance = FluidNotifyImportance.Urgent,
            category = NotificationCompat.CATEGORY_MESSAGE,
        ),
        FluidNotifyChannel(
            id = "account",
            name = "Account e sicurezza",
            description = "Avvisi su dispositivi, accesso e sicurezza dell'account",
            importance = FluidNotifyImportance.Urgent,
            digestible = false,
        ),
        FluidNotifyChannel(
            id = "chat_reserve",
            name = "Messaggi",
            description = "Avviso generico quando arriva un messaggio in attesa",
            importance = FluidNotifyImportance.Normal,
        ),
    )
}

/** Annuncia gli aggiornamenti con una sola notifica, Store compreso. */
class StoreNotifications(private val context: Context) {
    fun ensureChannel() = FluidNotify.get(context).ensureChannels()

    fun canPost(): Boolean = FluidNotify.get(context).notificationsAllowed()

    fun notifyUpdates(updates: List<PendingUpdate>) {
        if (updates.isEmpty() || !canPost()) return
        val names = updates.take(MaxLines).map { update ->
            val versions = listOfNotNull(update.installedVersion, update.availableVersion).joinToString(" → ")
            "${update.name}  $versions"
        }
        val text = (names + listOfNotNull((updates.size - MaxLines).takeIf { it > 0 }?.let { "e altre $it" }))
            .joinToString("\n")
        cancelLegacy()
        FluidNotify.get(context).post(
            FluidNotifyMessage(
                id = UpdatesMessageId,
                channel = ChannelId,
                title = StoreNotifyChannels.updates.summary(updates.size),
                text = text,
                open = StoreDeepLinks.UPDATES,
            ),
        )
    }

    fun syncWithUpdates(updates: List<PendingUpdate>) {
        if (updates.isEmpty()) cancel()
    }

    fun cancel() {
        FluidNotify.get(context).cancel(UpdatesMessageId)
        cancelLegacy()
    }

    private fun cancelLegacy() {
        runCatching { NotificationManagerCompat.from(context).cancel(LegacyNotificationId) }
    }

    fun openSettings() {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    companion object {
        const val ChannelId = "updates"
        const val UpdatesMessageId = "store-updates"
        const val ExtraRoute = "com.pampa.store.extra.ROUTE"
        const val RouteUpdates = "updates"
        private const val LegacyNotificationId = 4201
        private const val MaxLines = 5
    }
}
