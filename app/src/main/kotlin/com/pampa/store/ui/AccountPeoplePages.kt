package com.pampa.store.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pampa.store.R
import com.pampa.store.account.BoundWords
import com.pampa.store.account.ChatAppGrant
import com.pampa.store.account.PeopleView
import com.pampa.store.account.PersonRow
import com.pampa.store.account.StoreAccountHost
import com.pampa.store.account.StoreAccountState
import com.pampa.store.account.flag
import com.pampa.store.account.obj
import com.pampa.store.data.StoreUiState
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.chat.ChatPushState
import dev.antigravity.fluidengine.account.ui.FluidWordsChangedNotice
import dev.antigravity.fluidengine.account.ui.PampaAccountAvatar
import dev.antigravity.fluidengine.people.ContactNotice
import dev.antigravity.fluidengine.people.chat.ChatGrantWire
import dev.antigravity.fluidengine.people.chat.ChatPush
import dev.antigravity.fluidengine.people.crypto.PersonCard
import dev.antigravity.fluidengine.people.nearby.NearbySession
import dev.antigravity.fluidengine.qr.FluidZxingQr
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAvatar
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSecureWindowHold
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.icons.ContentCopy
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ═══════════════════════════════════════════════════════════════════════════════════════════════════════════════════
// Il riepilogo nella scheda Account
// ═══════════════════════════════════════════════════════════════════════════════════════════════════════════════════

/** Quello che le due voci «Persone e rubrica» e «Chat e permessi» mostrano nella scheda Account. */
data class PeopleSummary(
    val signedIn: Boolean,
    val active: Boolean,
    val contacts: Int,
    val requests: Int,
    val mailGrant: ChatGrantWire?,
    val push: ChatPush,
)

@Composable
internal fun rememberPeopleSummary(host: StoreAccountHost?, signedIn: Boolean): PeopleSummary? {
    host ?: return null
    val view by host.people.view.collectAsStateWithLifecycle()
    val chat by host.people.chat.collectAsStateWithLifecycle()
    val push by host.push.state.collectAsStateWithLifecycle()
    LaunchedEffect(host, signedIn) {
        withContext(Dispatchers.IO) {
            host.people.refresh()
            host.people.refreshChat()
        }
    }
    return PeopleSummary(
        signedIn = signedIn,
        active = view.active,
        contacts = view.accepted,
        requests = view.requests.size,
        mailGrant = chat.apps.firstOrNull { it.installed }?.state,
        push = push,
    )
}

/** Le due voci vive della scheda Account: conteggi e stati, mai un'identità o una chiave. */
@Composable
internal fun PeopleAccountRows(summary: PeopleSummary?, hub: StoreAccountState, open: (String) -> Unit) {
    AccountRow(
        AccountGlyph.People, stringResource(R.string.account_people_title),
        when {
            // «Non attivo» solo quando si sa: senza rete, o coi dati chiusi, la rubrica può esserci e non vedersi.
            summary == null || !summary.active && (hub.unreachable || hub.profile == null) -> stringResource(R.string.acct_people_about)
            !summary.active -> stringResource(if (hub.needsDoor) R.string.acct_open_first else R.string.account_people_inactive)
            else -> peopleCountLabel(summary.contacts, summary.requests)
        },
        modifier = Modifier.testTag("account-people-row"),
        trailing = if (summary != null && summary.requests > 0) ({ FluidGlassBadge(count = summary.requests) }) else null,
    ) { open(Routes.AccountPeople) }
    FluidListDivider()
    AccountRow(
        AccountGlyph.Chat, stringResource(R.string.account_chat_title),
        stringResource(
            when {
                summary?.mailGrant == null -> R.string.acct_chat_about
                summary.mailGrant == ChatGrantWire.GRANTED -> R.string.acct_chat_on
                else -> R.string.acct_chat_off
            },
        ),
        modifier = Modifier.testTag("account-chat-row"),
    ) { open(Routes.AccountChat) }
}

@Composable
private fun peopleCountLabel(contacts: Int, requests: Int): String {
    val people = if (contacts == 0) stringResource(R.string.acct_people_none) else pluralStringResource(R.plurals.people_contacts_count, contacts, contacts)
    return if (requests == 0) people else people + " • " + pluralStringResource(R.plurals.people_requests_count, requests, requests)
}

