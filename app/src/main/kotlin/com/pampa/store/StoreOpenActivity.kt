package com.pampa.store

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import com.pampa.store.account.StoreAccountHost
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class StoreOpenActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action != AccountProtocol.ACTION_OPEN) {
            finish()
        } else if (runCatching { PlacesConsent.isRequest(intent) }.getOrDefault(false)) {
            handleConsent()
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

    private var answering = false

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
}
