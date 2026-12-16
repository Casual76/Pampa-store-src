package com.pampa.store.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.pampa.store.R
import com.pampa.store.data.Channel
import com.pampa.store.data.DownloadState
import com.pampa.store.data.InstallPrerequisites
import com.pampa.store.data.StoreApp
import com.pampa.store.data.StorePreferences
import com.pampa.store.data.VersionInfo
import com.pampa.store.data.WatchReleaseResult
import com.pampa.store.data.enumOrDefault
import com.pampa.store.data.requiresUninstallFirst
import com.pampa.store.data.versionFor
import com.pampa.store.data.watchRelease
import com.pampa.store.util.formatBytes
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidFullScreenConfirmation
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroup
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroupItem
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidHero
import dev.antigravity.fluidengine.ui.fluid.FluidHeroMetric
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidImageViewer
import dev.antigravity.fluidengine.ui.fluid.FluidProgressBar
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.action.FluidActionState
import dev.antigravity.fluidengine.ui.fluid.action.FluidDropletActionButton
import dev.antigravity.fluidengine.ui.fluid.fluidExpandOrigin
import dev.antigravity.fluidengine.ui.fluid.fluidGlassGroups
import dev.antigravity.fluidengine.ui.fluid.icons.Apps
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.OpenInNew
import dev.antigravity.fluidengine.ui.fluid.icons.Pause
import dev.antigravity.fluidengine.ui.fluid.icons.PlayArrow
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.icons.SystemUpdateAlt
import dev.antigravity.fluidengine.ui.fluid.icons.Warning
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone

