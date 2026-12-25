package com.pampa.store.ui

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.pampa.store.R
import com.pampa.store.account.AppGrant
import com.pampa.store.account.ConnectedApp
import com.pampa.store.account.DeviceName
import com.pampa.store.account.PasskeyManager
import com.pampa.store.account.TransferConfirmation
import com.pampa.store.account.flag
import com.pampa.store.account.methods
import com.pampa.store.account.number
import com.pampa.store.account.obj
import com.pampa.store.account.parseConnectedApps
import com.pampa.store.account.rows
import com.pampa.store.account.text
import com.pampa.store.data.StoreUiState
import dev.antigravity.fluidengine.account.host.PlaceAccess
import dev.antigravity.fluidengine.account.host.custody.DoorSecret
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import dev.antigravity.fluidengine.account.host.custody.TransferOffer
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.people.chat.ChatGrantWire
import dev.antigravity.fluidengine.qr.FluidZxingQr
import dev.antigravity.fluidengine.security.FluidBiometrics
import dev.antigravity.fluidengine.security.rememberFluidSystemAuthenticator
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSecureWindowHold
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.share.FluidQrCode
import dev.antigravity.fluidengine.ui.fluid.share.FluidQrMatrix
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.vault.VaultAuthResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/** Il nome che le ha dato la persona o lo Store, poi chi la conserva; se non si sa nemmeno quello, «Passkey». */
@Composable
private fun passkeyTitle(passkey: JsonObject): String = passkey.text("nickname")?.takeIf(String::isNotBlank)
    ?: when (val manager = PasskeyManager.ofProvider(passkey.text("provider"))) {
        is PasskeyManager.Named -> manager.name
        is PasskeyManager.Worded -> stringResource(manager.name)
        null -> stringResource(R.string.hub_passkey)
    }

@Composable
private fun createdText(passkey: JsonObject): String? = passkey.number("createdAt")?.let { stringResource(R.string.acct_created, accountMoment(it)) }

