package com.pampa.store.platform

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.pampa.store.MainActivity
import com.pampa.store.R
import com.pampa.store.StoreDeepLinks
import com.pampa.store.data.PendingUpdate
import com.pampa.store.util.versionChange
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyChannel
import dev.antigravity.fluidengine.notify.FluidNotifyConfig
import dev.antigravity.fluidengine.notify.FluidNotifyImportance
import dev.antigravity.fluidengine.notify.FluidNotifyMessage

internal object StoreNotifyChannels {
    const val WATCH = "watch_delivery"

    /** Richieste di contatto, cose condivise, «I tuoi dispositivi». */
    const val PEOPLE = "people"

    /** La notifica di riserva della Chat: generica, senza mittente né testo (F8.126c). */
    const val CHAT_RESERVE = "chat_reserve"

    /** Riserva silenziosa quando il suono non deve partire (`mailAlerts = false` o passaggio silenzioso). */
    const val CHAT_RESERVE_SILENT = "chat_reserve_silent"

    val updates = FluidNotifyChannel(
        id = StoreNotifications.ChannelId,
        name = "Aggiornamenti disponibili",
        description = "Avvisa quando è disponibile una nuova versione delle app installate o di Pampa Store.",
        importance = FluidNotifyImportance.Normal,
        summary = { if (it == 1) "1 aggiornamento pronto" else "$it aggiornamenti pronti" },
        category = NotificationCompat.CATEGORY_RECOMMENDATION,
    )

    /** I canali di cose che lo Store può non offrire ancora. */
    private val account = setOf(PEOPLE, "account", CHAT_RESERVE, CHAT_RESERVE_SILENT)

    /**
     * All'avvio: gli aggiornamenti, e di account e orologio solo i canali che ci sono già. Il resto lo aggiunge [offer] quando c'è,
     * o nelle impostazioni si vedrebbero interruttori di cose che non esistono. Un canale creato resta: se ne ricorda Android.
     */
    fun install(context: Context) {
        val there = NotificationManagerCompat.from(context).notificationChannelsCompat.mapTo(HashSet()) { it.id }
        install(context, all(context).filter { it.id == StoreNotifications.ChannelId || it.id in there })
    }

    /** Aggiunge i canali dell'account o dell'orologio. Non ne toglie. */
    @Synchronized
    fun offer(context: Context, account: Boolean = false, watch: Boolean = false) {
        val app = context.applicationContext
        val known = FluidNotify.get(app).channels.mapTo(HashSet()) { it.id }
        val missing = all(app).filter { it.id !in known && (account && it.id in this.account || watch && it.id == WATCH) }
        if (missing.isNotEmpty()) install(app, all(app).filter { it.id in known || it in missing })
    }

    private fun install(context: Context, channels: List<FluidNotifyChannel>) {
        FluidNotify.install(
            context,
            FluidNotifyConfig(channels = channels, smallIcon = R.drawable.ic_stat_update, launchActivity = MainActivity::class.java),
        )
    }

    fun all(context: Context): List<FluidNotifyChannel> = listOf(
        FluidNotifyChannel(
            id = WATCH,
            name = context.getString(R.string.wrist_title),
            description = context.getString(R.string.wrist_notifications),
            importance = FluidNotifyImportance.Normal,
            digestible = false,
        ),
        FluidNotifyChannel(
            id = StoreNotifications.ChannelId,
            name = context.getString(R.string.notify_channel_updates_name),
            description = context.getString(R.string.notify_channel_updates_desc),
            importance = FluidNotifyImportance.Normal,
            summary = { count -> context.resources.getQuantityString(R.plurals.notify_updates_summary, count, count) },
            category = NotificationCompat.CATEGORY_RECOMMENDATION,
        ),
        FluidNotifyChannel(
            id = PEOPLE,
            name = context.getString(R.string.notify_channel_people_name),
            description = context.getString(R.string.notify_channel_people_desc),
            importance = FluidNotifyImportance.Urgent,
            category = NotificationCompat.CATEGORY_MESSAGE,
        ),
        FluidNotifyChannel(
            id = "account",
            name = context.getString(R.string.notify_channel_account_name),
            description = context.getString(R.string.notify_channel_account_desc),
            importance = FluidNotifyImportance.Urgent,
            digestible = false,
        ),
        FluidNotifyChannel(
            id = CHAT_RESERVE,
            name = context.getString(R.string.notify_channel_chat_reserve_name),
            description = context.getString(R.string.notify_channel_chat_reserve_desc),
            importance = FluidNotifyImportance.Normal,
        ),
        FluidNotifyChannel(
            id = CHAT_RESERVE_SILENT,
            name = context.getString(R.string.notify_channel_chat_reserve_silent_name),
            description = context.getString(R.string.notify_channel_chat_reserve_silent_desc),
            importance = FluidNotifyImportance.Quiet,
        ),
    )

    val all = listOf(
        updates,
        FluidNotifyChannel(
            id = PEOPLE,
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
            id = CHAT_RESERVE,
            name = "Messaggi",
            description = "Avviso generico quando arriva un messaggio in attesa",
            importance = FluidNotifyImportance.Normal,
        ),
        FluidNotifyChannel(
            id = CHAT_RESERVE_SILENT,
            name = "Messaggi (silenzioso)",
            description = "Avviso generico silenzioso per messaggi in attesa",
            importance = FluidNotifyImportance.Quiet,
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
            val versions = versionChange(update.installedVersion, update.availableVersion, update.installedCode, update.availableCode)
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
