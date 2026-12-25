package com.pampa.store.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pampa.store.R
import com.pampa.store.account.StoreAccountInput
import com.pampa.store.account.restoreCandidates
import com.pampa.store.data.StoreUiState
import dev.antigravity.fluidengine.account.Place
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.PlaceAccess
import dev.antigravity.fluidengine.account.host.backup.StoreBackupJob
import dev.antigravity.fluidengine.account.host.sync.StoreSyncResult
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidCheckbox
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val placeKinds = mapOf(
    Place.HOME to R.string.hub_place_home,
    Place.SCHOOL to R.string.hub_place_school,
    Place.WORK to R.string.hub_place_work,
    Place.OTHER to R.string.hub_place_other,
)

private class PlaceEdit(val place: Place?)

@Composable
internal fun PlacesPage(page: HubPage) {
    val changes by page.host.changes.collectAsStateWithLifecycle()
    var places by remember { mutableStateOf<List<Place>?>(null) }
    var edit by remember { mutableStateOf<PlaceEdit?>(null) }
    var delete by remember { mutableStateOf<Place?>(null) }
    var offline by remember { mutableStateOf(false) }
    var syncStatus by remember { mutableStateOf<Int?>(null) }

    fun sync() = page.run({ page.host.syncPlaces() }) {
        syncStatus = placesSyncStatusMessage(it)
    }

    LaunchedEffect(changes) {
        try {
            places = withContext(Dispatchers.IO) {
                page.host.preparePlaces()
                page.host.placesStore.all()
            }
            offline = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            offline = true
        }
    }

    HubScreen(
        R.string.hub_places, page.back,
        page.message() ?: if (offline) hubNote(R.string.hub_operation_failed) else syncStatus?.let { hubNote(it) { syncStatus = null } },
        // Finché il server non apre la raccolta, i luoghi restano qui e non c'è niente da aggiornare.
        // Lo stesso per chi non ha un account da poter usare: gli si direbbe di accedere.
        onRefresh = if (page.closed || page.signedIn == null && !LocalAccountOffered.current) null else ::sync,
    ) {
        item {
            AccountSection(null, footnote = if (places?.isEmpty() == true) stringResource(R.string.hub_no_places) else null) {
                for (place in places.orEmpty()) {
                    AccountRow(
                        AccountGlyph.Places, place.name,
                        listOfNotNull(stringResource(placeKinds[place.kind] ?: R.string.hub_place_other), place.address).joinToString(" · "),
                    ) { edit = PlaceEdit(place) }
                    FluidListDivider()
                }
                AccountRow(AccountGlyph.Add, stringResource(R.string.hub_place_add), stringResource(R.string.acct_place_add_about), enabled = !page.state.busy) { edit = PlaceEdit(null) }
            }
        }
        item {
            AccountSection(stringResource(R.string.acct_places_privacy)) {
                AccountRow(AccountGlyph.Security, stringResource(R.string.hub_place_access), stringResource(R.string.acct_place_access_about)) { page.open(Routes.AccountPlaceAccess) }
            }
        }
    }

    edit?.let { request ->
        PlaceEditor(
            request.place,
            dismiss = { edit = null },
            save = { place ->
                page.run({
                    page.host.preparePlaces()
                    check(page.host.placesStore.put(null, place))
                    if (page.host.signedIn() != null) page.host.syncPlaces()
                }) {}
            },
            delete = { place ->
                edit = null
                delete = place
            },
        )
    }

    delete?.let { place ->
        HubConfirm(R.string.hub_place_delete, R.string.hub_place_delete_detail, { delete = null }, confirm = R.string.hub_place_delete, destructive = true) {
            page.action {
                page.host.placesStore.delete(null, place.id)
                if (page.host.signedIn() != null) page.host.syncPlaces()
            }
        }
    }
}

