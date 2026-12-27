package com.pampa.store.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pampa.store.BuildConfig
import com.pampa.store.R
import com.pampa.store.data.Channel
import com.pampa.store.data.STORE_APP_ID
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.enumOrDefault
import dev.antigravity.fluidengine.qr.FluidQrLicenses
import dev.antigravity.fluidengine.ui.fluid.FluidEngineLicenses
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.fluidLicensesSection
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidTone

/** Gli scaricamenti, gli avvisi e che cosa può fermarli: le quattro righe che stavano in fondo alla scheda Account. */
@Composable
internal fun StoreDownloadsPage(
    state: StoreUiState,
    back: () -> Unit,
    open: (String) -> Unit,
    onOpenNotificationSettings: () -> Unit,
) = HubScreen(R.string.acct_downloads_title, back) {
    item {
        AccountSection(null, Modifier.testTag("account-transfers")) {
            val active = state.updateQueue.activeCount()
            AccountRow(
                AccountGlyph.Downloads, stringResource(R.string.action_transfers),
                if (active > 0) pluralStringResource(R.plurals.badge_transfers, active, active) else stringResource(R.string.account_transfers_idle),
                trailing = if (active > 0) ({ FluidGlassBadge(count = active) }) else null,
            ) { open(Routes.Transfers) }
        }
    }
    item {
        AccountSection(stringResource(R.string.acct_notifications_header), footnote = stringResource(R.string.account_check_every_six_hours)) {
            AccountRow(
                AccountGlyph.Notifications, stringResource(R.string.account_notifications_title), stringResource(R.string.account_notifications_subtitle),
            ) { open(Routes.Notifications) }
            FluidListDivider()
            val on = state.notificationsEnabled
            AccountRow(
                AccountGlyph.Settings, stringResource(R.string.account_android_notifications_title),
                stringResource(if (on) R.string.account_android_notifications_on else R.string.account_android_notifications_off),
                chip = AccountChip(stringResource(if (on) R.string.acct_chip_on else R.string.status_configure), if (on) FluidTone.Success else FluidTone.Warning),
                // Il permesso si concede una volta sola: dopo un rifiuto Android non mostra più il dialogo, e resta questa strada.
                onClick = onOpenNotificationSettings,
            )
            FluidListDivider()
            AccountRow(
                AccountGlyph.Warning, stringResource(R.string.account_notifications_health_title),
                stringResource(R.string.account_notifications_health_subtitle),
            ) { open(Routes.NotificationHealth) }
        }
    }
}

