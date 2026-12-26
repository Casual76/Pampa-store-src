package com.pampa.store.ui

import android.Manifest
import android.os.Build
import dev.antigravity.fluidengine.security.rememberFluidLockSafeLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pampa.store.R
import com.pampa.store.data.DownloadState
import com.pampa.store.data.QueueEntry
import com.pampa.store.data.STORE_APP_ID
import com.pampa.store.data.StoreApp
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.versionFor
import com.pampa.store.platform.mobileDownloadSize
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidCheckbox
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsuleDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsulePlacement
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroup
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroupItem
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroups
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidHero
import dev.antigravity.fluidengine.ui.fluid.FluidHeroMetric
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidLoadingBlock
import dev.antigravity.fluidengine.ui.fluid.FluidProgressBar
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.fluidCapsuleInsets
import dev.antigravity.fluidengine.ui.fluid.fluidExpandOrigin
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.CloudDownload
import dev.antigravity.fluidengine.ui.fluid.icons.DeleteSweep
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.MoreVert
import dev.antigravity.fluidengine.ui.fluid.icons.OpenInNew
import dev.antigravity.fluidengine.ui.fluid.icons.Pause
import dev.antigravity.fluidengine.ui.fluid.icons.Person
import dev.antigravity.fluidengine.ui.fluid.icons.PlayArrow
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.icons.Replay
import dev.antigravity.fluidengine.ui.fluid.icons.SystemUpdateAlt
import dev.antigravity.fluidengine.ui.fluidphysics.FluidMorphMenuButton
import dev.antigravity.fluidengine.ui.fluidphysics.LocalFluidMorphMenuState
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone

private const val HeroKey = "updates-hero"
private const val CommandsKey = "updates-commands"

/**
 * Le app che si possono scegliere per l'aggiornamento, con quelle scelte.
 *
 * Si ricordano le **escluse** e non le scelte: un aggiornamento che arriva mentre la scheda è aperta
 * entra già scelto, com'era prima delle caselle («Aggiorna tutto» voleva dire tutto). Puro, per provarlo.
 */
internal data class UpdateSelection(val candidates: List<String>, val excluded: Set<String>) {
    val selected: Set<String> get() = candidates.filterTo(LinkedHashSet()) { it !in excluded }
    val isAll: Boolean get() = candidates.isNotEmpty() && candidates.none { it in excluded }
    val isNone: Boolean get() = candidates.all { it in excluded }

    fun toggle(id: String, checked: Boolean): Set<String> = if (checked) excluded - id else excluded + id

    /** «Seleziona tutte» quando manca qualcosa, «nessuna» quando c'è tutto. */
    fun toggleAll(): Set<String> = if (isAll) candidates.toSet() else emptySet()
}

/**
 * La scheda che dice cosa c'è da aggiornare, e lo fa fare.
 *
 * Esisteva già un filtro "Aggiornabili" nel Catalogo, e non è la stessa cosa: un filtro è un modo di
 * guardare l'elenco delle app da installare, mentre questo è l'elenco di quello che *hai già* e che
 * è rimasto indietro. Dalla 4.0 si sceglie anche *cosa* aggiornare, con le caselle.
 */
