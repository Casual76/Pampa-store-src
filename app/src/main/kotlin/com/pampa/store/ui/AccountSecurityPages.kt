package com.pampa.store.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.pampa.store.R
import com.pampa.store.account.TransferConfirmation
import com.pampa.store.account.flag
import com.pampa.store.account.number
import com.pampa.store.account.obj
import com.pampa.store.account.rows
import com.pampa.store.account.text
import dev.antigravity.fluidengine.account.host.custody.DoorSecret
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import dev.antigravity.fluidengine.account.host.custody.TransferOffer
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.qr.FluidZxingQr
import dev.antigravity.fluidengine.security.FluidBiometrics
import dev.antigravity.fluidengine.security.rememberFluidSystemAuthenticator
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidSecureWindowHold
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.QrCode
import dev.antigravity.fluidengine.ui.fluid.icons.QrCodeScanner
import dev.antigravity.fluidengine.ui.fluid.share.FluidQrCode
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.vault.VaultAuthResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

@Composable
internal fun MethodsPage(page: HubPage) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_methods)
    val rows = rememberHubRows(page, "/v1/methods")
    val recoverySession = page.signedIn.kind == SessionKind.RECOVERY
    val hasRecovery = page.state.profile?.obj("methods")?.flag("recovery") == true || rows.data?.flag("recovery") == true
    var add by rememberSaveable { mutableStateOf(false) }
    var remove by remember { mutableStateOf<JsonObject?>(null) }
    var removeRecovery by rememberSaveable { mutableStateOf(false) }
    HubScreen(R.string.hub_methods, page.back, rows.message(page), rows.reload) {
        if (recoverySession) item { FluidSectionFootnote(stringResource(R.string.hub_recovery_session)) }
        item {
            FluidListGroup(glass = true) {
                HubRow(R.string.hub_add_passkey, enabled = !page.state.busy) { add = true }
                FluidListDivider()
                HubRow(R.string.hub_google) { page.open(Routes.AccountGoogle) }
                if (!recoverySession && !page.state.needsDoor) {
                    FluidListDivider()
                    HubRow(R.string.hub_recovery_code) { page.open(Routes.AccountRecoveryCode) }
                    if (hasRecovery) {
                        FluidListDivider()
                        HubRow(R.string.hub_remove_recovery, enabled = !page.state.busy) { removeRecovery = true }
                    }
                }
            }
        }
        for (passkey in rows.data?.rows("passkeys").orEmpty()) {
            val id = passkey.text("id") ?: continue
            item(key = id) {
                FluidListGroup(glass = true) {
                    FluidListRow(
                        title = passkey.text("name") ?: stringResource(R.string.hub_passkey),
                        subtitle = passkey.number("createdAt")?.let { hubDate(it) }.orEmpty(),
                        disclosure = !recoverySession,
                        onClick = if (recoverySession || page.state.busy) null else ({ remove = passkey }),
                    )
                }
            }
        }
        pendingActions(page)
    }
    if (add) HubEditText(R.string.hub_add_passkey, R.string.hub_passkey_name, "", { add = false }, R.string.hub_create_passkey) { name ->
        page.run({ addPasskey(name, page.credentials) }) {
            rows.reload()
            val s = page.controller.state.value
            if (s.activeRecoveryCode != null || s.hasPendingCode) page.open(Routes.AccountRecoveryCode)
        }
    }
    remove?.let { passkey ->
        HubConfirm(R.string.hub_remove_passkey, R.string.hub_remove_passkey_detail, { remove = null }, destructive = true) {
            val id = checkNotNull(passkey.text("id"))
            val credential = passkey.text("credentialId") ?: id
            page.run({ removeDoor("/v1/passkeys/${pathId(id)}", "prf:$credential", page.credentials) }) { rows.reload() }
        }
    }
    if (removeRecovery) HubConfirm(R.string.hub_remove_recovery, R.string.hub_remove_recovery_detail, { removeRecovery = false }, destructive = true) {
        page.run({ removeDoor("/v1/recovery", DoorSecret.RECOVERY_DOOR, page.credentials) }) { rows.reload() }
    }
}

