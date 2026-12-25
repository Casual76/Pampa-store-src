package com.pampa.store.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.StringRes
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pampa.store.R
import com.pampa.store.account.AccountCredentials
import com.pampa.store.account.AccountDevice
import com.pampa.store.account.AccountStanding
import com.pampa.store.account.AndroidAccountCredentials
import com.pampa.store.account.DeviceName
import com.pampa.store.account.PasskeyManager
import com.pampa.store.account.StoreAccountApi
import com.pampa.store.account.StoreAccountController
import com.pampa.store.account.StoreAccountHost
import com.pampa.store.account.StoreAccountState
import com.pampa.store.account.methods
import com.pampa.store.account.number
import com.pampa.store.account.standing
import com.pampa.store.account.text
import com.pampa.store.data.StoreUiState
import com.pampa.store.viewmodel.StoreViewModel
import dev.antigravity.fluidengine.account.AccountProfile
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccountClient
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.account.host.UnreadableWhy
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.account.ui.PampaAccountAvatar
import dev.antigravity.fluidengine.auth.AuthResult
import dev.antigravity.fluidengine.auth.FluidPasskeyResult
import dev.antigravity.fluidengine.auth.FluidPasskeys
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.security.FluidAppLockSettingsGroup
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassPreference
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSecureWindowHold
import dev.antigravity.fluidengine.ui.fluid.FluidSkeletonRow
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.fluidAppearanceSection
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import java.text.DateFormat
import java.util.Date
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** `null`: c'è un accesso, ma adesso non si legge. Chi lo disegna non deve invitare a entrare. */
internal fun HostSession.asAccountState(state: StoreAccountState): AccountState? = when (this) {
    is HostSession.Unreadable -> null
    HostSession.SignedOut -> AccountState.SignedOut
    is HostSession.SignedIn -> {
        val name = state.profile?.text("displayName")?.takeIf(String::isNotBlank) ?: displayName
        val initials = PampaAccountClient.initialsOf(name)
        AccountState.SignedIn(AccountProfile(accountId, name, initials, state.hasRecovery, kind == SessionKind.RECOVERY))
    }
}

internal tailrec fun Context.hubActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.hubActivity()
    else -> null
}

internal class HubPage(
    val host: StoreAccountHost,
    val session: HostSession,
    val state: StoreAccountState,
    val activity: Activity,
    val lock: FluidAppLock?,
    private val scope: CoroutineScope,
    val open: (String) -> Unit,
    val back: () -> Unit,
    val credentials: AccountCredentials = AndroidAccountCredentials(activity, lock),
) {
    val controller = host.controller
    val signedIn = session as? HostSession.SignedIn

    fun action(block: suspend StoreAccountController.() -> Unit) = run(block) {}

    fun <T> run(block: suspend StoreAccountController.() -> T, completed: (T) -> Unit) {
        // Le mutazioni su custodia e sessione girano nello scope dell'host così rotazione o «indietro»
        // non troncano mai un commit locale dopo la risposta del server.
        host.scope.launch {
            val result = controller.perform { controller.block() } ?: return@launch
            if (scope.isActive) {
                withContext(Dispatchers.Main.immediate) {
                    if (scope.isActive) completed(result)
                }
            }
        }
    }
}

@Composable
internal fun AccountHubPage(
    route: String,
    host: StoreAccountHost,
    storeState: StoreUiState,
    viewModel: StoreViewModel,
    lock: FluidAppLock?,
    open: (String) -> Unit,
    back: () -> Unit,
    argument: String? = null,
) = AccountHubPage(
    route = route,
    host = host,
    storeState = storeState,
    lock = lock,
    open = open,
    back = back,
    argument = argument,
    onAppearanceChange = { next -> viewModel.updatePreferences { it.withEngineSettings(next) } },
    onGlassPreferenceChange = viewModel::setGlassPreference,
    onGlassMotionLightChange = viewModel::setGlassMotionLight,
    onRestoreApps = viewModel::enqueueRestoredApps,
)

@Composable
internal fun AccountHubPage(
    route: String,
    host: StoreAccountHost,
    storeState: StoreUiState,
    lock: FluidAppLock?,
    open: (String) -> Unit,
    back: () -> Unit,
    argument: String? = null,
    onAppearanceChange: (EngineSettings) -> Unit = {},
    onGlassPreferenceChange: (Float) -> Unit = {},
    onGlassMotionLightChange: (Boolean) -> Unit = {},
    onRestoreApps: (Set<String>) -> Unit = {},
    /** Le prove toccano i tasti veri con passkey finte. */
    credentials: AccountCredentials? = null,
) {
    val activity = LocalContext.current.hubActivity() ?: return
    val session by host.session.state.collectAsStateWithLifecycle()
    // L'aspetto non è dell'account: funziona comunque. Rientrare si può, tranne se basta sbloccare. Le altre pagine offrirebbero di
    // entrare a chi è già dentro.
    val unreadable = (session as? HostSession.Unreadable)?.why
    if (unreadable != null && route != Routes.AccountAppearance && (route != Routes.AccountSignIn || unreadable == UnreadableWhy.LOCKED)) {
        return HubScreen(R.string.tab_account, back) { item { UnreadableCard(unreadable, host::reread) { open(Routes.AccountSignIn) } } }
    }
    val state by host.controller.state.collectAsStateWithLifecycle()
    val page = HubPage(host, session, state, activity, lock, rememberCoroutineScope(), open, back, credentials ?: AndroidAccountCredentials(activity, lock))

    LaunchedEffect(route) { host.controller.enterPage() }
    ObserveDeletionDeadline(host, state)
    val touch = remember(route) { AccountTouch() }
    // Finito un lavoro il segno non vale più: la riga può essere sparita, e quella che ne prende il posto non c'entra col lavoro dopo.
    LaunchedEffect(touch, state.busy) { if (!state.busy) touch.forget() }
    CompositionLocalProvider(LocalAccountWaiting provides AccountWaiting(state.work, state.busy, touch)) {
        AccountHubRoute(route, page, storeState, argument, onAppearanceChange, onGlassPreferenceChange, onGlassMotionLightChange, onRestoreApps)
    }
}

