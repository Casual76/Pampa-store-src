package com.pampa.store.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pampa.store.BuildConfig
import com.pampa.store.R
import com.pampa.store.data.QueueEntry
import com.pampa.store.data.StoreUiState
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
import dev.antigravity.fluidengine.ui.fluid.FluidHero
import dev.antigravity.fluidengine.ui.fluid.FluidHeroMetric
import dev.antigravity.fluidengine.ui.fluid.FluidHeroMotif
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidLoadingBlock
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.icons.CloudDownload
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GridView
import dev.antigravity.fluidengine.ui.fluid.icons.Person
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidTone
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: StoreUiState,
    onRefresh: () -> Unit,
    onOpenApp: (String) -> Unit,
    onOpenCatalog: () -> Unit,
    onShowUpdates: () -> Unit,
    onLaunchApp: (String) -> Unit,
    onOpenAccount: () -> Unit = {},
    onOpenTransfers: () -> Unit = {},
) {
    val layout = LocalStoreLayout.current
    val installed = state.apps.filter { it.installedVersion != null }
    val shownApps = installed.ifEmpty { state.apps.take(4) }
    val pending = state.updateCount + if (state.storeUpdate != null) 1 else 0
    val activeTransfers = state.updateQueue.activeCount()
    val heroValue = if (state.updateCount > 0) state.updateCount.toString() else state.installedCount.toString()
    val heroTitle = if (state.updateCount > 0) {
        pluralStringResource(R.plurals.updates_ready, state.updateCount)
    } else {
        stringResource(R.string.home_hero_collection)
    }
    val heroDescription = stringResource(
        if (state.updateCount > 0) R.string.home_hero_updates_description else R.string.home_hero_description,
    )
    val refreshLabel = stringResource(R.string.action_refresh_catalog)
    val transfersLabel = stringResource(R.string.action_transfers)
    val accountLabel = stringResource(R.string.tab_account)

    FluidScreen(
        title = stringResource(R.string.app_name),
        subtitle = homeSubtitle(state.lastUpdatedAt, state.isUsingCache),
        titleFacets = listOf(
            pluralStringResource(R.plurals.facet_apps, state.apps.size, state.apps.size),
            pluralStringResource(R.plurals.facet_updates, state.updateCount, state.updateCount),
        ),
        isRefreshing = state.isRefreshing,
        onRefresh = onRefresh,
        contentMaxWidth = layout.contentMaxWidth,
        // Il fondale della pagina. Serve perche' il vetro sopra una superficie piatta e' invisibile
        // per costruzione: una lente che rifrange un grigio uniforme produce un grigio uniforme.
        ambient = FluidAmbient(tone = FluidHeroTone.Primary, motif = FluidHeroMotif.Ripples),
        toolbar = {
            button(StoreToolbarIds.Refresh, FluidIcons.Refresh, refreshLabel, onClick = onRefresh)
            if (activeTransfers > 0) {
                button(
                    StoreToolbarIds.Transfers,
                    FluidIcons.CloudDownload,
                    transfersLabel,
                    onClick = onOpenTransfers,
                    badge = activeTransfers,
                )
            }
            button(StoreToolbarIds.Account, FluidIcons.Person, accountLabel, onClick = onOpenAccount)
        },
    ) {
        if (state.isLoading && state.apps.isEmpty()) {
            item { FluidLoadingBlock(modifier = Modifier.testTag("home-loading")) }
        } else {
            item {
                FluidHero(
                    tone = FluidHeroTone.Primary,
                    motif = FluidHeroMotif.Ripples,
                    eyebrow = stringResource(R.string.home_hero_eyebrow),
                    value = heroValue,
                    title = heroTitle,
                    description = heroDescription,
                    icon = FluidIcons.GridView,
                    metrics = listOf(
                        FluidHeroMetric(stringResource(R.string.metric_available), state.apps.size.toString(), onOpenCatalog),
                        FluidHeroMetric(stringResource(R.string.metric_installed), state.installedCount.toString(), onOpenCatalog),
                        FluidHeroMetric(stringResource(R.string.metric_beta), state.betaCount.toString(), onOpenCatalog),
                    ),
                    actionLabel = stringResource(
                        if (state.updateCount > 0) R.string.action_show_updates else R.string.action_open_catalog,
                    ),
                    onAction = if (state.updateCount > 0) onShowUpdates else onOpenCatalog,
                    modifier = Modifier.testTag("home-hero"),
                )
            }

            // Le evidenze in una riga di vetro: quello che è pronto, la cache offline, la versione dello
            // Store. Una FlowRow, così al 200% di testo vanno a capo invece di uscire dallo schermo.
            item {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().testTag("home-highlights"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (pending > 0) {
                        FluidGlassBadge(text = pluralStringResource(R.plurals.badge_updates_ready, pending, pending))
                    }
                    if (activeTransfers > 0) {
                        FluidGlassBadge(text = pluralStringResource(R.plurals.badge_transfers, activeTransfers, activeTransfers))
                    }
                    if (state.isUsingCache) {
                        FluidGlassBadge(text = stringResource(R.string.badge_offline))
                    }
                    FluidGlassBadge(text = stringResource(R.string.badge_store_version, BuildConfig.VERSION_NAME))
                }
            }

            state.storeUpdate?.let { update ->
                item {
                    FluidInlineMessage(
                        title = stringResource(R.string.home_store_update_title, update.version.version),
                        message = update.version.changelog.ifBlank { stringResource(R.string.home_store_update_message) },
                        tone = FluidTone.Primary,
                        onClick = onShowUpdates,
                        leading = { Icon(noticeIcon(FluidTone.Primary), contentDescription = null) },
                    )
                }
            }

            state.error?.let { message ->
                item {
                    FluidInlineMessage(
                        title = stringResource(R.string.catalog_unavailable),
                        message = message,
                        tone = FluidTone.Danger,
                        onClick = onRefresh,
                        leading = { Icon(noticeIcon(FluidTone.Danger), contentDescription = null) },
                    )
                }
            }
            state.warning?.takeIf { state.isUsingCache }?.let { message ->
                item {
                    FluidInlineMessage(
                        title = stringResource(R.string.offline_mode),
                        message = message,
                        tone = FluidTone.Warning,
                        onClick = onRefresh,
                        leading = { Icon(noticeIcon(FluidTone.Warning), contentDescription = null) },
                    )
                }
            }

            if (shownApps.isNotEmpty()) {
                item {
                    FluidSectionHeader(
                        title = stringResource(if (installed.isEmpty()) R.string.home_discover else R.string.home_your_apps),
                        detail = when {
                            installed.isEmpty() -> stringResource(R.string.home_discover_detail)
                            state.updateCount > 0 ->
                                pluralStringResource(R.plurals.home_to_update, state.updateCount, state.updateCount)
                            else -> stringResource(R.string.home_installed_detail)
                        },
                    )
                }
                item {
                    StoreAppGroup(
                        apps = shownApps,
                        onOpenApp = onOpenApp,
                        onLaunchApp = onLaunchApp,
                        modifier = Modifier.testTag("home-apps"),
                    )
                }
            }
        }
    }
}

/** Quante voci della coda sono ancora da fare: le altre sono la storia della corsa. */
internal fun List<QueueEntry>.activeCount(): Int = count { !it.isFinished }

private val homeDateFormatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

@Composable
private fun homeSubtitle(timestamp: Long?, usingCache: Boolean): String {
    if (timestamp == null) return stringResource(R.string.home_subtitle_default)
    val age = System.currentTimeMillis() - timestamp
    if (!usingCache && age in 0..59_999) return stringResource(R.string.home_subtitle_now)
    val date = Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).format(homeDateFormatter)
    return stringResource(if (usingCache) R.string.home_subtitle_cache else R.string.home_subtitle_updated, date)
}