@Composable
internal fun DevicesPage(page: HubPage) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_devices)
    val rows = rememberHubRows(page, "/v1/devices")
    val full = page.signedIn.kind == SessionKind.FULL
    var device by remember { mutableStateOf<JsonObject?>(null) }
    var edit by remember { mutableStateOf<JsonObject?>(null) }
    var revoke by remember { mutableStateOf<JsonObject?>(null) }
    var signOutThis by rememberSaveable { mutableStateOf(false) }
    var all by rememberSaveable { mutableStateOf(false) }
    HubScreen(R.string.hub_devices, page.back, rows.message(page), rows.reload) {
        items(rows.data?.rows("devices").orEmpty()) { row ->
            FluidListGroup(glass = true) {
                FluidListRow(
                    title = row.text("name") ?: stringResource(R.string.hub_device),
                    subtitle = if (row.flag("current")) stringResource(R.string.hub_this_device) else row.number("lastSeenDay")?.let {
                        stringResource(R.string.hub_last_seen, hubDay(it))
                    }.orEmpty(),
                    disclosure = full,
                    onClick = if (full && !page.state.busy) ({ device = row }) else null,
                )
            }
        }
        item {
            FluidListGroup(glass = true) {
                HubRow(R.string.hub_signout_others, enabled = !page.state.busy) { all = true }
            }
        }
        pendingActions(page)
    }
    device?.let { row ->
        val isCurrent = row.flag("current")
        FluidAlert(
            title = row.text("name") ?: stringResource(R.string.hub_device),
            onDismissRequest = { device = null },
            actions = listOf(
                FluidAlertAction(stringResource(R.string.hub_cancel), { device = null }),
                FluidAlertAction(stringResource(R.string.hub_rename_device), {
                    device = null
                    edit = row
                }),
                if (isCurrent) {
                    FluidAlertAction(stringResource(R.string.hub_signout), {
                        device = null
                        signOutThis = true
                    })
                } else {
                    FluidAlertAction(stringResource(R.string.hub_revoke_device), {
                        device = null
                        revoke = row
                    }, FluidAlertAction.Emphasis.Destructive)
                },
            ),
        )
    }
    if (signOutThis) HubConfirm(R.string.hub_signout, R.string.hub_signout_detail, { signOutThis = false }) {
        page.run({ signOut() }) { page.back() }
    }
    edit?.let { row ->
        HubEditText(R.string.hub_rename_device, R.string.hub_device_name, row.text("name").orEmpty(), { edit = null }) { name ->
            page.run({
                val id = checkNotNull(row.text("id"))
                change("PATCH", "/v1/devices/${pathId(id)}", page.credentials, jsonName("name", name))
            }) { rows.reload() }
        }
    }
    revoke?.let { row ->
        HubConfirm(R.string.hub_revoke_device, R.string.hub_revoke_device_detail, { revoke = null }, destructive = true) {
            page.run({ revokeDevice(checkNotNull(row.text("id")), page.credentials) }) { rows.reload() }
        }
    }
    if (all) HubConfirm(R.string.hub_signout_others, R.string.hub_signout_others_detail, { all = false }, destructive = true) {
        page.run({
            change("POST", "/v1/devices/sign-out-others", page.credentials, strong = true)
        }) { rows.reload() }
    }
}

@Composable
internal fun ActivityPage(page: HubPage) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_activity)
    val rows = rememberHubRows(page, "/v1/security-events")
    val events = rows.data?.rows("events")
    HubScreen(R.string.hub_activity, page.back, rows.message(page), rows.reload) {
        if (events?.isEmpty() == true) item { FluidSectionFootnote(stringResource(R.string.hub_no_events)) }
        items(events.orEmpty()) { event ->
            val kind = event.text("type") ?: event.text("kind") ?: event.text("action")
            val title = when (kind) {
                "login", "session.login", "sign_in", "passkey.login", "google.login" -> R.string.hub_signin
                "device.revoked", "device.revoke", "session_revoked" -> R.string.hub_revoke_device
                "devices.sign_out_others", "devices.signout_others" -> R.string.hub_event_signout_others
                "keys.transfer.refused", "transfer.refused" -> R.string.hub_not_me
                "google.link", "google.linked" -> R.string.hub_link_google
                "google.unlink", "google.unlinked" -> R.string.hub_event_google_unlink
                "recovery.redeem" -> R.string.hub_signin_recovery
                "recovery.create", "recovery.replace", "recovery.created" -> R.string.hub_event_recovery_create
                "recovery.remove", "recovery.delete", "recovery.removed" -> R.string.hub_event_recovery_remove
                "passkey.add", "passkey.added", "passkey.register" -> R.string.hub_event_passkey_add
                "passkey.remove", "passkey.delete", "passkey.removed" -> R.string.hub_event_passkey_remove
                "keys.rotate", "keys.rotate_lost", "epoch.rotate" -> R.string.hub_event_keys_rotate
                "keys.reset" -> R.string.hub_event_keys_reset
                "account.delete", "account.deleting" -> R.string.hub_event_account_delete
                "account.restore", "account.restored" -> R.string.hub_event_account_restore
                else -> R.string.hub_security_event
            }
            FluidListGroup(glass = true) {
                FluidListRow(
                    title = stringResource(title),
                    subtitle = (event.number("createdAt") ?: event.number("at"))?.let { hubDate(it) }.orEmpty(),
                    meta = event.text("deviceName"),
                    disclosure = false,
                )
            }
        }
    }
}