@Composable
fun DetailScreen(
    app: StoreApp?,
    preferences: StorePreferences,
    prerequisites: InstallPrerequisites,
    onBack: () -> Unit,
    onInstall: (Channel) -> Unit,
    onInstallVersion: (VersionInfo) -> Unit,
    onOpen: (String) -> Unit,
    onOpenInstallSettings: () -> Unit,
    onPauseTransfer: (String) -> Unit = {},
    onResumeTransfer: (String) -> Unit = {},
    onForceTransfer: (String) -> Unit = {},
    onCancelTransfer: (String) -> Unit = {},
    onRetryApp: (() -> Boolean)? = null,
    onRefresh: (() -> Unit)? = null,
    onWatch: (String) -> Unit = {},
) {
    if (app == null) {
        FluidScreen(title = stringResource(R.string.detail_not_found), onBack = onBack) {
            item {
                FluidEmptyState(
                    stringResource(R.string.detail_not_found_title),
                    stringResource(R.string.detail_not_found_detail),
                )
            }
        }
        return
    }
    val layout = LocalStoreLayout.current

    // Identità stabile della release scelta nella cronologia (version + tag + asset + data):
    // se un refresh aggiunge una nuova release in cima, la chiave continua a puntare allo stesso APK
    // (o sparisce chiudendo popover/avviso invece di cambiare destinazione).
    var historyPickKey by rememberSaveable(app.entry.id) { mutableStateOf<String?>(null) }
    val pickedVersion = historyPickKey?.let { key -> app.entry.history.firstOrNull { it.historyKey() == key } }
    val historyOrigins = remember(app.entry.id) { mutableMapOf<String, Rect>() }

    // Dove torna il pannello quando si chiude.
    //
    // Snapshot state, e soprattutto **non azzerato** alla chiusura: l'host legge `origin` mentre
    // l'uscita e' in corso, e una lambda che smette di sapere da dove era partita fa collassare il
    // pannello al centro dello schermo invece che dentro la riga che l'aveva aperto.
    var pickedOrigin by remember(app.entry.id) { mutableStateOf<Rect?>(null) }

    // Il ritorno a una versione più vecchia, in attesa del sì: chiave stabile della release scelta.
    var downgradeKey by rememberSaveable(app.entry.id) { mutableStateOf<String?>(null) }
    val downgradeVersion = downgradeKey?.let { key -> app.entry.history.firstOrNull { it.historyKey() == key } }
    // La schermata aperta nel visore, -1 se chiuso.
    var viewerPage by rememberSaveable(app.entry.id) { mutableIntStateOf(-1) }

    LaunchedEffect(historyPickKey, pickedVersion) {
        if (historyPickKey != null && pickedVersion == null) historyPickKey = null
    }
    LaunchedEffect(downgradeKey, downgradeVersion) {
        if (downgradeKey != null && downgradeVersion == null) downgradeKey = null
    }
    LaunchedEffect(app.entry.screenshots.size) {
        val count = app.entry.screenshots.size
        if (count == 0) viewerPage = -1
        else if (viewerPage >= count) viewerPage = count - 1
    }

    val defaultChannel = enumOrDefault(preferences.defaultChannel, Channel.STABLE)
    var selectedChannel by rememberSaveable(app.entry.id) {
        mutableStateOf(if (defaultChannel == Channel.BETA && app.entry.beta != null) Channel.BETA else Channel.STABLE)
    }
    val selectedVersion = app.entry.versionFor(selectedChannel)
    val watchVersion = remember(app.entry, selectedChannel) {
        when (val result = app.entry.watchRelease(selectedChannel)) {
            is WatchReleaseResult.Valid -> result.release.version
            is WatchReleaseResult.DisplayOnly -> result.release.version
            else -> null
        }
    }
    val targetInstalled = selectedVersion?.version == app.installedVersion
    val action = detailAction(app, selectedVersion)
    // La faccia di riposo: quella che il tasto riprende dopo la spunta o propone dopo un errore.
    val restingAction = detailAction(app.copy(downloadState = DownloadState.Idle), selectedVersion)
    val channelLabels = Channel.entries.associateWith { channelLabel(it) }

    // L'installazione di quest'app appena finita bene: l'onda e la conferma a tutto schermo, una volta.
    // Lo stato visto per ultimo parte da quello d'apertura, così entrare nel dettaglio di un'app già
    // installata non festeggia niente.
    var celebrate by remember(app.entry.id) { mutableStateOf(false) }
    var lastSeen by remember(app.entry.id) { mutableStateOf(app.downloadState) }
    LaunchedEffect(app.downloadState) {
        val now = app.downloadState
        if (now is DownloadState.Installed && lastSeen !is DownloadState.Installed) celebrate = true
        lastSeen = now
    }

    fun perform(target: DetailAction) {
        when (target) {
            is DetailAction.Install, is DetailAction.Update -> onInstall(selectedChannel)
            DetailAction.Open -> onOpen(app.entry.packageName)
            is DetailAction.Paused -> onResumeTransfer(target.transferId)
            is DetailAction.ForceDownload -> onForceTransfer(target.transferId)
            is DetailAction.Failed -> {
                val retried = onRetryApp?.invoke() == true
                if (!retried && selectedVersion != null) onInstall(selectedChannel)
            }
            else -> Unit
        }
    }

    val refreshLabel = stringResource(R.string.action_refresh_catalog)
    val openLabel = stringResource(R.string.action_open_app)
    val installedTitle = stringResource(R.string.detail_installed_title, app.entry.name)
    val installedSubtitle = (app.downloadState as? DownloadState.Installed)?.let {
        stringResource(R.string.detail_installed_subtitle, it.version)
    }

    FluidScreen(
        title = app.entry.name,
        subtitle = "${app.entry.developer}  •  ${app.entry.category}",
        onBack = onBack,
        titleFacets = listOf(channelLabels.getValue(selectedChannel), selectedVersion?.version.orEmpty()),
        contentMaxWidth = layout.contentMaxWidth,
        ambient = FluidAmbient(
            tone = FluidHeroTone.PrimaryToSecondary,
        ),
        toolbar = {
            if (onRefresh != null) {
                button(StoreToolbarIds.Refresh, FluidIcons.Refresh, refreshLabel, onClick = onRefresh)
            }
            if (app.installedVersion != null && app.entry.packageName.isNotBlank() && action != DetailAction.Open) {
                button(StoreToolbarIds.Open, FluidIcons.OpenInNew, openLabel, onClick = { onOpen(app.entry.packageName) })
            }
        },
        overlay = { backdrop ->
            // Discreta e rispettosa del movimento ridotto: l'onda e la conferma le regola l'engine
            // (senza onda né distorsione, solo un bagliore, con «Riduci movimento»).
            FluidFullScreenConfirmation(
                visible = celebrate,
                title = installedTitle,
                subtitle = installedSubtitle,
                onDismiss = { celebrate = false },
                backdrop = backdrop,
                modifier = Modifier.testTag("detail-installed-confirmation"),
            )
        },
    ) {
        item {
            FluidHero(
                tone = if (app.hasUpdate) FluidHeroTone.Primary else FluidHeroTone.PrimaryToSecondary,
                eyebrow = stringResource(if (app.hasUpdate) R.string.detail_eyebrow_update else R.string.detail_eyebrow_app),
                value = selectedVersion?.version?.let { "v$it" } ?: "—",
                title = app.entry.name,
                description = app.entry.description,
                icon = FluidIcons.Apps,
                metrics = listOf(
                    FluidHeroMetric(stringResource(R.string.metric_size), formatBytes(selectedVersion?.sizeBytes ?: 0L)),
                    FluidHeroMetric(stringResource(R.string.metric_channel), channelLabels.getValue(selectedChannel)),
                    FluidHeroMetric(stringResource(R.string.metric_category), app.entry.category),
                ),
                modifier = Modifier.testTag("detail-hero"),
            )
        }

        item {
            DetailPrimaryAction(
                action = action,
                resting = restingAction,
                onPerform = ::perform,
                onPause = onPauseTransfer,
                onCancel = onCancelTransfer,
            )
        }

        if (app.entry.beta != null) {
            item { FluidSectionHeader(stringResource(R.string.detail_channel_header)) }
            item {
                FluidGlassTabs(
                    options = Channel.entries,
                    selected = selectedChannel,
                    onSelect = { selectedChannel = it },
                    label = { channelLabels.getValue(it) },
                    modifier = Modifier.testTag("detail-channel"),
                )
            }
        }

        if (!prerequisites.canInstallPackages && !targetInstalled) {
            item {
                FluidInlineMessage(
                    title = stringResource(R.string.permission_needed),
                    message = prerequisites.message.orEmpty(),
                    tone = FluidTone.Warning,
                    onClick = onOpenInstallSettings,
                    leading = { Icon(noticeIcon(FluidTone.Warning), contentDescription = null) },
                )
            }
        }

        if (app.downloadState !is DownloadState.Idle) {
            item { DownloadStatusCard(state = app.downloadState) }
        }

        if (app.entry.screenshots.isNotEmpty()) {
            item { FluidSectionHeader(stringResource(R.string.detail_preview)) }
            item {
                val count = app.entry.screenshots.size
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    itemsIndexed(app.entry.screenshots, key = { index, url -> "$index:$url" }) { index, screenshot ->
                        AsyncImage(
                            model = screenshot,
                            contentDescription = stringResource(R.string.cd_screenshot, index + 1, count, app.entry.name),
                            modifier = Modifier
                                .width(if (layout.wide) 300.dp else 240.dp)
                                .height(if (layout.wide) 600.dp else 480.dp)
                                .clip(ContinuousCornerShape(FluidRadius.Group))
                                .clickable(
                                    role = Role.Image,
                                    onClickLabel = stringResource(R.string.action_open_screenshot),
                                ) { viewerPage = index }
                                .testTag("detail-screenshot-$index"),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
            }
        }

        val infoSection: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FluidSectionHeader(stringResource(R.string.detail_info))
                FluidListGroup(glass = true) {
                    FluidListRow(
                        title = stringResource(R.string.detail_available_version),
                        subtitle = selectedVersion?.version ?: stringResource(R.string.detail_not_available),
                        meta = selectedVersion?.releaseDate?.takeIf(String::isNotBlank),
                        tone = FluidTone.Primary,
                    )
                    FluidListDivider()
                    FluidListRow(
                        title = stringResource(R.string.detail_installed_version),
                        subtitle = app.installedVersion ?: stringResource(R.string.detail_not_installed),
                        tone = if (app.installedVersion != null) FluidTone.Success else FluidTone.Neutral,
                    )
                    if (watchVersion != null) {
                        FluidListDivider()
                        FluidListRow(
                            title = stringResource(R.string.detail_watch_available),
                            subtitle = stringResource(R.string.version_title, watchVersion),
                            onClick = { onWatch(app.entry.packageName) },
                            tone = FluidTone.Primary,
                        )
                    } else if (com.pampa.store.wear.protocol.WatchTrust.published.catalogPackageName(app.entry.packageName) != null) {
                        FluidListDivider()
                        FluidListRow(title = stringResource(R.string.wrist_title), subtitle = app.entry.name, onClick = { onWatch(app.entry.packageName) })
                    }
                    FluidListDivider()
                    FluidListRow(
                        title = stringResource(R.string.detail_package),
                        subtitle = app.entry.packageName.ifBlank { stringResource(R.string.detail_package_missing) },
                        tone = FluidTone.Neutral,
                    )
                }
            }
        }
        val changelog = selectedVersion?.changelog?.takeIf(String::isNotBlank)
        val changelogSection: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FluidSectionHeader(stringResource(R.string.detail_whats_new))
                FluidCard(glass = true) {
                    Text(
                        text = changelog.orEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
        if (layout.wide && changelog != null) {
            // Sul tablet informazioni e novità stanno accanto: due colonne corte invece di una lunga.
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.Top) {
                    infoSection(Modifier.weight(1f))
                    changelogSection(Modifier.weight(1f))
                }
            }
        } else {
            item { infoSection(Modifier.fillMaxWidth()) }
            if (changelog != null) item { changelogSection(Modifier.fillMaxWidth()) }
        }

        if (app.entry.history.isNotEmpty()) {
            item {
                FluidSectionHeader(
                    title = stringResource(R.string.detail_history),
                    detail = stringResource(R.string.detail_history_detail),
                )
            }
            // Una lista lunga in pannelli di vetro da otto righe che sembrano uno solo: e' la meccanica
            // dell'engine (`fluidGlassGroups`), la stessa di ClasseViva da cui l'avevamo portata.
            fluidGlassGroups(
                items = app.entry.history.withIndex().toList(),
                key = "history",
            ) { (_, version) ->
                val releaseKey = version.historyKey()
                HistoryRow(
                    version = version,
                    isCurrent = version.version == app.installedVersion,
                    isPicked = { historyPickKey == releaseKey },
                    onMeasured = { rect -> historyOrigins[releaseKey] = rect },
                    onPick = {
                        pickedOrigin = historyOrigins[releaseKey]
                        historyPickKey = releaseKey
                    },
                )
            }
        }
    }

    // La release scelta dalla cronologia cresce dalla propria riga (il popover che si trasforma), come
    // fa un aggiornamento nella scheda Aggiornamenti: stesso gesto per la stessa cosa.
    FluidGlassModalPortal(
        item = pickedVersion,
        onDismissRequest = { historyPickKey = null },
        origin = { pickedOrigin },
        presentation = FluidGlassModalPresentation.Popover,
        paneTitle = pickedVersion?.let { stringResource(R.string.version_title, it.version) },
    ) { version ->
        HistoryVersionPane(
            version = version,
            installedVersion = app.installedVersion,
            appName = app.entry.name,
            onInstall = {
                val key = version.historyKey()
                historyPickKey = null
                if (requiresUninstallFirst(app.installedVersion, version.version)) {
                    // Tornare indietro toglie i dati dell'app: prima del tocco che lo fa serve un sì esplicito.
                    downgradeKey = key
                } else {
                    onInstallVersion(version)
                }
            },
        )
    }

    downgradeVersion?.let { version ->
        DowngradeConfirmation(
            appName = app.entry.name,
            installedVersion = app.installedVersion,
            version = version,
            onConfirm = {
                downgradeKey = null
                onInstallVersion(version)
            },
            onDismiss = { downgradeKey = null },
        )
    }

    // Il visore a tutto schermo delle schermate: pizzico, doppio tocco, e giù col dito per chiudere.
    val screenshots = app.entry.screenshots
    FluidImageViewer(
        visible = viewerPage >= 0 && screenshots.isNotEmpty(),
        onDismissRequest = { viewerPage = -1 },
        pageCount = screenshots.size.coerceAtLeast(1),
        initialPage = viewerPage.coerceIn(0, (screenshots.size - 1).coerceAtLeast(0)),
        onPageChange = { if (viewerPage >= 0) viewerPage = it },
    ) { page ->
        AsyncImage(
            model = screenshots.getOrNull(page),
            contentDescription = stringResource(R.string.cd_screenshot, page + 1, screenshots.size.coerceAtLeast(1), app.entry.name),
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
        )
    }
}

