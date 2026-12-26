package com.pampa.store.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pampa.store.BuildConfig
import com.pampa.store.R
import com.pampa.store.account.AccountOverview
import com.pampa.store.account.AccountStanding
import com.pampa.store.account.ConnectedApp
import com.pampa.store.account.SignInMethods
import com.pampa.store.account.StoreAccountHost
import com.pampa.store.account.StoreAccountState
import com.pampa.store.account.methods
import com.pampa.store.account.number
import com.pampa.store.account.standing
import com.pampa.store.data.AppThemeMode
import com.pampa.store.data.Channel
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.enumOrDefault
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButtonSize
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidColumnSection
import dev.antigravity.fluidengine.ui.fluid.FluidColumnsDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidMasonry
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidSkeletonRow
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.rememberFluidScreenMetrics
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone

/** Il riepilogo dell'account per questa pagina: lo tiene il controller, così tornando qui non lampeggia. */
@Composable
internal fun rememberAccountOverview(host: StoreAccountHost?, signedIn: Boolean): AccountOverview {
    host ?: return AccountOverview()
    val overview by host.controller.overview.collectAsStateWithLifecycle()
    LaunchedEffect(host, signedIn) { if (signedIn) host.controller.refreshOverview() }
    return overview
}

/**
 * La scheda Account: chi sei, la cosa da fare adesso se ce n'è una, poi un gruppo per argomento. Ogni riga dice che cosa c'è
 * dentro con i dati veri, o a parole finché non sono arrivati. Da fuori la stessa pagina ha un invito solo e le cose che
 * funzionano anche senza account.
 */