/** Le impostazioni dello Store, fuori dalla scheda Account: aggiornamenti, installazione, orologio, catalogo e licenze. */
@Composable
internal fun StoreSettingsPage(
    state: StoreUiState,
    back: () -> Unit,
    open: (String) -> Unit,
    onDefaultChannel: (Channel) -> Unit,
    onStoreChannel: (Channel) -> Unit,
    onAutoCheck: (Boolean) -> Unit,
    onCheckStoreUpdate: () -> Unit,
    onInstallStoreUpdate: () -> Unit,
    onOpenInstallSettings: () -> Unit,
    onUnlockAccount: () -> Unit = {},
) {
    val preferences = state.preferences
    val offered = LocalAccountOffered.current
    var taps by remember { mutableIntStateOf(0) }
    val defaultChannel = enumOrDefault(preferences.defaultChannel, Channel.STABLE)
    val storeChannel = enumOrDefault(preferences.storeUpdateChannel, Channel.STABLE)
    val labels = Channel.entries.associateWith { channelLabel(it) }
    val update = state.storeUpdate
    // L'aggiornamento chiesto da qui: la riga toccata dice a che punto è, e perché si è fermato.
    val work = state.updateQueue.firstOrNull { update != null && it.appId == STORE_APP_ID && !it.isDone }
    HubScreen(R.string.acct_settings_title, back) {
        item {
            AccountSection(stringResource(R.string.acct_updates_header), Modifier.testTag("store-updates")) {
                // Il controllo a mano vive qui: è l'unico punto in cui la risposta — anche «niente di nuovo» — viene detta.
                AccountRow(
                    AccountGlyph.Store,
                    if (update != null) stringResource(R.string.account_store_update_to, update.version.version) else stringResource(R.string.action_check_updates),
                    when {
                        work != null -> queueSubtitle(work)
                        update != null -> stringResource(R.string.account_store_update_tap)
                        state.isRefreshing -> stringResource(R.string.account_store_checking)
                        !preferences.autoCheckStoreUpdates -> stringResource(R.string.account_store_manual)
                        else -> stringResource(R.string.account_store_up_to_date, labels.getValue(storeChannel))
                    },
                    chip = work?.let { AccountChip(downloadLabel(it.state), downloadTone(it.state)) }
                        ?: update?.let { AccountChip(stringResource(R.string.status_update), FluidTone.Primary) },
                    onClick = if (update != null) onInstallStoreUpdate else onCheckStoreUpdate,
                )
                FluidListDivider()
                FluidToggleRow(
                    title = stringResource(R.string.account_auto_check),
                    subtitle = stringResource(R.string.account_auto_check_detail),
                    checked = preferences.autoCheckStoreUpdates,
                    onCheckedChange = onAutoCheck,
                    leading = { AccountIcon(AccountGlyph.Sync) },
                    leadingTile = false,
                )
                FluidListDivider()
                AccountRow(AccountGlyph.Channel, stringResource(R.string.account_store_channel), stringResource(R.string.acct_channel_about))
                ChannelTabs(storeChannel, onStoreChannel, labels, "account-store-channel")
            }
        }
        if (work?.needsPermission == true && !state.prerequisites.canInstallPackages) {
            item { InstallPermissionNotice(blocked = true, onOpenInstallSettings) }
        }
        item {
            AccountSection(stringResource(R.string.acct_install_header), Modifier.testTag("account-install")) {
                val allowed = state.prerequisites.canInstallPackages
                AccountRow(
                    AccountGlyph.Install, stringResource(R.string.account_unknown_sources),
                    stringResource(if (allowed) R.string.account_unknown_sources_on else R.string.account_unknown_sources_off),
                    // Quando va tutto bene lo dice già la frase: il segno serve solo se manca qualcosa.
                    chip = if (allowed) null else AccountChip(stringResource(R.string.status_configure), FluidTone.Warning),
                    onClick = onOpenInstallSettings,
                )
                if (state.watchReady) {
                    FluidListDivider()
                    AccountRow(AccountGlyph.Watch, stringResource(R.string.wrist_title), stringResource(R.string.acct_watch_about)) { open(Routes.WatchSetup) }
                }
                FluidListDivider()
                AccountRow(AccountGlyph.Channel, stringResource(R.string.account_default_channel), stringResource(R.string.account_default_channel_detail))
                ChannelTabs(defaultChannel, onDefaultChannel, labels, "account-default-channel")
            }
        }
        item {
            AccountSection(stringResource(R.string.acct_about_header)) {
                AccountRow(
                    AccountGlyph.Info, stringResource(R.string.account_installed_version), BuildConfig.VERSION_NAME, disclosure = false,
                    // Chi ha già l'account e cambia telefono prima che apra per tutti: sette tocchi, come le opzioni sviluppatore.
                    onClick = if (offered) null else ({ if (++taps == UnlockTaps) onUnlockAccount() }),
                )
                FluidListDivider()
                AccountRow(
                    AccountGlyph.Apps, stringResource(R.string.account_catalog),
                    listOf(
                        pluralStringResource(R.plurals.facet_apps, state.apps.size, state.apps.size),
                        pluralStringResource(R.plurals.facet_installed, state.installedCount, state.installedCount),
                        pluralStringResource(R.plurals.facet_updatable, state.updateCount, state.updateCount),
                    ).joinToString(" • "),
                    chip = if (state.isUsingCache) AccountChip(stringResource(R.string.account_catalog_cache), FluidTone.Warning) else null,
                )
            }
        }
        // Le opere di terzi che l'APK porta dentro: l'engine (vetro, font, LibrePods), il QR (ZXing) e quelle dello Store. Le
        // licenze chiedono che l'avviso viaggi con l'app.
        fluidLicensesSection(licences = FluidEngineLicenses + FluidQrLicenses + StoreThirdPartyLicenses, glass = true)
        item {
            FluidSectionFootnote(
                stringResource(if (BuildConfig.GOOGLE_LIBRARIES) R.string.licenses_gpl_section7 else R.string.licenses_gpl),
                modifier = Modifier.testTag("account-gpl"),
            )
        }
    }
}

internal const val UnlockTaps = 7

/** Il canale come schede di vetro, sotto le parole della riga che lo spiega. */
@Composable
private fun ChannelTabs(selected: Channel, onSelect: (Channel) -> Unit, labels: Map<Channel, String>, tag: String) =
    Box(Modifier.fillMaxWidth().padding(start = 72.dp, end = 16.dp, bottom = 16.dp), contentAlignment = Alignment.CenterStart) {
        FluidGlassTabs(
            options = Channel.entries,
            selected = selected,
            onSelect = onSelect,
            label = { labels.getValue(it) },
            modifier = Modifier.testTag(tag),
        )
    }
