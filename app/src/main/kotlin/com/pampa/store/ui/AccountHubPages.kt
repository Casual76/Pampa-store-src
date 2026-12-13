package com.pampa.store.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pampa.store.R
import com.pampa.store.account.AccountCredentials
import com.pampa.store.account.AndroidAccountCredentials
import com.pampa.store.account.StoreAccountApi
import com.pampa.store.account.StoreAccountController
import com.pampa.store.account.StoreAccountHost
import com.pampa.store.account.StoreAccountState
import com.pampa.store.account.flag
import com.pampa.store.account.obj
import com.pampa.store.account.text
import com.pampa.store.data.StoreUiState
import com.pampa.store.viewmodel.StoreViewModel
import dev.antigravity.fluidengine.account.AccountProfile
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccountClient
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.account.ui.PampaAccountAvatar
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.security.FluidAppLockSettingsGroup
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidCheckbox
import dev.antigravity.fluidengine.ui.fluid.FluidGlassPreference
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSecureWindowHold
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.fluidAppearanceSection
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Key
import dev.antigravity.fluidengine.ui.fluid.icons.Link
import dev.antigravity.fluidengine.ui.fluid.icons.Lock
import dev.antigravity.fluidengine.ui.fluid.icons.Person
import dev.antigravity.fluidengine.ui.fluid.icons.QrCode
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import java.text.DateFormat
import java.util.Date
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun HostSession.asAccountState(state: StoreAccountState): AccountState = when (this) {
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
) {
    val controller = host.controller
    val credentials: AccountCredentials = AndroidAccountCredentials(activity, lock)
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
) {
    val activity = LocalContext.current.hubActivity() ?: return
    val session by host.session.state.collectAsStateWithLifecycle()
    val state by host.controller.state.collectAsStateWithLifecycle()
    val page = HubPage(host, session, state, activity, lock, rememberCoroutineScope(), open, back)

    LaunchedEffect(route) { host.controller.clearNotice() }
    when (route) {
        Routes.AccountSignIn -> SignInPage(page)
        Routes.AccountGoogle -> GooglePage(page)
        Routes.AccountProfile -> ProfilePage(page)
        Routes.AccountSecurity -> SecurityPage(page)
        Routes.AccountDevices -> DevicesPage(page)
        Routes.AccountMethods -> MethodsPage(page)
        Routes.AccountPlaces -> PlacesPage(page)
        Routes.AccountPlaceAccess -> PlaceAccessPage(page)
        Routes.AccountAppearance -> AppearancePage(page, storeState, onAppearanceChange, onGlassPreferenceChange, onGlassMotionLightChange)
        Routes.AccountBackup -> BackupPage(page, storeState, onRestoreApps)
        Routes.AccountActivity -> ActivityPage(page)
        Routes.AccountApps -> ConnectedAppsPage(page)
        Routes.AccountRecoveryCode -> RecoveryCodePage(page)
        Routes.AccountQrTransfer -> TransferPage(page)
        Routes.AccountPeople -> PeoplePage(page)
        Routes.AccountPeopleAdd -> PeoplePage(page, startAdding = true)
        Routes.AccountChat -> ChatHubPage(page)
        Routes.AccountPersonDetail -> PersonDetailPage(page, argument.orEmpty())
    }
}