@Composable
internal fun AccountScreen(
    state: StoreUiState,
    onRefresh: () -> Unit,
    open: (String) -> Unit,
    /** `null` se un accesso c'è ma adesso non si legge. */
    account: AccountState? = AccountState.SignedOut,
    hub: StoreAccountState = StoreAccountState(),
    overview: AccountOverview = AccountOverview(),
    people: PeopleSummary? = null,
    /** Falso finché il portachiavi dell'account non è pronto: la pagina aspetta invece di dire «non sei entrato». */
    ready: Boolean = true,
    /** Perché l'accesso non si legge, quando [account] è `null`. */
    unreadable: HostSession.Why = HostSession.Why.RETRY,
    /** Riprova a leggere l'accesso: vero se adesso si legge. */
    onReread: suspend () -> Boolean = { true },
) {
    val profile = (account as? AccountState.SignedIn)?.profile
    val metrics = rememberFluidScreenMetrics()
    val offered = LocalAccountOffered.current
    val standing = hub.standing(if (profile?.recoverySession == true) SessionKind.RECOVERY else SessionKind.FULL)
    val body: @Composable ColumnScope.() -> Unit = {
        if (!ready) {
            FluidCard(glass = true) { FluidSkeletonRow() }
        } else if (account == null) {
            UnreadableCard(unreadable, onReread) { open(Routes.AccountSignIn) }
        } else if (profile == null) {
            if (hub.hasRemoteExit) {
                FluidInlineMessage(stringResource(R.string.hub_remote_exit), tone = FluidTone.Warning, glass = true)
            }
            if (offered) EntryCard(open)
        } else {
            // Senza rete gli altri avvisi non si possono sistemare: si dice solo quello.
            if (hub.unreachable && standing != AccountStanding.Tampered) {
                AccountOfflineCard(stringResource(R.string.acct_offline_text), hub.busy || hub.refreshing, onRefresh)
            } else {
                // Un'attesa ha la sua scheda, che dice quale: qui la voce generica non serve.
                standingWords(standing)?.takeIf { standing != AccountStanding.Protected && standing != AccountStanding.Waiting }?.let { words ->
                    AccountStatusCard(
                        words.glyph, stringResource(words.title),
                        standingText(standing, words, hub), hue = words.hue,
                        modifier = Modifier.testTag("account-notice"),
                        actions = if (hub.deletionStarted && standing == AccountStanding.Deleting) emptyList() else listOf(AccountAction(stringResource(words.action)) { open(words.route) }),
                    )
                }
                // Può non essere tua: si vede anche quando c'è altro da sistemare.
                for (wait in hub.waits) {
                    val label = stringResource(if (profile.recoverySession) R.string.acct_open_security else R.string.acct_wait_see)
                    WaitCard(wait, !profile.recoverySession, AccountAction(label, FluidButtonStyle.Tinted) { open(Routes.AccountSecurity) })
                }
            }
        }
        val columns = metrics.columns(maxColumns = 2)
        val cards = buildList {
            // In eliminazione, e col codice di recupero, il server chiude quasi tutto: resta quello che si può usare adesso. Cinque righe
            // con scritto «prima aggiungi una passkey» lo direbbero cinque volte, e la scheda in alto lo dice già.
            // A sessione finita non si apre niente: la scheda in alto dice come rientrare, o che non c'è più niente a cui tornare.
            val closed = hub.deleting || hub.sessionEnded
            if (ready && profile != null && profile.recoverySession && !closed) {
                add(FluidColumnSection("security") { SecuritySection(hub, overview, true, open) })
                add(FluidColumnSection("device") { LocalSection(open) })
            } else if (ready && profile != null && !closed) {
                add(FluidColumnSection("data") { DataSection(state, overview, open) })
                add(FluidColumnSection("security") { SecuritySection(hub, overview, false, open) })
                add(FluidColumnSection("people") {
                    AccountSection(stringResource(R.string.acct_people_header), Modifier.testTag("account-people")) {
                        PeopleAccountRows(people, hub, open)
                    }
                })
            } else if (ready && account != null) {
                add(FluidColumnSection("device") { LocalSection(open) })
            }
            add(FluidColumnSection("store") { StoreSection(state, open) })
        }
        if (columns <= 1) {
            cards.forEach { it.content() }
        } else {
            FluidMasonry(
                columns = columns,
                horizontalSpacing = FluidColumnsDefaults.Spacing,
                verticalSpacing = FluidScreenDefaults.ItemSpacing,
            ) {
                cards.forEach { it.content() }
            }
        }
    }
    AccountInk {
        if (ready && profile != null) {
            val since = hub.profile?.number("createdAt")
            val accountLabel = stringResource(R.string.account_hero_eyebrow)
            val name = profile.displayName
            val words = standingWords(standing)
            StoreAccountHeader(
                identity = profile.id,
                name = name,
                supporting = if (since != null) stringResource(R.string.acct_since, accountLongDay(since))
                    else accountLabel.takeUnless { name.isBlank() || name == it },
                badge = { words?.let { FluidStatusBadge(stringResource(it.badge), tone = it.tone) } },
                metrics = metrics,
                refreshing = state.isRefreshing,
                onRefresh = onRefresh,
                onProfile = { open(Routes.AccountProfile) },
                body = body,
            )
        } else {
            val refreshLabel = stringResource(R.string.acct_refresh)
            FluidScreen(
                title = stringResource(if (offered) R.string.tab_account else R.string.tab_settings),
                isRefreshing = state.isRefreshing,
                onRefresh = onRefresh,
                metrics = metrics,
                contentMaxWidth = LocalStoreLayout.current.contentMaxWidth,
                ambient = FluidAmbient(tone = FluidHeroTone.Secondary),
                toolbar = { button(StoreToolbarIds.Refresh, FluidIcons.Refresh, refreshLabel, onClick = onRefresh) },
            ) {
                item(key = "body") {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(FluidScreenDefaults.ItemSpacing),
                        content = body,
                    )
                }
            }
        }
    }
}

/** Sul fondo colorato della scheda il grigio dei testi secondari scende sotto 4,5:1, in chiaro: qui è un po' più scuro. */
@Composable
private fun AccountInk(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val light = colors.surface.luminance() > 0.5f
    MaterialTheme(
        colorScheme = if (light) colors.copy(onSurfaceVariant = lerp(colors.onSurfaceVariant, colors.onSurface, 0.2f)) else colors,
        content = content,
    )
}