@Composable
fun UpdatesScreen(
    state: StoreUiState,
    onRefresh: () -> Unit,
    onUpdateAll: () -> Unit,
    onUpdateOne: (String) -> Unit,
    onInstallStoreUpdate: () -> Unit,
    onRetryFailed: () -> Unit,
    onClearQueue: () -> Unit,
    onOpenApp: (String) -> Unit,
    onOpenCatalog: () -> Unit,
    onOpenInstallSettings: () -> Unit,
    onPauseTransfer: (String) -> Unit = {},
    onResumeTransfer: (String) -> Unit = {},
    onForceTransfer: (String) -> Unit = {},
    onCancelTransfer: (String) -> Unit = {},
    onUpdateSelected: (Set<String>) -> Unit = {},
    onOpenTransfers: () -> Unit = {},
    onOpenAccount: () -> Unit = {},
    onForceQueue: () -> Unit = {},
    onRetryApp: (String) -> Unit = {},
) {
    val updatable = state.updatableApps
    val queue = state.updateQueue
    val total = updatable.size + if (state.storeUpdate != null) 1 else 0
    val activeTransfers = queue.activeCount()
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    val expanded = updatable.firstOrNull { it.entry.id == expandedId }

    var excluded by rememberSaveable { mutableStateOf(emptySet<String>()) }
    val candidates = buildList {
        if (state.storeUpdate != null) add(STORE_APP_ID)
        updatable.forEach { add(it.entry.id) }
    }
    val selection = UpdateSelection(candidates, excluded)
    val network by FluidDeviceConditions.state.collectAsStateWithLifecycle()
    val mobileSize = if ((network.metered || network.roaming) && !selection.isNone) {
        LocalContext.current.mobileDownloadSize(state.updateDownloadBytes(selection.selected))
    } else null
    val hasFailures = queue.any(QueueEntry::isFailed)
    val hasPending = queue.any { it.isWaiting || it.isPausedOrWaiting || it.isFinished }
    val updateSelection: () -> Unit = {
        if (selection.isAll) onUpdateAll() else onUpdateSelected(selection.selected)
    }

    // Dove sta la riga che ha aperto il pannello. Una mappa e non uno stato per riga: l'origine
    // serve al *portale*, che vive fuori dalla lista, e nel momento in cui il modale chiede "da
    // dove cresco" la riga potrebbe essere già stata riciclata dalla lazy list.
    val origins = remember { mutableMapOf<String, Rect>() }

    // Il rettangolo su cui il pannello torna, fissato al tocco e **non azzerato** alla chiusura:
    // l'host legge `origin` mentre l'uscita e' in corso.
    var pickedOrigin by remember { mutableStateOf<Rect?>(null) }

    RequestNotificationPermissionOnce(missing = !state.notificationsEnabled)

    val refreshLabel = stringResource(R.string.action_check_updates)
    val transfersLabel = stringResource(R.string.action_transfers)
    val accountLabel = stringResource(R.string.tab_account)
    val accountOffered = LocalAccountOffered.current

    // In cima «Aggiorna tutto» sta già nel riquadro e nei comandi della corsa: la capsula, uguale, li copriva.
    // Arriva quando loro sono usciti dallo schermo, e serve in mezzo alla lista.
    val listState = rememberLazyListState()
    val capsuleNeeded by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.run { isNotEmpty() && none { it.key == HeroKey || it.key == CommandsKey } } }
    }

    FluidScreen(
        title = stringResource(R.string.tab_updates),
        listState = listState,
        subtitle = if (capsuleNeeded && mobileSize != null) mobileSize else updatesSubtitle(total, queue),
        titleFacets = listOf(
            pluralStringResource(R.plurals.facet_waiting, total, total),
            pluralStringResource(R.plurals.facet_installed, state.installedCount, state.installedCount),
        ),
        isRefreshing = state.isRefreshing,
        onRefresh = onRefresh,
        // Il colore della pagina significa qualcosa: con qualcosa da fare è Alert portato a errore
        // pieno da `urgent`; a coda vuota è il terziario, che è calmo.
        ambient = FluidAmbient(
            tone = if (total > 0) FluidHeroTone.Alert else FluidHeroTone.Tertiary,
            urgent = total > 0,
        ),
        toolbar = {
            button(StoreToolbarIds.Refresh, FluidIcons.Refresh, refreshLabel, onClick = onRefresh)
            button(
                StoreToolbarIds.Transfers,
                FluidIcons.CloudDownload,
                transfersLabel,
                onClick = onOpenTransfers,
                badge = activeTransfers.takeIf { it > 0 },
            )
            if (accountOffered) button(StoreToolbarIds.Account, FluidIcons.Person, accountLabel, onClick = onOpenAccount)
        },
        overlay = { backdrop ->
            if (total > 0) {
                UpdateAllCapsule(
                    visible = capsuleNeeded,
                    allSelected = selection.isAll,
                    anySelected = !selection.isNone,
                    onRecheck = onRefresh,
                    hasFailures = hasFailures,
                    hasPending = hasPending,
                    onUpdateSelection = updateSelection,
                    onRetryFailed = onRetryFailed,
                    onClearQueue = onClearQueue,
                    backdrop = backdrop,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        },
    ) {
        if (state.isLoading && state.apps.isEmpty()) {
            item { FluidLoadingBlock(modifier = Modifier.testTag("updates-loading")) }
            return@FluidScreen
        }

        item(key = HeroKey) {
            FluidHero(
                tone = if (total > 0) FluidHeroTone.Alert else FluidHeroTone.Tertiary,
                urgent = total > 0,
                eyebrow = stringResource(R.string.updates_hero_eyebrow),
                value = total.toString(),
                title = pluralStringResource(R.plurals.updates_ready, total),
                description = mobileSize ?: stringResource(
                    if (total > 0) R.string.updates_hero_description else R.string.updates_hero_all_done,
                ),
                icon = FluidIcons.Download,
                metrics = listOf(
                    FluidHeroMetric(stringResource(R.string.metric_installed), state.installedCount.toString(), onOpenCatalog),
                    FluidHeroMetric(stringResource(R.string.metric_in_catalog), state.apps.size.toString(), onOpenCatalog),
                    FluidHeroMetric(stringResource(R.string.metric_in_queue), activeTransfers.toString(), onOpenTransfers),
                ),
                actionLabel = when {
                    total == 0 || selection.isNone -> null
                    selection.isAll -> stringResource(R.string.action_update_all)
                    else -> pluralStringResource(
                        R.plurals.action_update_selected,
                        selection.selected.size,
                        selection.selected.size,
                    )
                },
                onAction = if (total > 0 && !selection.isNone) updateSelection else null,
                modifier = Modifier.testTag("updates-hero"),
            )
        }

        // I comandi della corsa in un vetro solo, senza ritardi: le scelte, i falliti, la coda e la
        // pagina dei trasferimenti con pausa, velocità e tempo che manca.
        if (total > 0 || queue.isNotEmpty()) {
            item(key = CommandsKey) {
                UpdateCommands(
                    total = total,
                    selectedCount = selection.selected.size,
                    allSelected = selection.isAll,
                    hasFailures = hasFailures,
                    hasPending = hasPending,
                    onUpdateSelection = updateSelection,
                    onRetryFailed = onRetryFailed,
                    onClearQueue = onClearQueue,
                    onOpenTransfers = onOpenTransfers,
                )
            }
        }

        if (!state.prerequisites.canInstallPackages) {
            item {
                FluidInlineMessage(
                    title = stringResource(R.string.permission_needed),
                    message = state.prerequisites.message ?: stringResource(R.string.permission_needed_message),
                    tone = FluidTone.Warning,
                    onClick = onOpenInstallSettings,
                    leading = { Icon(noticeIcon(FluidTone.Warning), contentDescription = null) },
                )
            }
        }

        if (!state.notificationsEnabled) {
            item {
                FluidInlineMessage(
                    title = stringResource(R.string.notifications_off_title),
                    message = stringResource(R.string.notifications_off_message),
                    tone = FluidTone.Info,
                )
            }
        }

        if (queue.isNotEmpty()) {
            item { FluidSectionHeader(title = stringResource(R.string.updates_queue), detail = queueDetail(queue)) }
            item {
                FluidListGroup(glass = true, modifier = Modifier.testTag("update-queue")) {
                    queue.forEachIndexed { index, entry ->
                        QueueRow(
                            entry = entry,
                            onRetryApp = onRetryApp,
                            onPauseTransfer = onPauseTransfer,
                            onResumeTransfer = onResumeTransfer,
                            onForceTransfer = onForceTransfer,
                            onCancelTransfer = onCancelTransfer,
                        )
                        if (index != queue.lastIndex) FluidListDivider()
                    }
                }
            }
            // Ferme per la rete: il sì vale per quelle in coda adesso, e il tasto dice quante sono.
            val held = queue.count(QueueEntry::isHeld)
            if (held > 1 && queue.any { (it.state as? DownloadState.Waiting)?.canForce == true }) {
                item {
                    FluidButton(
                        text = stringResource(R.string.action_download_all_anyway, held),
                        onClick = onForceQueue,
                        style = FluidButtonStyle.Tinted,
                        fillWidth = true,
                        modifier = Modifier.testTag("queue-force-all"),
                    )
                }
            }
        }

        if (candidates.isNotEmpty()) {
            item {
                FluidSectionHeader(
                    title = stringResource(R.string.updates_to_update),
                    detail = stringResource(R.string.updates_to_update_detail),
                )
            }
            item {
                FluidCheckbox(
                    checked = selection.isAll,
                    indeterminate = !selection.isAll && !selection.isNone,
                    onCheckedChange = { excluded = selection.toggleAll() },
                    label = stringResource(R.string.updates_select_all),
                    description = pluralStringResource(
                        R.plurals.updates_selected_count,
                        selection.selected.size,
                        selection.selected.size,
                        candidates.size,
                    ),
                    modifier = Modifier.padding(horizontal = 4.dp).testTag("updates-select-all"),
                )
            }
        }

        state.storeUpdate?.let { update ->
            item { FluidSectionHeader(title = stringResource(R.string.app_name), detail = stringResource(R.string.updates_store_detail)) }
            item {
                FluidListGroup(glass = true) {
                    FluidListRow(
                        title = stringResource(R.string.version_title, update.version.version),
                        subtitle = releaseNotes(update.version.changelog.ifBlank { stringResource(R.string.updates_store_ready) }).text,
                        meta = update.version.releaseDate.takeIf(String::isNotBlank),
                        tone = FluidTone.Primary,
                        leadingTile = false,
                        leading = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SelectionCheckbox(
                                    id = STORE_APP_ID,
                                    name = stringResource(R.string.app_name),
                                    checked = STORE_APP_ID in selection.selected,
                                    onCheckedChange = { excluded = selection.toggle(STORE_APP_ID, it) },
                                )
                                Icon(FluidIcons.SystemUpdateAlt, contentDescription = null)
                            }
                        },
                        labels = { FluidStatusBadge(stringResource(R.string.status_update), tone = FluidTone.Primary) },
                        onClick = onInstallStoreUpdate,
                    )
                }
            }
        }

        if (updatable.isNotEmpty()) {
            item {
                FluidListGroup(glass = true, modifier = Modifier.testTag("updatable-apps")) {
                    updatable.forEachIndexed { index, app ->
                        UpdatableRow(
                            app = app,
                            checked = app.entry.id in selection.selected,
                            onCheckedChange = { excluded = selection.toggle(app.entry.id, it) },
                            isExpanded = { expandedId == app.entry.id },
                            onMeasured = { origins[app.entry.id] = it },
                            onExpand = {
                                pickedOrigin = origins[app.entry.id]
                                expandedId = app.entry.id
                            },
                            onUpdate = { onUpdateOne(app.entry.id) },
                            onOpenDetail = { onOpenApp(app.entry.id) },
                        )
                        if (index != updatable.lastIndex) FluidListDivider()
                    }
                }
            }
        } else if (queue.isEmpty() && state.storeUpdate == null) {
            item {
                FluidEmptyState(
                    title = stringResource(R.string.updates_all_done_title),
                    detail = stringResource(R.string.updates_all_done_detail),
                )
            }
        }

        item { FluidSectionFootnote(stringResource(R.string.updates_footnote)) }
        if (total > 0) {
            // Spazio di respiro per la capsula flottante UpdateAllCapsule sopra la pillola delle schede.
            item { Spacer(Modifier.height(72.dp)) }
        }
    }

    // Il pannello che nasce dalla riga toccata: cresce dal suo rettangolo con la rifrazione addosso e
    // ci ritorna dentro. Popover con un'origine: dalla 1.9.5 è l'ancora a fare il viaggio.
    FluidGlassModalPortal(
        item = expanded,
        onDismissRequest = { expandedId = null },
        origin = { pickedOrigin },
        presentation = FluidGlassModalPresentation.Popover,
        paneTitle = expanded?.entry?.name,
    ) { app ->
        UpdateDetailPane(
            app = app,
            onUpdate = {
                onUpdateOne(app.entry.id)
                expandedId = null
            },
            onOpenDetail = {
                onOpenApp(app.entry.id)
                expandedId = null
            },
        )
    }
}

