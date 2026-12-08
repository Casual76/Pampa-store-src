package com.pampa.store.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.pampa.store.BuildConfig
import com.pampa.store.R
import com.pampa.store.data.AccentSource
import com.pampa.store.data.AppThemeMode
import com.pampa.store.data.Channel
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.enumOrDefault
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.qr.FluidQrLicenses
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidEngineLicenses
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
import dev.antigravity.fluidengine.ui.fluid.FluidGlassPreference
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidHero
import dev.antigravity.fluidengine.ui.fluid.FluidHeroMetric
import dev.antigravity.fluidengine.ui.fluid.FluidHeroMotif
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.fluidAppearanceSection
import dev.antigravity.fluidengine.ui.fluid.fluidLicensesSection
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
import dev.antigravity.fluidengine.ui.fluid.icons.CloudDownload
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Forum
import dev.antigravity.fluidengine.ui.fluid.icons.Groups
import dev.antigravity.fluidengine.ui.fluid.icons.Info
import dev.antigravity.fluidengine.ui.fluid.icons.Notifications
import dev.antigravity.fluidengine.ui.fluid.icons.NotificationsActive
import dev.antigravity.fluidengine.ui.fluid.icons.Person
import dev.antigravity.fluidengine.ui.fluid.icons.PriorityHigh
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.icons.Security
import dev.antigravity.fluidengine.ui.fluid.icons.Settings
import dev.antigravity.fluidengine.ui.fluid.icons.Sync
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone

/**
 * La scheda «Account», al posto di «Altro» (decisione D1 di Alessio): il posto dove arriverà l'Hub
 * Pampa Account e dove stanno già le impostazioni dello Store.
 *
 * L'ordine è quello dell'Hub: chi sei (Pampa Account, Fase 3), le persone (Fase 4), poi trasferimenti
 * e notifiche, l'aspetto, l'installazione, lo Store e le licenze. Le prime due sezioni sono pronte ma
 * **non fanno niente**: nessuna rete, nessuna chiamata a un server, nessuna identità o chiave creata.
 */