@Composable
internal fun ConnectedAppsPage(page: HubPage) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_apps)
    val rows = rememberHubRows(page, "/v1/apps")
    var disconnect by remember { mutableStateOf<String?>(null) }
    val apps = rows.data?.rows("apps")
    HubScreen(R.string.hub_apps, page.back, rows.message(page), rows.reload) {
        if (apps?.isEmpty() == true) item { FluidSectionFootnote(stringResource(R.string.hub_no_apps)) }
        items(apps.orEmpty()) { row ->
            val packageName = row.text("package") ?: return@items
            val connected = !row.flag("disconnected") && row.text("status") != "disconnected" &&
                row["connected"]?.let { row.flag("connected") } != false
            FluidListGroup(glass = true) {
                FluidListRow(
                    title = page.host.policy.entryFor(packageName)?.name ?: row.text("name") ?: packageName,
                    subtitle = "",
                    disclosure = false,
                )
                FluidListDivider()
                HubRow(if (connected) R.string.hub_disconnect_app else R.string.hub_connect_app, enabled = !page.state.busy) {
                    if (connected) {
                        disconnect = packageName
                    } else {
                        page.run({
                            change("POST", "/v1/apps/${pathId(packageName)}/connect", page.credentials)
                            page.host.appConnectionChanged(packageName)
                        }) { rows.reload() }
                    }
                }
            }
        }
        pendingActions(page)
    }
    disconnect?.let { packageName ->
        HubConfirm(R.string.hub_disconnect_app, R.string.hub_disconnect_app_detail, { disconnect = null }, destructive = true) {
            page.run({
                change("DELETE", "/v1/apps/${pathId(packageName)}", page.credentials, strong = true)
                page.host.appConnectionChanged(packageName)
            }) { rows.reload() }
        }
    }
}

@Composable
internal fun RecoveryCodePage(page: HubPage) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_recovery_code)
    FluidSecureWindowHold(active = true, blockScreenshots = true)
    var code by remember(page.signedIn.deviceId) { mutableStateOf<RecoveryCode?>(null) }
    val first = !page.state.hasCustody
    val recoveryWaiting = page.state.pending.any { it.action?.startsWith("recovery.") == true }
    val shown = page.state.activeRecoveryCode ?: code

    HubScreen(if (first) R.string.hub_start_encryption else R.string.hub_recovery_code, page.back, page.message()) {
        item { FluidSectionFootnote(stringResource(if (shown == null) R.string.hub_recovery_intro else R.string.hub_recovery_keep_safe)) }
        if (shown != null) {
            item {
                FluidListGroup(glass = true, modifier = Modifier.testTag("hub-recovery-secret")) {
                    FluidListRow(title = shown.display, subtitle = "", disclosure = false)
                    FluidListDivider()
                    page.ActionRow(R.string.hub_save_password) { page.credentials.saveRecovery(shown) }
                    FluidListDivider()
                    HubRow(R.string.hub_code_seen, enabled = !page.state.busy) {
                        page.run({ recoveryCodeSeen() }) {
                            code = null
                            page.back()
                        }
                    }
                }
            }
        } else {
            item {
                FluidListGroup(glass = true) {
                    HubRow(
                        when {
                            page.state.hasPendingCode -> R.string.hub_show_pending_code
                            first -> R.string.hub_start_encryption
                            else -> R.string.hub_create_recovery
                        },
                        enabled = !page.state.busy && !page.state.needsDoor,
                    ) {
                        page.run({
                            if (first && !recoveryWaiting) startEncryption(page.credentials) else createRecoveryCode(page.credentials)
                        }) { code = it }
                    }
                }
            }
        }
        pendingActions(page)
    }
}