@Composable
private fun AccountHubRoute(
    route: String,
    page: HubPage,
    storeState: StoreUiState,
    argument: String?,
    onAppearanceChange: (EngineSettings) -> Unit,
    onGlassPreferenceChange: (Float) -> Unit,
    onGlassMotionLightChange: (Boolean) -> Unit,
    onRestoreApps: (Set<String>) -> Unit,
) {
    when (route) {
        Routes.AccountSignIn -> SignInPage(page)
        Routes.AccountRegister -> RegisterPage(page)
        Routes.AccountGoogle -> GooglePage(page)
        Routes.AccountProfile -> ProfilePage(page)
        Routes.AccountSecurity -> SecurityPage(page)
        Routes.AccountDevices -> DevicesPage(page)
        Routes.AccountMethods -> MethodsPage(page)
        Routes.AccountPlaces -> PlacesPage(page)
        Routes.AccountPlaceAccess -> PlaceAccessPage(page, storeState)
        Routes.AccountAppearance -> AppearancePage(
            storeState, page.back, page.message(),
            if (page.signedIn == null || page.closed) null else ({ page.action { page.host.appearance.synchronize() } }),
            onAppearanceChange, onGlassPreferenceChange, onGlassMotionLightChange,
        )
        Routes.AccountBackup -> BackupPage(page, storeState, onRestoreApps)
        Routes.AccountActivity -> ActivityPage(page)
        Routes.AccountApps -> ConnectedAppsPage(page, storeState)
        Routes.AccountRecoveryCode -> RecoveryCodePage(page)
        Routes.AccountQrTransfer -> TransferPage(page)
        Routes.AccountLost -> LostDevicePage(page)
        Routes.AccountPeople -> PeoplePage(page)
        Routes.AccountPeopleAdd -> PeoplePage(page, startAdding = true)
        Routes.AccountChat -> ChatHubPage(page, storeState)
        Routes.AccountPersonDetail -> PersonDetailPage(page, argument.orEmpty())
    }
}

internal suspend fun StoreAccountHost.reread(): Boolean = withContext(Dispatchers.IO) { rereadSession() }

/**
 * L'accesso c'è ma adesso il telefono non lo legge (E-318). Mai «entra»: chi legge è già dentro. Se può passare si riprova, e
 * «Rientra» compare solo quando riprovare non è bastato; con la chiave persa riprovare non serve, e resta solo quello.
 */
@Composable
internal fun UnreadableCard(why: UnreadableWhy, reread: suspend () -> Boolean, signIn: () -> Unit) {
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var again by rememberSaveable { mutableStateOf(false) }
    val lost = why == UnreadableWhy.LOST
    AccountStatusCard(
        if (lost) AccountGlyph.Passkey else AccountGlyph.Lock,
        stringResource(if (lost) R.string.acct_again_title else R.string.acct_unreadable_title),
        stringResource(
            when {
                lost -> R.string.acct_unreadable_lost
                why == UnreadableWhy.LOCKED -> R.string.acct_unreadable_locked
                again -> R.string.acct_unreadable_again
                else -> R.string.acct_unreadable_text
            },
        ),
        hue = AccountHue.Amber,
        modifier = Modifier.testTag("account-unreadable"),
        actions = listOfNotNull(
            if (lost) null else AccountAction(stringResource(if (working) R.string.acct_unreadable_working else R.string.status_retry), enabled = !working) {
                working = true
                scope.launch {
                    try {
                        again = !reread()
                    } finally {
                        working = false
                    }
                }
            },
            if (lost || again && why == UnreadableWhy.RETRY) {
                AccountAction(stringResource(R.string.acct_again_action), if (lost) FluidButtonStyle.Filled else FluidButtonStyle.Tinted, !working, signIn)
            } else null,
        ),
        working = working,
    )
}

/** Una pagina dell'account aperta prima del suo portachiavi: aspetta, e diventa quella vera da sola. */
@Composable
internal fun AccountPreparingPage(back: () -> Unit) =
    HubScreen(if (LocalAccountOffered.current) R.string.tab_account else R.string.tab_settings, back) {
        item { FluidCard(Modifier.testTag("account-preparing")) { FluidSkeletonRow() } }
    }

@Composable
internal fun HubScreen(
    @StringRes title: Int,
    back: () -> Unit,
    message: HubNote? = null,
    onRefresh: (() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val refresh = stringResource(R.string.acct_refresh)
    AccountNote(message)
    val waiting by rememberUpdatedState(LocalAccountWaiting.current)
    FluidScreen(
        title = stringResource(title),
        modifier = Modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                waiting?.touch(null)
            }
        },
        onBack = back,
        toolbar = {
            if (onRefresh != null) button("account-refresh", FluidIcons.Refresh, refresh, onClick = onRefresh)
        },
    ) { content() }
}

@Composable
internal fun HubPage.message(): HubNote? = state.notice?.let { hubNote(it, controller::clearNotice) }
    ?: state.credentialNotice?.let { HubNote(it, FluidNotificationTone.Warning, controller::clearNotice) }
    ?: if (state.busy && LocalAccountWaiting.current?.shownInPlace != true) HubNote(stringResource(state.work?.now?.label ?: R.string.hub_working), FluidNotificationTone.Info, working = true) else null

@Composable
internal fun HubRow(
    @StringRes title: Int,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    FluidListRow(
        title = stringResource(title),
        subtitle = subtitle.orEmpty(),
        leading = icon?.let { { Icon(it, contentDescription = null) } },
        disclosure = enabled && onClick != null,
        onClick = if (enabled) onClick else null,
    )
}

@Composable
internal fun HubPage.ActionRow(@StringRes title: Int, subtitle: String? = null, block: suspend StoreAccountController.() -> Unit) {
    HubRow(title, subtitle, enabled = !state.busy) { action(block) }
}