@Composable
internal fun MethodsPage(page: HubPage) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_methods)
    if (page.deleting) return ClosedPage(page, R.string.hub_methods)
    val rows = rememberHubRows(page, "/v1/methods")
    val recoverySession = heldWhileWorking(page.signedIn.kind == SessionKind.RECOVERY)
    // Entrando con quella che c'è già, il server ricomincia da un dispositivo nuovo: finché non ha finito i tasti restano questi.
    val passkeyHere = heldWhileWorking(page.state.passkeyHere)
    val someExist = heldWhileWorking(rows.data?.rows("passkeys").orEmpty().isNotEmpty())
    val hasRecovery = page.state.profile?.obj("methods")?.flag("recovery") == true || rows.data?.flag("recovery") == true
    // Se apre anche i dati. Nullo quando non si sa, o quando non c'è ancora niente di cifrato: allora non si dice.
    val encrypted = page.state.profile?.obj("e2e")?.flag("enabled") == true
    fun opens(passkey: JsonObject): Boolean? = if (encrypted && "prfDoor" in passkey) passkey.flag("prfDoor") else null
    val last = rows.data?.rows("passkeys")?.size == 1
    var chosen by remember { mutableStateOf<JsonObject?>(null) }
    var rename by remember { mutableStateOf<JsonObject?>(null) }
    var remove by remember { mutableStateOf<JsonObject?>(null) }
    fun add() = page.run({ addPasskey(null, page.credentials, page::passkeyName).also { done(R.string.hub_event_passkey_add) } }) {
        rows.reload()
        val s = page.controller.state.value
        // Il codice usato per rientrare non c'è più: si propone subito il nuovo, o alla prossima non si rientra. Coi dati ancora
        // chiusi non si può fare: prima si aprono.
        if (s.codeSpent && s.needsDoor) page.open(Routes.AccountSecurity)
        else if (s.activeRecoveryCode != null || s.hasPendingCode || s.codeSpent && !s.hasRecovery) {
            page.controller.carryNotice()
            page.open(Routes.AccountRecoveryCode)
        }
    }
    // Con una passkey già qui, crearne un'altra è impossibile: si entra con quella, e il codice si rifà solo se il server non l'ha più.
    fun useExisting() = page.run({ login(page.credentials) }) {
        val s = page.controller.state.value
        page.open(if (s.needsDoor) Routes.AccountSecurity else if (!s.hasRecovery) Routes.AccountRecoveryCode else Routes.AccountProfile)
    }
    // «Appena torna la rete» vale anche per chi resta a guardare: finché i dati aspettano, si riprova da qui.
    if (page.state.dataWaiting) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var pause = 8_000L
                while (true) {
                    delay(pause)
                    page.controller.checkRevocationOrRefresh()
                    pause = (pause * 2).coerceAtMost(60_000)
                }
            }
        }
    }
    HubScreen(R.string.hub_methods, page.back, rows.message(page), {
        rows.reload()
        if (page.state.dataWaiting) page.controller.resume()
    }) {
        if (recoverySession) item {
            AccountStatusCard(
                AccountGlyph.Passkey, stringResource(if (passkeyHere) R.string.acct_existing_title else R.string.acct_recovering_title),
                stringResource(
                    when {
                        passkeyHere -> R.string.acct_existing_text
                        page.state.dataWaiting -> R.string.acct_recovery_data_waiting
                        else -> R.string.hub_recovery_session
                    },
                ),
                hue = AccountHue.Amber,
                // Se il server ne conosce già una si offre sempre: non tutti i gestori dicono che c'è, qualcuno risponde «annullato».
                actions = listOfNotNull(
                    AccountAction(stringResource(R.string.hub_add_passkey), if (passkeyHere) FluidButtonStyle.Tinted else FluidButtonStyle.Filled, !page.state.busy) { add() },
                    if (passkeyHere || someExist) {
                        AccountAction(stringResource(R.string.acct_existing_use), if (passkeyHere) FluidButtonStyle.Filled else FluidButtonStyle.Tinted, !page.state.busy) { useExisting() }
                    } else null,
                ).let { if (passkeyHere) it.reversed() else it },
            )
        }
        failedRows(rows)
        val passkeys = rows.data?.rows("passkeys").orEmpty().filter { it.text("id") != null }
        // Col codice di recupero l'aggiunta è già il tasto della scheda in alto.
        if (!recoverySession || passkeys.isNotEmpty()) item {
            AccountSection(stringResource(R.string.acct_passkeys_header), footnote = if (passkeys.isEmpty() || recoverySession) null else stringResource(R.string.acct_passkeys_note)) {
                val names = passkeys.groupingBy { it.text("nickname") to it.text("provider") }.eachCount()
                passkeys.forEachIndexed { index, passkey ->
                    if (index > 0) FluidListDivider()
                    // Due con lo stesso nome si distinguono solo da quando sono nate.
                    val used = passkey.number("lastUsedDay")?.takeIf { names[passkey.text("nickname") to passkey.text("provider")] == 1 }
                    AccountRow(
                        AccountGlyph.Passkey, passkeyTitle(passkey),
                        used?.let { stringResource(R.string.acct_passkey_last_used, accountDay(it)) } ?: createdText(passkey).orEmpty(),
                        meta = opens(passkey)?.let { stringResource(if (it) R.string.acct_passkey_opens else R.string.acct_passkey_enters) },
                        enabled = !page.state.busy, disclosure = !recoverySession,
                        onClick = if (recoverySession) null else ({ chosen = passkey }),
                    )
                }
                if (!recoverySession) {
                    if (passkeys.isNotEmpty()) FluidListDivider()
                    AccountRow(AccountGlyph.Add, stringResource(R.string.hub_add_passkey), stringResource(R.string.acct_add_passkey_about), enabled = !page.state.busy) { add() }
                }
            }
        }
        if (page.showsGoogle) item { AccountSection(stringResource(R.string.acct_other_ways)) { GoogleRow(page) } }
        pendingActions(page)
    }
    chosen?.let { passkey ->
        // Per il server la passkey **è** la sua credenziale: lo stesso valore dà il nome alla porta dei dati.
        val credential = passkey.text("id")
        val closed = opens(passkey) == false
        FluidAlert(
            title = passkeyTitle(passkey),
            message = listOfNotNull(createdText(passkey)?.let { "$it." }, if (closed) stringResource(R.string.acct_passkey_enters_text) else null).joinToString("\n\n").ifEmpty { null },
            onDismissRequest = { chosen = null },
            actions = listOfNotNull(
                // La porta la può scrivere solo chi ha i dati aperti.
                if (closed && credential != null && page.canRotate) FluidAlertAction(stringResource(R.string.acct_passkey_let_open), {
                    chosen = null
                    page.run({
                        letPasskeyOpenData(credential, page.credentials)
                        done(R.string.acct_done_passkey_opens)
                    }) { rows.reload() }
                }, FluidAlertAction.Emphasis.Preferred) else null,
                FluidAlertAction(stringResource(R.string.acct_rename), {
                    chosen = null
                    rename = passkey
                }),
                FluidAlertAction(stringResource(R.string.hub_remove_passkey), {
                    chosen = null
                    remove = passkey
                }, FluidAlertAction.Emphasis.Destructive),
                FluidAlertAction(stringResource(R.string.hub_cancel), { chosen = null }),
            ),
        )
    }
    rename?.let { passkey ->
        HubEditText(R.string.acct_rename_passkey, R.string.hub_passkey_name, passkeyTitle(passkey), { rename = null }) { name ->
            page.run({ renamePasskey(checkNotNull(passkey.text("id")), name) }) { rows.reload() }
        }
    }
    remove?.let { passkey ->
        HubConfirm(
            R.string.hub_remove_passkey,
            if (!last) R.string.hub_remove_passkey_detail else if (hasRecovery) R.string.acct_last_passkey else R.string.acct_last_way,
            { remove = null }, confirm = R.string.hub_remove_passkey, destructive = true,
            named = stringResource(R.string.acct_remove_passkey_named, passkeyTitle(passkey)),
        ) {
            val id = checkNotNull(passkey.text("id"))
            page.run({
                removeDoor("/v1/passkeys/${pathId(id)}", "prf:$id", page.credentials)
                done(R.string.hub_event_passkey_remove)
            }) { rows.reload() }
        }
    }
}

