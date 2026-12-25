package com.pampa.store

import android.content.Intent
import android.net.Uri
import com.pampa.store.data.currentWatchTrust
import com.pampa.store.platform.StoreNotifications
import dev.antigravity.fluidengine.account.AccountSections
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistClientConfig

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
        /** Fase 4 · «Persone e rubrica» (`pampastore://account/people`). */
        People(SECTION_PEOPLE),
        /** F7 Mail · Aggiunta rapida persona (`section = people.add`, `pampastore://account/people.add`). */
        PeopleAdd(SECTION_PEOPLE_ADD),
        /** Fase 4 · «Chat e permessi» (`pampastore://account/chat`). */
        Chat(SECTION_CHAT),
    }

    /** F7 Mail · Dettaglio contatto da `section = people` + extra `pid` (`pampastore://account/people/pid/<pid>`). */
    data class PeopleContact(val pid: String) : StoreDestination

    data object WatchSetup : StoreDestination
    data class UnknownWatch(val packageName: String) : StoreDestination

    data class App(val packageName: String, val watchPackageName: String? = null) : StoreDestination
}

internal val StoreDestination.opensWatch: Boolean
    get() = this == StoreDestination.WatchSetup || this is StoreDestination.UnknownWatch || this is StoreDestination.App && watchPackageName != null

/** Pagine che senza account non hanno niente da mostrare. L'aspetto e i luoghi funzionano anche senza. */
internal val StoreDestination.needsAccount: Boolean
    get() = this is StoreDestination.PeopleContact ||
        this is StoreDestination.AccountSection && this != StoreDestination.AccountSection.Appearance && this != StoreDestination.AccountSection.Places

/** Le sezioni dello Store che `engine-account` non nomina ancora: persone, aggiunta persona e Chat. */
internal const val SECTION_PEOPLE = "people"
internal const val SECTION_PEOPLE_ADD = "people.add"
internal const val SECTION_CHAT = "chat"
internal const val EXTRA_PID = "pid"

internal object StoreDeepLinks {
    private const val Scheme = "pampastore"
    private const val SegmentPid = "pid"
    const val UPDATES = "$Scheme://updates"

    fun destination(intent: Intent): StoreDestination? {
        val uri = intent.data
        if (intent.action == Intent.ACTION_VIEW && uri?.scheme == Scheme) {
            return when {
                uri.toString() == "pampastore://watch" -> StoreDestination.WatchSetup
                uri.encodedAuthority == "watch" -> uri.pathSegments.singleOrNull()?.takeIf {
                    it.length <= 255 && packagePattern.matches(it) && uri.toString() == "pampastore://watch/$it"
                }?.let { variant ->
                    currentWatchTrust.catalogPackageName(variant)?.let { StoreDestination.App(it, variant) }
                        ?: StoreDestination.UnknownWatch(variant)
                }
                uri.host == AiAssistClientConfig.StoreSectionApp -> app(uri.pathSegments.singleOrNull())
                uri.host == AccountSections.ACCOUNT && uri.pathSegments.size == 1 -> section(uri.pathSegments.single())
                uri.host == AccountSections.ACCOUNT &&
                    uri.pathSegments.size == 3 &&
                    uri.pathSegments[0] == SECTION_PEOPLE &&
                    uri.pathSegments[1] == SegmentPid -> validPid(uri.pathSegments[2])?.let(StoreDestination::PeopleContact)
                else -> (section(uri.host) ?: tab(uri.host))?.takeIf { uri.pathSegments.isEmpty() }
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

    fun openDestination(intent: Intent): StoreDestination? {
        val sec = intent.safeStringExtra(AiAssistClientConfig.StoreExtraSection)
        if (sec == SECTION_PEOPLE) {
            val pid = validPid(intent.safeStringExtra(EXTRA_PID))
            return if (pid != null) StoreDestination.PeopleContact(pid) else StoreDestination.AccountSection.People
        }
        return section(sec) ?: accountDestination(intent)
    }

    private fun section(value: String?): StoreDestination.AccountSection? =
        StoreDestination.AccountSection.entries.firstOrNull { it.section == value }

    private fun validPid(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 && pidPattern.matches(it) }

    private fun Intent.safeStringExtra(key: String): String? = runCatching { getStringExtra(key) }.getOrNull()

    fun uri(destination: StoreDestination): Uri = Uri.Builder().scheme(Scheme).apply {
        when (destination) {
            StoreDestination.WatchSetup -> authority("watch")
            is StoreDestination.UnknownWatch -> authority("watch").appendPath(destination.packageName)
            is StoreDestination.Tab -> authority(destination.route)
            is StoreDestination.AccountSection -> authority(AccountSections.ACCOUNT).appendPath(destination.section)
            is StoreDestination.PeopleContact -> authority(AccountSections.ACCOUNT)
                .appendPath(SECTION_PEOPLE)
                .appendPath(SegmentPid)
                .appendPath(destination.pid)
            is StoreDestination.App -> if (destination.watchPackageName != null) {
                authority("watch").appendPath(destination.watchPackageName)
            } else {
                authority(AiAssistClientConfig.StoreSectionApp).appendPath(destination.packageName)
            }
        }
    }.build()

    /** Mantiene i collegamenti alla scheda già usati dalle versioni precedenti dello Store. */
    private fun tab(route: String?): StoreDestination.Tab? =
        StoreDestination.Tab.entries.firstOrNull { it.route == route }
            ?: StoreDestination.Tab.Account.takeIf { route in accountAliases }

    private val accountAliases = setOf("more", "signin", "google", "devices", "appearance", "places", SECTION_PEOPLE, SECTION_PEOPLE_ADD, SECTION_CHAT)

    private fun app(packageName: String?): StoreDestination.App? =
        packageName?.takeIf { it.length <= 255 && packagePattern.matches(it) }?.let { StoreDestination.App(it) }

    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val pidPattern = Regex("[A-Za-z0-9_\\-]+")
}