/** L'invito: un'azione sola piena, il valore in una frase, il resto a lato. */
@Composable
private fun EntryCard(open: (String) -> Unit) = FluidCard(Modifier.testTag("account-entry"), glass = true) {
    Column(
        // Il secondo tasto è solo testo e porta già la sua aria: sotto ne basta poca.
        Modifier.fillMaxWidth().padding(start = 8.dp, top = 14.dp, end = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AccountConstellation(Modifier.padding(bottom = 10.dp))
        Text(
            stringResource(R.string.acct_entry_title),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineMedium.copy(lineBreak = LineBreak.Heading),
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.acct_entry_text),
            Modifier.widthIn(max = 420.dp),
            style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Paragraph),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Box(Modifier.widthIn(max = 420.dp).padding(top = 10.dp)) {
            AccountActions(
                listOf(
                    AccountAction(stringResource(R.string.acct_entry_create)) { open(Routes.AccountRegister) },
                    AccountAction(stringResource(R.string.acct_entry_have), FluidButtonStyle.Plain) { open(Routes.AccountSignIn) },
                ),
                FluidButtonSize.Large,
            )
        }
    }
}

/** Le cose che l'account tiene insieme, intorno a chi le possiede. Solo figura: le parole sono sotto. */
@Composable
internal fun AccountConstellation(modifier: Modifier = Modifier) =
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        AccountIcon(AccountGlyph.Places, size = 36.dp)
        AccountIcon(AccountGlyph.Backup, size = 48.dp)
        AccountIcon(AccountGlyph.Profile, size = 76.dp)
        AccountIcon(AccountGlyph.Devices, size = 48.dp)
        AccountIcon(AccountGlyph.People, size = 36.dp)
    }

@Composable
private fun DataSection(state: StoreUiState, overview: AccountOverview, open: (String) -> Unit) =
    AccountSection(stringResource(R.string.acct_data_header), Modifier.testTag("account-data")) {
        val apps = overview.apps?.filter(ConnectedApp::connected)
        AccountRow(
            AccountGlyph.Apps, stringResource(R.string.hub_apps), connectedAppsLabel(apps),
            // Su un telefono stretto tre icone manderebbero a capo il titolo: i nomi sono già nella riga.
            trailing = if (apps.isNullOrEmpty() || largeText() || LocalConfiguration.current.screenWidthDp < 400) null else ({ AppCluster(state, apps) }),
        ) { open(Routes.AccountApps) }
        FluidListDivider()
        AccountRow(
            AccountGlyph.Backup, stringResource(R.string.acct_sync_title),
            overview.backups.let { backups ->
                when {
                    backups == null -> stringResource(R.string.acct_sync_about)
                    backups.isEmpty() -> stringResource(R.string.acct_sync_no_backup)
                    else -> stringResource(R.string.acct_sync_last, backups.first().name, accountMoment(backups.first().createdAt))
                }
            },
            // Lo spazio della sincronizzazione, a parte dai backup: il server li conta così.
            meta = overview.sync?.let { stringResource(R.string.acct_sync_space, spaceLabel(it.bytes, it.cap)) },
        ) { open(Routes.AccountBackup) }
        FluidListDivider()
        PlacesRow(open)
    }

@Composable
private fun PlacesRow(open: (String) -> Unit) =
    AccountRow(AccountGlyph.Places, stringResource(R.string.hub_places), stringResource(R.string.acct_places_about)) { open(Routes.AccountPlaces) }

/** Le prime tre app: si riconoscono prima di leggerle. */
@Composable
private fun AppCluster(state: StoreUiState, apps: List<ConnectedApp>) =
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (app in apps.take(3)) AccountAppIcon(app.packageName, app.name, state.iconUrl(app.packageName), size = 24.dp)
    }

internal fun StoreUiState.iconUrl(packageName: String): String =
    apps.firstOrNull { it.entry.packageName == packageName }?.entry?.iconUrl.orEmpty()

@Composable
private fun connectedAppsLabel(apps: List<ConnectedApp>?): String = when {
    apps == null -> stringResource(R.string.acct_apps_about)
    apps.isEmpty() -> stringResource(R.string.acct_apps_none)
    apps.size == 1 -> apps[0].name
    apps.size == 2 -> stringResource(R.string.acct_two, apps[0].name, apps[1].name)
    else -> pluralStringResource(R.plurals.acct_apps_more, apps.size - 2, apps[0].name, apps[1].name, apps.size - 2)
}