private fun VersionInfo.historyKey(): String =
    listOf(version, releaseTag, apkAsset, releaseDate).joinToString("\u0000")

@Composable
internal fun channelLabel(channel: Channel): String = stringResource(
    when (channel) {
        Channel.STABLE -> R.string.channel_stable
        Channel.BETA -> R.string.channel_beta
    },
)

/**
 * Il tasto principale del dettaglio, a goccia (`FluidDropletActionButton`), e accanto i comandi del
 * trasferimento che ha senso dare adesso (Pausa, Annulla).
 *
 * Il tasto a goccia non risponde mentre lavora (è la sua regola: la goccia fusa *è* il riscontro),
 * quindi la pausa non può stare dentro di lui: sta in un gruppo di vetro accanto, senza ritardi.
 * In pausa e in un'attesa forzabile invece il tasto torna a riposo e fa la cosa che serve:
 * «Riprendi», «Scarica comunque».
 */
@Composable
private fun DetailPrimaryAction(
    action: DetailAction,
    resting: DetailAction,
    onPerform: (DetailAction) -> Unit,
    onPause: (String) -> Unit,
    onCancel: (String) -> Unit,
) {
    val face = actionFace(action, resting)
    val progressState = rememberUpdatedState((action as? DetailAction.Downloading)?.progress)
    val determinate = progressState.value != null
    val working = remember(determinate) {
        if (determinate) FluidActionState.Working({ progressState.value ?: 0f }) else FluidActionState.Working(null)
    }
    val state = when (action) {
        is DetailAction.Downloading, is DetailAction.Busy -> working
        is DetailAction.Installed -> FluidActionState.Succeeded
        is DetailAction.Failed -> FluidActionState.Failed
        else -> FluidActionState.Idle
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FluidDropletActionButton(
            label = face.label,
            state = state,
            onClick = {
                when (action) {
                    is DetailAction.Installed -> onPerform(resting)
                    is DetailAction.Failed -> onPerform(action)
                    else -> onPerform(action)
                }
            },
            pendingLabel = face.pending,
            successLabel = stringResource(R.string.action_installed),
            errorLabel = stringResource(R.string.status_retry),
            icon = face.icon,
            enabled = action != DetailAction.Unavailable,
            // Dopo la spunta torna a riposo («Apri»). Niente resetKey: cambiarlo riporta a riposo anche il
            // lavoro in corso, e la goccia di uno scaricamento si staccava al primo cambio di stato.
            resetAfterMillis = if (action is DetailAction.Installed) 2_400L else 0L,
            modifier = Modifier.testTag("detail-action"),
        )
        val transferId = action.transferId
        if (transferId != null) {
            FluidGlassButtonGroup(modifier = Modifier.testTag("detail-transfer-controls")) {
                if (action is DetailAction.Downloading) {
                    FluidGlassButtonGroupItem(
                        text = stringResource(R.string.action_pause),
                        onClick = { onPause(transferId) },
                        leading = { Icon(FluidIcons.Pause, contentDescription = null) },
                        modifier = Modifier.testTag("detail-pause"),
                    )
                }
                FluidGlassButtonGroupItem(
                    text = stringResource(R.string.action_cancel),
                    onClick = { onCancel(transferId) },
                    destructive = true,
                    leading = { Icon(FluidIcons.Close, contentDescription = null) },
                    modifier = Modifier.testTag("detail-cancel"),
                )
            }
        }
    }
}