/** La casella di una riga: TalkBack la legge col nome dell'app («Aggiorna KeyVoice»). */
@Composable
private fun SelectionCheckbox(id: String, name: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    FluidCheckbox(
        checked = checked,
        onCheckedChange = onCheckedChange,
        contentDescription = stringResource(R.string.cd_select_update, name),
        modifier = Modifier.testTag("update-check-$id"),
    )
}

/**
 * I comandi della corsa, in un gruppo di vetro: «Aggiorna selezionate» per primo (è la cosa ovvia), poi
 * i tre che servono durante una corsa. Restano attivi mentre la coda gira, perché «Svuota la coda» e
 * «Riprova i falliti» servono proprio allora.
 */
@Composable
private fun UpdateCommands(
    total: Int,
    selectedCount: Int,
    allSelected: Boolean,
    hasFailures: Boolean,
    hasPending: Boolean,
    onUpdateSelection: () -> Unit,
    onRetryFailed: () -> Unit,
    onClearQueue: () -> Unit,
    onOpenTransfers: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        FluidGlassButtonGroups(modifier = Modifier.testTag("updates-commands")) {
            // A corsa finita non resta niente da aggiornare. E il testo è corto: i due gruppi stanno in fila anche su 360 dp.
            if (total > 0) FluidGlassButtonGroup {
                FluidGlassButtonGroupItem(
                    text = if (allSelected) stringResource(R.string.action_update_all) else stringResource(R.string.action_update_count, selectedCount),
                    onClick = onUpdateSelection,
                    enabled = selectedCount > 0,
                    leading = { Icon(FluidIcons.Download, contentDescription = null) },
                    modifier = Modifier.testTag("updates-update-selected"),
                )
            }
            FluidGlassButtonGroup {
                FluidGlassButtonGroupItem(
                    icon = FluidIcons.Replay,
                    contentDescription = stringResource(R.string.action_retry_failed),
                    onClick = onRetryFailed,
                    enabled = hasFailures,
                    modifier = Modifier.testTag("updates-retry-failed"),
                )
                FluidGlassButtonGroupItem(
                    icon = FluidIcons.DeleteSweep,
                    contentDescription = stringResource(R.string.action_clear_queue),
                    onClick = onClearQueue,
                    enabled = hasPending,
                    destructive = true,
                    modifier = Modifier.testTag("updates-clear-queue"),
                )
                FluidGlassButtonGroupItem(
                    icon = FluidIcons.CloudDownload,
                    contentDescription = stringResource(R.string.action_transfers),
                    onClick = onOpenTransfers,
                    modifier = Modifier.testTag("updates-open-transfers"),
                )
            }
        }
    }
}