@Composable
private fun SecuritySection(hub: StoreAccountState, overview: AccountOverview, recovering: Boolean, open: (String) -> Unit) =
    AccountSection(stringResource(R.string.hub_security), Modifier.testTag("account-security")) {
        AccountRow(
            AccountGlyph.Security, stringResource(R.string.acct_access_title),
            if (hub.profile == null) stringResource(R.string.acct_access_about) else methodsLabel(hub.methods),
        ) { open(Routes.AccountSecurity) }
        FluidListDivider()
        val devices = overview.devices
        AccountRow(
            AccountGlyph.Devices, stringResource(R.string.hub_devices),
            when {
                devices.isNullOrEmpty() -> stringResource(R.string.acct_devices_about)
                devices.size == 1 -> stringResource(R.string.acct_devices_one)
                else -> pluralStringResource(R.plurals.acct_devices_more, devices.size - 1, devices.size - 1)
            },
        ) { open(Routes.AccountDevices) }
        if (!recovering) {
            FluidListDivider()
            AccountRow(AccountGlyph.Activity, stringResource(R.string.acct_activity_title), stringResource(R.string.acct_activity_about)) {
                open(Routes.AccountActivity)
            }
        }
    }

/** «2 passkey, Google, codice di recupero»: solo i modi che ci sono davvero. */
@Composable
internal fun methodsLabel(methods: SignInMethods): String {
    val parts = buildList {
        methods.passkeys?.takeIf { it > 0 }?.let { add(pluralStringResource(R.plurals.acct_passkeys, it, it)) }
        if (methods.google) add(stringResource(R.string.hub_google))
        if (methods.recovery) add(stringResource(R.string.acct_recovery_inline))
    }
    return if (parts.isEmpty()) stringResource(R.string.acct_access_about) else parts.joinToString(", ")
}

/** Quello che si può sistemare anche senza account. */
@Composable
private fun LocalSection(open: (String) -> Unit) =
    AccountSection(stringResource(R.string.acct_local_header), Modifier.testTag("account-local")) {
        PlacesRow(open)
        FluidListDivider()
        AccountRow(AccountGlyph.AppLock, stringResource(R.string.acct_lock_title), stringResource(R.string.acct_lock_about)) { open(Routes.AccountSecurity) }
    }

@Composable
private fun StoreSection(state: StoreUiState, open: (String) -> Unit) =
    AccountSection(stringResource(R.string.app_name), Modifier.testTag("account-store")) {
        AccountRow(AccountGlyph.Appearance, stringResource(R.string.acct_appearance_title),
            // Com'è adesso, non che cosa c'è dentro: si legge senza aprire.
            stringResource(
                when (enumOrDefault(state.preferences.themeMode, AppThemeMode.SYSTEM)) {
                    AppThemeMode.SYSTEM -> R.string.acct_theme_system
                    AppThemeMode.LIGHT -> R.string.acct_theme_light
                    AppThemeMode.DARK -> R.string.acct_theme_dark
                },
            ),
        ) {
            open(Routes.AccountAppearance)
        }
        FluidListDivider()
        val active = state.updateQueue.activeCount()
        AccountRow(
            AccountGlyph.Downloads, stringResource(R.string.acct_downloads_title),
            if (active > 0) pluralStringResource(R.plurals.badge_transfers, active, active)
            else stringResource(if (state.notificationsEnabled) R.string.acct_notifications_on else R.string.acct_downloads_about),
            chip = if (state.notificationsEnabled) null else AccountChip(stringResource(R.string.acct_notifications_off), FluidTone.Warning),
            trailing = if (active > 0) ({ FluidGlassBadge(count = active) }) else null,
        ) { open(Routes.StoreDownloads) }
        FluidListDivider()
        val update = state.storeUpdate
        AccountRow(
            AccountGlyph.Store, stringResource(R.string.acct_settings_title),
            if (update != null) stringResource(R.string.acct_settings_update, update.version.version)
            else stringResource(
                R.string.acct_settings_about, BuildConfig.VERSION_NAME,
                channelLabel(enumOrDefault(state.preferences.storeUpdateChannel, Channel.STABLE)),
            ),
            chip = if (state.prerequisites.canInstallPackages) null else AccountChip(stringResource(R.string.status_configure), FluidTone.Warning),
        ) { open(Routes.StoreSettings) }
    }