@Composable
internal fun DevicesPage(page: HubPage) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_devices)
    if (page.deleting) return ClosedPage(page, R.string.hub_devices)
    val rows = rememberHubRows(page, "/v1/devices")
    val full = page.signedIn.kind == SessionKind.FULL
    var device by remember { mutableStateOf<JsonObject?>(null) }
    var edit by remember { mutableStateOf<JsonObject?>(null) }
    var revoke by remember { mutableStateOf<JsonObject?>(null) }
    var signOutThis by rememberSaveable { mutableStateOf(false) }
    var all by rememberSaveable { mutableStateOf(false) }
    var changeKey by rememberSaveable { mutableStateOf(false) }
    HubScreen(R.string.hub_devices, page.back, rows.message(page), rows.reload) {
        val (here, others) = rows.data?.rows("devices").orEmpty()
            .sortedByDescending { it.number("lastSeenDay") ?: 0 }.partition { it.flag("current") }
        failedRows(rows)
        if (rows.data == null && !rows.failed) item(key = "loading") { AccountLoading() }
        // Dietro il dialogo che chiede la stessa cosa, la scheda sarebbe un'eco.
        if (!changeKey) keyChange(page)
        val tap: (JsonObject) -> (() -> Unit)? = { row -> if (full) ({ device = row }) else null }
        if (here.isNotEmpty()) item(key = "here") {
            AccountSection(stringResource(R.string.hub_this_device)) {
                for (row in here) AccountRow(
                    AccountGlyph.Devices, row.text("name") ?: stringResource(R.string.hub_device), stringResource(R.string.acct_device_here),
                    enabled = !page.state.busy, onClick = tap(row),
                )
            }
        }
        if (others.isNotEmpty()) item(key = "others") {
            // Il server lascia al codice di recupero solo l'uscita di tutti gli altri insieme.
            val hint = if (full) R.string.acct_devices_lost_hint else R.string.acct_devices_recovery_hint
            AccountSection(stringResource(R.string.acct_devices_others), footnote = stringResource(hint)) {
                others.forEachIndexed { index, row ->
                    if (index > 0) FluidListDivider()
                    AccountRow(
                        AccountGlyph.Devices, row.text("name") ?: stringResource(R.string.hub_device),
                        row.number("lastSeenDay")?.let { stringResource(R.string.hub_last_seen, accountDay(it)) }.orEmpty(),
                        hue = AccountHue.Slate, enabled = !page.state.busy, onClick = tap(row),
                    )
                }
            }
        }
        // Finché l'elenco non è arrivato la voce resta: chi ha fretta di chiudere gli altri non deve aspettarlo.
        val canClose = others.isNotEmpty() || here.isEmpty()
        // Con la cifratura mai partita non c'è niente da passare, e col codice di recupero il server non lo fa fare.
        val canTransfer = full && !page.state.encryptionOffer
        // A sessione finita non si può fare niente di tutto questo: la scheda sopra dice già come rientrare.
        if (!page.state.sessionEnded) item(key = "more") {
            AccountSection(stringResource(R.string.acct_devices_manage)) {
                AccountRows(
                    if (!canTransfer) null else ({ TransferRow(page) }),
                    if (!canClose) null else ({
                        AccountRow(
                            AccountGlyph.SignOut, stringResource(R.string.hub_signout_others),
                            stringResource(if (rows.failed) R.string.acct_needs_network else R.string.acct_signout_others_about),
                            hue = AccountHue.Red, enabled = !page.state.busy && !rows.failed,
                        ) { all = true }
                    }),
                    {
                        AccountRow(AccountGlyph.Lost, stringResource(R.string.hub_rotate_lost), stringResource(R.string.acct_lost_about), hue = AccountHue.Red) {
                            page.open(Routes.AccountLost)
                        }
                    },
                )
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
    if (signOutThis) SignOutAlert(page) { signOutThis = false }
    if (changeKey) ChangeKeyAlert(page) { changeKey = false }
    edit?.let { row ->
        HubEditText(R.string.hub_rename_device, R.string.hub_device_name, row.text("name").orEmpty(), { edit = null }, limit = DeviceName.MaxLength) { name ->
            page.run({ renameDevice(checkNotNull(row.text("id")), name, row.flag("current"), page.credentials) }) { rows.reload() }
        }
    }
    revoke?.let { row ->
        fun out(lost: Boolean) {
            revoke = null
            page.run({
                revokeDevice(checkNotNull(row.text("id")), page.credentials, lost)
                done(R.string.acct_event_device_out)
            }) {
                rows.reload()
                // Perso: i passi che restano sono lì, nell'ordine giusto.
                if (lost) {
                    page.controller.carryNotice()
                    page.open(Routes.AccountLost)
                } else changeKey = page.canRotate
            }
        }
        FluidAlert(
            title = row.text("name")?.let { stringResource(R.string.acct_revoke_device_named, it) } ?: stringResource(R.string.hub_revoke_device),
            message = stringResource(R.string.hub_revoke_device_detail),
            onDismissRequest = { revoke = null },
            actions = listOf(
                FluidAlertAction(stringResource(R.string.hub_revoke_device), { out(false) }, FluidAlertAction.Emphasis.Destructive),
                FluidAlertAction(stringResource(R.string.acct_revoke_lost), { out(true) }, FluidAlertAction.Emphasis.Destructive),
                FluidAlertAction(stringResource(R.string.hub_cancel), { revoke = null }),
            ),
        )
    }
    // Da un dispositivo entrato da poco, o col codice di recupero, il server aspetta 24 ore.
    val recent = !full || rows.data?.rows("devices").orEmpty().firstOrNull { it.flag("current") }?.number("createdAt")
        ?.let { System.currentTimeMillis() - it < 7 * 86_400_000L } == true
    if (all) HubConfirm(R.string.hub_signout_others, if (recent) R.string.acct_signout_others_later else R.string.hub_signout_others_detail, { all = false }, confirm = R.string.acct_signout_others_confirm, destructive = true) {
        page.run({
            signOutOthers(page.credentials)
            done(R.string.hub_event_signout_others)
        }) {
            rows.reload()
            changeKey = page.canRotate
        }
    }
}

@Composable
internal fun ActivityPage(page: HubPage) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.acct_activity_title)
    if (page.closed) return ClosedPage(page, R.string.acct_activity_title)
    val rows = rememberHubRows(page, "/v1/security-events")
    val events = rows.data?.rows("events")?.filter { securityEventWords(it) != null }
    val names = rememberHubRows(page, "/v1/devices").data?.rows("devices").orEmpty().associate { it.text("id") to it.text("name") }
    val apps by page.controller.overview.collectAsStateWithLifecycle()
    val now = remember { System.currentTimeMillis() }
    HubScreen(R.string.acct_activity_title, page.back, rows.message(page), rows.reload) {
        failedRows(rows)
        if (events == null && !rows.failed) item { AccountLoading() }
        if (events?.isEmpty() == true) item { AccountStatusCard(AccountGlyph.Activity, stringResource(R.string.acct_activity_empty), stringResource(R.string.hub_no_events)) }
        // Un gruppo per giorno: si cerca «che cosa è successo ieri», non la ventesima riga.
        val days = events.orEmpty().groupBy { event -> event.at()?.let { daysBetween(it, now) } }
        for ((day, rowsOfDay) in days) item(key = "day-$day") {
            val at = rowsOfDay.first().at()
            AccountSection(
                when {
                    at == null -> null
                    day == 0 -> stringResource(R.string.acct_today)
                    day == 1 -> stringResource(R.string.acct_yesterday)
                    else -> accountLongDay(at)
                },
            ) {
                rowsOfDay.forEachIndexed { index, event ->
                    if (index > 0) FluidListDivider()
                    val words = securityEventWords(event) ?: return@forEachIndexed
                    val app = event.obj("detail")?.text("package")?.let { name -> apps.apps?.firstOrNull { it.packageName == name }?.name ?: name }
                    // Il dispositivo è quello che l'ha fatto. Se intanto è uscito, il suo nome non c'è più.
                    AccountRow(
                        words.glyph, stringResource(words.title),
                        words.about?.let { stringResource(it) } ?: app ?: listOfNotNull(event.at()?.let { accountTime(it) }, names[event.text("deviceId")]).joinToString(" · "),
                        meta = if (words.about == null && app == null) null else listOfNotNull(event.at()?.let { accountTime(it) }, names[event.text("deviceId")]).joinToString(" · "),
                        hue = words.hue,
                    )
                }
            }
        }
    }
}