@Composable
private fun PlaceEditor(place: Place?, dismiss: () -> Unit, save: (Place) -> Unit, delete: (Place) -> Unit) {
    var name by remember { mutableStateOf(place?.name.orEmpty()) }
    var address by remember { mutableStateOf(place?.address.orEmpty()) }
    var kind by remember { mutableStateOf(place?.kind ?: Place.OTHER) }
    var lat by remember { mutableStateOf(place?.latitude?.toString().orEmpty()) }
    var lon by remember { mutableStateOf(place?.longitude?.toString().orEmpty()) }
    val latitude = lat.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
    val longitude = lon.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
    FluidAlert(
        title = stringResource(if (place == null) R.string.hub_place_add else R.string.hub_place_edit),
        onDismissRequest = dismiss,
        actions = buildList {
            add(FluidAlertAction(stringResource(R.string.hub_cancel), dismiss))
            if (place != null) add(FluidAlertAction(stringResource(R.string.hub_place_delete), { delete(place) }, FluidAlertAction.Emphasis.Destructive))
            add(FluidAlertAction(stringResource(R.string.hub_save), {
                val value = Place(
                    place?.id ?: UUID.randomUUID().toString(), name.trim(), kind,
                    checkNotNull(latitude), checkNotNull(longitude), address.trim().takeIf(String::isNotEmpty),
                )
                dismiss()
                save(value)
            }, enabled = name.isNotBlank() && latitude != null && longitude != null))
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HubField(name, R.string.hub_place_name, limit = 80) { name = it }
                for ((value, label) in placeKinds) {
                    FluidCheckbox(checked = kind == value, onCheckedChange = { kind = value }, label = stringResource(label))
                }
                HubField(lat, R.string.hub_place_latitude, limit = 24) { lat = it }
                HubField(lon, R.string.hub_place_longitude, limit = 24) { lon = it }
                HubField(address, R.string.hub_place_address, limit = 250) { address = it }
            }
        },
    )
}

