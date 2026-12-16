package com.pampa.store.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.pampa.store.R
import com.pampa.store.watch.adb.*
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidIndeterminateBar
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.FluidTextFieldErrorStyle
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.theme.FluidListGroup

@Composable
internal fun WatchInstallScreen(
    state: AdbState,
    candidates: List<WatchAdbFound>,
    onBegin: () -> Unit,
    onPair: (WatchAddress, String) -> Unit,
    onPort: (Int) -> Unit,
    onConfirm: (Boolean) -> Unit,
    onCancel: () -> Unit,
    onBack: () -> Unit,
) {
    if (Build.VERSION.SDK_INT < 31) {
        FluidScreen(title = stringResource(R.string.watch_title), onBack = onBack) {
            item { Text(stringResource(R.string.watch_phone_sdk)) }
        }
        return
    }
    val step = state.step
    val list = rememberLazyListState()
    val cancel = stringResource(R.string.action_cancel)
    val active = step != Step.Idle && step != Step.Done && step != Step.Cancelled && step != Step.Failed
    LaunchedEffect(step, state.error) { list.scrollToItem(0) }
    // Lo stato dei campi non entra né nel Bundle né nei dati dell'installazione.
    var address by remember(state) { mutableStateOf<String?>(null) }
    var code by remember(state) { mutableStateOf("") }
    var port by remember(state) { mutableStateOf("") }
    var consent by remember(state) { mutableStateOf(false) }
    var addressError by remember(state) { mutableStateOf(false) }
    var codeError by remember(state) { mutableStateOf(state.error == WatchAdbFailure.WrongCode) }
    var portError by remember(state) { mutableStateOf(false) }
    val detected = candidates.mapNotNull {
        WatchAddress(it.pairingHost ?: return@mapNotNull null, it.pairingPort ?: return@mapNotNull null)
    }.distinct().singleOrNull()
    val displayed = address ?: detected?.toString().orEmpty()

    FluidScreen(
        title = stringResource(R.string.watch_title), onBack = onBack, listState = list,
        modifier = Modifier.imePadding(),
        toolbar = {
            if (active) button("watch-stop", FluidIcons.Close, cancel, onClick = onCancel)
        },
    ) {
        item("status") {
            Text(
                stringResource(state.statusText()),
                Modifier.testTag("watch-status").semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleMedium,
                color = if (step == Step.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        }
        if (state.closeWarning) item { Text(stringResource(R.string.watch_close_warning)) }
        state.debugDisabled?.let { disabled ->
            item { Text(stringResource(if (disabled) R.string.watch_debug_off else R.string.watch_debug)) }
        }
        when (step) {
            Step.Idle, Step.Cancelled, Step.Failed -> {
                if (step != Step.Idle) item { Text(stringResource(R.string.watch_cleanup)) }
                item { Text(stringResource(R.string.watch_network)) }
                item {
                    FluidButton(stringResource(if (step == Step.Idle) R.string.watch_prepare else R.string.watch_retry),
                        onBegin, fillWidth = true)
                }
            }
            Step.Ready -> {
                item { GuideTitle(R.string.watch_galaxy) }
                item { Text(stringResource(R.string.watch_galaxy_steps)) }
                item { GuideTitle(R.string.watch_pixel) }
                item { Text(stringResource(R.string.watch_pixel_steps)) }
                item { Text(stringResource(R.string.watch_enable)) }
                item { Text(stringResource(R.string.watch_warning), style = MaterialTheme.typography.titleMedium) }
                item("pair") {
                    val ipFocus = remember { FocusRequester() }
                    val codeFocus = remember { FocusRequester() }
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        WatchField("watch-address", R.string.watch_address, displayed, ipFocus,
                            if (addressError) R.string.watch_address_error else null,
                            hint = R.string.watch_address_hint, type = KeyboardType.Ascii,
                        ) {
                            address = it.take(96)
                            addressError = false
                        }
                        WatchField("watch-code", R.string.watch_code, code, codeFocus,
                            if (codeError) R.string.watch_code_error else null, type = KeyboardType.NumberPassword,
                        ) {
                            code = it.take(7)
                            codeError = false
                            if (address == null && detected != null) address = displayed
                        }
                        FluidButton(stringResource(R.string.watch_pair), {
                            val parsed = WatchAdbRules.parseAddress(displayed)
                            addressError = parsed == null
                            codeError = !WatchAdbRules.isPairingCode(code)
                            when {
                                parsed == null -> ipFocus.requestFocus()
                                codeError -> codeFocus.requestFocus()
                                else -> {
                                    onPair(parsed, code)
                                    code = ""
                                }
                            }
                        }, Modifier.testTag("watch-pair"), fillWidth = true)
                    }
                }
            }
            Step.Port -> {
                item { Text(stringResource(R.string.watch_port_hint, "\u2066${state.host}\u2069")) }
                item("port") {
                    val focus = remember { FocusRequester() }
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        WatchField("watch-port", R.string.watch_port, port, focus,
                            if (portError) R.string.watch_port_error else null,
                        ) {
                            port = it.take(6)
                            portError = false
                        }
                        FluidButton(stringResource(R.string.watch_retry), {
                            val value = WatchAdbRules.port(port)
                            if (value == null || value == state.pairingPort) {
                                portError = true
                                focus.requestFocus()
                            } else onPort(value)
                        }, fillWidth = true)
                    }
                }
            }
            Step.Confirm -> {
                item { Text(stringResource(R.string.watch_identity, "\u2066${state.model.orEmpty()}\u2069", "\u2066${state.host}\u2069")) }
                item { Text(stringResource(R.string.watch_permission)) }
                item {
                    FluidListGroup(glass = true) {
                        FluidToggleRow(
                            title = stringResource(R.string.watch_disable),
                            subtitle = stringResource(R.string.watch_consent),
                            checked = consent, onCheckedChange = { consent = it },
                            modifier = Modifier.testTag("watch-consent"),
                        )
                    }
                }
                item {
                    FluidButton(stringResource(R.string.watch_install), { onConfirm(consent) },
                        Modifier.testTag("watch-confirm"), fillWidth = true)
                }
            }
            Step.Done -> {
                item { Text(stringResource(R.string.watch_cleanup)) }
                item {
                    FluidButton(stringResource(R.string.watch_another), onBegin,
                        Modifier.testTag("watch-another"), style = FluidButtonStyle.Tinted, fillWidth = true)
                }
            }
            else -> item { FluidIndeterminateBar() }
        }
        if (active) item("cancel") {
            FluidButton(cancel, onCancel, Modifier.testTag("watch-cancel"), style = FluidButtonStyle.Tinted, fillWidth = true)
        }
    }
}