@Composable
internal fun pushLabel(push: ChatPush): String = stringResource(
    when (push.state) {
        ChatPushState.FCM -> R.string.chat_push_fcm
        ChatPushState.POLLING -> R.string.chat_push_polling
        ChatPushState.DEGRADED -> R.string.chat_push_degraded
        ChatPushState.OFF -> R.string.chat_push_off
    },
)

// ═══════════════════════════════════════════════════════════════════════════════════════════════════════════════════
// «Persone e rubrica»
// ═══════════════════════════════════════════════════════════════════════════════════════════════════════════════════

@Composable
private fun PeopleView.message(dismiss: () -> Unit): HubNote? =
    notice?.let { hubNote(it, dismiss) } ?: if (busy) HubNote(stringResource(R.string.hub_working), FluidNotificationTone.Info, working = true) else null

@Composable
private fun PeopleScreen(
    title: String,
    back: () -> Unit,
    message: HubNote?,
    onRefresh: (() -> Unit)?,
    content: LazyListScope.() -> Unit,
) {
    val refresh = stringResource(R.string.acct_refresh)
    AccountNote(message)
    FluidScreen(
        title = title,
        onBack = back,
        toolbar = {
            if (onRefresh != null) button("people-refresh", FluidIcons.Refresh, refresh, onClick = onRefresh)
        },
    ) { content() }
}

