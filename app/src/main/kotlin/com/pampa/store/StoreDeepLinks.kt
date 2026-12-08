package com.pampa.store

import android.content.Intent
import android.net.Uri
import com.pampa.store.platform.StoreNotifications
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistClientConfig

internal sealed interface StoreDestination {
    enum class Tab(val route: String) : StoreDestination {
        Home("home"),
        Catalog("catalog"),
        Updates(StoreNotifications.RouteUpdates),
        Account("account"),
    }

    data class App(val packageName: String) : StoreDestination
}

internal object StoreDeepLinks {
    private const val Scheme = "pampastore"
    const val UPDATES = "$Scheme://updates"

    fun destination(intent: Intent): StoreDestination? {
        val uri = intent.data
        if (intent.action == Intent.ACTION_VIEW && uri?.scheme == Scheme) {
            return if (uri.host == AiAssistClientConfig.StoreSectionApp) {
                app(uri.pathSegments.singleOrNull())
            } else {
                tab(uri.host)?.takeIf { uri.pathSegments.isEmpty() }
            }
        }
        return tab(intent.safeStringExtra(StoreNotifications.ExtraRoute)) ?: accountDestination(intent)
    }

    fun accountDestination(intent: Intent): StoreDestination? {
        val section = intent.safeStringExtra(AiAssistClientConfig.StoreExtraSection)
        return if (section == AiAssistClientConfig.StoreSectionApp) {
            app(intent.safeStringExtra(AiAssistClientConfig.StoreExtraApp))
        } else {
            tab(section)
        }
    }

    private fun Intent.safeStringExtra(key: String): String? = runCatching { getStringExtra(key) }.getOrNull()

    fun uri(destination: StoreDestination): Uri = Uri.Builder().scheme(Scheme).apply {
        when (destination) {
            is StoreDestination.Tab -> authority(destination.route)
            is StoreDestination.App -> authority(AiAssistClientConfig.StoreSectionApp).appendPath(destination.packageName)
        }
    }.build()

    /**
     * La scheda di una rotta. `more` è la scheda «Altro» fino alla 1.9.x: un collegamento salvato (o un'app
     * Pampa che non si è ancora aggiornata) arriva ad «Account», che ne ha preso il posto. Le sezioni
     * dell'Hub Account (accesso, Google, dispositivi, aspetto e luoghi comuni) aprono la stessa scheda,
     * pronta a scendere alla sezione quando l'Hub arriverà (Fase 3).
     */
    private fun tab(route: String?): StoreDestination.Tab? =
        StoreDestination.Tab.entries.firstOrNull { it.route == route }
            ?: StoreDestination.Tab.Account.takeIf { route in accountAliases }

    private val accountAliases = setOf("more", "signin", "google", "devices", "appearance", "places")

    private fun app(packageName: String?): StoreDestination.App? =
        packageName?.takeIf { it.length <= 255 && packagePattern.matches(it) }?.let(StoreDestination::App)

    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
}