private fun JsonObject.at(): Long? = number("at")

internal class EventWords(
    @param:StringRes val title: Int,
    val glyph: AccountGlyph,
    val hue: AccountHue = glyph.hue,
    /** Di che cosa si parla, quando il titolo da solo non basta. */
    @param:StringRes val about: Int? = null,
)

/**
 * Le parole di un evento. I nomi sono quelli del server (`src/events.ts`), tutti col trattino basso; le azioni in attesa invece
 * hanno il punto. Un nome nuovo resta «Evento di sicurezza»: meglio generico che sbagliato.
 */
internal fun securityEventWords(event: JsonObject): EventWords? {
    val detail = event.obj("detail")
    val reason = detail?.text("reason")
    val google = detail?.text("method") == "google"
    return when (event.text("kind")) {
        "account_created" -> EventWords(R.string.acct_event_created, AccountGlyph.Profile)
        "sign_in" -> if (google) EventWords(R.string.acct_event_signin_google, AccountGlyph.Link) else EventWords(R.string.acct_event_signin, AccountGlyph.Passkey)
        "recovery_used" -> EventWords(R.string.acct_event_signin_recovery, AccountGlyph.Recovery)
        "passkey_added" -> EventWords(R.string.hub_event_passkey_add, AccountGlyph.Passkey)
        "passkey_removed" -> EventWords(R.string.hub_event_passkey_remove, AccountGlyph.Passkey, AccountHue.Slate)
        "google_linked" -> EventWords(R.string.acct_event_google_link, AccountGlyph.Link)
        "google_unlinked" -> EventWords(R.string.hub_event_google_unlink, AccountGlyph.Link, AccountHue.Slate)
        "recovery_set" -> EventWords(if (detail?.flag("replaced") == true) R.string.acct_event_code_replaced else R.string.hub_event_recovery_create, AccountGlyph.Recovery)
        "recovery_removed" -> EventWords(R.string.hub_event_recovery_remove, AccountGlyph.Recovery, AccountHue.Slate)
        // Chi l'ha fatto è sempre il dispositivo dell'evento: quale sia uscito, il server non lo dice.
        "device_removed" -> EventWords(if (reason == "logout") R.string.acct_event_left else R.string.acct_event_device_out, AccountGlyph.Devices, AccountHue.Slate)
        "signed_out_all" -> EventWords(R.string.hub_event_signout_others, AccountGlyph.SignOut)
        "app_connected" -> EventWords(R.string.acct_event_app_in, AccountGlyph.Apps)
        "app_disconnected" -> EventWords(R.string.acct_event_app_out, AccountGlyph.Apps, AccountHue.Slate)
        "export_requested" -> EventWords(R.string.acct_event_export, AccountGlyph.Backup)
        "delete_requested" -> EventWords(R.string.hub_event_account_delete, AccountGlyph.Delete)
        "delete_cancelled" -> EventWords(R.string.hub_event_account_restore, AccountGlyph.Profile)
        "action_waiting" -> EventWords(R.string.acct_event_waiting, AccountGlyph.Waiting, about = waitTitle(detail?.text("action")))
        "action_executed" -> EventWords(R.string.acct_event_executed, AccountGlyph.Security, about = waitTitle(detail?.text("action")))
        "action_cancelled" -> when {
            reason == null -> EventWords(R.string.acct_event_cancelled, AccountGlyph.Waiting, AccountHue.Slate)
            // Preparato prima che cambiasse la chiave: chi l'ha scritto su carta deve saperlo, qualunque sia il motivo.
            detail.text("action") == "recovery.replace" -> EventWords(R.string.acct_event_code_dead, AccountGlyph.Recovery, AccountHue.Red, R.string.acct_event_code_dead_text)
            else -> EventWords(R.string.acct_event_failed, AccountGlyph.Waiting, AccountHue.Slate, waitTitle(detail.text("action")))
        }
        "e2e_started" -> EventWords(R.string.acct_event_encrypted, AccountGlyph.Lock, AccountHue.Blue)
        "keys_rotated" -> EventWords(R.string.hub_event_keys_rotate, AccountGlyph.Keys)
        "keys_reset" -> EventWords(R.string.hub_event_keys_reset, AccountGlyph.Keys, AccountHue.Red)
        // Le porte del dispositivo vanno e vengono con ingressi e uscite, che hanno già la loro riga. Quale sia stata tolta non si sa.
        "door_removed" -> null
        "door_added" -> when (detail?.text("kind")) {
            "device" -> null
            "recovery" -> EventWords(R.string.acct_event_door_code, AccountGlyph.Lock, AccountHue.Blue)
            else -> EventWords(R.string.acct_event_door_passkey, AccountGlyph.Lock, AccountHue.Blue)
        }
        "transfer_sealed" -> EventWords(R.string.acct_event_transfer_given, AccountGlyph.Qr)
        "transfer_received" -> EventWords(R.string.acct_event_transfer_got, AccountGlyph.Qr)
        "transfer_refused" -> EventWords(R.string.acct_event_transfer_refused, AccountGlyph.Qr, AccountHue.Red)
        else -> EventWords(R.string.hub_security_event, AccountGlyph.Security)
    }
}

