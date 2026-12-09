package com.pampa.store.account

import android.app.Activity
import android.content.Intent
import dev.antigravity.fluidengine.account.AccountChatCapabilities
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountSections
import dev.antigravity.fluidengine.account.host.PlacesConsent

/**
 * Richiesta M-45 catturata all'apertura di `chat.request` e ricontrollata al commit sotto `chatGrants.lock` (A2).
 */
internal data class ChatConsentRequest(
    val caller: String,
    val appName: String,
    val installTime: Long,
    val accountId: String,
    val accountDisplayName: String,
    val generation: Long,
)

/**
 * M-45 · La pagina con cui Pampa Mail chiede il sì alla Chat (`dev.pampa.account.OPEN` con `section = chat.request`).
 *
 * Come la richiesta dei luoghi: si apre **solo** con `startActivityForResult`, e chi chiede lo dice il sistema
 * (`callingPackage`), mai l'intent. Senza chiamante, con un'altra firma, un'app senza la capacità `chat` nella tabella
 * delle app, o senza nessuno dentro lo Store: `RESULT_CANCELED` subito, senza mostrare niente.
 */
internal object StoreChatConsent {
    const val SECTION = AccountSections.CHAT_REQUEST

    fun isRequest(intent: Intent?): Boolean = runCatching {
        intent?.action == AccountProtocol.ACTION_OPEN && intent.getStringExtra(AccountProtocol.EXTRA_SECTION) == SECTION
    }.getOrDefault(false)

    /** Chi chiede, se può chiedere: dal sistema, con la firma dello Store e la capacità `chat`; altrimenti `null`. */
    fun callerOf(activity: Activity, host: StoreAccountHost): String? {
        val caller = PlacesConsent.callerOf(activity) ?: return null
        return validCaller(caller, host)
    }

    /** I controlli che non dipendono da Android: la tabella delle app e l'account. */
    fun validCaller(caller: String, host: StoreAccountHost): String? {
        if (!host.policy.allowsCapability(caller, AccountChatCapabilities.CHAT)) return null
        if (host.signedIn() == null) return null
        return caller
    }

    /** Prepara la richiesta vincolata a chiamante, installazione, account attivo e generazione corrente (A2). */
    fun prepare(activity: Activity, host: StoreAccountHost): ChatConsentRequest? {
        val caller = callerOf(activity, host) ?: return null
        val signedIn = host.signedIn() ?: return null
        val (gen, accountId) = host.people.currentConsentSession() ?: return null
        if (accountId != signedIn.accountId) return null
        val installTime = host.people.chatHost.installedAt(caller) ?: return null
        val appName = host.policy.entryFor(caller)?.name ?: caller
        return ChatConsentRequest(
            caller = caller,
            appName = appName,
            installTime = installTime,
            accountId = accountId,
            accountDisplayName = signedIn.displayName.ifBlank { accountId },
            generation = gen,
        )
    }
}