@Composable
private fun UpdatableRow(
    app: StoreApp,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    isExpanded: () -> Boolean,
    onMeasured: (Rect) -> Unit,
    onExpand: () -> Unit,
    onUpdate: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    val from = app.installedVersion.orEmpty()
    val to = app.availableVersion.orEmpty()
    val updateNow = stringResource(R.string.action_update_now)
    val openCard = stringResource(R.string.action_open_card)
    FluidListRow(
        title = app.entry.name,
        subtitle = if (from.isNotBlank() && to.isNotBlank()) app.updateLabel else app.entry.category,
        meta = app.installedChannel?.let { channelLabel(it) },
        tone = FluidTone.Primary,
        leadingTile = false,
        leading = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SelectionCheckbox(app.entry.id, app.entry.name, checked, onCheckedChange)
                AppIcon(app.entry.iconUrl, app.entry.packageName, app.entry.name)
            }
        },
        // Sotto il titolo quando non c'è posto: a destra, con casella e icona, lasciava al nome una colonna di sillabe.
        labels = {
            FluidStatusBadge(downloadLabel(app.downloadState), tone = downloadTone(app.downloadState))
        },
        onClick = onExpand,
        contextActions = {
            listOf(
                FluidContextAction(updateNow, FluidIcons.Download, onClick = onUpdate),
                FluidContextAction(openCard, FluidIcons.OpenInNew, onClick = onOpenDetail),
            )
        },
        customActions = listOf(
            CustomAccessibilityAction(updateNow) { onUpdate(); true },
            CustomAccessibilityAction(openCard) { onOpenDetail(); true },
        ),
        modifier = Modifier.fluidExpandOrigin(open = isExpanded, onMeasured = onMeasured),
    )
}