private data class ActionFace(val label: String, val pending: String, val icon: ImageVector)

@Composable
private fun actionFace(action: DetailAction, resting: DetailAction): ActionFace = when (action) {
    DetailAction.Unavailable -> ActionFace(stringResource(R.string.detail_not_available), "", FluidIcons.Download)
    is DetailAction.Install -> stringResource(R.string.action_install_version, action.version)
        .let { ActionFace(it, it, FluidIcons.Download) }
    is DetailAction.Update -> stringResource(R.string.action_update_to, action.version)
        .let { ActionFace(it, it, FluidIcons.SystemUpdateAlt) }
    DetailAction.Open -> stringResource(R.string.action_open).let { ActionFace(it, it, FluidIcons.OpenInNew) }
    is DetailAction.Downloading -> ActionFace(
        label = stringResource(R.string.action_pause),
        pending = action.progress?.let { stringResource(R.string.detail_downloading_percent, percentLabel(it)) }
            ?: stringResource(R.string.detail_downloading),
        icon = FluidIcons.Download,
    )
    is DetailAction.Paused -> stringResource(R.string.action_resume).let { ActionFace(it, it, FluidIcons.PlayArrow) }
    is DetailAction.ForceDownload -> stringResource(R.string.action_download_anyway)
        .let { ActionFace(it, it, FluidIcons.Download) }
    is DetailAction.Busy -> stringResource(
        when (action.phase) {
            BusyPhase.Queued -> R.string.status_queued_long
            BusyPhase.Waiting -> R.string.status_waiting
            BusyPhase.Verifying -> R.string.status_verifying_long
            BusyPhase.AwaitingUser -> R.string.status_confirm_long
            BusyPhase.Installing -> R.string.status_installing_long
        },
    ).let { ActionFace(it, it, FluidIcons.Download) }
    // Dopo la spunta, e dopo un errore, il tasto è quello di riposo: «Apri», o di nuovo «Installa».
    is DetailAction.Installed, is DetailAction.Failed ->
        if (resting is DetailAction.Installed || resting is DetailAction.Failed) {
            ActionFace(stringResource(R.string.action_open), "", FluidIcons.OpenInNew)
        } else {
            actionFace(resting, resting)
        }
}

