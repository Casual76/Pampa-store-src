package com.pampa.store.account

import android.app.BroadcastOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import com.pampa.store.platform.StoreNotifyChannels
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.crypto.PampaCrypto
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyMessage
import dev.antigravity.fluidengine.people.store.AppNotifier
import dev.antigravity.fluidengine.people.store.StoreNotice

/**
 * Come le persone e la Chat avvisano le app (`b\api.md` § 5.4) e l'utente.
 *
 * - **Le app**: un broadcast **esplicito** `dev.pampa.account.CHANGED` al solo pacchetto, con dentro solo `what`
 *   (`share`, `people`, `chat`), e solo alle app con la firma dello Store. Da Android 14 lo Store dice chi è
 *   (`BroadcastOptions.setShareIdentityEnabled`, ST-02): `engine-account` scarta da sé un avviso che non viene dallo
 *   Store. Un'app che non c'è (o con un'altra firma) rende `false`, e allora la notifica la fa lo Store ([show]).
 * - **L'utente**: le notifiche dello Store passano da `FluidNotify`. Quella di riserva della Chat (il
 *   `PeopleDispatcher.genericNotice`) va nel canale [StoreNotifyChannels.CHAT_RESERVE] e non porta mai chi scrive né il
 *   testo; le richieste e «I tuoi dispositivi» nel canale delle persone.
 */
/** Comportamento della notifica di riserva della Chat in base alle preferenze utente (`ChatPrefs.mailAlerts`). */
internal enum class ChatReserveMode { NORMAL, SILENT, SUPPRESS }

internal class StoreAppNotifier(
    private val context: Context,
    private val chatReserveMode: () -> ChatReserveMode = { ChatReserveMode.NORMAL },
) : AppNotifier {
    override fun notifyApp(packageName: String, what: String): Boolean {
        val pm = context.packageManager
        if (runCatching { pm.getPackageInfo(packageName, 0) }.isFailure) return false
        // Solo le app con la firma dello Store (come `AccountChangedBroadcaster`): il nome del pacchetto di una cosa
        // condivisa arriva da chi la manda, e un'app estranea non deve nemmeno sapere che qualcosa è cambiato.
        if (runCatching { pm.checkSignatures(context.packageName, packageName) }.getOrNull() != PackageManager.SIGNATURE_MATCH) return false
        val intent = Intent(AccountProtocol.ACTION_CHANGED)
            .setPackage(packageName)
            // Anche a un'app mai aperta o fermata a mano: la sveglia per mostrare la sua notifica (come AndroidAppNotifier).
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            .putStringArrayListExtra(AccountProtocol.EXTRA_WHAT, arrayListOf(what))
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) sendWithIdentity(intent) else context.sendBroadcast(intent)
        }.isSuccess
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun sendWithIdentity(intent: Intent) {
        val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true)
        context.sendBroadcast(intent, null, options.toBundle())
    }

    override fun show(notice: StoreNotice) {
        val chat = notice.app == MAIL && notice.address == null
        val reserveMode = if (chat) chatReserveMode() else ChatReserveMode.NORMAL
        if (chat && reserveMode == ChatReserveMode.SUPPRESS) return
        val channel = when {
            !chat -> StoreNotifyChannels.PEOPLE
            reserveMode == ChatReserveMode.SILENT -> StoreNotifyChannels.CHAT_RESERVE_SILENT
            else -> StoreNotifyChannels.CHAT_RESERVE
        }
        // Il processo può essere stato svegliato da questo avviso: nessuna schermata ha ancora aggiunto i canali.
        runCatching { StoreNotifyChannels.offer(context, account = true) }
        val notify = runCatching { FluidNotify.get(context) }.getOrNull() ?: return
        runCatching {
            notify.post(
                FluidNotifyMessage(
                    id = if (chat) CHAT_RESERVE_ID else "people-" + PampaBase64.encode(PampaCrypto.random(9)),
                    channel = channel,
                    title = notice.title.ifBlank { context.packageManager.getApplicationLabel(context.applicationInfo).toString() },
                    text = notice.text.takeIf(String::isNotBlank),
                    open = notice.address,
                    // La riserva della Chat è generica per costruzione: niente nome, niente testo sulla schermata di blocco.
                    sensitive = !chat,
                ),
            )
        }
    }

    companion object {
        const val MAIL = "dev.pampa.mail"

        /** Una sola notifica di riserva per la Chat: un messaggio nuovo la sostituisce invece di impilarne un'altra. */
        const val CHAT_RESERVE_ID = "chat-reserve"
    }
}