@Composable
internal fun HubField(
    text: String,
    @StringRes label: Int,
    limit: Int = DeviceName.MaxLength,
    secret: Boolean = false,
    /** Che cosa ci va, dentro il campo ancora vuoto: senza, sembra un tasto spento. */
    @StringRes hint: Int? = null,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    changed: (String) -> Unit,
) {
    val labelText = stringResource(label)
    FluidTextField(
        value = text,
        onValueChange = { changed(it.take(limit)) },
        label = labelText,
        placeholder = hint?.let { stringResource(it) },
        glass = true,
        secret = secret,
        keyboardOptions = keyboardOptions,
        // FluidTextField scrive l'etichetta sopra ma non la lega al campo: questo la dice a TalkBack, e non si vede.
        trailing = { Box(Modifier.size(1.dp).semantics { contentDescription = labelText }) },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Il codice di recupero si copia da un foglio: si deve vedere quello che si scrive. Lo schermo è già protetto dalle catture. */
@Composable
internal fun RecoveryCodeField(text: String, changed: (String) -> Unit) = HubField(
    // Più lungo del codice: incollato con spazi e trattini non deve perdere la coda.
    text, R.string.hub_recovery_code, limit = 80, hint = R.string.acct_code_hint,
    // Da password: la tastiera non lo impara e non lo suggerisce.
    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
    changed = changed,
)

@Composable
internal fun HubConfirm(
    @StringRes title: Int,
    @StringRes description: Int,
    dismiss: () -> Unit,
    @StringRes confirm: Int = R.string.hub_confirm,
    destructive: Boolean = false,
    /** Il titolo che nomina la cosa: «Vuoi rimuovere «Bitwarden»?». */
    named: String? = null,
    accept: () -> Unit,
) = FluidAlert(
    title = named ?: stringResource(title),
    message = stringResource(description),
    onDismissRequest = dismiss,
    actions = listOf(
        FluidAlertAction(stringResource(R.string.hub_cancel), dismiss),
        FluidAlertAction(stringResource(confirm), {
            dismiss()
            accept()
        }, if (destructive) FluidAlertAction.Emphasis.Destructive else FluidAlertAction.Emphasis.Preferred),
    ),
)

@Composable
internal fun HubEditText(
    @StringRes title: Int,
    @StringRes field: Int,
    initial: String,
    dismiss: () -> Unit,
    @StringRes confirm: Int = R.string.hub_save,
    limit: Int = DeviceName.MaxLength,
    /** Che cosa vuol dire lasciarlo vuoto, quando si può. */
    @StringRes blank: Int? = null,
    accept: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    FluidAlert(
        title = stringResource(title),
        message = blank?.let { stringResource(it) },
        onDismissRequest = dismiss,
        actions = listOf(
            FluidAlertAction(stringResource(R.string.hub_cancel), dismiss),
            FluidAlertAction(stringResource(confirm), {
                dismiss()
                accept(value.trim())
            }, FluidAlertAction.Emphasis.Preferred, enabled = blank != null || value.isNotBlank()),
        ),
        content = { HubField(value, field, limit) { value = it } },
    )
}

/**
 * Dopo l'accesso: se c'è un codice da salvare si passa di lì, altrimenti si torna alla scheda Account. Un account appena creato
 * ([created]) passa di lì anche se il codice manca: è il momento in cui serve, e la pagina lo propone.
 */
private fun HubPage.afterSignIn(created: Boolean = false) {
    val now = controller.state.value
    if (now.activeRecoveryCode != null || now.hasPendingCode || (created && !now.hasRecovery)) open(Routes.AccountRecoveryCode) else back()
}

/** Chi è entrato ed è passato al passo dopo, tornando indietro non deve ritrovare il modulo d'ingresso: si torna alla scheda. */
@Composable
private fun HubPage.skipWhenSignedIn() {
    val arrivedInside = remember { signedIn != null && !state.canSignInAgain }
    // Solo a pagina davvero davanti: il gesto «indietro» la compone anche mentre la si sbircia, e poi può tornare giù.
    LifecycleResumeEffect(Unit) {
        if (arrivedInside) back()
        onPauseOrDispose {}
    }
}

@Composable
internal fun SignInPage(page: HubPage) {
    var recovery by rememberSaveable { mutableStateOf(false) }
    page.skipWhenSignedIn()
    var code by remember { mutableStateOf("") }

    // Chi rientra è ancora dentro per il telefono: gli serve solo la passkey del suo account.
    val unreadable = heldWhileWorking(page.session is HostSession.Unreadable)
    val again = heldWhileWorking(page.session is HostSession.Unreadable || page.signedIn != null && page.state.canSignInAgain)
    val inside = heldWhileWorking(page.session !is HostSession.SignedOut)
    var signOut by rememberSaveable { mutableStateOf(false) }
    // Finché il campo del codice è in vista, anche mentre l'ingresso finisce.
    FluidSecureWindowHold(active = recovery && !inside, blockScreenshots = true)
    HubScreen(R.string.hub_signin, page.back, page.message()) {
        if (inside && !again) {
            item {
                AccountSection(null) {
                    AccountRow(AccountGlyph.Profile, stringResource(R.string.hub_profile), stringResource(R.string.hub_signed_in)) { page.open(Routes.AccountProfile) }
                    if (page.state.encryptionOffer) {
                        FluidListDivider()
                        AccountRow(AccountGlyph.Lock, stringResource(R.string.hub_start_encryption), stringResource(R.string.acct_encrypt_text)) {
                            page.open(Routes.AccountRecoveryCode)
                        }
                    }
                }
            }
            return@HubScreen
        }
        item {
            AccountStatusCard(
                AccountGlyph.Passkey, stringResource(if (again) R.string.acct_again_title else R.string.acct_signin_title),
                stringResource(if (unreadable) R.string.acct_unreadable_lost else if (again) R.string.acct_again_text else R.string.acct_signin_text),
                working = page.state.work != null && !recovery,
                actions = listOf(
                    AccountAction(stringResource(R.string.hub_signin_passkey), enabled = !page.state.busy) {
                        page.run({ login(page.credentials) }) { page.afterSignIn() }
                    },
                ),
            )
        }
        if (again) {
            item { FluidSectionFootnote(stringResource(if (unreadable) R.string.acct_unreadable_no_passkey else R.string.acct_again_no_passkey)) }
            item {
                AccountActions(listOf(
                    // Il profilo, da cui si esce di solito, senza un accesso che si legge non si apre.
                    if (unreadable) AccountAction(stringResource(R.string.hub_signout), FluidButtonStyle.Plain, !page.state.busy) { signOut = true }
                    else AccountAction(stringResource(R.string.acct_go_profile), FluidButtonStyle.Plain) { page.open(Routes.AccountProfile) },
                ))
            }
            return@HubScreen
        }
        item {
            AccountSection(stringResource(R.string.acct_other_ways)) {
                AccountRows(
                    // Finché questa versione non lo sa fare, Google non c'è: una voce spenta in cima confonde e basta.
                    if (!page.controller.googleEnabled) null else ({
                        AccountRow(AccountGlyph.Link, stringResource(R.string.hub_continue_google), stringResource(R.string.acct_google_about)) {
                            page.open(Routes.AccountGoogle)
                        }
                    }),
                    {
                        AccountRow(
                            AccountGlyph.Recovery, stringResource(R.string.hub_signin_recovery), stringResource(R.string.acct_recovery_signin_about),
                            enabled = !page.state.busy, disclosure = !recovery,
                        ) { recovery = !recovery }
                    },
                )
            }
        }
        if (recovery) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RecoveryCodeField(code) { code = it }
                    // Entrando il server lo cancella: chi non lo sa resta dentro senza un modo per rientrare.
                    FluidSectionFootnote(stringResource(R.string.acct_code_single_use))
                }
            }
            item {
                AccountActions(listOf(AccountAction(stringResource(R.string.hub_signin), enabled = code.isNotBlank() && !page.state.busy) {
                    // Il codice si spende entrando: senza blocco schermo la passkey non si può fare, e uscendo si perderebbe l'account.
                    val missing = FluidPasskeys.unsupportedReason(page.activity)
                    if (missing == AuthResult.Why.NoScreenLock) page.controller.done(R.string.acct_code_needs_lock)
                    else if (missing != null) page.controller.done(R.string.acct_needs_android9)
                    // Il campo si svuota solo a ingresso riuscito: senza rete, ventisei caratteri non si ridigitano.
                    else page.run({ recoveryLogin(code) }) {
                        code = ""
                        page.open(Routes.AccountMethods)
                    }
                }))
            }
        }
        item(key = "device") { DeviceNameRow(page) }
        item {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                AccountActions(listOf(AccountAction(stringResource(R.string.acct_no_account), FluidButtonStyle.Plain) { page.open(Routes.AccountRegister) }))
            }
        }
    }
    if (signOut) SignOutAlert(page) { signOut = false }
}