@Composable
internal fun PlaceAccessPage(page: HubPage, state: StoreUiState) {
    val changes by page.host.changes.collectAsStateWithLifecycle()
    var decisions by remember { mutableStateOf<Map<String, PlaceAccess>>(emptyMap()) }
    var failed by remember { mutableStateOf(false) }
    var app by remember { mutableStateOf<AppPolicy.AppEntry?>(null) }

    LaunchedEffect(changes) {
        try {
            decisions = withContext(Dispatchers.IO) {
                page.host.preparePlaces()
                page.host.placesStore.decisions()
            }
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val policy = page.host.policy
    val entries = (policy.apps.keys + decisions.keys).mapNotNull(policy::entryFor).filter { it.places == AppPolicy.Places.ASK }
        .sortedWith(compareBy(AppPolicy.AppEntry::name, AppPolicy.AppEntry::packageName))

    HubScreen(R.string.hub_place_access, page.back, page.message() ?: if (failed) hubNote(R.string.hub_operation_failed) else null) {
        item {
            AccountSection(null, footnote = stringResource(R.string.acct_place_access_note)) {
                entries.forEachIndexed { index, entry ->
                    if (index > 0) FluidListDivider()
                    FluidListRow(
                        title = entry.name,
                        subtitle = stringResource(decisions[entry.packageName].stateLabel()),
                        leading = { AccountAppIcon(entry.packageName, entry.name, state.iconUrl(entry.packageName)) },
                        leadingTile = false,
                        onClick = { app = entry },
                    )
                }
            }
        }
    }
    app?.let { entry ->
        fun set(access: PlaceAccess?) {
            app = null
            page.action {
                if (access == null) page.host.placesStore.forget(entry.packageName)
                else check(page.host.placesStore.setAccess(entry.packageName, access))
            }
        }

        FluidAlert(
            title = entry.name,
            message = stringResource(decisions[entry.packageName].stateLabel()),
            onDismissRequest = { app = null },
            actions = listOf(
                FluidAlertAction(stringResource(R.string.hub_cancel), { app = null }),
                FluidAlertAction(stringResource(R.string.hub_places_read), { set(PlaceAccess.READ) }),
                FluidAlertAction(stringResource(R.string.hub_places_write), { set(PlaceAccess.READ_WRITE) }),
                FluidAlertAction(stringResource(R.string.hub_places_revoke), { set(PlaceAccess.NONE) }, FluidAlertAction.Emphasis.Destructive),
                FluidAlertAction(stringResource(R.string.hub_places_ask_again), { set(null) }),
            ),
        )
    }
}

@StringRes
internal fun placesSyncStatusMessage(result: StoreSyncResult): Int = when (result) {
    is StoreSyncResult.Ok -> R.string.hub_places_synced
    StoreSyncResult.SignedOut -> R.string.hub_places_local
    StoreSyncResult.NoE2e, StoreSyncResult.Locked -> R.string.hub_backup_needs_keys
    StoreSyncResult.Offline -> R.string.hub_offline
    is StoreSyncResult.Failed -> when (val failure = result.failure) {
        SyncFailure.Offline -> R.string.hub_offline
        is SyncFailure.RetryLater -> R.string.hub_places_retry_later
        is SyncFailure.Rejected -> when (failure.code) {
            SyncFailure.QuotaExceeded -> R.string.hub_places_quota_full
            SyncFailure.Detached -> R.string.hub_places_local
            else -> R.string.hub_operation_failed
        }
    }
}

/** Com'è adesso, non il comando che lo cambia: «Può leggerli», non «Consenti lettura». */
@StringRes
private fun PlaceAccess?.stateLabel(): Int = when (this) {
    PlaceAccess.READ -> R.string.acct_place_reads
    PlaceAccess.READ_WRITE -> R.string.acct_place_writes
    PlaceAccess.NONE -> R.string.hub_places_denied
    null -> R.string.hub_places_undecided
}

@Composable
internal fun BackupPage(page: HubPage, state: StoreUiState, enqueue: (Set<String>) -> Unit) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.acct_sync_title)
    if (page.closed) return ClosedPage(page, R.string.acct_sync_title)
    val overview by page.controller.overview.collectAsStateWithLifecycle()
    var loaded by remember(page.signedIn.deviceId) { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<Int?>(null) }
    var packages by remember(page.signedIn.deviceId) { mutableStateOf<Set<String>?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var version by remember { mutableIntStateOf(0) }

    LaunchedEffect(page.signedIn.deviceId, version) {
        page.controller.refreshOverview(force = version > 0)
        loaded = true
    }

    val backups = overview.backups
    val mine = backups?.firstOrNull { it.packageName == AppPolicy.STORE }
    val keysClosed = page.state.needsDoor || !page.state.hasCustody
    HubScreen(
        R.string.acct_sync_title, page.back,
        page.message() ?: outcome?.let { hubNote(it) { outcome = null } },
        onRefresh = { outcome = null; version++ },
    ) {
        if (page.state.unreachable || loaded && backups == null) item(key = "offline") {
            AccountOfflineCard(stringResource(R.string.acct_offline_list), page.state.busy) { version++ }
        } else if (keysClosed && page.state.profile != null) item(key = "closed") {
            val locked = page.state.needsDoor
            AccountStatusCard(
                AccountGlyph.Lock, stringResource(if (locked) R.string.acct_locked_title else R.string.acct_encrypt_title),
                stringResource(if (locked) R.string.acct_backup_locked else R.string.acct_encrypt_text), hue = AccountHue.Amber,
                actions = listOf(AccountAction(stringResource(if (locked) R.string.hub_open_encryption else R.string.hub_start_encryption)) {
                    page.open(if (locked) Routes.AccountSecurity else Routes.AccountRecoveryCode)
                }),
            )
        }
        item(key = "space") {
            AccountStatusCard(AccountGlyph.Sync, stringResource(R.string.acct_space_title), stringResource(R.string.acct_space_text)) {
                // Due voci e nessun totale: la quota della sincronizzazione non conta i backup, e un numero unico mentirebbe.
                val waiting = stringResource(if (loaded) R.string.acct_space_unknown else R.string.acct_space_loading)
                val sync = overview.sync
                val saved = overview.backupSpace
                AccountSpaceBar(stringResource(R.string.acct_space_sync), sync?.let { spaceLabel(it.bytes, it.cap) } ?: waiting, sync?.fraction ?: 0f, AccountHue.Violet)
                AccountSpaceBar(stringResource(R.string.acct_space_backup), saved?.let { spaceLabel(it.bytes, it.cap) } ?: waiting, saved?.fraction ?: 0f, AccountHue.Blue)
            }
        }
        // Una voce spenta dice perché: i dati chiusi, o ancora nessun backup da cui partire.
        val closed = if (!keysClosed) null else if (page.state.needsDoor) R.string.acct_open_first else R.string.acct_backup_off
        val missing = when {
            mine != null -> null
            backups != null -> R.string.hub_no_backup
            else -> if (loaded) R.string.hub_backup_unavailable else R.string.hub_backup_status_loading
        }
        item(key = "store") {
            AccountSection(stringResource(R.string.acct_backup_store), footnote = stringResource(R.string.acct_backup_store_note)) {
                AccountRow(
                    AccountGlyph.Backup, stringResource(R.string.hub_backup_now),
                    if (closed == null && mine != null) stringResource(R.string.acct_backup_last, accountMoment(mine.createdAt))
                    else stringResource(closed ?: missing ?: R.string.hub_no_backup),
                    enabled = !page.state.busy && !keysClosed, disclosure = false,
                ) {
                    page.run({ page.host.runBackup() }) {
                        outcome = when (it) {
                            is StoreBackupJob.Outcome.Uploaded -> R.string.hub_backup_done
                            StoreBackupJob.Outcome.Unchanged -> R.string.hub_backup_unchanged
                            StoreBackupJob.Outcome.NoE2e, StoreBackupJob.Outcome.Locked -> R.string.hub_backup_needs_keys
                            StoreBackupJob.Outcome.SignedOut -> R.string.hub_signin_required
                            StoreBackupJob.Outcome.Offline -> R.string.hub_offline
                            is StoreBackupJob.Outcome.Failed -> R.string.hub_operation_failed
                        }
                        if (it is StoreBackupJob.Outcome.Uploaded) version++
                    }
                }
                FluidListDivider()
                AccountRow(
                    AccountGlyph.Restore, stringResource(R.string.hub_restore_backup), stringResource(closed ?: missing ?: R.string.acct_restore_about),
                    enabled = !page.state.busy && mine != null && !keysClosed,
                ) {
                    page.run({
                        restorePackages() ?: throw StoreAccountInput(R.string.hub_no_backup)
                    }) {
                        packages = it
                        selected = state.apps.restoreCandidates(it).map { app -> app.entry.packageName }.toSet()
                    }
                }
            }
        }
        val others = backups.orEmpty().filter { it.packageName != AppPolicy.STORE }
        if (others.isNotEmpty()) item(key = "apps") {
            AccountSection(stringResource(R.string.acct_backup_apps), footnote = stringResource(R.string.acct_backup_apps_note)) {
                others.forEachIndexed { index, backup ->
                    if (index > 0) FluidListDivider()
                    FluidListRow(
                        title = backup.name,
                        subtitle = stringResource(R.string.acct_backup_last, accountMoment(backup.createdAt)),
                        leading = { AccountAppIcon(backup.packageName, backup.name, state.iconUrl(backup.packageName)) },
                        leadingTile = false,
                        badge = {
                            Text(
                                accountBytes(backup.total, LocalLocale.current.platformLocale),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        disclosure = false,
                    )
                }
            }
        }
    }

    packages?.let { restored ->
        val candidates = state.apps.restoreCandidates(restored)
        val eligible = candidates.map { it.entry.packageName }.toSet()
        val chosen = selected.intersect(eligible)
        FluidAlert(
            title = if (candidates.isEmpty()) stringResource(R.string.hub_restore_none)
            else pluralStringResource(R.plurals.hub_restore_offer, restored.size, restored.size),
            message = if (candidates.isNotEmpty() && candidates.size != restored.size) {
                pluralStringResource(R.plurals.hub_restore_available, candidates.size, candidates.size)
            } else null,
            onDismissRequest = { packages = null },
            actions = listOf(
                FluidAlertAction(stringResource(if (candidates.isEmpty()) R.string.action_ok else R.string.hub_cancel), { packages = null }),
                FluidAlertAction(stringResource(R.string.hub_install), {
                    if (page.host.signedIn()?.deviceId == page.signedIn.deviceId) enqueue(chosen)
                    packages = null
                }, enabled = chosen.isNotEmpty()),
            ),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (candidate in candidates) {
                        val packageName = candidate.entry.packageName
                        FluidCheckbox(
                            checked = packageName in selected,
                            onCheckedChange = { selected = if (it) selected + packageName else selected - packageName },
                            label = candidate.entry.name,
                        )
                    }
                }
            },
        )
    }
}