/** R3 · La persona nasce solo qui, col tocco su «Attiva Persone». */
@Composable
internal fun PeoplePage(page: HubPage, startAdding: Boolean = false) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.account_people_title)
    if (page.closed) return ClosedPage(page, R.string.account_people_title)
    val people = page.host.people
    val view by people.view.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var scanning by rememberSaveable { mutableStateOf(false) }
    var showQr by rememberSaveable { mutableStateOf(false) }
    var addByCode by rememberSaveable(startAdding) { mutableStateOf(startAdding) }
    var found by remember { mutableStateOf<PersonCard?>(null) }
    var request by remember { mutableStateOf<Long?>(null) }
    var unblock by remember { mutableStateOf<String?>(null) }
    var rotate by rememberSaveable { mutableStateOf(false) }
    var nearby by rememberSaveable { mutableStateOf(false) }
    var said by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(page.signedIn.deviceId) {
        people.clearNotice()
        withContext(Dispatchers.IO) { people.refresh() }
    }

    if (scanning) {
        QrScannerScreen(
            onBack = { scanning = false },
            enabled = !view.busy,
            message = view.message(people::clearNotice),
            onCode = { text -> scope.launch { if (people.requestFromQr(text)) scanning = false } },
        )
        return
    }
    if (showQr) return MyQrPage(page, onBack = { showQr = false })
    if (nearby) return NearbyPage(page, onBack = { nearby = false })

    val message = view.message(people::clearNotice) ?: said?.let { hubNote(it) { said = null } }
    val clipLabel = stringResource(R.string.people_code_field)
    PeopleScreen(
        stringResource(R.string.account_people_title), page.back, message,
        onRefresh = if (view.active) ({ scope.launch { runCatching { people.ring() } } }) else null,
    ) {
        // Con i dati chiusi non si sa se la persona c'è già: attivarne una nuova taglierebbe fuori codice e contatti di prima.
        if (!view.active && page.state.needsDoor) {
            item {
                AccountStatusCard(
                    AccountGlyph.Lock, stringResource(R.string.acct_locked_title), stringResource(R.string.acct_people_locked), hue = AccountHue.Amber,
                    modifier = Modifier.testTag("people-locked"),
                    actions = listOf(AccountAction(stringResource(R.string.hub_open_encryption)) { page.open(Routes.AccountSecurity) }),
                )
            }
            return@PeopleScreen
        }
        if (!view.active) {
            item { FluidSectionFootnote(stringResource(R.string.people_intro)) }
            item {
                FluidListGroup(glass = true, modifier = Modifier.testTag("people-activate")) {
                    FluidListRow(
                        title = stringResource(R.string.people_activate),
                        subtitle = stringResource(R.string.people_activate_detail),
                        tone = FluidTone.Primary,
                        leading = { AccountIcon(AccountGlyph.PersonAdd) },
                        leadingTile = false,
                        onClick = if (view.busy) null else ({
                            val name = page.signedIn.displayName
                            val mayHaveCopy = page.state.profile?.obj("e2e")?.flag("enabled") != false
                            scope.launch { people.activate(name, mayHaveCopy) }
                        }),
                    )
                }
            }
            return@PeopleScreen
        }
        if (view.locked) item { FluidSectionFootnote(stringResource(R.string.people_locked)) }

        item { FluidSectionHeader(stringResource(R.string.people_me_header)) }
        item {
            FluidListGroup(glass = true, modifier = Modifier.testTag("people-me")) {
                val name = view.name.orEmpty()
                FluidListRow(
                    title = name.ifBlank { stringResource(R.string.account_hero_eyebrow) },
                    subtitle = view.code ?: stringResource(R.string.people_code_pending),
                    leading = { PampaAccountAvatar(page.session.asAccountState(page.state) ?: AccountState.SignedOut, size = AccountIconSize) },
                    leadingTile = false,
                    badge = { Icon(FluidIcons.ContentCopy, contentDescription = stringResource(R.string.people_copy_code)) },
                    disclosure = false,
                    onClick = view.code?.let { code ->
                        {
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText(clipLabel, code))
                            said = R.string.people_code_copied
                        }
                    },
                )
                FluidListDivider()
                FluidToggleRow(
                    title = stringResource(R.string.people_findable),
                    subtitle = stringResource(R.string.people_findable_detail),
                    checked = view.findable ?: true,
                    enabled = !view.busy,
                    onCheckedChange = { on -> scope.launch { people.setFindable(on) } },
                    leading = { AccountIcon(AccountGlyph.Find) },
                    leadingTile = false,
                )
                FluidListDivider()
                FluidListRow(
                    title = stringResource(R.string.people_show_qr),
                    subtitle = stringResource(R.string.people_qr_detail),
                    leading = { AccountIcon(AccountGlyph.Qr) },
                    leadingTile = false,
                    onClick = { showQr = true },
                )
            }
        }

        item { FluidSectionHeader(stringResource(R.string.people_add_header)) }
        item {
            FluidListGroup(glass = true, modifier = Modifier.testTag("people-add")) {
                FluidListRow(
                    title = stringResource(R.string.people_scan),
                    subtitle = stringResource(R.string.people_scan_detail),
                    leading = { AccountIcon(AccountGlyph.Scan) },
                    leadingTile = false,
                    onClick = if (view.busy) null else ({ scanning = true }),
                )
                FluidListDivider()
                FluidListRow(
                    title = stringResource(R.string.people_add_code),
                    subtitle = stringResource(R.string.people_add_code_detail),
                    leading = { AccountIcon(AccountGlyph.PersonAdd) },
                    leadingTile = false,
                    onClick = if (view.busy) null else ({ addByCode = true }),
                )
                // Senza il collegamento diretto non porta da nessuna parte: compare il giorno che funziona.
                if (people.nearbyAvailable) {
                    FluidListDivider()
                    FluidListRow(
                        title = stringResource(R.string.people_nearby),
                        subtitle = stringResource(R.string.people_nearby_detail),
                        leading = { AccountIcon(AccountGlyph.Nearby) },
                        leadingTile = false,
                        onClick = { nearby = true },
                    )
                }
            }
        }

        if (view.requests.isNotEmpty()) {
            item { FluidSectionHeader(stringResource(R.string.people_requests_header)) }
            item {
                FluidListGroup(glass = true, modifier = Modifier.testTag("people-requests")) {
                    view.requests.forEachIndexed { i, r ->
                        if (i > 0) FluidListDivider()
                        FluidListRow(
                            title = stringResource(R.string.people_request_from, r.name),
                            subtitle = r.greeting.ifBlank { r.code },
                            leading = { FluidAvatar(r.name, key = r.mineral, size = AccountIconSize) },
                            leadingTile = false,
                            onClick = if (view.busy) null else ({ request = r.n }),
                        )
                    }
                }
            }
        }

        item { FluidSectionHeader(stringResource(R.string.people_contacts_header)) }
        if (view.contacts.isEmpty()) {
            item { FluidSectionFootnote(stringResource(R.string.people_no_contacts)) }
        } else {
            item {
                FluidListGroup(glass = true, modifier = Modifier.testTag("people-contacts")) {
                    view.contacts.forEachIndexed { i, c ->
                        if (i > 0) FluidListDivider()
                        ContactRow(c) { page.open(Routes.personDetail(c.code)) }
                    }
                }
            }
        }

        if (view.blocked.isNotEmpty()) {
            item { FluidSectionHeader(stringResource(R.string.people_blocked_header)) }
            item {
                FluidListGroup(glass = true, modifier = Modifier.testTag("people-blocked")) {
                    view.blocked.forEachIndexed { i, b ->
                        if (i > 0) FluidListDivider()
                        FluidListRow(
                            title = stringResource(R.string.people_blocked_row, b.label),
                            subtitle = stringResource(R.string.people_unblock),
                            leading = { AccountIcon(AccountGlyph.Block) },
                            leadingTile = false,
                            onClick = if (view.busy) null else ({ unblock = b.mailbox }),
                        )
                    }
                }
            }
        }

        item { FluidSectionHeader(stringResource(R.string.people_keys_header)) }
        item {
            FluidListGroup(glass = true) {
                FluidListRow(
                    title = stringResource(R.string.people_rotate),
                    subtitle = stringResource(R.string.people_rotate_subtitle),
                    tone = FluidTone.Warning,
                    leading = { AccountIcon(AccountGlyph.Security, hue = AccountHue.Green) },
                    leadingTile = false,
                    onClick = if (view.busy) null else ({ rotate = true }),
                )
            }
        }
    }

    if (addByCode) AddByCodeAlert(dismiss = { addByCode = false }) { code ->
        addByCode = false
        scope.launch { found = people.lookup(code) }
    }
    found?.let { card ->
        var greeting by remember(card.code) { mutableStateOf("") }
        FluidAlert(
            title = stringResource(R.string.people_request_to, card.name),
            message = stringResource(R.string.people_request_to_detail, card.name, card.code),
            onDismissRequest = { found = null },
            actions = listOf(
                FluidAlertAction(stringResource(R.string.hub_cancel), { found = null }),
                FluidAlertAction(stringResource(R.string.people_send_request), {
                    found = null
                    scope.launch { people.request(card, greeting) }
                }, FluidAlertAction.Emphasis.Preferred),
            ),
            content = { HubField(greeting, R.string.people_greeting, limit = 280) { greeting = it } },
        )
    }
    request?.let { n ->
        val r = view.requests.firstOrNull { it.n == n }
        if (r == null) {
            request = null
        } else {
            FluidAlert(
                title = stringResource(R.string.people_request_from, r.name),
                message = r.greeting.ifBlank { stringResource(R.string.people_request_no_greeting, r.code) },
                onDismissRequest = { request = null },
                actions = listOf(
                    FluidAlertAction(stringResource(R.string.people_accept), {
                        request = null
                        scope.launch { people.accept(n) }
                    }, FluidAlertAction.Emphasis.Preferred),
                    FluidAlertAction(stringResource(R.string.people_ignore), {
                        request = null
                        scope.launch { people.ignore(n) }
                    }),
                    FluidAlertAction(stringResource(R.string.people_block), {
                        request = null
                        scope.launch { people.blockRequest(n) }
                    }, FluidAlertAction.Emphasis.Destructive),
                ),
            )
        }
    }
    unblock?.let { mailbox ->
        HubConfirm(R.string.people_unblock, R.string.people_unblock_detail, { unblock = null }, confirm = R.string.people_unblock) {
            scope.launch { people.unblock(mailbox) }
        }
    }
    if (rotate) HubConfirm(R.string.people_rotate, R.string.people_rotate_detail, { rotate = false }, confirm = R.string.people_rotate_confirm, destructive = true) {
        scope.launch { if (people.rotateWork() != null) said = R.string.acct_done_people_keys }
    }
}