@Composable
internal fun ConnectedAppsPage(page: HubPage, state: StoreUiState) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_apps)
    if (page.closed) return ClosedPage(page, R.string.hub_apps)
    val rows = rememberHubRows(page, "/v1/apps")
    val overview by page.controller.overview.collectAsStateWithLifecycle()
    val chat by page.host.people.chat.collectAsStateWithLifecycle()
    LaunchedEffect(page.signedIn.deviceId) {
        page.controller.refreshOverview()
        withContext(Dispatchers.IO) { page.host.people.refreshChat() }
    }
    val changes by page.host.changes.collectAsStateWithLifecycle()
    var placing by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(changes) {
        placing = withContext(Dispatchers.IO) {
            runCatching {
                page.host.preparePlaces()
                page.host.placesStore.decisions().filterValues { it != PlaceAccess.NONE }.keys
            }.getOrDefault(emptySet())
        }
    }
    // La tabella dice che cosa un'app può chiedere; la chat e i luoghi valgono solo se le hai detto di sì.
    val chatting = chat.apps.filter { it.state == ChatGrantWire.GRANTED }.map { it.packageName }.toSet()
    var detail by remember { mutableStateOf<ConnectedApp?>(null) }
    var disconnect by remember { mutableStateOf<String?>(null) }
    val apps = rows.data?.let { parseConnectedApps(it, page.host.policy) }
        ?.map { app ->
            val chatGrant = if (app.packageName in chatting) app.grants else app.grants - AppGrant.Chat
            app.copy(grants = if (app.packageName in placing) chatGrant + AppGrant.Places else chatGrant)
        }
    HubScreen(R.string.hub_apps, page.back, rows.message(page), rows.reload) {
        failedRows(rows)
        if (apps == null && !rows.failed) item { AccountLoading() }
        if (apps?.isEmpty() == true) item { AccountStatusCard(AccountGlyph.Apps, stringResource(R.string.acct_apps_empty), stringResource(R.string.acct_apps_empty_text)) }
        val (connected, gone) = apps.orEmpty().partition(ConnectedApp::connected)
        if (connected.isNotEmpty()) item(key = "connected") {
            AccountSection(null, footnote = stringResource(R.string.acct_apps_note)) {
                connected.forEachIndexed { index, app ->
                    if (index > 0) FluidListDivider()
                    AppRow(app, state, enabled = !page.state.busy) { detail = app }
                }
            }
        }
        if (gone.isNotEmpty()) item(key = "gone") {
            AccountSection(stringResource(R.string.acct_apps_disconnected)) {
                gone.forEachIndexed { index, app ->
                    if (index > 0) FluidListDivider()
                    AppRow(app, state, enabled = !page.state.busy) { detail = app }
                }
            }
        }
        pendingActions(page)
    }
    detail?.let { app ->
        val backup = overview.backups?.firstOrNull { it.packageName == app.packageName }
        FluidAlert(
            title = app.name,
            message = listOfNotNull(
                if (app.connected) stringResource(R.string.acct_app_can, grantsLabel(app.grants - AppGrant.Places).replaceFirstChar(Char::lowercaseChar))
                else stringResource(R.string.acct_app_gone_text),
                if (AppGrant.Places in app.grants) stringResource(R.string.acct_app_places) else null,
                app.lastDay?.let { stringResource(R.string.acct_app_last_used, accountDay(it)) },
                backup?.let { stringResource(R.string.acct_app_backup, accountMoment(it.createdAt), accountBytes(it.total, LocalLocale.current.platformLocale)) },
            ).joinToString("\n\n"),
            onDismissRequest = { detail = null },
            actions = listOf(
                FluidAlertAction(stringResource(R.string.action_ok), { detail = null }, FluidAlertAction.Emphasis.Preferred),
                if (app.connected) {
                    FluidAlertAction(stringResource(R.string.hub_disconnect_app), {
                        detail = null
                        disconnect = app.packageName
                    }, FluidAlertAction.Emphasis.Destructive)
                } else {
                    FluidAlertAction(stringResource(R.string.hub_connect_app), {
                        detail = null
                        page.run({
                            change("POST", "/v1/apps/${pathId(app.packageName)}/connect", page.credentials)
                            page.host.appConnectionChanged(app.packageName)
                            done(R.string.acct_done_app_in)
                        }) { rows.reload() }
                    })
                },
            ),
        )
    }
    disconnect?.let { packageName ->
        HubConfirm(R.string.hub_disconnect_app, R.string.hub_disconnect_app_detail, { disconnect = null }, confirm = R.string.hub_disconnect_app, destructive = true) {
            page.run({
                change("DELETE", "/v1/apps/${pathId(packageName)}", page.credentials, strong = true)
                page.host.appConnectionChanged(packageName)
                done(R.string.acct_done_app_out)
            }) { rows.reload() }
        }
    }
}