/**
 * Il sì prima di tornare a una versione più vecchia: Android non sovrascrive un pacchetto con uno
 * precedente, quindi l'unica strada è disinstallare — e con l'app se ne vanno i suoi dati.
 *
 * Una conferma che interrompe (l'avviso concentrico dell'engine), con l'azione distruttiva nel suo
 * colore: scoprirlo dopo aver toccato sarebbe scoprirlo troppo tardi.
 */
@Composable
internal fun DowngradeConfirmation(
    appName: String,
    installedVersion: String?,
    version: VersionInfo,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    FluidAlert(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.downgrade_title, appName),
        icon = FluidIcons.Warning,
        message = stringResource(
            R.string.downgrade_message,
            installedVersion ?: "—",
            version.version,
            appName,
        ),
        actions = listOf(
            FluidAlertAction(stringResource(R.string.action_cancel), onDismiss),
            FluidAlertAction(
                label = stringResource(R.string.downgrade_confirm, version.version),
                onClick = onConfirm,
                emphasis = FluidAlertAction.Emphasis.Destructive,
            ),
        ),
        modifier = Modifier.testTag("downgrade-confirmation"),
    )
}

/**
 * Una release della cronologia: tocca per vedere cosa porta e rimetterla.
 *
 * La lista lunga (ClasseViva ha settantotto release) la taglia `fluidGlassGroups` in pannelli da otto
 * righe, perche' un solo nodo alto decine di migliaia di pixel smette di ricevere i tocchi molto prima
 * di smettere di disegnarsi. Qui resta solo la riga, con l'ancora da cui cresce il pannello.
 */