@Composable
private fun ContactRow(c: PersonRow, onClick: () -> Unit) {
    val changed = c.notice != null
    FluidListRow(
        title = c.name,
        subtitle = stringResource(
            when {
                !c.accepted -> R.string.people_waiting
                changed -> R.string.people_words_changed
                c.verified -> R.string.people_verified
                else -> R.string.people_not_verified
            },
        ),
        leading = { FluidAvatar(c.name, key = c.mineral, size = AccountIconSize) },
        leadingTile = false,
        badge = when {
            changed -> ({ FluidStatusBadge(stringResource(R.string.people_words_changed_short), tone = FluidTone.Warning) })
            c.verified -> ({ FluidStatusBadge(stringResource(R.string.people_verified_short), tone = FluidTone.Success) })
            else -> null
        },
        onClick = onClick,
    )
}

@Composable
private fun AddByCodeAlert(dismiss: () -> Unit, search: (String) -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    FluidAlert(
        title = stringResource(R.string.people_add_code),
        message = stringResource(R.string.people_add_code_detail),
        onDismissRequest = dismiss,
        actions = listOf(
            FluidAlertAction(stringResource(R.string.hub_cancel), dismiss),
            FluidAlertAction(stringResource(R.string.people_search), { search(code.trim()) }, FluidAlertAction.Emphasis.Preferred, enabled = code.isNotBlank()),
        ),
        content = { HubField(code, R.string.people_code_field, limit = 20) { code = it } },
    )
}

