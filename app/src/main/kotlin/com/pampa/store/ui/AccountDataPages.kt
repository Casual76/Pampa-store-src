package com.pampa.store.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pampa.store.R
import com.pampa.store.account.StoreAccountInput
import com.pampa.store.account.restoreCandidates
import com.pampa.store.data.StoreUiState
import dev.antigravity.fluidengine.account.BackupInfo
import dev.antigravity.fluidengine.account.Place
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.PlaceAccess
import dev.antigravity.fluidengine.account.host.backup.StoreBackupJob
import dev.antigravity.fluidengine.account.host.sync.StoreSyncResult
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidCheckbox
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Security
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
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
        page.message() ?: if (offline) stringResource(R.string.hub_operation_failed) else syncStatus?.let { stringResource(it) },
        onRefresh = ::sync,
    ) {
        item {
            FluidListGroup(glass = true) {
                HubRow(R.string.hub_place_add, icon = FluidIcons.Add, enabled = !page.state.busy) { edit = PlaceEdit(null) }
                FluidListDivider()
                HubRow(R.string.hub_place_access, icon = FluidIcons.Security) { page.open(Routes.AccountPlaceAccess) }
            }
        }
        if (places?.isEmpty() == true) item { FluidSectionFootnote(stringResource(R.string.hub_no_places)) }
        items(places.orEmpty(), key = Place::id) { place ->
            FluidListGroup(glass = true) {
                FluidListRow(
                    title = place.name,
                    subtitle = stringResource(placeKinds[place.kind] ?: R.string.hub_place_other),
                    meta = place.address,
                    onClick = { edit = PlaceEdit(place) },
                )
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
        HubConfirm(R.string.hub_place_delete, R.string.hub_place_delete_detail, { delete = null }, destructive = true) {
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
                HubField(name, R.string.hub_place_name) { name = it }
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
internal fun PlaceAccessPage(page: HubPage) {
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

    HubScreen(R.string.hub_place_access, page.back, page.message() ?: if (failed) stringResource(R.string.hub_operation_failed) else null) {
        items(entries, key = AppPolicy.AppEntry::packageName) { entry ->
            FluidListGroup(glass = true) {
                FluidListRow(
                    title = entry.name,
                    subtitle = stringResource(decisions[entry.packageName].label()),
                    meta = entry.packageName,
                    onClick = { app = entry },
                )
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
            message = stringResource(decisions[entry.packageName].label()),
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

@StringRes
private fun PlaceAccess?.label(): Int = when (this) {
    PlaceAccess.READ -> R.string.hub_places_read
    PlaceAccess.READ_WRITE -> R.string.hub_places_write
    PlaceAccess.NONE -> R.string.hub_places_denied
    null -> R.string.hub_places_undecided
}

@Composable
internal fun BackupPage(page: HubPage, state: StoreUiState, enqueue: (Set<String>) -> Unit) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_backup)
    var latest by remember(page.signedIn.deviceId) { mutableStateOf<BackupInfo?>(null) }
    var loaded by remember(page.signedIn.deviceId) { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<Int?>(null) }
    var packages by remember(page.signedIn.deviceId) { mutableStateOf<Set<String>?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }

    fun refresh() = page.run({ listOfNotNull(lastBackup()) }) {
        latest = it.firstOrNull()
        loaded = true
    }

    LaunchedEffect(page.signedIn.deviceId) {
        try {
            latest = withContext(Dispatchers.IO) { page.controller.lastBackup() }
            loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            outcome = R.string.hub_backup_unavailable
        }
    }

    HubScreen(R.string.hub_backup, page.back, page.message() ?: outcome?.let { stringResource(it) }, onRefresh = ::refresh) {
        item {
            FluidListGroup(glass = true) {
                FluidListRow(
                    title = stringResource(R.string.hub_last_backup),
                    subtitle = latest?.let { hubDate(it.createdAt) } ?: stringResource(if (loaded) R.string.hub_no_backup else R.string.hub_backup_status_loading),
                    disclosure = false,
                )
                FluidListDivider()
                HubRow(R.string.hub_backup_now, enabled = !page.state.busy) {
                    page.run({ page.host.runBackup() }) {
                        outcome = when (it) {
                            is StoreBackupJob.Outcome.Uploaded -> R.string.hub_backup_done
                            StoreBackupJob.Outcome.Unchanged -> R.string.hub_backup_unchanged
                            StoreBackupJob.Outcome.NoE2e, StoreBackupJob.Outcome.Locked -> R.string.hub_backup_needs_keys
                            StoreBackupJob.Outcome.SignedOut -> R.string.hub_signin_required
                            StoreBackupJob.Outcome.Offline -> R.string.hub_offline
                            is StoreBackupJob.Outcome.Failed -> R.string.hub_operation_failed
                        }
                        if (it is StoreBackupJob.Outcome.Uploaded) refresh()
                    }
                }
                FluidListDivider()
                HubRow(R.string.hub_restore_backup, enabled = !page.state.busy) {
                    page.run({
                        restorePackages() ?: throw StoreAccountInput(R.string.hub_no_backup)
                    }) {
                        packages = it
                        selected = state.apps.restoreCandidates(it).map { app -> app.entry.packageName }.toSet()
                    }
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