@Composable
internal fun TransferPage(page: HubPage) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_transfer)
    FluidSecureWindowHold(active = true, blockScreenshots = true)
    var offer by remember(page.signedIn.deviceId) { mutableStateOf<TransferOffer?>(null) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    var done by rememberSaveable { mutableStateOf(false) }
    var expired by rememberSaveable { mutableStateOf(false) }
    var transfer by remember { mutableStateOf<TransferConfirmation?>(null) }
    var suspicious by rememberSaveable { mutableStateOf<String?>(null) }
    val authenticator = rememberFluidSystemAuthenticator()
    val confirmTitle = stringResource(R.string.hub_transfer_confirm)
    val current = offer
    val confirmation = transfer

    DisposableEffect(current) { onDispose { current?.forget() } }
    DisposableEffect(confirmation) { onDispose { confirmation?.forget() } }
    LaunchedEffect(current) {
        if (current != null) {
            val completed = withTimeoutOrNull(600_000) {
                page.controller.pollTransferSession(current)
            } == true
            done = completed
            expired = !completed && page.controller.state.value.notice == null
            offer = null
        }
    }

    if (scanning) {
        QrScannerScreen(
            onBack = { scanning = false },
            enabled = !page.state.busy && confirmation == null,
            message = page.message(),
            onCode = { text ->
                page.run({ inspectTransfer(text) }) {
                    transfer = it
                    scanning = false
                }
            },
        )
    } else {
        HubScreen(R.string.hub_transfer, page.back, page.message()) {
            if (done || expired) item { FluidSectionFootnote(stringResource(if (done) R.string.hub_transfer_done else R.string.hub_qr_ended)) }
            if (current == null) {
                item {
                    FluidListGroup(glass = true) {
                        HubRow(R.string.hub_show_qr, icon = FluidIcons.QrCode, enabled = !page.state.busy && !page.state.transferPolling) {
                            page.run({ beginTransfer() }) {
                                expired = false
                                done = false
                                offer = it
                            }
                        }
                        FluidListDivider()
                        HubRow(
                            R.string.hub_scan_qr, icon = FluidIcons.QrCodeScanner,
                            enabled = page.state.hasCustody && !page.state.needsDoor && !page.state.busy,
                        ) { scanning = true }
                    }
                }
            } else {
                item { FluidSectionFootnote(stringResource(R.string.hub_transfer_instructions)) }
                item {
                    // La matrice vive finché l'offerta è in pagina. Il testo del QR non entra nelle semantiche.
                    val matrix = remember(current) { runCatching { FluidZxingQr.encode(current.qr) }.getOrNull() }
                    if (matrix != null) FluidQrCode(
                        matrix,
                        contentDescription = stringResource(R.string.hub_transfer_qr_description),
                        modifier = Modifier.fillMaxWidth().testTag("hub-transfer-qr"),
                    )
                }
                item { FluidListGroup(glass = true) { HubRow(R.string.hub_cancel) { offer = null } } }
            }
        }
    }

    if (confirmation != null) {
        FluidAlert(
            title = confirmTitle,
            message = stringResource(R.string.hub_transfer_device, confirmation.deviceName ?: stringResource(R.string.hub_device)),
            onDismissRequest = { if (!page.state.busy) transfer = null },
            actions = listOf(
                FluidAlertAction(stringResource(R.string.hub_cancel), { transfer = null }, enabled = !page.state.busy),
                FluidAlertAction(stringResource(R.string.hub_not_me), {
                    page.run({ refuseTransfer(confirmation) }) {
                        suspicious = it
                        transfer = null
                    }
                }, FluidAlertAction.Emphasis.Destructive, enabled = !page.state.busy),
                FluidAlertAction(stringResource(R.string.hub_confirm), {
                    val capability = FluidBiometrics.capability(page.activity)
                    page.run({
                        val authorized = if (capability.anyBiometrics || capability.deviceCredential) {
                            withContext(Dispatchers.Main.immediate) {
                                authenticator?.authenticateUser(confirmTitle) == VaultAuthResult.Success
                            }
                        } else true
                        if (authorized) confirmTransfer(confirmation, page.credentials)
                        authorized
                    }) { authorized ->
                        if (authorized) {
                            done = true
                            transfer = null
                        }
                    }
                }, enabled = !page.state.busy),
            ),
        )
    }
    suspicious?.let { device ->
        HubConfirm(R.string.hub_revoke_device, R.string.hub_suspicious_device, { suspicious = null }, destructive = true) {
            page.action { revokeDevice(device, page.credentials) }
        }
    }
}