@Composable
fun AccountScreen(
    state: StoreUiState,
    onRefresh: () -> Unit,
    /** La sezione «Aspetto» riscrive le impostazioni dell'engine intere: chi le riceve le traduce in preferenze. */
    onAppearanceChange: (EngineSettings) -> Unit,
    onGlassPreferenceChange: (Float) -> Unit,
    onGlassMotionLightChange: (Boolean) -> Unit,
    onDefaultChannel: (Channel) -> Unit,
    onStoreChannel: (Channel) -> Unit,
    onAutoCheck: (Boolean) -> Unit,
    onCheckStoreUpdate: () -> Unit,
    onInstallStoreUpdate: () -> Unit,
    onOpenInstallSettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenTransfers: () -> Unit = {},
    onOpenNotificationCenter: () -> Unit = {},
    onOpenNotificationHealth: () -> Unit = {},
) {
    val preferences = state.preferences
    val themeMode = enumOrDefault(preferences.themeMode, AppThemeMode.SYSTEM)
    val defaultChannel = enumOrDefault(preferences.defaultChannel, Channel.STABLE)
    val storeChannel = enumOrDefault(preferences.storeUpdateChannel, Channel.STABLE)
    val channelLabels = Channel.entries.associateWith { channelLabel(it) }
    val activeTransfers = state.updateQueue.activeCount()
    var accountInfo by rememberSaveable { mutableStateOf(false) }
    val refreshLabel = stringResource(R.string.action_refresh_catalog)

    FluidScreen(
        title = stringResource(R.string.tab_account),
        subtitle = stringResource(R.string.account_subtitle),
        titleFacets = listOf(themeModeLabel(themeMode), selectedAccentLabel(state)),
        isRefreshing = state.isRefreshing,
        onRefresh = onRefresh,
        ambient = FluidAmbient(tone = FluidHeroTone.Secondary, motif = FluidHeroMotif.Dots),
        toolbar = {
            button(StoreToolbarIds.Refresh, FluidIcons.Refresh, refreshLabel, onClick = onRefresh)
        },
    ) {
        // Pampa Account: pronto per l'accesso (Fase 3). Oggi dice solo che non sei connesso, e perché.
        item {
            FluidHero(
                tone = FluidHeroTone.Secondary,
                motif = FluidHeroMotif.Dots,
                eyebrow = stringResource(R.string.account_hero_eyebrow),
                value = stringResource(R.string.account_hero_value),
                title = stringResource(R.string.account_hero_title),
                description = stringResource(R.string.account_hero_description),
                icon = FluidIcons.Person,
                metrics = listOf(
                    FluidHeroMetric(stringResource(R.string.account_metric_status), stringResource(R.string.account_status_signed_out)),
                    FluidHeroMetric(stringResource(R.string.account_metric_devices), "—"),
                ),
                actionLabel = stringResource(R.string.account_hero_action),
                onAction = { accountInfo = true },
                modifier = Modifier.testTag("account-hero"),
            )
        }

        // Persone e chat: la voce riepilogativa (Fase 4). Nessuna identità, nessuna chiave.
        item { FluidSectionHeader(stringResource(R.string.account_people_header), detail = stringResource(R.string.account_people_detail)) }
        item {
            FluidListGroup(glass = true, modifier = Modifier.testTag("account-people")) {
                FluidListRow(
                    title = stringResource(R.string.account_people_title),
                    subtitle = stringResource(R.string.account_people_subtitle),
                    tone = FluidTone.Info,
                    leading = { Icon(FluidIcons.Groups, contentDescription = null) },
                    badge = { FluidGlassBadge(text = stringResource(R.string.badge_soon)) },
                    disclosure = false,
                )
                FluidListDivider()
                FluidListRow(
                    title = stringResource(R.string.account_chat_title),
                    subtitle = stringResource(R.string.account_chat_subtitle),
                    tone = FluidTone.Info,
                    leading = { Icon(FluidIcons.Forum, contentDescription = null) },
                    badge = { FluidGlassBadge(text = stringResource(R.string.badge_soon)) },
                    disclosure = false,
                )
            }
        }

        item { FluidSectionHeader(stringResource(R.string.account_transfers_header), detail = stringResource(R.string.account_transfers_detail)) }
        item {
            FluidListGroup(glass = true, modifier = Modifier.testTag("account-transfers")) {
                FluidListRow(
                    title = stringResource(R.string.action_transfers),
                    subtitle = if (activeTransfers > 0) {
                        pluralStringResource(R.plurals.badge_transfers, activeTransfers, activeTransfers)
                    } else {
                        stringResource(R.string.account_transfers_idle)
                    },
                    tone = FluidTone.Primary,
                    leading = { Icon(FluidIcons.CloudDownload, contentDescription = null) },
                    badge = if (activeTransfers > 0) {
                        { FluidGlassBadge(count = activeTransfers) }
                    } else {
                        null
                    },
                    onClick = onOpenTransfers,
                )
                FluidListDivider()
                FluidListRow(
                    title = stringResource(R.string.account_notifications_title),
                    subtitle = stringResource(R.string.account_notifications_subtitle),
                    tone = FluidTone.Info,
                    leading = { Icon(FluidIcons.Notifications, contentDescription = null) },
                    onClick = onOpenNotificationCenter,
                )
                FluidListDivider()
                FluidListRow(
                    title = stringResource(R.string.account_notifications_health_title),
                    subtitle = stringResource(R.string.account_notifications_health_subtitle),
                    tone = FluidTone.Warning,
                    leading = { Icon(FluidIcons.PriorityHigh, contentDescription = null) },
                    onClick = onOpenNotificationHealth,
                )
                FluidListDivider()
                FluidListRow(
                    title = stringResource(R.string.account_android_notifications_title),
                    subtitle = stringResource(
                        if (state.notificationsEnabled) {
                            R.string.account_android_notifications_on
                        } else {
                            R.string.account_android_notifications_off
                        },
                    ),
                    meta = stringResource(R.string.account_check_every_six_hours),
                    tone = if (state.notificationsEnabled) FluidTone.Success else FluidTone.Warning,
                    leading = { Icon(FluidIcons.NotificationsActive, contentDescription = null) },
                    badge = {
                        FluidStatusBadge(
                            stringResource(if (state.notificationsEnabled) R.string.status_active else R.string.status_configure),
                            tone = if (state.notificationsEnabled) FluidTone.Success else FluidTone.Warning,
                        )
                    },
                    // Il permesso si concede una volta sola: dopo un rifiuto Android non mostra piu'
                    // il dialogo, e l'unica strada che resta sono le impostazioni di sistema.
                    onClick = onOpenNotificationSettings,
                )
            }
        }

        // Tema, accento, aptica, cursore del vetro e luce in movimento: la sezione è dell'engine (la
        // stessa di ogni app Pampa). Nebula 76 è il marchio: il selettore offre gli altri.
        fluidAppearanceSection(
            settings = preferences.toEngineSettings(),
            onSettingsChange = onAppearanceChange,
            brand = PampaBrand,
            presets = PampaSelectablePresets,
            glass = true,
            glassPreference = preferences.glassPreference.sanitizedGlassPreference() ?: FluidGlassPreference.Default,
            onGlassPreferenceChange = onGlassPreferenceChange,
            glassMotionLight = preferences.glassMotionLight,
            onGlassMotionLightChange = onGlassMotionLightChange,
        )

        item { FluidSectionHeader(title = stringResource(R.string.account_install_header), detail = stringResource(R.string.account_install_detail)) }
        item {
            FluidListGroup(glass = true, modifier = Modifier.testTag("account-install")) {
                FluidListRow(
                    title = stringResource(R.string.account_default_channel),
                    subtitle = stringResource(R.string.account_default_channel_detail),
                    tone = FluidTone.Info,
                    leading = { Icon(FluidIcons.Download, contentDescription = null) },
                    disclosure = false,
                )
                ChannelTabs(defaultChannel, onDefaultChannel, channelLabels, "account-default-channel")
                FluidListDivider()
                FluidListRow(
                    title = stringResource(R.string.account_unknown_sources),
                    subtitle = stringResource(
                        if (state.prerequisites.canInstallPackages) {
                            R.string.account_unknown_sources_on
                        } else {
                            R.string.account_unknown_sources_off
                        },
                    ),
                    tone = if (state.prerequisites.canInstallPackages) FluidTone.Success else FluidTone.Warning,
                    leading = { Icon(FluidIcons.Security, contentDescription = null) },
                    badge = {
                        FluidStatusBadge(
                            stringResource(if (state.prerequisites.canInstallPackages) R.string.status_active else R.string.status_configure),
                            tone = if (state.prerequisites.canInstallPackages) FluidTone.Success else FluidTone.Warning,
                        )
                    },
                    onClick = onOpenInstallSettings,
                )
            }
        }

        item { FluidSectionHeader(title = stringResource(R.string.account_store_header), detail = stringResource(R.string.account_store_detail)) }
        item {
            val storeUpdate = state.storeUpdate
            FluidListGroup(glass = true, modifier = Modifier.testTag("account-store")) {
                // Il controllo a mano vive qui: è la sezione in cui si viene a cercarlo, ed è l'unico
                // punto in cui la risposta — anche quando è "niente di nuovo" — viene detta.
                FluidListRow(
                    title = if (storeUpdate != null) {
                        stringResource(R.string.account_store_update_to, storeUpdate.version.version)
                    } else {
                        stringResource(R.string.action_check_updates)
                    },
                    subtitle = when {
                        storeUpdate != null -> stringResource(R.string.account_store_update_tap)
                        state.isRefreshing -> stringResource(R.string.account_store_checking)
                        !preferences.autoCheckStoreUpdates -> stringResource(R.string.account_store_manual)
                        else -> stringResource(R.string.account_store_up_to_date, channelLabels.getValue(storeChannel))
                    },
                    tone = if (storeUpdate != null) FluidTone.Primary else FluidTone.Neutral,
                    leading = {
                        Icon(if (storeUpdate != null) FluidIcons.Download else FluidIcons.Refresh, contentDescription = null)
                    },
                    badge = {
                        FluidStatusBadge(
                            stringResource(if (storeUpdate != null) R.string.status_update else R.string.status_check),
                            tone = if (storeUpdate != null) FluidTone.Primary else FluidTone.Info,
                        )
                    },
                    onClick = if (storeUpdate != null) onInstallStoreUpdate else onCheckStoreUpdate,
                )
                FluidListDivider()
                FluidToggleRow(
                    title = stringResource(R.string.account_auto_check),
                    subtitle = stringResource(R.string.account_auto_check_detail),
                    checked = preferences.autoCheckStoreUpdates,
                    onCheckedChange = onAutoCheck,
                    tone = FluidTone.Primary,
                    leading = { Icon(FluidIcons.Sync, contentDescription = null) },
                )
                FluidListDivider()
                FluidListRow(
                    title = stringResource(R.string.account_store_channel),
                    subtitle = channelLabels.getValue(storeChannel),
                    tone = FluidTone.Neutral,
                    leading = { Icon(FluidIcons.Settings, contentDescription = null) },
                    disclosure = false,
                )
                ChannelTabs(storeChannel, onStoreChannel, channelLabels, "account-store-channel")
                FluidListDivider()
                FluidListRow(
                    title = stringResource(R.string.account_installed_version),
                    subtitle = BuildConfig.VERSION_NAME,
                    tone = FluidTone.Neutral,
                    leading = { Icon(FluidIcons.Info, contentDescription = null) },
                    disclosure = false,
                )
                FluidListDivider()
                FluidListRow(
                    title = stringResource(R.string.account_catalog),
                    subtitle = listOf(
                        pluralStringResource(R.plurals.facet_apps, state.apps.size, state.apps.size),
                        pluralStringResource(R.plurals.facet_installed, state.installedCount, state.installedCount),
                        pluralStringResource(R.plurals.facet_updatable, state.updateCount, state.updateCount),
                    ).joinToString(" • "),
                    meta = stringResource(if (state.isUsingCache) R.string.account_catalog_cache else R.string.account_catalog_online),
                    tone = if (state.isUsingCache) FluidTone.Warning else FluidTone.Success,
                    leading = { Icon(FluidIcons.CheckCircle, contentDescription = null) },
                    disclosure = false,
                )
            }
        }

        item { FluidSectionFootnote(stringResource(R.string.account_android_only)) }

        // Le opere di terzi che l'APK porta dentro: l'engine (vetro, font, LibrePods), il QR (ZXing) e
        // quelle dello Store, col permesso della GPL-3.0 § 7 per i moduli opzionali di Google. Le
        // licenze chiedono che l'avviso viaggi con la distribuzione.
        fluidLicensesSection(
            licences = FluidEngineLicenses + FluidQrLicenses + StoreThirdPartyLicenses,
            glass = true,
        )
        item {
            FluidSectionFootnote(
                stringResource(R.string.licenses_gpl_section7),
                modifier = Modifier.testTag("account-gpl-section7"),
            )
        }
    }

    if (accountInfo) {
        FluidAlert(
            onDismissRequest = { accountInfo = false },
            title = stringResource(R.string.account_info_title),
            icon = FluidIcons.Person,
            message = stringResource(R.string.account_info_message),
            actions = listOf(FluidAlertAction(stringResource(R.string.action_ok), { accountInfo = false })),
        )
    }
}

/** Il canale come schede di vetro, centrate sotto la riga che lo spiega. */
@Composable
private fun ChannelTabs(
    selected: Channel,
    onSelect: (Channel) -> Unit,
    labels: Map<Channel, String>,
    tag: String,
) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        FluidGlassTabs(
            options = Channel.entries,
            selected = selected,
            onSelect = onSelect,
            label = { labels.getValue(it) },
            modifier = Modifier.testTag(tag),
        )
    }
}

@Composable
private fun themeModeLabel(mode: AppThemeMode): String = stringResource(
    when (mode) {
        AppThemeMode.SYSTEM -> R.string.theme_system
        AppThemeMode.LIGHT -> R.string.theme_light
        AppThemeMode.DARK -> R.string.theme_dark
    },
)

@Composable
private fun selectedAccentLabel(state: StoreUiState): String =
    if (enumOrDefault(state.preferences.accentSource, AccentSource.PRESET) == AccentSource.DYNAMIC) {
        stringResource(R.string.accent_material_you)
    } else {
        state.preferences.selectedAccentPreset().label
    }