/** Il mio QR: porta un segreto per 24 ore e un uso, quindi la finestra resta protetta finché è in pagina. */
@Composable
private fun MyQrPage(page: HubPage, onBack: () -> Unit) {
    FluidSecureWindowHold(active = true, blockScreenshots = true)
    val people = page.host.people
    val view by people.view.collectAsStateWithLifecycle()
    var text by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) { text = people.newQr() }
    PeopleScreen(stringResource(R.string.people_show_qr), onBack, view.message(people::clearNotice), onRefresh = { attempt++ }) {
        item { FluidSectionFootnote(stringResource(R.string.people_qr_detail)) }
        val current = text
        if (current != null) item {
            val matrix = remember(current) { runCatching { FluidZxingQr.encode(current) }.getOrNull() }
            if (matrix != null) AccountQrCode(
                matrix,
                description = stringResource(R.string.people_qr_description),
                modifier = Modifier.testTag("people-my-qr"),
            )
        }
        item {
            FluidListGroup(glass = true) {
                view.code?.let { FluidListRow(title = it, subtitle = view.name.orEmpty(), disclosure = false) }
            }
        }
    }
}

/**
 * «Vicino»: saluto firmato sul canale diretto, la stessa runa sui due schermi, conferma o annulla. Il canale locale
 * (Nearby Connections) non c'è ancora nello Store: senza, la pagina lo dice e propone il QR, verificato allo stesso modo.
 */