@Composable
private fun AppRow(app: ConnectedApp, state: StoreUiState, enabled: Boolean, onClick: () -> Unit) = FluidListRow(
    title = app.name,
    subtitle = if (app.connected) grantsLabel(app.grants) else stringResource(R.string.acct_app_gone),
    modifier = Modifier.accountEnabled(enabled),
    // L'ultimo accesso, non l'ultima sincronizzazione: quella il server non la sa.
    meta = app.lastDay?.let { stringResource(R.string.acct_app_last_used, accountDay(it)) },
    leading = { AccountAppIcon(app.packageName, app.name, state.iconUrl(app.packageName)) },
    leadingTile = false,
    onClick = onClick.takeIf { enabled },
)

/** Che cosa l'app può tenere nell'account: «Dati e backup», oppure solo il tuo nome e l'aspetto. */
@Composable
private fun grantsLabel(grants: List<AppGrant>): String {
    val words = grants.map {
        stringResource(
            when (it) {
                AppGrant.Data -> R.string.acct_grant_data
                AppGrant.Notes -> R.string.acct_grant_notes
                AppGrant.People -> R.string.acct_grant_people
                AppGrant.Chat -> R.string.acct_grant_chat
                AppGrant.Backup -> R.string.acct_grant_backup
                AppGrant.Places -> R.string.acct_grant_places
            },
        )
    }
    return when (words.size) {
        0 -> stringResource(R.string.acct_grant_none)
        1 -> words[0]
        else -> stringResource(R.string.acct_two, words.dropLast(1).joinToString(", "), words.last())
    }.replaceFirstChar(Char::uppercaseChar)
}