@Composable
private fun GuideTitle(id: Int) {
    Text(stringResource(id), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun WatchField(
    tag: String, label: Int, value: String, focus: FocusRequester, problem: Int?,
    hint: Int? = null, type: KeyboardType = KeyboardType.Number, change: (String) -> Unit,
) {
    val message = problem?.let { stringResource(it) }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        FluidTextField(
            value = value, onValueChange = change, label = stringResource(label),
            modifier = Modifier.fillMaxWidth().testTag(tag).focusRequester(focus).semantics {
                if (message != null) error(message)
            },
            keyboardOptions = KeyboardOptions(keyboardType = type),
            secret = type == KeyboardType.NumberPassword,
            isError = message != null, supportingText = message ?: hint?.let { stringResource(it) },
            errorStyle = FluidTextFieldErrorStyle.Pill,
        )
    }
}

private fun AdbState.statusText() = when (error) {
    WatchAdbFailure.WrongCode -> R.string.watch_wrong
    WatchAdbFailure.Network -> R.string.watch_unreachable
    WatchAdbFailure.Timeout -> R.string.watch_timeout
    WatchAdbFailure.NotFound -> R.string.watch_missing_port
    WatchAdbFailure.PairingFailed -> R.string.watch_pair_failed
    WatchAdbFailure.NoRelease -> R.string.watch_no_release
    WatchAdbFailure.Download -> R.string.watch_download
    WatchAdbFailure.InvalidApk -> R.string.watch_invalid
    WatchAdbFailure.SignatureConflict -> R.string.watch_signature
    WatchAdbFailure.Downgrade -> R.string.watch_downgrade
    WatchAdbFailure.UnknownInstaller -> R.string.watch_owner
    WatchAdbFailure.InstallFailed -> R.string.watch_failed
    WatchAdbFailure.Permission -> R.string.watch_denied
    WatchAdbFailure.Sdk -> R.string.watch_sdk
    WatchAdbFailure.NotWatch -> R.string.watch_not_watch
    WatchAdbFailure.Abi -> R.string.watch_abi
    WatchAdbFailure.Identity -> R.string.watch_mismatch
    WatchAdbFailure.AppOps -> R.string.watch_appops
    WatchAdbFailure.Launch -> R.string.watch_launch
    WatchAdbFailure.InputTimeout -> R.string.watch_input_timeout
    WatchAdbFailure.PhoneSdk -> R.string.watch_phone_sdk
    null -> when (step) {
        Step.Idle -> R.string.watch_intro
        Step.Preparing -> R.string.watch_preparing
        Step.Ready -> R.string.watch_ready
        Step.Pairing -> R.string.watch_pairing
        Step.Searching -> R.string.watch_searching
        Step.Port -> R.string.watch_missing_port
        Step.Connecting -> R.string.watch_connecting
        Step.Confirm -> R.string.watch_confirm
        Step.Installing -> R.string.watch_installing
        Step.Checking -> R.string.watch_checking
        Step.Authorizing -> R.string.watch_authorizing
        Step.Opening -> R.string.watch_opening
        Step.Disabling -> R.string.watch_disabling
        Step.Done -> R.string.watch_done
        Step.Failed -> R.string.watch_failed
        Step.Cancelled -> R.string.watch_cancelled
    }
}
