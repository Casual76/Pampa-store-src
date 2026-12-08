package com.pampa.store

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.pampa.store.account.ChatConsentRequest
import com.pampa.store.account.StoreAccountHost
import com.pampa.store.account.StoreChatConsent
import com.pampa.store.data.StorePreferences
import com.pampa.store.ui.PampaTheme
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.host.PlacesConsent
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class StoreOpenActivity : ComponentActivity() {
    private var answering = false
    private var consentRequestId: String = ""
    private var awaitingNotificationPermission = false

    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // M1 · Anche se l'utente nega POST_NOTIFICATIONS, il consenso Chat resta valido e torniamo RESULT_OK.
            complete(Activity.RESULT_OK)
        }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_CONSENT_REQUEST_ID, consentRequestId)
        outState.putBoolean(KEY_AWAITING_NOTIFY, awaitingNotificationPermission)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        consentRequestId = savedInstanceState?.getString(KEY_CONSENT_REQUEST_ID).orEmpty().ifBlank { UUID.randomUUID().toString() }
        awaitingNotificationPermission = savedInstanceState?.getBoolean(KEY_AWAITING_NOTIFY, false) == true
        if (intent.action != AccountProtocol.ACTION_OPEN) {
            finish()
        } else if (runCatching { PlacesConsent.isRequest(intent) }.getOrDefault(false)) {
            handleConsent()
        } else if (StoreChatConsent.isRequest(intent)) {
            handleChatConsent()
        } else {
            val destination = StoreDeepLinks.openDestination(intent) ?: StoreDestination.Tab.Home
            startActivity(Intent(Intent.ACTION_VIEW, StoreDeepLinks.uri(destination), this, MainActivity::class.java))
            finish()
        }
    }

    private fun handleConsent() {
        val caller = PlacesConsent.callerOf(this)
        if (caller == null) {
            complete(Activity.RESULT_CANCELED)
            return
        }
        val host = (application as PampaStoreApplication).accountHost
        lifecycleScope.launch {
            val step = try {
                withContext(Dispatchers.IO) {
                    host.preparePlaces()
                    host.placesConsent.begin(caller, PlacesConsent.wantsWrite(intent))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                PlacesConsent.Step.Refused
            }
            when (step) {
                PlacesConsent.Step.Refused -> complete(Activity.RESULT_CANCELED)
                is PlacesConsent.Step.Decided -> complete(Activity.RESULT_OK)
                is PlacesConsent.Step.Ask -> ask(host, step)
            }
        }
    }

    private fun ask(host: StoreAccountHost, ask: PlacesConsent.Step.Ask) {
        setContent {
            PampaTheme(StorePreferences()) {
                val modals = rememberFluidGlassModalHostState()
                CompositionLocalProvider(LocalFluidGlassModalHostState provides modals) {
                    val names = ask.placeNames.joinToString(", ").takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
                    val question = if (FluidLanguage.of(this) == FluidLanguage.Italian) ask.question else {
                        stringResource(
                            if (ask.write) R.string.hub_places_ask_write else R.string.hub_places_ask_read,
                            ask.appName, names,
                        )
                    }
                    Box(Modifier.fillMaxSize()) {
                        FluidAlert(
                            title = stringResource(R.string.hub_places),
                            message = question,
                            onDismissRequest = { complete(Activity.RESULT_CANCELED) },
                            actions = listOf(
                                FluidAlertAction(stringResource(R.string.hub_places_deny), { answer(host, ask, false) }),
                                FluidAlertAction(stringResource(R.string.hub_places_allow), { answer(host, ask, true) }),
                            ),
                        )
                        FluidGlassModalHost(modals, backdrop = null)
                    }
                }
            }
        }
    }

    /**
     * M-45 · Pampa Mail chiede il sì alla Chat.
     * - Verifica `callingPackage`, firma dello Store, capability `chat`, installazione e account attivo.
     * - Mostra il nome dell'app **e** dell'account attivo (A2).
     * - Alla ricreazione dopo il commit non ripropone la domanda (A2); al commit ricontrolla tutto sotto `chatGrants.lock`.
     * - Dopo il sì su Android 13+ chiede `POST_NOTIFICATIONS` se mancante (M1), prima di restituire `RESULT_OK`.
     */
    private fun handleChatConsent() {
        val host = (application as PampaStoreApplication).accountHost
        if (host.people.isConsentHandled(consentRequestId)) {
            if (!awaitingNotificationPermission) complete(Activity.RESULT_OK)
            return
        }
        val request = StoreChatConsent.prepare(this, host)
        if (request == null) {
            complete(Activity.RESULT_CANCELED)
            return
        }
        setContent {
            PampaTheme(StorePreferences()) {
                val modals = rememberFluidGlassModalHostState()
                CompositionLocalProvider(LocalFluidGlassModalHostState provides modals) {
                    Box(Modifier.fillMaxSize()) {
                        FluidAlert(
                            title = stringResource(R.string.chat_consent_title),
                            message = stringResource(R.string.chat_consent_message, request.appName, request.accountDisplayName),
                            onDismissRequest = { complete(Activity.RESULT_CANCELED) },
                            // Tre risposte, impilate nell'ordine dichiarato: il sì in cima, «Annulla» in fondo.
                            actions = listOf(
                                FluidAlertAction(
                                    stringResource(R.string.chat_consent_allow),
                                    { answerChat(host, request, true) },
                                    FluidAlertAction.Emphasis.Preferred,
                                ),
                                FluidAlertAction(stringResource(R.string.chat_consent_deny), { answerChat(host, request, false) }),
                                FluidAlertAction(stringResource(R.string.hub_cancel), { complete(Activity.RESULT_CANCELED) }),
                            ),
                        )
                        FluidGlassModalHost(modals, backdrop = null)
                    }
                }
            }
        }
    }

    private fun answerChat(host: StoreAccountHost, request: ChatConsentRequest, allow: Boolean) {
        if (answering) return
        answering = true
        lifecycleScope.launch {
            val done = withContext(Dispatchers.IO) {
                host.people.commitChatConsent(
                    requestId = consentRequestId,
                    caller = request.caller,
                    expectedInstall = request.installTime,
                    expectedAccountId = request.accountId,
                    expectedGen = request.generation,
                    allow = allow,
                    recheckCaller = { PlacesConsent.callerOf(this@StoreOpenActivity) == request.caller },
                )
            }
            if (!done) {
                complete(Activity.RESULT_CANCELED)
                return@launch
            }
            if (allow && needsNotificationPermission()) {
                awaitingNotificationPermission = true
                requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                complete(Activity.RESULT_OK)
            }
        }
    }

    private fun needsNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    private fun answer(host: StoreAccountHost, ask: PlacesConsent.Step.Ask, allow: Boolean) {
        if (answering) return
        answering = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { host.placesConsent.answer(ask, allow) }
            }
            complete(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED)
        }
    }

    private fun complete(result: Int) {
        setResult(result)
        finish()
    }

    private companion object {
        const val KEY_CONSENT_REQUEST_ID = "consent_request_id"
        const val KEY_AWAITING_NOTIFY = "awaiting_notify_permission"
    }
}