/** Crea l'account in una pagina sola: il nome, l'età, e che cos'è la passkey prima che il telefono la chieda. */
@Composable
internal fun RegisterPage(page: HubPage) {
    var name by rememberSaveable { mutableStateOf("") }
    // L'anno si dimentica con la pagina: nello stato salvato resterebbe scritto sul telefono.
    var year by remember { mutableStateOf("") }
    var tooYoung by remember { mutableStateOf(page.host.ageGate.closed) }
    var check by remember { mutableStateOf(false) }
    page.skipWhenSignedIn()
    fun create() = page.run({ register(name, year.toIntOrNull(), page.credentials, page::passkeyName) }) { done ->
        year = ""
        if (done) page.afterSignIn(created = true) else tooYoung = true
    }
    HubScreen(R.string.acct_register_title, page.back, page.message()) {
        if (tooYoung) {
            item {
                val again = page.host.ageGate.reopensAt
                AccountStatusCard(
                    AccountGlyph.Profile, stringResource(R.string.acct_age_no_title),
                    if (again == null) stringResource(R.string.acct_age_no_text) else stringResource(R.string.acct_age_no_until, accountLongDay(again)),
                    hue = AccountHue.Slate,
                    // Prende il posto del modulo: TalkBack lo deve dire senza che lo si cerchi.
                    modifier = Modifier.testTag("age-no").semantics { liveRegion = LiveRegionMode.Polite },
                    actions = listOf(AccountAction(stringResource(R.string.action_ok), onClick = page.back)),
                )
            }
            return@HubScreen
        }
        item { AccountStatusCard(AccountGlyph.Passkey, stringResource(R.string.acct_register_lead), stringResource(R.string.acct_register_text)) }
        item { HubField(name, R.string.hub_display_name, hint = R.string.acct_name_hint) { name = it } }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HubField(
                    // Un esempio d'anno suggerirebbe la risposta: si dice solo quante cifre.
                    year, R.string.acct_birth_year, limit = 4, hint = R.string.acct_year_hint,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                ) { year = it.filter(Char::isDigit) }
                FluidSectionFootnote(stringResource(R.string.acct_birth_note))
            }
        }
        item(key = "device") { DeviceNameRow(page) }
        item {
            AccountActions(listOf(
                // Sempre acceso: se manca il nome o l'anno lo dice lui, invece di restare spento senza spiegare.
                AccountAction(stringResource(R.string.hub_create_passkey), enabled = !page.state.busy && page.signedIn == null) {
                    // Un no dura sette giorni: una cifra sbagliata si deve poter correggere prima. Si chiede per ogni anno, o la
                    // domanda direbbe da sola qual è la risposta giusta.
                    if (name.isNotBlank() && year.toIntOrNull()?.let(page.host.ageGate::plausible) == true) check = true else create()
                },
            ))
        }
        item { FluidSectionFootnote(stringResource(R.string.acct_register_note)) }
    }
    if (check) FluidAlert(
        title = stringResource(R.string.acct_birth_check, year),
        message = stringResource(R.string.acct_birth_check_text),
        onDismissRequest = { check = false },
        actions = listOf(
            FluidAlertAction(stringResource(R.string.acct_birth_fix), { check = false }),
            FluidAlertAction(stringResource(R.string.acct_birth_right), {
                check = false
                create()
            }, FluidAlertAction.Emphasis.Preferred),
        ),
    )
}

/** Il nome con cui il dispositivo comparirà nell'account: già scritto, e si cambia solo se si vuole. */
@Composable
private fun DeviceNameRow(page: HubPage) {
    val name by page.host.deviceName.current.collectAsStateWithLifecycle()
    var edit by rememberSaveable { mutableStateOf(false) }
    AccountSection(null) {
        AccountRow(
            AccountGlyph.Devices, stringResource(R.string.acct_device_will_be), name,
            // Può contenere il nome della persona: si dice dove finisce prima che parta.
            meta = stringResource(R.string.acct_device_will_be_note),
            modifier = Modifier.testTag("device-name"), enabled = !page.state.busy,
        ) { edit = true }
    }
    if (edit) HubEditText(
        R.string.hub_rename_device, R.string.hub_device_name, name, { edit = false },
        limit = DeviceName.MaxLength, blank = R.string.acct_device_name_blank, accept = page.host.deviceName::choose,
    )
}

@Composable
private fun GooglePage(page: HubPage) {
    val linked = page.state.methods.google
    val available = page.controller.googleEnabled
    var unlink by rememberSaveable { mutableStateOf(false) }
    HubScreen(R.string.hub_google, page.back, page.message(), onRefresh = { page.action { refreshProfile() } }) {
        item {
            val (title, text) = when {
                linked -> R.string.acct_google_linked to R.string.acct_google_linked_text
                !available -> R.string.acct_google_off to R.string.hub_google_disabled
                else -> R.string.hub_continue_google to R.string.acct_google_about
            }
            AccountStatusCard(
                AccountGlyph.Link, stringResource(title), stringResource(text),
                hue = if (linked) AccountHue.Green else if (available) AccountHue.Blue else AccountHue.Slate,
                actions = when {
                    // Col codice di recupero il server non lo lascia scollegare.
                    linked && page.recovering -> emptyList()
                    linked -> listOf(AccountAction(stringResource(R.string.hub_unlink_google), FluidButtonStyle.Destructive, !page.state.busy) { unlink = true })
                    !available -> emptyList()
                    page.signedIn == null -> listOf(AccountAction(stringResource(R.string.hub_continue_google), enabled = !page.state.busy) {
                        page.run({ googleLogin(page.credentials) }) {
                            val now = page.controller.state.value
                            page.open(if (now.activeRecoveryCode != null || now.hasPendingCode) Routes.AccountRecoveryCode else Routes.AccountProfile)
                        }
                    })
                    else -> listOf(AccountAction(stringResource(R.string.hub_link_google), enabled = !page.state.busy) {
                        page.run({ linkGoogle(page.credentials).also { done(R.string.acct_event_google_link) } }) {
                            val now = page.controller.state.value
                            if (now.activeRecoveryCode != null || now.hasPendingCode) page.open(Routes.AccountRecoveryCode)
                        }
                    })
                },
            )
        }
        pendingActions(page)
    }
    if (unlink) HubConfirm(
        R.string.hub_unlink_google,
        when {
            page.state.methods.passkeys != 0 -> R.string.hub_unlink_google_detail
            page.state.hasRecovery -> R.string.acct_last_google
            else -> R.string.acct_last_google_alone
        },
        { unlink = false }, confirm = R.string.hub_unlink_google, destructive = true,
    ) {
        page.action {
            change("DELETE", "/v1/google/link", page.credentials, strong = true)
            refreshProfile()
            done(R.string.hub_event_google_unlink)
        }
    }
}

