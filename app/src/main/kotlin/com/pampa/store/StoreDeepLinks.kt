package com.pampa.store

import android.content.Intent
import android.net.Uri
import com.pampa.store.platform.StoreNotifications
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistClientConfig
import dev.antigravity.fluidengine.account.AccountSections

internal sealed interface StoreDestination {
    enum class Tab(val route: String) : StoreDestination {
        Home("home"),
        Catalog("catalog"),
        Updates(StoreNotifications.RouteUpdates),
        Account("account"),
    }

    enum class AccountSection(val section: String) : StoreDestination {
        SignIn(AccountSections.SIGN_IN),
        Google(AccountSections.GOOGLE),
        Devices(AccountSections.DEVICES),
        Appearance(AccountSections.APPEARANCE),
        Places(AccountSections.PLACES),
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
            } else if (uri.host == AccountSections.ACCOUNT && uri.pathSegments.size == 1) {
                section(uri.pathSegments.single())
            } else {
                (section(uri.host) ?: tab(uri.host))?.takeIf { uri.pathSegments.isEmpty() }
            }
        }
        return tab(intent.safeStringExtra(StoreNotifications.ExtraRoute)) ?: openDestination(intent)
    }

    fun accountDestination(intent: Intent): StoreDestination? {
        val section = intent.safeStringExtra(AiAssistClientConfig.StoreExtraSection)
        return if (section == AiAssistClientConfig.StoreSectionApp) {
            app(intent.safeStringExtra(AiAssistClientConfig.StoreExtraApp))
        } else {
            tab(section)
        }
    }

    fun openDestination(intent: Intent): StoreDestination? =
        section(intent.safeStringExtra(AiAssistClientConfig.StoreExtraSection)) ?: accountDestination(intent)

    private fun section(value: String?): StoreDestination.AccountSection? =
        StoreDestination.AccountSection.entries.firstOrNull { it.section == value }

    private fun Intent.safeStringExtra(key: String): String? = runCatching { getStringExtra(key) }.getOrNull()

    fun uri(destination: StoreDestination): Uri = Uri.Builder().scheme(Scheme).apply {
        when (destination) {
            is StoreDestination.Tab -> authority(destination.route)
            is StoreDestination.AccountSection -> authority(AccountSections.ACCOUNT).appendPath(destination.section)
            is StoreDestination.App -> authority(AiAssistClientConfig.StoreSectionApp).appendPath(destination.packageName)
        }
    }.build()

    /** Mantiene i collegamenti alla scheda già usati dalle versioni precedenti dello Store. */
    private fun tab(route: String?): StoreDestination.Tab? =
        StoreDestination.Tab.entries.firstOrNull { it.route == route }
            ?: StoreDestination.Tab.Account.takeIf { route in accountAliases }

    private val accountAliases = setOf("more", "signin", "google", "devices", "appearance", "places")

    private fun app(packageName: String?): StoreDestination.App? =
        packageName?.takeIf { it.length <= 255 && packagePattern.matches(it) }?.let(StoreDestination::App)

    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
}