@Composable
internal fun HubScreen(
    @StringRes title: Int,
    back: () -> Unit,
    message: String? = null,
    onRefresh: (() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val refresh = stringResource(R.string.action_refresh_catalog)
    FluidScreen(
        title = stringResource(title),
        onBack = back,
        toolbar = {
            if (onRefresh != null) button("account-refresh", FluidIcons.Refresh, refresh, onClick = onRefresh)
        },
    ) {
        if (message != null) item { FluidSectionFootnote(message) }
        content()
    }
}

@Composable
internal fun HubPage.message(): String? = state.notice?.let { stringResource(it) } ?: state.credentialNotice
    ?: if (state.busy) stringResource(R.string.hub_working) else null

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
    limit: Int = 80,
    secret: Boolean = false,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    changed: (String) -> Unit,
) {
    val labelText = stringResource(label)
    FluidTextField(
        value = text,
        onValueChange = { changed(it.take(limit)) },
        label = labelText,
        placeholder = labelText,
        glass = true,
        secret = secret,
        keyboardOptions = keyboardOptions,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun HubConfirm(
    @StringRes title: Int,
    @StringRes description: Int,
    dismiss: () -> Unit,
    @StringRes confirm: Int = R.string.hub_confirm,
    destructive: Boolean = false,
    accept: () -> Unit,
) = FluidAlert(
    title = stringResource(title),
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
    accept: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    FluidAlert(
        title = stringResource(title),
        onDismissRequest = dismiss,
        actions = listOf(
            FluidAlertAction(stringResource(R.string.hub_cancel), dismiss),
            FluidAlertAction(stringResource(confirm), {
                dismiss()
                accept(value.trim())
            }, enabled = value.isNotBlank()),
        ),
        content = { HubField(value, field) { value = it } },
    )
}

@Composable
internal fun SignInPage(page: HubPage) {
    var register by rememberSaveable { mutableStateOf(false) }
    var recovery by rememberSaveable { mutableStateOf(false) }
    FluidSecureWindowHold(active = recovery && page.signedIn == null, blockScreenshots = true)
    var code by remember { mutableStateOf("") }

    HubScreen(R.string.hub_signin, page.back, page.message()) {
        item {
            FluidListGroup(glass = true) {
                if (page.signedIn != null) {
                    HubRow(R.string.hub_profile, icon = FluidIcons.Person) { page.open(Routes.AccountProfile) }
                } else {
                    HubRow(R.string.hub_signin_passkey, icon = FluidIcons.Key, enabled = !page.state.busy) {
                        page.run({ login(page.credentials) }) {
                            val s = page.controller.state.value
                            if (s.activeRecoveryCode != null || s.hasPendingCode) page.open(Routes.AccountRecoveryCode) else page.back()
                        }
                    }
                    FluidListDivider()
                    HubRow(R.string.hub_register, icon = FluidIcons.Person, enabled = !page.state.busy) { register = true }
                    FluidListDivider()
                    HubRow(
                        R.string.hub_continue_google,
                        subtitle = if (!page.controller.googleEnabled) stringResource(R.string.hub_google_disabled) else null,
                        icon = FluidIcons.Link,
                        enabled = page.controller.googleEnabled,
                    ) { page.open(Routes.AccountGoogle) }
                    FluidListDivider()
                    HubRow(R.string.hub_signin_recovery, icon = FluidIcons.Lock, enabled = !page.state.busy) { recovery = !recovery }
                }
            }
        }
        if (recovery && page.signedIn == null) {
            item { HubField(code, R.string.hub_recovery_code, limit = 80, secret = true) { code = it } }
            item {
                FluidListGroup(glass = true) {
                    HubRow(R.string.hub_signin, enabled = code.isNotBlank() && !page.state.busy) {
                        val input = code
                        code = ""
                        page.run({ recoveryLogin(input) }) { page.open(Routes.AccountMethods) }
                    }
                }
            }
        }
        if (page.signedIn != null && page.state.encryptionOffer) {
            item { FluidListGroup(glass = true) { HubRow(R.string.hub_start_encryption) { page.open(Routes.AccountRecoveryCode) } } }
        }
    }

    if (register) {
        var name by rememberSaveable { mutableStateOf("") }
        var age by rememberSaveable { mutableStateOf(false) }
        FluidAlert(
            title = stringResource(R.string.hub_register),
            onDismissRequest = { register = false },
            actions = listOf(
                FluidAlertAction(stringResource(R.string.hub_cancel), { register = false }),
                FluidAlertAction(stringResource(R.string.hub_create_passkey), {
                    register = false
                    page.run({ register(name, age, page.credentials) }) {
                        val s = page.controller.state.value
                        if (s.activeRecoveryCode != null || s.hasPendingCode || s.encryptionOffer) {
                            page.open(Routes.AccountRecoveryCode)
                        } else {
                            page.back()
                        }
                    }
                }, enabled = name.isNotBlank() && age),
            ),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HubField(name, R.string.hub_display_name) { name = it }
                    FluidCheckbox(checked = age, onCheckedChange = { age = it }, label = stringResource(R.string.hub_age_confirm))
                }
            },
        )
    }
}