@Composable
private fun ProfilePage(page: HubPage) {
    val account = page.session.asAccountState(page.state) as? AccountState.SignedIn ?: return SignedInRequired(page, R.string.acct_profile_title)
    var edit by rememberSaveable { mutableStateOf(false) }
    var delete by rememberSaveable { mutableStateOf(false) }
    var forceDelete by rememberSaveable { mutableStateOf(false) }
    // Ad account eliminato si arriva qui da «Esci»: la conferma è già aperta, non c'è altro da fare.
    var signOut by rememberSaveable { mutableStateOf(page.state.sessionEnded && !page.state.canSignInAgain) }
    val deleting = page.deleting
    val full = page.signedIn?.kind == SessionKind.FULL
    val name = account.profile.displayName.ifBlank { stringResource(R.string.account_hero_eyebrow) }
    HubScreen(R.string.acct_profile_title, page.back, page.message(), { page.action { refreshProfile() } }) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PampaAccountAvatar(account, size = 96.dp)
                Text(
                    name, Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                )
                page.state.profile?.number("createdAt")?.let {
                    Text(
                        stringResource(R.string.acct_since, accountLongDay(it)),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    )
                }
            }
        }
        if (deleting) item {
            AccountStatusCard(
                AccountGlyph.Delete, stringResource(R.string.acct_deleting_title),
                deletingText(page.state),
                actions = page.cancelDeletion(),
            )
        }
        if (!deleting) item {
            AccountSection(null) {
                AccountRow(
                    AccountGlyph.Profile, stringResource(R.string.hub_display_name), name,
                    meta = if (full) null else stringResource(R.string.acct_passkey_first),
                    enabled = full && !page.state.busy,
                ) { edit = true }
                FluidListDivider()
                AccountRow(AccountGlyph.Security, stringResource(R.string.acct_access_title), methodsLabel(page.state.methods)) { page.open(Routes.AccountSecurity) }
            }
        }
        item {
            AccountSection(stringResource(R.string.acct_leave_header)) {
                AccountRow(AccountGlyph.SignOut, stringResource(R.string.hub_signout), stringResource(R.string.acct_signout_about), enabled = !page.state.busy) { signOut = true }
                if (!deleting) {
                    FluidListDivider()
                    AccountRow(
                        AccountGlyph.Delete, stringResource(R.string.hub_delete_account),
                        stringResource(if (full) R.string.acct_delete_about else R.string.acct_passkey_first),
                        enabled = full && !page.state.busy,
                    ) { delete = true }
                }
            }
        }
        pendingActions(page)
    }

    if (edit) HubEditText(R.string.hub_edit_profile, R.string.hub_display_name, account.profile.displayName, { edit = false }) { next ->
        page.action { updateDisplayName(next, page.credentials) }
    }
    // Le 24 ore in più riguardano solo chi è entrato da poco. Se non si sa, la data vera la dà la scheda subito dopo.
    val overview by page.controller.overview.collectAsStateWithLifecycle()
    val here = overview.devices?.firstOrNull(AccountDevice::current)?.createdAt
    val recent = here != null && page.host.client.serverNow() - here < 7 * 86_400_000L
    if (delete) HubConfirm(R.string.acct_delete_title, if (recent) R.string.acct_delete_text_recent else R.string.acct_delete_text, { delete = false }, confirm = R.string.hub_delete_account, destructive = true) {
        page.run({
            try {
                deleteAccount(page.credentials)
                false
            } catch (_: com.pampa.store.account.GroupsExitPendingException) {
                true
            }
        }) { needsForce ->
            if (needsForce) forceDelete = true
        }
    }
    if (forceDelete) HubConfirm(
        R.string.people_groups_exit_pending_title,
        R.string.people_groups_exit_pending,
        { forceDelete = false },
        confirm = R.string.hub_delete_anyway,
        destructive = true,
    ) {
        page.action { deleteAccount(page.credentials, forceGroupsExit = true) }
    }
    if (signOut) SignOutAlert(page) { signOut = false }
}