@Composable
private fun NearbyPage(page: HubPage, onBack: () -> Unit) {
    val people = page.host.people
    val view by people.view.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var session by remember { mutableStateOf<NearbySession?>(null) }
    PeopleScreen(stringResource(R.string.people_nearby), {
        session?.let { s -> scope.launch { people.nearbyCancel(s) } }
        onBack()
    }, view.message(people::clearNotice), onRefresh = null) {
        if (!people.nearbyAvailable) {
            item { FluidSectionFootnote(stringResource(R.string.people_nearby_unavailable)) }
            item { FluidListGroup(glass = true) { HubRow(R.string.hub_cancel, onClick = onBack) } }
            return@PeopleScreen
        }
        val current = session
        if (current == null) {
            item { FluidSectionFootnote(stringResource(R.string.people_nearby_detail)) }
            item {
                FluidListGroup(glass = true) {
                    FluidListRow(
                        title = stringResource(R.string.people_nearby_start),
                        subtitle = "",
                        leading = { AccountIcon(AccountGlyph.Nearby) },
                        leadingTile = false,
                        onClick = if (view.busy) null else ({ scope.launch { session = people.nearbyStart() } }),
                    )
                }
            }
        } else {
            item { FluidSectionHeader(stringResource(R.string.people_nearby_rune)) }
            item {
                FluidListGroup(glass = true, modifier = Modifier.testTag("people-rune")) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(current.rune, style = MaterialTheme.typography.displayMedium, modifier = Modifier.fillMaxWidth())
                    }
                    FluidListDivider()
                    FluidListRow(
                        title = stringResource(R.string.people_nearby_same),
                        subtitle = current.peer.name,
                        leading = { AccountIcon(AccountGlyph.ShieldOk) },
                        leadingTile = false,
                        onClick = if (view.busy) null else ({
                            scope.launch {
                                if (people.nearbyConfirm(current) != null) {
                                    session = null
                                    onBack()
                                }
                            }
                        }),
                    )
                    FluidListDivider()
                    HubRow(R.string.hub_cancel) {
                        scope.launch { people.nearbyCancel(current) }
                        session = null
                    }
                }
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════════════════════════════════════════════════
// Il dettaglio di un contatto
// ═══════════════════════════════════════════════════════════════════════════════════════════════════════════════════

@Composable
internal fun PersonDetailPage(page: HubPage, code: String) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.account_people_title)
    if (page.closed) return ClosedPage(page, R.string.account_people_title)
    val people = page.host.people
    val view by people.view.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val contact = view.contacts.firstOrNull { it.code == code }
    var bound by remember(code) { mutableStateOf<BoundWords?>(null) }
    var block by rememberSaveable { mutableStateOf(false) }
    var remove by rememberSaveable { mutableStateOf(false) }

    // M4 · Invalida subito la vista parole prima di ricaricarla, così non si possono mai confermare parole stantie.
    LaunchedEffect(code, contact?.verified, contact?.notice, contact?.accepted) {
        bound = null
        bound = people.boundWords(code)
    }

    PeopleScreen(contact?.name ?: stringResource(R.string.account_people_title), page.back, view.message(people::clearNotice), onRefresh = {
        scope.launch { runCatching { people.ring() } }
    }) {
        if (contact == null) {
            item { FluidSectionFootnote(stringResource(R.string.people_contact_gone)) }
            return@PeopleScreen
        }
        item {
            FluidListGroup(glass = true, modifier = Modifier.testTag("person-card")) {
                FluidListRow(
                    title = contact.name,
                    subtitle = contact.code,
                    leading = { FluidAvatar(contact.name, key = contact.mineral, size = AccountIconSize) },
                    leadingTile = false,
                    disclosure = false,
                )
                FluidListDivider()
                FluidListRow(
                    title = stringResource(
                        when {
                            !contact.accepted -> R.string.people_waiting
                            contact.verified -> R.string.people_verified
                            else -> R.string.people_not_verified
                        },
                    ),
                    subtitle = stringResource(R.string.people_verified_detail),
                    tone = if (contact.verified) FluidTone.Success else FluidTone.Warning,
                    leading = { AccountIcon(if (contact.verified) AccountGlyph.ShieldOk else if (contact.accepted) AccountGlyph.ShieldWarning else AccountGlyph.Waiting) },
                    leadingTile = false,
                    disclosure = false,
                )
            }
        }
        contact.notice?.let { notice ->
            item {
                FluidWordsChangedNotice(
                    name = contact.name,
                    byThem = notice == ContactNotice.WORDS_CHANGED_THEIRS,
                    onCompare = {
                        scope.launch {
                            bound = null
                            bound = people.boundWords(code)
                        }
                    },
                    onDismiss = { scope.launch { people.dismissNotice(code) } },
                )
            }
        }
        item { FluidSectionHeader(stringResource(R.string.people_words_header), detail = stringResource(R.string.people_words_detail)) }
        item {
            FluidListGroup(glass = true, modifier = Modifier.testTag("person-words")) {
                val current = bound
                if (current == null) {
                    FluidListRow(title = stringResource(R.string.people_words_pending), subtitle = "", disclosure = false)
                } else {
                    FluidListRow(
                        title = current.view.words.joinToString("  ·  "),
                        subtitle = stringResource(R.string.people_words_compare),
                        leading = { AccountIcon(AccountGlyph.Words) },
                        leadingTile = false,
                        disclosure = false,
                    )
                    if (!contact.verified || contact.notice != null) {
                        FluidListDivider()
                        FluidListRow(
                            title = stringResource(R.string.people_mark_verified),
                            subtitle = "",
                            tone = FluidTone.Success,
                            leading = { AccountIcon(AccountGlyph.ShieldOk) },
                            leadingTile = false,
                            onClick = if (view.busy) null else ({
                                scope.launch {
                                    if (!people.markVerified(code, expected = current)) {
                                        bound = people.boundWords(code)
                                    }
                                }
                            }),
                        )
                    }
                }
            }
        }
        item {
            FluidListGroup(glass = true) {
                FluidListRow(
                    title = stringResource(R.string.people_block),
                    subtitle = stringResource(R.string.people_block_detail),
                    tone = FluidTone.Warning,
                    leading = { AccountIcon(AccountGlyph.Block) },
                    leadingTile = false,
                    onClick = if (view.busy) null else ({ block = true }),
                )
                FluidListDivider()
                FluidListRow(
                    title = stringResource(R.string.people_remove),
                    subtitle = stringResource(R.string.people_remove_subtitle),
                    tone = FluidTone.Danger,
                    leading = { AccountIcon(AccountGlyph.Delete) },
                    leadingTile = false,
                    onClick = if (view.busy) null else ({ remove = true }),
                )
            }
        }
    }

    if (block) HubConfirm(R.string.people_block, R.string.people_block_detail, { block = false }, confirm = R.string.people_block, destructive = true) {
        scope.launch { if (people.blockContact(code) != null) page.back() }
    }
    if (remove) HubConfirm(R.string.people_remove, R.string.people_remove_detail, { remove = false }, confirm = R.string.people_remove, destructive = true) {
        scope.launch { if (people.remove(code) != null) page.back() }
    }
}