@Composable
private fun GooglePage(page: HubPage) {
    val linked = page.state.profile?.obj("methods")?.flag("google") == true
    var unlink by rememberSaveable { mutableStateOf(false) }
    HubScreen(R.string.hub_google, page.back, page.message(), onRefresh = { page.action { refreshProfile() } }) {
        item {
            FluidListGroup(glass = true) {
                when {
                    !page.controller.googleEnabled && !linked -> HubRow(R.string.hub_continue_google, subtitle = stringResource(R.string.hub_google_disabled))
                    page.signedIn == null -> HubRow(R.string.hub_continue_google, enabled = !page.state.busy) {
                        page.run({ googleLogin(page.credentials) }) {
                            val s = page.controller.state.value
                            if (s.activeRecoveryCode != null || s.hasPendingCode) {
                                page.open(Routes.AccountRecoveryCode)
                            } else {
                                page.open(Routes.AccountProfile)
                            }
                        }
                    }
                    linked -> HubRow(R.string.hub_unlink_google, enabled = !page.state.busy) { unlink = true }
                    else -> HubRow(R.string.hub_link_google, enabled = !page.state.busy) {
                        page.run({ linkGoogle(page.credentials) }) {
                            val s = page.controller.state.value
                            if (s.activeRecoveryCode != null || s.hasPendingCode) page.open(Routes.AccountRecoveryCode)
                        }
                    }
                }
            }
        }
    }
    if (unlink) HubConfirm(R.string.hub_unlink_google, R.string.hub_unlink_google_detail, { unlink = false }, destructive = true) {
        page.action {
            change("DELETE", "/v1/google/link", page.credentials, strong = true)
            refreshProfile()
        }
    }
}

