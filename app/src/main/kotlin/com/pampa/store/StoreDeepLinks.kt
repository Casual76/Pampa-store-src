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
        More("more"),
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

    private fun tab(route: String?) = StoreDestination.Tab.entries.firstOrNull { it.route == route }

    private fun app(packageName: String?): StoreDestination.App? =
        packageName?.takeIf { it.length <= 255 && packagePattern.matches(it) }?.let(StoreDestination::App)

    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
}