/** Un comando di una riga in coda: il tasto visibile, la voce del menu e l'azione di TalkBack sono lo stesso. */
private data class QueueCommand(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val destructive: Boolean,
    val run: () -> Unit,
)

@Composable
private fun QueueRow(
    entry: QueueEntry,
    onRetryApp: (String) -> Unit,
    onPauseTransfer: (String) -> Unit,
    onResumeTransfer: (String) -> Unit,
    onForceTransfer: (String) -> Unit,
    onCancelTransfer: (String) -> Unit,
) {
    val pause = stringResource(R.string.action_pause)
    val resume = stringResource(R.string.action_resume)
    val force = stringResource(R.string.action_download_anyway)
    val cancel = stringResource(R.string.action_cancel)
    val state = entry.state
    // I comandi sono legati al trasferimento: senza un id (un'installazione già passata al sistema) non
    // c'è niente da mettere in pausa, e un tasto che non fa niente è peggio di nessun tasto.
    val commands: List<QueueCommand> = when (state) {
        is DownloadState.Error -> listOf(
            QueueCommand("retry", stringResource(R.string.status_retry), FluidIcons.Replay, false) { onRetryApp(entry.appId) },
        )
        is DownloadState.Downloading -> state.transferId?.let { id ->
            listOf(
                QueueCommand("pause", pause, FluidIcons.Pause, false) { onPauseTransfer(id) },
                QueueCommand("cancel", cancel, FluidIcons.Close, true) { onCancelTransfer(id) },
            )
        }.orEmpty()
        is DownloadState.Paused -> state.transferId?.let { id ->
            listOf(
                QueueCommand("resume", resume, FluidIcons.PlayArrow, false) { onResumeTransfer(id) },
                QueueCommand("cancel", cancel, FluidIcons.Close, true) { onCancelTransfer(id) },
            )
        }.orEmpty()
        is DownloadState.Waiting -> state.transferId?.let { id ->
            buildList {
                if (state.canForce) add(QueueCommand("force", force, FluidIcons.PlayArrow, false) { onForceTransfer(id) })
                add(QueueCommand("cancel", cancel, FluidIcons.Close, true) { onCancelTransfer(id) })
            }
        }.orEmpty()
        else -> emptyList()
    }
    // Il tocco sulla riga fa la cosa ovvia: pausa mentre scarica, riprendi in pausa, forza in attesa, riprova dopo un errore.
    val primary = commands.firstOrNull { !it.destructive }
    FluidListRow(
        title = entry.name,
        subtitle = queueSubtitle(entry),
        meta = "v${entry.targetVersion}",
        tone = downloadTone(entry.state),
        badge = { FluidStatusBadge(downloadLabel(entry.state), tone = downloadTone(entry.state)) },
        onClick = primary?.run,
        contextActions = commands.takeIf { it.isNotEmpty() }?.let { list ->
            {
                list.map { FluidContextAction(it.label, it.icon, destructive = it.destructive, onClick = it.run) }
            }
        },
        customActions = commands.map { command -> CustomAccessibilityAction(command.label) { command.run(); true } },
    )
    // La barra vive sotto la riga invece che dentro: FluidListRow non ha uno slot per una cosa
    // larga quanto se stessa, e infilarcela come badge la schiaccerebbe nella colonna di destra.
    val progress = when (state) {
        is DownloadState.Downloading -> state.progress
        is DownloadState.Paused -> state.progress
        else -> null
    }
    if (progress != null || commands.isNotEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (progress != null) {
                FluidProgressBar(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            if (commands.isNotEmpty()) {
                // I comandi in vista, non solo alla pressione lunga: Pausa, Riprendi, Scarica comunque, Annulla.
                // Su un telefono da 360 dp accanto a «Scarica comunque» non ci sta un'altra parola: di «Annulla» resta il segno, e lui
                // col testo grande va su due righe.
                val long = commands.any { it.key == "force" }
                FluidGlassButtonGroup {
                    commands.forEach { command ->
                        val modifier = Modifier.testTag("queue-${entry.appId}-${command.key}")
                        if (long && command.destructive) FluidGlassButtonGroupItem(
                            icon = command.icon,
                            contentDescription = command.label,
                            onClick = command.run,
                            destructive = true,
                            modifier = modifier,
                        ) else FluidGlassButtonGroupItem(
                            text = command.label,
                            onClick = command.run,
                            destructive = command.destructive,
                            leading = if (long) null else { { Icon(command.icon, contentDescription = null) } },
                            maxLines = if (long) 2 else 1,
                            modifier = modifier,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateDetailPane(app: StoreApp, onUpdate: () -> Unit, onOpenDetail: () -> Unit) {
    val version = app.installedChannel?.let(app.entry::versionFor)
    Column(
        modifier = Modifier.fillMaxWidth().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = app.updateLabel,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = releaseNotes(version?.changelog.orEmpty().ifBlank { stringResource(R.string.release_no_notes) }),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 12,
            overflow = TextOverflow.Ellipsis,
        )
        FluidListGroup {
            FluidListRow(
                title = stringResource(R.string.action_update_now),
                subtitle = stringResource(R.string.updates_confirm_once),
                tone = FluidTone.Primary,
                leading = { Icon(FluidIcons.Download, contentDescription = null) },
                onClick = onUpdate,
            )
            FluidListDivider()
            FluidListRow(
                title = stringResource(R.string.action_open_card),
                subtitle = stringResource(R.string.updates_open_card_detail),
                tone = FluidTone.Neutral,
                leading = { Icon(FluidIcons.OpenInNew, contentDescription = null) },
                onClick = onOpenDetail,
            )
        }
    }
}

/**
 * Il tasto che si trasforma nel proprio menù.
 *
 * Il tocco fa la cosa ovvia — aggiorna le app scelte, tutte se sono tutte scelte — e tenerlo premuto
 * apre le tre che non meritano un tasto proprio. Resta abilitato anche mentre la coda gira: «svuota la
 * coda» e «riprova i falliti» servono **proprio** durante una corsa.
 */
@Composable
private fun UpdateAllCapsule(
    visible: Boolean,
    allSelected: Boolean,
    anySelected: Boolean,
    onRecheck: () -> Unit,
    hasFailures: Boolean,
    hasPending: Boolean,
    onUpdateSelection: () -> Unit,
    onRetryFailed: () -> Unit,
    onClearQueue: () -> Unit,
    backdrop: GlassBackdropState,
    modifier: Modifier = Modifier,
) {
    val morphMenu = LocalFluidMorphMenuState.current ?: return
    val retry = stringResource(R.string.action_retry_failed)
    val clear = stringResource(R.string.action_clear_queue)
    val recheck = stringResource(R.string.action_check_now)
    // Sopra la pillola delle schede, alla distanza che l'engine le dà: la pillola è una sola su ogni
    // schermo, anche sul tablet.
    val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
    AnimatedVisibility(visible, modifier, FluidFloatingCapsuleDefaults.enter(reducedMotion), FluidFloatingCapsuleDefaults.exit(reducedMotion)) {
        Box(Modifier.fluidCapsuleInsets(FluidFloatingCapsulePlacement.AboveTabBar)) {
            FluidMorphMenuButton(
                state = morphMenu,
                actions = {
                    listOf(
                        FluidContextAction(label = retry, icon = FluidIcons.Replay, enabled = hasFailures, onClick = onRetryFailed),
                        FluidContextAction(
                            label = clear,
                            icon = FluidIcons.DeleteSweep,
                            enabled = hasPending,
                            destructive = true,
                            onClick = onClearQueue,
                        ),
                        FluidContextAction(label = recheck, icon = FluidIcons.Refresh, onClick = onRecheck),
                    )
                },
                onClick = { if (anySelected) onUpdateSelection() },
                text = stringResource(
                    when {
                        !anySelected -> R.string.action_queue_options
                        allSelected -> R.string.action_update_all
                        else -> R.string.action_update_selected_short
                    },
                ),
                icon = if (anySelected) FluidIcons.Download else FluidIcons.MoreVert,
                opensOnTap = !anySelected,
                backdrop = backdrop,
                modifier = Modifier.testTag("update-all"),
            )
        }
    }
}

/**
 * Chiede il permesso notifiche una volta sola, e solo qui.
 *
 * Qui e non all'avvio: un dialogo di sistema come primo fotogramma di un'app appena installata è una
 * domanda senza contesto, e la risposta prevedibile è no.
 */
@Composable
private fun RequestNotificationPermissionOnce(missing: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberFluidLockSafeLauncher(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(missing, asked) {
        if (missing && !asked) {
            asked = true
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun updatesSubtitle(total: Int, queue: List<QueueEntry>): String {
    queue.firstOrNull(QueueEntry::isRunning)?.let { return stringResource(R.string.updates_working_on, it.name) }
    return when (total) {
        0 -> stringResource(R.string.updates_subtitle_none)
        else -> pluralStringResource(R.plurals.updates_subtitle_behind, total, total)
    }
}

@Composable
private fun queueDetail(queue: List<QueueEntry>): String {
    val done = queue.count(QueueEntry::isDone)
    val failed = queue.count(QueueEntry::isFailed)
    return buildList {
        add(pluralStringResource(R.plurals.queue_in_list, queue.size, queue.size))
        if (done > 0) add(pluralStringResource(R.plurals.queue_done, done, done))
        if (failed > 0) add(pluralStringResource(R.plurals.queue_failed, failed, failed))
    }.joinToString(" • ")
}

@Composable
private fun queueSubtitle(entry: QueueEntry): String = when (val state = entry.state) {
    is DownloadState.Error -> state.message
    is DownloadState.Verifying -> state.message
    is DownloadState.AwaitingUser -> state.message
    is DownloadState.Installing -> state.message
    is DownloadState.Installed -> stringResource(R.string.queue_installed, state.version)
    is DownloadState.Downloading -> stringResource(R.string.download_downloading_detail)
    is DownloadState.Paused -> stringResource(R.string.download_paused_detail)
    is DownloadState.Waiting -> state.reason
    DownloadState.Queued -> stringResource(R.string.queue_waiting_turn)
    DownloadState.Idle -> stringResource(R.string.queue_ready)
}