@Composable
private fun HistoryRow(
    version: VersionInfo,
    isCurrent: Boolean,
    isPicked: () -> Boolean,
    onMeasured: (Rect) -> Unit,
    onPick: () -> Unit,
) {
    val installable = version.apkAsset.isNotBlank() && version.releaseTag.isNotBlank()
    FluidListRow(
        title = stringResource(R.string.version_title, version.version),
        subtitle = version.releaseDate.ifBlank { stringResource(R.string.history_previous_release) },
        meta = version.changelog.takeIf(String::isNotBlank),
        tone = if (isCurrent) FluidTone.Success else FluidTone.Neutral,
        badge = {
            when {
                isCurrent -> FluidStatusBadge(stringResource(R.string.action_installed), tone = FluidTone.Success)
                installable -> FluidStatusBadge(stringResource(R.string.status_install), tone = FluidTone.Primary)
                else -> FluidStatusBadge(stringResource(R.string.history_no_apk), tone = FluidTone.Neutral)
            }
        },
        onClick = if (installable && !isCurrent) onPick else null,
        modifier = Modifier
            .fluidExpandOrigin(open = isPicked, onMeasured = onMeasured)
            .testTag("history-${version.version}"),
    )
}

/**
 * Cosa succede davvero se rimetti questa versione.
 *
 * Risalire è un aggiornamento qualunque, tornare indietro no: il pannello lo dice *prima* del tocco, e
 * il tocco su un ritorno indietro apre la conferma ([DowngradeConfirmation]) invece di procedere.
 */