@Composable
private fun ProfilePage(page: HubPage) {
    val account = page.session.asAccountState(page.state) as? AccountState.SignedIn
    var edit by rememberSaveable { mutableStateOf(false) }
    var delete by rememberSaveable { mutableStateOf(false) }
    var forceDelete by rememberSaveable { mutableStateOf(false) }
    var signOut by rememberSaveable { mutableStateOf(false) }
    val deleting = page.state.profile?.text("status") == "deleting"
    HubScreen(R.string.hub_profile, page.back, page.message(), { page.action { refreshProfile() } }) {
        item {
            FluidListGroup(glass = true) {
                if (account == null) {
                    HubRow(R.string.hub_signin) { page.open(Routes.AccountSignIn) }
                } else {
                    FluidListRow(
                        title = account.profile.displayName.ifBlank { stringResource(R.string.account_hero_eyebrow) },
                        subtitle = stringResource(if (deleting) R.string.hub_account_deleting else R.string.hub_display_name),
                        leading = { PampaAccountAvatar(account) },
                        onClick = if (deleting || page.signedIn?.kind == SessionKind.RECOVERY) null else ({ edit = true }),
                    )
                    FluidListDivider()
                    if (deleting) {
                        page.ActionRow(R.string.hub_restore_account) {
                            change("POST", "/v1/account/restore", page.credentials, strong = true)
                            refreshProfile()
                        }
                    } else {
                        HubRow(R.string.hub_security, icon = FluidIcons.Lock) { page.open(Routes.AccountSecurity) }
                        if (page.signedIn?.kind == SessionKind.FULL) {
                            FluidListDivider()
                            HubRow(R.string.hub_delete_account, enabled = !page.state.busy) { delete = true }
                        }
                    }
                    FluidListDivider()
                    HubRow(R.string.hub_signout, enabled = !page.state.busy) { signOut = true }
                }
            }
        }
        pendingActions(page)
    }

    if (edit) HubEditText(R.string.hub_edit_profile, R.string.hub_display_name, account?.profile?.displayName.orEmpty(), { edit = false }) { name ->
        page.action {
            updateDisplayName(name, page.credentials)
        }
    }
    if (delete) HubConfirm(R.string.hub_delete_account, R.string.hub_delete_account_detail, { delete = false }, destructive = true) {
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
    if (signOut) HubConfirm(R.string.hub_signout, R.string.hub_signout_detail, { signOut = false }) {
        page.run({ signOut() }) { page.back() }
    }
}

@Composable
internal fun SecurityPage(page: HubPage) {
    var openRecovery by rememberSaveable { mutableStateOf(false) }
    FluidSecureWindowHold(active = openRecovery, blockScreenshots = true)
    var recovery by remember { mutableStateOf("") }
    var rotate by rememberSaveable { mutableStateOf(false) }
    var reset by rememberSaveable { mutableIntStateOf(0) }
    var forceReset by rememberSaveable { mutableStateOf(false) }

    HubScreen(R.string.hub_security, page.back, page.message(), { page.action { refreshProfile() } }) {
        if (page.state.tampered) item { FluidSectionFootnote(stringResource(R.string.hub_custody_tampered)) }
        if (page.state.needsDoor) item { FluidSectionFootnote(stringResource(R.string.hub_custody_behind)) }
        if (page.signedIn != null) {
            item {
                FluidListGroup(glass = true) {
                    HubRow(R.string.hub_methods, icon = FluidIcons.Key) { page.open(Routes.AccountMethods) }
                    FluidListDivider()
                    HubRow(
                        when {
                            page.state.hasPendingCode || page.state.activeRecoveryCode != null -> R.string.hub_show_pending_code
                            page.state.encryptionOffer -> R.string.hub_start_encryption
                            else -> R.string.hub_recovery_code
                        },
                        icon = FluidIcons.Lock,
                        enabled = page.signedIn.kind == SessionKind.FULL && !page.state.needsDoor,
                    ) { page.open(Routes.AccountRecoveryCode) }
                    FluidListDivider()
                    HubRow(R.string.hub_transfer, icon = FluidIcons.QrCode) { page.open(Routes.AccountQrTransfer) }
                    if (page.state.needsDoor) {
                        FluidListDivider()
                        page.ActionRow(R.string.hub_reopen_passkey) { openWithPasskey(page.credentials) }
                        FluidListDivider()
                        HubRow(R.string.hub_reopen_recovery, enabled = !page.state.busy) { openRecovery = !openRecovery }
                    }
                    if (page.signedIn.kind == SessionKind.FULL) {
                        if (page.state.hasCustody && !page.state.needsDoor) {
                            FluidListDivider()
                            HubRow(R.string.hub_rotate_lost, enabled = !page.state.busy) { rotate = true }
                        } else if (page.state.needsDoor) {
                            FluidListDivider()
                            HubRow(R.string.hub_reset, enabled = !page.state.busy) { reset = 1 }
                        }
                    }
                }
            }
            if (openRecovery) {
                item { HubField(recovery, R.string.hub_recovery_code, secret = true) { recovery = it } }
                item {
                    FluidListGroup(glass = true) {
                        HubRow(R.string.hub_open_encryption, enabled = recovery.isNotBlank() && !page.state.busy) {
                            val code = recovery
                            recovery = ""
                            page.run({ openWithRecovery(code, page.credentials) }) { openRecovery = false }
                        }
                    }
                }
            }
            pendingActions(page)
        } else {
            item { FluidListGroup(glass = true) { HubRow(R.string.hub_signin) { page.open(Routes.AccountSignIn) } } }
        }
        page.lock?.let { lock -> item { FluidAppLockSettingsGroup(lock = lock) } }
    }

    if (rotate) HubConfirm(R.string.hub_rotate_lost, R.string.hub_rotate_detail, { rotate = false }, destructive = true) {
        page.action { rotateLost(page.credentials) }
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

internal fun LazyListScope.pendingActions(page: HubPage) {
    for (wait in page.state.pending) item(key = "pending-${wait.id}") {
        FluidListGroup(glass = true) {
            page.ActionRow(R.string.hub_cancel_pending, stringResource(R.string.hub_waiting, hubDate(wait.executeAt))) {
                cancelPending(wait, page.credentials)
            }
        }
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
            FluidListGroup(glass = true) {
                HubRow(R.string.hub_signin, subtitle = stringResource(R.string.hub_signin_required)) { page.open(Routes.AccountSignIn) }
            }
        }
    }
}

@Composable
private fun AppearancePage(
    page: HubPage,
    state: StoreUiState,
    onAppearanceChange: (EngineSettings) -> Unit,
    onGlassPreferenceChange: (Float) -> Unit,
    onGlassMotionLightChange: (Boolean) -> Unit,
) {
    val preferences = state.preferences
    val selectableAccents = preferences.selectableAccents()
    HubScreen(R.string.hub_appearance, page.back, page.message(), { page.action { page.host.appearance.synchronize() } }) {
        fluidAppearanceSection(
            settings = preferences.toEngineSettings(),
            onSettingsChange = onAppearanceChange,
            brand = PampaBrand,
            presets = selectableAccents,
            glass = true,
            glassPreference = preferences.glassPreference.sanitizedGlassPreference() ?: FluidGlassPreference.Default,
            onGlassPreferenceChange = onGlassPreferenceChange,
            glassMotionLight = preferences.glassMotionLight,
            onGlassMotionLightChange = onGlassMotionLightChange,
        )
    }
}

internal class HubRows(val data: JsonObject?, val failed: Boolean, val reload: () -> Unit)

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
    return HubRows(data, failed) { version++ }
}

@Composable
internal fun HubRows.message(page: HubPage): String? =
    page.message() ?: if (failed) stringResource(R.string.hub_operation_failed) else null

internal fun jsonName(key: String, name: String) = buildJsonObject { put(key, name) }

internal fun pathId(id: String) = StoreAccountApi.segment(id)