@Composable
internal fun RecoveryCodePage(page: HubPage) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_recovery_code)
    if (page.closed) return ClosedPage(page, R.string.hub_recovery_code)
    FluidSecureWindowHold(active = true, blockScreenshots = true)
    var code by remember(page.signedIn.deviceId) { mutableStateOf<RecoveryCode?>(null) }
    var saved by rememberSaveable { mutableStateOf(false) }
    var remove by rememberSaveable { mutableStateOf(false) }
    val first = !page.state.hasCustody
    val recoveryWaiting = page.state.pending.any { it.action?.startsWith("recovery.") == true }
    val later = page.state.pending.firstOrNull { it.isNewCode }
    val spent = page.state.codeSpent && !page.state.hasRecovery
    val shown = page.state.activeRecoveryCode ?: code

    HubScreen(R.string.hub_recovery_code, page.back, page.message()) {
        if (shown != null) {
            item(key = "code") {
                RecoveryCodeCard(
                    shown.display,
                    text = when {
                        later == null -> stringResource(R.string.hub_recovery_keep_safe)
                        // Trascriverlo e buttare il vecchio lascerebbe senza niente fino a quel giorno.
                        later.action?.startsWith("recovery.replace") == true -> stringResource(R.string.acct_code_later_replace, hubDate(later.executeAt))
                        else -> stringResource(R.string.acct_code_later, hubDate(later.executeAt))
                    },
                )
            }
            item(key = "actions") {
                AccountActions(listOf(
                    AccountAction(stringResource(R.string.hub_save_password), enabled = !page.state.busy) {
                        page.action {
                            page.credentials.saveRecovery(shown)
                            done(R.string.acct_done_code_saved)
                        }
                    },
                    AccountAction(stringResource(R.string.hub_code_seen), FluidButtonStyle.Tinted, !page.state.busy) { saved = true },
                ))
            }
            item(key = "note") { FluidSectionFootnote(stringResource(R.string.acct_code_once)) }
        } else if (page.state.needsDoor) {
            item(key = "locked") {
                AccountStatusCard(
                    AccountGlyph.Lock, stringResource(R.string.acct_locked_title), stringResource(R.string.acct_code_locked), hue = AccountHue.Amber,
                    modifier = Modifier.testTag("code-locked"),
                    actions = listOf(AccountAction(stringResource(R.string.hub_open_encryption)) { page.open(Routes.AccountSecurity) }),
                )
            }
        } else {
            item(key = "intro") {
                AccountStatusCard(
                    AccountGlyph.Recovery,
                    stringResource(if (first) R.string.acct_encrypt_title else if (spent) R.string.acct_code_spent_title else R.string.acct_code_title),
                    stringResource(if (first) R.string.acct_code_first_text else if (spent) R.string.acct_code_spent_text else R.string.hub_recovery_intro),
                    working = LocalAccountWaiting.current?.run { fromButton && shownInPlace } == true,
                    actions = listOf(AccountAction(
                        stringResource(
                            when {
                                page.state.hasPendingCode -> R.string.hub_show_pending_code
                                first -> R.string.hub_start_encryption
                                page.state.hasRecovery -> R.string.acct_code_replace
                                else -> R.string.hub_create_recovery
                            },
                        ),
                        enabled = !page.state.busy,
                    ) {
                        page.run({
                            if (first && !recoveryWaiting) startEncryption(page.credentials) else createRecoveryCode(page.credentials)
                        }) { code = it }
                    }),
                )
            }
            item(key = "how") {
                AccountSection(stringResource(R.string.acct_code_how)) {
                    AccountRow(AccountGlyph.Info, stringResource(R.string.acct_code_how_what), stringResource(R.string.acct_code_how_what_text), hue = AccountHue.Orange)
                    FluidListDivider()
                    AccountRow(AccountGlyph.Security, stringResource(R.string.acct_code_how_where), stringResource(R.string.acct_code_how_where_text))
                    FluidListDivider()
                    AccountRow(AccountGlyph.Warning, stringResource(R.string.acct_code_how_share), stringResource(R.string.acct_code_how_share_text))
                }
            }
            if (page.signedIn.kind == SessionKind.FULL && page.state.hasRecovery && !first) item(key = "remove") {
                AccountSection(null) {
                    AccountRow(
                        AccountGlyph.Delete, stringResource(R.string.hub_remove_recovery), stringResource(R.string.acct_remove_recovery_about),
                        enabled = !page.state.busy,
                    ) { remove = true }
                }
            }
        }
        pendingActions(page, mine = shown != null)
    }
    // Un tocco solo lo farebbe sparire per sempre: si chiede, e si dice che non torna.
    if (saved) FluidAlert(
        title = stringResource(R.string.acct_code_saved_title),
        message = stringResource(R.string.acct_code_saved_text),
        onDismissRequest = { saved = false },
        actions = listOf(
            FluidAlertAction(stringResource(R.string.acct_code_saved_no), { saved = false }),
            FluidAlertAction(stringResource(R.string.acct_code_saved_yes), {
                saved = false
                page.run({ recoveryCodeSeen() }) {
                    code = null
                    page.back()
                }
            }, FluidAlertAction.Emphasis.Preferred),
        ),
    )
    if (remove) HubConfirm(
        R.string.hub_remove_recovery,
        if ((page.state.methods.passkeys ?: 0) > 1) R.string.hub_remove_recovery_detail else R.string.acct_remove_recovery_last,
        { remove = false }, confirm = R.string.acct_remove_recovery_confirm, destructive = true,
    ) {
        page.action {
            removeDoor("/v1/recovery", DoorSecret.RECOVERY_DOOR, page.credentials)
            done(R.string.hub_event_recovery_remove)
        }
    }
}

/**
 * Il codice in gruppi numerati, che si trascrivono senza perdere il segno. TalkBack lo legge lettera per lettera, un gruppo
 * alla volta, e la parola «gruppo» dice a che punto si è.
 */