@Composable
internal fun SecurityPage(page: HubPage) {
    var openRecovery by rememberSaveable { mutableStateOf(false) }
    FluidSecureWindowHold(active = openRecovery, blockScreenshots = true)
    var recovery by remember { mutableStateOf("") }
    var reset by rememberSaveable { mutableIntStateOf(0) }
    var forceReset by rememberSaveable { mutableStateOf(false) }

    val offered = LocalAccountOffered.current
    HubScreen(R.string.acct_access_title, page.back, page.message(), if (page.signedIn == null) null else ({ page.action { refreshProfile() } })) {
        if (page.signedIn != null) {
            val full = page.signedIn.kind == SessionKind.FULL
            val methods = page.state.methods
            val standing = page.state.standing(page.signedIn.kind)
            keyChange(page)
            // Un'attesa e la chiave da cambiare hanno già la loro scheda, col modo di sistemarle: «protetto» accanto le smentirebbe.
            if (page.state.unreachable || standing != AccountStanding.Waiting && standing != AccountStanding.KeyToChange) item(key = "standing") {
                val words = standingWords(standing)
                if (page.state.unreachable && standing != AccountStanding.Tampered) {
                    AccountOfflineCard(stringResource(R.string.acct_offline_text), page.state.busy || page.state.refreshing) { page.action { refreshProfile() } }
                } else if (words == null && (page.state.busy || page.state.refreshing)) {
                    FluidCard(glass = true) { FluidSkeletonRow() }
                } else if (words == null) {
                    AccountStatusCard(AccountGlyph.Info, stringResource(R.string.acct_unknown_title), stringResource(R.string.acct_unknown_text), hue = AccountHue.Slate)
                } else {
                    AccountStatusCard(
                        words.glyph, stringResource(words.title),
                        standingText(standing, words, page.state),
                        hue = words.hue,
                        modifier = Modifier.testTag("security-standing"),
                        actions = when (if (standing == AccountStanding.Tampered && page.state.needsDoor) AccountStanding.Locked else standing) {
                            // Anche con l'allarme: a dati chiusi togliere le strade per aprirli lascerebbe solo «Ricomincia».
                            AccountStanding.Locked, AccountStanding.Confirm -> listOf(
                                AccountAction(stringResource(if (page.state.hasCustody) R.string.acct_confirm_passkey else R.string.hub_reopen_passkey), enabled = !page.state.busy) { page.action { openWithPasskey(page.credentials) } },
                                AccountAction(stringResource(if (page.state.hasCustody) R.string.acct_confirm_code else R.string.hub_reopen_recovery), FluidButtonStyle.Tinted, !page.state.busy) { openRecovery = !openRecovery },
                                AccountAction(stringResource(R.string.acct_locked_qr), FluidButtonStyle.Plain) { page.open(Routes.AccountQrTransfer) },
                            )
                            AccountStanding.Deleting -> page.cancelDeletion()
                            AccountStanding.Protected, AccountStanding.Tampered, AccountStanding.Waiting -> emptyList()
                            else -> listOf(AccountAction(stringResource(words.action), enabled = !page.state.busy) { page.open(words.route) })
                        },
                    )
                }
            }
            if (openRecovery && page.state.needsDoor) item(key = "open-recovery") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    RecoveryCodeField(recovery) { recovery = it }
                    AccountActions(listOf(AccountAction(stringResource(R.string.hub_open_encryption), enabled = recovery.isNotBlank() && !page.state.busy) {
                        // Rifiutato, resta scritto: di solito è una lettera sola.
                        page.run({ openWithRecovery(recovery, page.credentials) }) {
                            recovery = ""
                            openRecovery = false
                        }
                    }))
                }
            }
            pendingActions(page)
            // In eliminazione il server tiene aperto solo il ripristino: passkey, chiavi e dispositivi tornano con lui.
            if (!page.deleting && !page.state.sessionEnded) item(key = "ways") {
                AccountSection(stringResource(R.string.acct_ways_header), detail = stringResource(R.string.acct_ways_detail)) {
                    AccountRow(
                        AccountGlyph.Passkey, stringResource(R.string.hub_methods),
                        methods.passkeys?.let { if (it == 0) stringResource(R.string.acct_no_passkeys) else pluralStringResource(R.plurals.acct_passkeys, it, it) }
                            ?: stringResource(R.string.acct_passkeys_about),
                    ) { page.open(Routes.AccountMethods) }
                    if (page.showsGoogle) {
                        FluidListDivider()
                        GoogleRow(page)
                    }
                    FluidListDivider()
                    val toSave = page.state.hasPendingCode || page.state.activeRecoveryCode != null
                    AccountRow(
                        AccountGlyph.Recovery,
                        stringResource(if (toSave) R.string.hub_show_pending_code else R.string.hub_recovery_code),
                        // Spenta, dice quale passo viene prima.
                        stringResource(if (!full) R.string.acct_passkey_first else if (page.state.needsDoor) R.string.acct_open_first else R.string.acct_recovery_about),
                        chip = when {
                            toSave -> AccountChip(stringResource(R.string.acct_chip_to_save), FluidTone.Warning)
                            methods.recovery -> AccountChip(stringResource(R.string.acct_chip_created), FluidTone.Success)
                            page.state.profile != null -> AccountChip(stringResource(R.string.acct_chip_to_create), FluidTone.Warning)
                            else -> null
                        },
                        enabled = full && !page.state.needsDoor,
                    ) { page.open(Routes.AccountRecoveryCode) }
                }
            }
            if (!page.deleting && !page.state.sessionEnded) item(key = "data") {
                AccountSection(stringResource(R.string.acct_encrypted_header)) {
                    val (text, chip) = when {
                        page.state.needsDoor && page.state.hasCustody -> R.string.acct_encryption_confirm to AccountChip(stringResource(R.string.acct_badge_check), FluidTone.Warning)
                        page.state.needsDoor -> R.string.acct_encryption_locked to AccountChip(stringResource(R.string.acct_chip_locked), FluidTone.Warning)
                        page.state.hasCustody -> R.string.acct_encryption_on to AccountChip(stringResource(R.string.status_active), FluidTone.Success)
                        else -> R.string.acct_encrypt_text to AccountChip(stringResource(R.string.acct_chip_off), FluidTone.Warning)
                    }
                    AccountRow(AccountGlyph.Lock, stringResource(R.string.acct_encryption_title), stringResource(text), chip = chip)
                    // Con la cifratura mai partita non c'è niente da passare; con i dati chiusi lo offre già la scheda in alto.
                    if (full && !page.state.encryptionOffer && !page.state.needsDoor) {
                        FluidListDivider()
                        TransferRow(page)
                    }
                }
            }
            if (!page.deleting && !page.state.sessionEnded) item(key = "watch") {
                AccountSection(stringResource(R.string.acct_watch_header)) {
                    // Dispositivi e attività stanno già nella scheda Account, un passo prima: qui resta quello che si fa quando serve.
                    // Chi ha perso il telefono entra da uno nuovo, coi dati ancora chiusi: la voce c'è anche allora.
                    AccountRow(AccountGlyph.Lost, stringResource(R.string.hub_rotate_lost), stringResource(R.string.acct_lost_about)) { page.open(Routes.AccountLost) }
                    if (full && page.state.needsDoor) {
                        FluidListDivider()
                        AccountRow(AccountGlyph.Keys, stringResource(R.string.hub_reset), stringResource(R.string.acct_reset_about), hue = AccountHue.Red, enabled = !page.state.busy) { reset = 1 }
                    }
                }
            }
        }
        page.lock?.let { lock ->
            item(key = "lock") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FluidSectionHeader(stringResource(R.string.acct_lock_title))
                    FluidAppLockSettingsGroup(lock = lock, glass = true)
                }
            }
        }
        if (page.signedIn == null && offered) item(key = "signed-out") {
            AccountStatusCard(
                AccountGlyph.Security, stringResource(R.string.acct_signed_out_title), stringResource(R.string.acct_signed_out_security),
                actions = listOf(AccountAction(stringResource(R.string.hub_signin), FluidButtonStyle.Tinted) { page.open(Routes.AccountSignIn) }),
            )
        }
    }

    when (reset) {
        1 -> HubConfirm(R.string.hub_reset, R.string.hub_reset_detail, { reset = 0 }, confirm = R.string.hub_continue, destructive = true) { reset = 2 }
        2 -> HubConfirm(R.string.hub_reset, R.string.hub_reset_final, { reset = 0 }, confirm = R.string.hub_reset, destructive = true) {
            page.run({
                try {
                    reset(page.credentials) to false
                } catch (_: com.pampa.store.account.GroupsExitPendingException) {
                    null to true
                }
            }) { (code, needsForce) ->
                if (needsForce) {
                    forceReset = true
                } else if (code != null) {
                    page.open(Routes.AccountRecoveryCode)
                }
            }
        }
    }
    if (forceReset) HubConfirm(
        R.string.people_groups_exit_pending_title,
        R.string.people_groups_exit_pending,
        { forceReset = false },
        confirm = R.string.hub_reset_anyway,
        destructive = true,
    ) {
        page.run({ reset(page.credentials, forceGroupsExit = true) }) { code ->
            if (code != null) page.open(Routes.AccountRecoveryCode)
        }
    }
}

/** Come chiamare una passkey nuova: chi la conserva, o se non si sa dove è nata. Quella di Google la riconosce il server, e senza nome salvato resta nella lingua di chi legge. */
internal fun HubPage.passkeyName(created: FluidPasskeyResult): String? = when (val manager = PasskeyManager.of(created.authenticatorData.aaguid)) {
    is PasskeyManager.Named -> manager.name
    is PasskeyManager.Worded -> null
    null -> activity.getString(R.string.acct_passkey_made_on, host.deviceName.current.value).take(DeviceName.MaxLength).trimEnd()
}

/** Google compare solo se serve: collegato, o collegabile da questa versione. */
internal val HubPage.showsGoogle: Boolean get() = state.methods.google || controller.googleEnabled

/** Google può essere usato per rientrare solo se è sia collegato sull'account sia abilitato in questa build. */
internal val HubPage.canSignInWithGoogle: Boolean get() = state.methods.google && controller.googleEnabled

@Composable
internal fun GoogleRow(page: HubPage) {
    val linked = page.state.methods.google
    AccountRow(
        AccountGlyph.Link, stringResource(R.string.hub_google),
        stringResource(if (linked) R.string.acct_google_linked_text else R.string.acct_google_about),
        chip = if (linked) AccountChip(stringResource(R.string.acct_chip_linked), FluidTone.Success) else null,
    ) { page.open(Routes.AccountGoogle) }
}