// ═══════════════════════════════════════════════════════════════════════════════════════════════════════════════════
// «Chat e permessi»
// ═══════════════════════════════════════════════════════════════════════════════════════════════════════════════════

@Composable
internal fun ChatHubPage(page: HubPage, state: StoreUiState) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.account_chat_title)
    if (page.closed) return ClosedPage(page, R.string.account_chat_title)
    val people = page.host.people
    val view by people.view.collectAsStateWithLifecycle()
    val chat by people.chat.collectAsStateWithLifecycle()
    val push by page.host.push.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var revoke by remember { mutableStateOf<ChatAppGrant?>(null) }
    LaunchedEffect(page.signedIn.deviceId, version) {
        withContext(Dispatchers.IO) {
            people.refresh()
            people.refreshChat()
        }
    }
    fun later(block: () -> Unit) {
        scope.launch {
            withContext(Dispatchers.IO) { block() }
            version++
        }
    }

    PeopleScreen(stringResource(R.string.account_chat_title), page.back, view.message(people::clearNotice), onRefresh = { version++ }) {
        if (!view.active) {
            item {
                FluidListGroup(glass = true) {
                    FluidListRow(
                        title = stringResource(R.string.people_activate),
                        subtitle = stringResource(R.string.chat_needs_people),
                        leading = { AccountIcon(AccountGlyph.PersonAdd) },
                        leadingTile = false,
                        onClick = { page.open(Routes.AccountPeople) },
                    )
                }
            }
        }

        item { FluidSectionHeader(stringResource(R.string.chat_apps_header), detail = stringResource(R.string.chat_apps_detail)) }
        items(chat.apps, key = { it.packageName }) { app ->
            FluidListGroup(glass = true, modifier = Modifier.testTag("chat-app-${app.packageName}")) {
                FluidListRow(
                    title = app.name,
                    subtitle = stringResource(
                        when {
                            !app.installed -> R.string.chat_not_installed
                            app.state == ChatGrantWire.GRANTED -> R.string.acct_chat_app_on
                            app.state == ChatGrantWire.DENIED -> R.string.acct_chat_app_denied
                            else -> R.string.acct_chat_app_ask
                        },
                    ),
                    leading = { AccountAppIcon(app.packageName, app.name, state.iconUrl(app.packageName)) },
                    leadingTile = false,
                    labels = if (!app.installed || app.state != ChatGrantWire.GRANTED) null else ({
                        FluidStatusBadge(stringResource(R.string.chat_granted), tone = FluidTone.Success)
                    }),
                    disclosure = false,
                )
                if (app.installed) {
                    FluidListDivider()
                    if (app.state == ChatGrantWire.GRANTED) {
                        FluidListRow(
                            title = stringResource(R.string.chat_revoke),
                            subtitle = stringResource(R.string.chat_revoke_subtitle),
                            tone = FluidTone.Danger,
                            leading = { AccountIcon(AccountGlyph.Block, hue = AccountHue.Red) },
                            leadingTile = false,
                            onClick = { revoke = app },
                        )
                    } else {
                        FluidListRow(
                            title = stringResource(R.string.chat_grant),
                            subtitle = stringResource(R.string.chat_grant_subtitle, app.name),
                            // Lo scudo verde altrove vuol dire «protetto»: qui l'accesso non c'è ancora.
                            leading = { AccountIcon(AccountGlyph.Chat) },
                            leadingTile = false,
                            onClick = { later { people.grantChat(app.packageName) } },
                        )
                    }
                }
            }
        }

        item { FluidSectionHeader(stringResource(R.string.chat_push_header)) }
        item {
            FluidListGroup(glass = true, modifier = Modifier.testTag("chat-push")) {
                FluidListRow(
                    title = pushLabel(push),
                    subtitle = stringResource(
                        when (push.state) {
                            ChatPushState.FCM -> R.string.chat_push_fcm_detail
                            ChatPushState.POLLING -> R.string.chat_push_polling_detail
                            ChatPushState.DEGRADED -> R.string.chat_push_degraded_detail
                            ChatPushState.OFF -> R.string.chat_push_off_detail
                        },
                    ),
                    tone = if (push.state == ChatPushState.FCM) FluidTone.Success else FluidTone.Info,
                    leading = { AccountIcon(AccountGlyph.Notifications) },
                    leadingTile = false,
                    disclosure = false,
                )
                if (chat.queued > 0) {
                    FluidListDivider()
                    FluidListRow(
                        title = pluralStringResource(R.plurals.chat_queued, chat.queued, chat.queued),
                        subtitle = stringResource(R.string.chat_queued_detail),
                        leading = { AccountIcon(AccountGlyph.Chat) },
                        leadingTile = false,
                        disclosure = false,
                    )
                }
            }
        }

        item { FluidSectionHeader(stringResource(R.string.chat_prefs_header), detail = stringResource(R.string.chat_prefs_detail)) }
        item {
            FluidListGroup(glass = true, modifier = Modifier.testTag("chat-prefs")) {
                val prefs = chat.prefs
                FluidToggleRow(
                    title = stringResource(R.string.chat_receipts),
                    subtitle = stringResource(R.string.acct_chat_receipts_about),
                    checked = prefs.receipts,
                    onCheckedChange = { on -> later { people.setChatPrefs(prefs.copy(receipts = on)) } },
                    leading = { AccountIcon(AccountGlyph.Read) },
                    leadingTile = false,
                )
                FluidListDivider()
                FluidToggleRow(
                    title = stringResource(R.string.chat_typing),
                    subtitle = stringResource(R.string.acct_chat_typing_about),
                    checked = prefs.typing,
                    onCheckedChange = { on -> later { people.setChatPrefs(prefs.copy(typing = on)) } },
                    leading = { AccountIcon(AccountGlyph.Typing) },
                    leadingTile = false,
                )
                FluidListDivider()
                FluidToggleRow(
                    title = stringResource(R.string.chat_presence),
                    subtitle = stringResource(R.string.acct_chat_presence_about),
                    checked = prefs.presence,
                    onCheckedChange = { on -> later { people.setChatPrefs(prefs.copy(presence = on)) } },
                    leading = { AccountIcon(AccountGlyph.Online) },
                    leadingTile = false,
                )
            }
        }
    }

    revoke?.let { app ->
        FluidAlert(
            title = stringResource(R.string.chat_revoke),
            message = stringResource(R.string.chat_revoke_detail, app.name),
            onDismissRequest = { revoke = null },
            actions = listOf(
                FluidAlertAction(stringResource(R.string.hub_cancel), { revoke = null }),
                FluidAlertAction(stringResource(R.string.chat_revoke), {
                    revoke = null
                    later { people.revokeChat(app.packageName) }
                }, FluidAlertAction.Emphasis.Destructive),
            ),
        )
    }
}