@Composable
internal fun RecoveryCodeCard(display: String, modifier: Modifier = Modifier, text: String = stringResource(R.string.hub_recovery_keep_safe)) {
    val groups = remember(display) { display.split('-', ' ').filter(String::isNotBlank) }
    val hue = AccountHue.Orange
    val columns = if (largeText()) 1 else 2
    // I gruppi arrivano uno dopo l'altro: dopo l'attesa si vede che è nato adesso, e l'occhio parte dal primo.
    var arrived by rememberSaveable { mutableStateOf(false) }
    val reduced = LocalFluidMotionPolicy.current.reducedMotion
    val arrival = remember { Animatable(if (arrived || reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        arrival.animateTo(1f, tween(720, easing = LinearEasing))
        arrived = true
    }
    AccountStatusCard(AccountGlyph.Recovery, stringResource(R.string.acct_code_ready), text, modifier.testTag("hub-recovery-secret")) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            groups.chunked(columns).forEachIndexed { row, cells ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    cells.forEachIndexed { column, group ->
                        val number = row * columns + column + 1
                        val spoken = stringResource(R.string.acct_code_group, number, group.toList().joinToString(" "))
                        Row(
                            Modifier.weight(1f)
                                .graphicsLayer {
                                    val here = FluidMotion.EaseOut.transform(((arrival.value * (groups.size + 2) - (number - 1)) / 3f).coerceIn(0f, 1f))
                                    alpha = here
                                    translationY = (1f - here) * 10.dp.toPx()
                                }
                                .background(hue.top.copy(alpha = 0.16f), ContinuousCornerShape(FluidRadius.Control))
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                                .clearAndSetSemantics { contentDescription = spoken },
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Le cifre non sono tutte larghe uguale: senza posto fisso i gruppi non stanno in colonna.
                            Text(number.toString(), Modifier.widthIn(min = with(LocalDensity.current) { 10.sp.toDp() }), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f))
                            Text(group, style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace), fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                    repeat(columns - cells.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            // Un riquadro con una lettera sola sembra tagliato: si dice quanti sono in tutto.
            if (groups.size > 1 && groups.last().length < groups.first().length) Text(
                pluralStringResource(R.plurals.acct_code_count, groups.last().length, groups.sumOf(String::length), groups.size, groups.last().length),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Il lato di un QR: si inquadra bene da vicino, e sul tablet lascia in vista le parole e il tasto. */
private val QrSide = 340.dp

/** Il QR nella sua cornice bianca: tagliargli gli angoli da fuori toccherebbe i quattro moduli vuoti che servono ai lettori. */
@Composable
internal fun AccountQrCode(matrix: FluidQrMatrix, description: String, modifier: Modifier = Modifier) = Box(
    Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = QrSide).clip(ContinuousCornerShape(FluidRadius.Card)).background(Color.White).padding(8.dp),
) { FluidQrCode(matrix, contentDescription = description, modifier = modifier) }

@Composable
internal fun TransferPage(page: HubPage) {
    // Chi mostra il QR resta chi riceve: le chiavi arrivano a pagina aperta, e da sole la farebbero passare dall'altra parte.
    var receiving by rememberSaveable { mutableStateOf(false) }
    val give = page.state.hasCustody && !page.state.needsDoor && !receiving
    val title = if (give) R.string.acct_transfer_title else R.string.acct_transfer_title_here
    if (page.signedIn == null) return SignedInRequired(page, title)
    if (page.closed) return ClosedPage(page, title)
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
            // Scaduto o rifiutato lo dice la scheda, che resta: l'avviso sparirebbe da solo.
            val notice = page.controller.state.value.notice
            expired = !completed && (notice == null || notice == R.string.hub_qr_ended)
            if (expired) page.controller.clearNotice()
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
        HubScreen(title, page.back, page.message()) {
            if (done || expired) item(key = "outcome") {
                AccountStatusCard(
                    if (done) AccountGlyph.ShieldOk else AccountGlyph.Waiting,
                    stringResource(if (done) R.string.acct_transfer_done else R.string.acct_transfer_expired),
                    stringResource(if (!done) R.string.hub_qr_ended else if (receiving) R.string.acct_transfer_received else R.string.hub_transfer_done),
                    modifier = Modifier.testTag("transfer-outcome"),
                    actions = if (done && receiving) listOf(AccountAction(stringResource(R.string.action_ok), onClick = page.back)) else emptyList(),
                )
            }
            // Chi ha appena ricevuto i dati ha finito: un altro invito qui sotto lo farebbe ricominciare.
            if (current == null && done && receiving) return@HubScreen
            if (current == null) {
                item(key = "choose") {
                    when {
                        give -> AccountStatusCard(
                            AccountGlyph.Scan, stringResource(R.string.acct_transfer_give), stringResource(R.string.acct_transfer_give_text),
                            actions = listOf(AccountAction(stringResource(R.string.hub_scan_qr), enabled = !page.state.busy) { scanning = true }),
                        )
                        page.state.encryptionOffer -> AccountStatusCard(
                            AccountGlyph.Lock, stringResource(R.string.acct_encrypt_title), stringResource(R.string.acct_transfer_nothing),
                            hue = AccountHue.Amber,
                            actions = listOf(AccountAction(stringResource(R.string.hub_start_encryption)) { page.open(Routes.AccountRecoveryCode) }),
                        )
                        else -> AccountStatusCard(
                            AccountGlyph.Qr, stringResource(R.string.acct_transfer_receive), stringResource(R.string.acct_transfer_receive_text),
                            actions = listOf(AccountAction(stringResource(R.string.hub_show_qr), enabled = !page.state.busy && !page.state.transferPolling) {
                                page.run({ beginTransfer() }) {
                                    receiving = true
                                    expired = false
                                    done = false
                                    offer = it
                                }
                            }),
                        )
                    }
                }
            } else {
                item(key = "steps") { AccountStatusCard(AccountGlyph.Qr, stringResource(R.string.acct_transfer_waiting), stringResource(R.string.hub_transfer_instructions)) }
                item(key = "qr") {
                    // La matrice vive finché l'offerta è in pagina. Il testo del QR non entra nelle semantiche.
                    val matrix = remember(current) { runCatching { FluidZxingQr.encode(current.qr) }.getOrNull() }
                    if (matrix != null) AccountQrCode(
                        matrix,
                        description = stringResource(R.string.hub_transfer_qr_description),
                        modifier = Modifier.testTag("hub-transfer-qr"),
                    )
                }
                item(key = "cancel") {
                    // Sotto un QR al centro anche il tasto sta al centro.
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        AccountActions(listOf(AccountAction(stringResource(R.string.hub_cancel), FluidButtonStyle.Tinted) {
                            offer = null
                            // Ha rinunciato a ricevere: se poi apre i dati in un altro modo, questa pagina torna quella di chi li dà.
                            receiving = false
                        }))
                    }
                }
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
                FluidAlertAction(stringResource(R.string.acct_transfer_yes), {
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
        HubConfirm(R.string.hub_revoke_device, R.string.hub_suspicious_device, { suspicious = null }, confirm = R.string.hub_revoke_device, destructive = true) {
            page.action {
                revokeDevice(device, page.credentials)
                done(R.string.acct_event_device_out)
            }
        }
    }
}