/** Il secondo passo, finché non è fatto o rifiutato: chi lo rimanda, o ha aspettato le 24 ore, lo ritrova qui. */
internal fun LazyListScope.keyChange(page: HubPage) {
    if (page.state.keyChangeDue && page.canRotate) item(key = "key-change") {
        AccountStatusCard(
            AccountGlyph.Keys, stringResource(R.string.acct_key_next_title), keyChangeText(page.state), hue = AccountHue.Amber,
            modifier = Modifier.testTag("key-change"),
            actions = listOfNotNull(
                AccountAction(stringResource(R.string.acct_key_next_first)) { page.open(Routes.AccountLost) },
                if (page.state.keyBetterFrom != null) null else AccountAction(stringResource(R.string.acct_key_next_yes), FluidButtonStyle.Tinted, !page.state.busy) { page.changeKey() },
                if (page.state.keyChangeLost) null else AccountAction(stringResource(R.string.acct_key_next_no), FluidButtonStyle.Plain, !page.state.busy, page.controller::keyChangeSettled),
            ),
        )
    }
}

/** Offerto anche appena il primo passo è riuscito: nessuno deve ricordarselo. Chiuso senza scegliere, resta la scheda. */
@Composable
internal fun ChangeKeyAlert(page: HubPage, dismiss: () -> Unit) = FluidAlert(
    title = stringResource(R.string.acct_key_next_title),
    message = keyChangeText(page.state),
    onDismissRequest = dismiss,
    actions = listOfNotNull(
        FluidAlertAction(stringResource(R.string.acct_key_next_first), {
            dismiss()
            page.open(Routes.AccountLost)
        }, FluidAlertAction.Emphasis.Preferred),
        // Con qualcosa che aspetta, il tasto diretto salterebbe l'avviso: si passa dai passi.
        if (page.state.keyBetterFrom != null) null else FluidAlertAction(stringResource(R.string.acct_key_next_yes), {
            dismiss()
            page.changeKey()
        }),
        if (page.state.keyChangeLost) null else FluidAlertAction(stringResource(R.string.acct_key_next_no), {
            dismiss()
            page.controller.keyChangeSettled()
        }),
    ),
)

internal val HubPage.canRotate: Boolean get() = signedIn?.kind == SessionKind.FULL && state.hasCustody && !state.needsDoor

internal fun HubPage.changeKey() = action {
    done(if (rotateLost(credentials)) R.string.acct_done_key_code_dropped else R.string.hub_event_keys_rotate)
}

/**
 * Uscire toglie l'account anche alle altre app Pampa di qui. Senza un codice di recupero lo si dice prima, col modo di rimediare.
 * Chi è entrato col codice l'ha già consumato: uscendo può perdere l'account, e il rimedio è la passkey.
 */
@Composable
internal fun SignOutAlert(page: HubPage, dismiss: () -> Unit) {
    val exposed = page.state.hasCustody && page.state.profile != null && !page.state.hasRecovery
    val toSave = page.state.hasPendingCode || page.state.activeRecoveryCode != null
    val deletingRecovering = page.deleting && page.recovering && !page.state.deletionStarted
    // In eliminazione le pagine di sicurezza (passkey e codice) sono chiuse, e proporle porterebbe a un vicolo cieco.
    val calm = page.state.deletionStarted || page.deleting && !page.recovering
    val risky = !calm && (deletingRecovering || page.recovering || exposed || toSave)
    // Qui non si sa che cosa la persona ha per rientrare: si dicono tutte le strade.
    val unreadable = page.session is HostSession.Unreadable
    FluidAlert(
        title = stringResource(R.string.hub_signout),
        modifier = Modifier.testTag("signout-alert"),
        message = stringResource(
            when {
                unreadable -> R.string.acct_unreadable_signout
                page.state.deletionStarted -> if (page.state.sessionEnded) R.string.acct_gone_text else R.string.acct_signout_delete_started
                calm -> R.string.acct_signout_deleting
                deletingRecovering -> R.string.acct_signout_deleting_recovering
                page.recovering -> if (page.canSignInWithGoogle) R.string.acct_signout_recovering_google else R.string.acct_signout_recovering
                toSave -> R.string.acct_signout_code_to_save
                exposed -> R.string.acct_signout_no_code
                else -> R.string.hub_signout_detail
            },
        ),
        onDismissRequest = dismiss,
        actions = buildList {
            if (risky) add(FluidAlertAction(
                stringResource(
                    when {
                        deletingRecovering -> R.string.hub_restore_account
                        page.recovering -> R.string.hub_add_passkey
                        toSave -> R.string.acct_signout_show_code
                        else -> R.string.acct_signout_create_code
                    },
                ),
                {
                    dismiss()
                    if (deletingRecovering) {
                        page.action {
                            cancelDeletion(page.credentials)
                            done(R.string.acct_done_deletion_off)
                        }
                    } else {
                        page.open(if (page.recovering) Routes.AccountMethods else Routes.AccountRecoveryCode)
                    }
                }, FluidAlertAction.Emphasis.Preferred,
            ))
            else add(FluidAlertAction(stringResource(R.string.hub_cancel), dismiss))
            add(FluidAlertAction(stringResource(if (risky || unreadable) R.string.acct_signout_anyway else R.string.acct_signout_confirm), {
                dismiss()
                page.run({ signOut() }) { page.back() }
            }, if (risky || unreadable) FluidAlertAction.Emphasis.Destructive else FluidAlertAction.Emphasis.Preferred))
            if (risky) add(FluidAlertAction(stringResource(R.string.hub_cancel), dismiss))
        },
    )
}

/** Aggiorna `deletionStarted` allo scadere di `deleteAfter` basandosi sull'ora del server, senza attendere il 409. */
@Composable
internal fun ObserveDeletionDeadline(host: StoreAccountHost, state: StoreAccountState) {
    val deleteAfter = state.deleteAfter
    if (state.deleting && !state.deletionStarted && deleteAfter != null) {
        LaunchedEffect(host, deleteAfter) {
            while (!host.controller.refreshDeletionDeadline()) {
                val wait = (deleteAfter - host.client.serverNow()).coerceAtLeast(1_000L)
                delay(wait.coerceAtMost(60_000L))
            }
        }
    }
}

/** Il passaggio col QR, detto dal lato di chi guarda: dare i dati, o riceverli. */
@Composable
internal fun TransferRow(page: HubPage) {
    val give = page.state.hasCustody && !page.state.needsDoor
    AccountRow(
        AccountGlyph.Qr, stringResource(if (give) R.string.acct_transfer_title else R.string.acct_transfer_title_here),
        stringResource(if (give) R.string.acct_transfer_about else R.string.acct_transfer_about_here),
    ) { page.open(Routes.AccountQrTransfer) }
}

/** Il posto del contenuto finché il server non ha risposto: della stessa forma, così la pagina non salta. */
@Composable
internal fun AccountLoading() = FluidListGroup(glass = true) { repeat(3) { FluidSkeletonRow(variant = it) } }