@Composable
private fun HistoryVersionPane(
    version: VersionInfo,
    installedVersion: String?,
    appName: String,
    onInstall: () -> Unit,
) {
    val isDowngrade = requiresUninstallFirst(installedVersion, version.version)
    // fillMaxWidth + padding come nella galleria dell'engine: il pannello e' una card di larghezza
    // fissa, e un contenuto che non la riempie le lascia decidere la propria misura su niente.
    Column(
        modifier = Modifier.fillMaxWidth().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (installedVersion != null) {
            Text(
                text = "$installedVersion → ${version.version}",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        // Il peso solo quando si sa: quindici delle settantotto release di ClasseViva non lo
        // dichiarano, e un trattino accanto alla data si legge come un dato mancante messo in mostra.
        listOfNotNull(
            version.releaseDate.takeIf(String::isNotBlank)?.let { stringResource(R.string.history_published, it) },
            version.sizeBytes.takeIf { it > 0L }?.let(::formatBytes),
        ).takeIf(List<String>::isNotEmpty)?.let { parts ->
            Text(
                text = parts.joinToString("  •  "),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = version.changelog.takeIf(String::isNotBlank) ?: stringResource(R.string.release_no_notes),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 10,
            overflow = TextOverflow.Ellipsis,
        )
        if (isDowngrade) {
            FluidInlineMessage(
                title = stringResource(R.string.downgrade_inline_title),
                message = stringResource(R.string.downgrade_inline_message, appName, version.version),
                tone = FluidTone.Warning,
            )
        }
        FluidButton(
            text = if (isDowngrade) {
                stringResource(R.string.downgrade_confirm, version.version)
            } else {
                stringResource(R.string.history_install_version, version.version)
            },
            onClick = onInstall,
            style = FluidButtonStyle.Filled,
            fillWidth = true,
            modifier = Modifier.testTag("history-install"),
        )
    }
}

/** Lo stato del lavoro in corso, in parole e con la barra: i comandi stanno accanto al tasto principale. */
@Composable
private fun DownloadStatusCard(state: DownloadState) {
    val title: String
    val detail: String
    val progress: Float?
    when (state) {
        DownloadState.Idle -> return
        DownloadState.Queued -> {
            title = stringResource(R.string.status_queued_long)
            detail = stringResource(R.string.download_queued_detail)
            progress = null
        }
        is DownloadState.Downloading -> {
            title = downloadLabel(state)
            detail = stringResource(R.string.download_downloading_detail)
            progress = state.progress
        }
        is DownloadState.Paused -> {
            title = downloadLabel(state)
            detail = stringResource(R.string.download_paused_detail)
            progress = state.progress
        }
        is DownloadState.Waiting -> {
            title = downloadLabel(state)
            detail = state.reason
            progress = null
        }
        is DownloadState.Verifying -> {
            title = stringResource(R.string.status_verifying_long)
            detail = state.message
            progress = null
        }
        is DownloadState.AwaitingUser -> {
            title = stringResource(R.string.status_confirm_long)
            detail = state.message
            progress = null
        }
        is DownloadState.Installing -> {
            title = stringResource(R.string.status_installing_long)
            detail = state.message
            progress = null
        }
        is DownloadState.Installed -> {
            title = stringResource(R.string.download_installed_title)
            detail = stringResource(R.string.download_installed_detail, state.version)
            progress = 1f
        }
        is DownloadState.Error -> {
            title = stringResource(R.string.download_error_title)
            detail = state.message
            progress = null
        }
    }
    FluidCard(
        glass = true,
        modifier = Modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("download-status"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodyMedium)
            if (progress != null) {
                FluidProgressBar(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