/** Le azioni che aspettano le 24 ore: che cosa succederà, quando, e il modo di fermarla. */
internal fun LazyListScope.pendingActions(page: HubPage, mine: Boolean = false) {
    val full = page.signedIn?.kind == SessionKind.FULL
    for (wait in page.state.waits) item(key = "pending-${wait.id}") {
        WaitCard(
            wait, full,
            if (full) AccountAction(stringResource(R.string.hub_cancel_pending), FluidButtonStyle.Tinted, !page.state.busy) {
                page.action {
                    cancelPending(wait, page.credentials)
                    done(R.string.acct_done_canceled)
                }
            } else null,
            mine = mine,
        )
    }
}

@Composable
internal fun hubDate(millis: Long): String {
    val locale = LocalLocale.current.platformLocale
    return remember(millis, locale) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(millis)) }
}

@Composable
internal fun hubDay(epochDay: Long): String {
    val locale = LocalLocale.current.platformLocale
    return remember(epochDay, locale) {
        DateFormat.getDateInstance(DateFormat.MEDIUM, locale).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(epochDay * 86_400_000L))
    }
}

@Composable
internal fun SignedInRequired(page: HubPage, @StringRes title: Int) {
    HubScreen(title, page.back, page.message()) {
        item {
            AccountStatusCard(
                AccountGlyph.Profile, stringResource(R.string.acct_signed_out_title), stringResource(R.string.hub_signin_required),
                actions = listOf(AccountAction(stringResource(R.string.hub_signin)) { page.open(Routes.AccountSignIn) }),
            )
        }
    }
}

/** Entrati col codice di recupero: il server apre quasi tutto solo quando c'è di nuovo un modo per entrare. */
internal val HubPage.recovering: Boolean get() = signedIn?.kind == SessionKind.RECOVERY

internal val HubPage.deleting: Boolean get() = signedIn != null && state.deleting

/** Le pagine che il server adesso rifiuterebbe. */
internal val HubPage.closed: Boolean get() = recovering || deleting

/**
 * Lo può fare anche chi è entrato col codice di recupero: viene prima della passkey, che durante l'eliminazione è chiusa. Nessun
 * tasto quando il server ha già cominciato a cancellare.
 */
@Composable
internal fun HubPage.cancelDeletion(): List<AccountAction> = if (state.deletionStarted) emptyList() else listOf(
    AccountAction(stringResource(R.string.hub_restore_account), enabled = !state.busy) {
        action {
            cancelDeletion(credentials)
            done(R.string.acct_done_deletion_off)
        }
    },
)

/** Al posto di una pagina che il server non aprirebbe: senza, direbbe che l'account non risponde. */
@Composable
internal fun ClosedPage(page: HubPage, @StringRes title: Int) {
    HubScreen(title, page.back, page.message()) {
        item {
            if (page.deleting) AccountStatusCard(
                AccountGlyph.Delete, stringResource(R.string.acct_deleting_title),
                if (page.state.deletionStarted) stringResource(R.string.acct_delete_started)
                else page.state.deleteAfter?.let { stringResource(R.string.acct_deleting_page_on, hubDate(it)) } ?: stringResource(R.string.acct_deleting_page),
                modifier = Modifier.testTag("deleting-first"),
                actions = page.cancelDeletion(),
            ) else AccountStatusCard(
                AccountGlyph.Passkey, stringResource(R.string.acct_recovering_title), stringResource(R.string.acct_recovering_page), hue = AccountHue.Amber,
                modifier = Modifier.testTag("recovery-first"),
                actions = listOf(AccountAction(stringResource(R.string.acct_add_way)) { page.open(Routes.AccountMethods) }),
            )
        }
    }
}

/** L'aspetto dello Store. Con l'account acceso si tiene uguale sugli altri dispositivi; senza, vale qui. */
@Composable
internal fun AppearancePage(
    state: StoreUiState,
    back: () -> Unit,
    message: HubNote?,
    onRefresh: (() -> Unit)?,
    onAppearanceChange: (EngineSettings) -> Unit,
    onGlassPreferenceChange: (Float) -> Unit,
    onGlassMotionLightChange: (Boolean) -> Unit,
) {
    val preferences = state.preferences
    val selectableAccents = preferences.selectableAccents()
    HubScreen(R.string.acct_appearance_title, back, message, onRefresh) {
        // Tema, accento, aptica, cursore del vetro e luce in movimento: la sezione è dell'engine (la stessa di ogni app
        // Pampa). Nebula 76 è il marchio: il selettore offre gli altri.
        fluidAppearanceSection(
            settings = preferences.toEngineSettings(),
            onSettingsChange = onAppearanceChange,
            brand = PampaBrand,
            // Il titolo ce l'ha già la pagina.
            title = null,
            presets = selectableAccents,
            glass = true,
            glassPreference = preferences.glassPreference.sanitizedGlassPreference() ?: FluidGlassPreference.Default,
            onGlassPreferenceChange = onGlassPreferenceChange,
            glassMotionLight = preferences.glassMotionLight,
            onGlassMotionLightChange = onGlassMotionLightChange,
        )
    }
}

internal class HubRows(val data: JsonObject?, val failed: Boolean, val standing: StandingWords? = null, val open: (String) -> Unit = {}, val reload: () -> Unit)

@Composable
internal fun rememberHubRows(page: HubPage, path: String): HubRows {
    val device = page.signedIn?.deviceId
    var data by remember(device, path) { mutableStateOf<JsonObject?>(null) }
    var failed by remember(device, path) { mutableStateOf(false) }
    var version by remember(device, path) { mutableIntStateOf(0) }
    LaunchedEffect(device, path, version) {
        if (device == null) return@LaunchedEffect
        failed = false
        try {
            data = withContext(Dispatchers.IO) { page.controller.rowData(path) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    // Se la sessione è finita non è colpa della rete, e riprovare non serve: si dice quello.
    val ended = if (page.state.sessionEnded) standingWords(page.state.standing(SessionKind.FULL)) else null
    return HubRows(data, failed, ended, page.open) { version++ }
}

/** Il guasto di un elenco sta nella sua scheda ([failedRows]): qui resta solo quello che ha da dire un'azione. */
@Composable
internal fun HubRows.message(page: HubPage): HubNote? = page.message()?.takeUnless { failed && page.state.notice == R.string.hub_offline }

/** L'elenco non è arrivato: al suo posto la ragione e «Riprova», non una pagina vuota. */
internal fun LazyListScope.failedRows(rows: HubRows) {
    if (rows.failed) item(key = "failed") {
        val ended = rows.standing
        if (ended == null) AccountOfflineCard(stringResource(R.string.acct_offline_list), busy = false, retry = rows.reload)
        else AccountStatusCard(
            ended.glyph, stringResource(ended.title), stringResource(ended.text), hue = ended.hue,
            actions = listOf(AccountAction(stringResource(ended.action)) { rows.open(ended.route) }),
        )
    }
}

internal fun pathId(id: String) = StoreAccountApi.segment(id)
