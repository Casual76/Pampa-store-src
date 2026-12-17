package com.pampa.store.wear

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Phase as WirePhase
import dev.antigravity.fluidengine.ui.fluid.FluidEngineLicenses
import dev.antigravity.fluidengine.wear.components.FluidWearList
import dev.antigravity.fluidengine.wear.components.FluidWearListScope
import dev.antigravity.fluidengine.wear.theme.FluidWearDimens
import java.text.DateFormat
import java.util.Date

private enum class Page { HOME, CATALOG, DETAIL, CONFIRM, NEWS, SETTINGS, CHANNEL, LICENSES }

@Composable
internal fun StoreContent(
    state: StoreState,
    operation: String?,
    opened: () -> Unit,
    request: (CatalogEntry) -> Unit,
    cancel: (String) -> Unit,
    automatic: (Boolean) -> Unit,
    channel: (String, ReleaseChannel?) -> Unit,
    confirm: (InstallSession) -> Unit,
    permission: () -> Unit,
    notifications: () -> Unit,
    dismiss: (String) -> Unit,
    alone: (Boolean) -> Unit = {},
) {
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    var selected by rememberSaveable { mutableStateOf("") }
    var origin by rememberSaveable { mutableStateOf(Page.HOME) }
    val session = state.sessions.singleOrNull { it.offer.packageName == selected }
    val entry = state.catalog?.apps?.find { it.packageName == selected }
    val installed = state.installed.find { it.packageName == selected }
    val apps = state.installed.map { it.packageName } + state.catalog?.apps.orEmpty().map { it.packageName }
    val context = LocalContext.current
    LaunchedEffect(operation, state.sessions) {
        val target = state.sessions.find { it.offer.operationId == operation } ?: return@LaunchedEffect
        selected = target.offer.packageName
        origin = Page.HOME
        page = if (target.needsAction()) Page.CONFIRM else Page.DETAIL
        opened()
    }
    fun back() {
        page = when (page) {
            Page.DETAIL, Page.CHANNEL -> origin
            Page.LICENSES -> Page.SETTINGS
            else -> Page.HOME
        }
    }
    fun detail(name: String) {
        origin = page
        selected = name
        page = Page.DETAIL
    }
    BackHandler(enabled = page != Page.HOME) { back() }
    if (page == Page.CONFIRM && session != null && session.needsAction()) {
        ConfirmationScreen(appName(selected), "${session.version} (${session.offer.versionCode})", session.kind,
            session.phase == Phase.RESUMABLE, { confirm(session) }, { cancel(session.offer.operationId) },
            notifications.takeUnless { state.notificationsAllowed }, permission.takeUnless { state.allowed })
        return
    }
    key(page, selected) {
        val title = when (page) {
            Page.HOME, Page.CONFIRM -> stringResource(R.string.mine)
            Page.CATALOG -> stringResource(R.string.catalog)
            Page.SETTINGS -> stringResource(R.string.settings)
            Page.LICENSES -> stringResource(R.string.licenses)
            Page.NEWS -> stringResource(R.string.news)
            Page.CHANNEL, Page.DETAIL -> appName(selected)
        }
        FluidWearList(title = null) {
            item { Heading(title) }
            val operations = page == Page.HOME || page == Page.DETAIL || page == Page.CONFIRM
            if (operations) {
                if (!state.allowed) {
                    item { Note(stringResource(R.string.grant_hint)) }
                    item { Action(stringResource(R.string.permissions), click = permission) }
                }
                state.request?.let { pending ->
                    val status = if (pending.own) R.string.waiting_wifi else R.string.waiting
                    item { Note(stringResource(R.string.app_version, appName(pending.packageName), stringResource(status))) }
                    item { CancelButton(pending.packageName) { cancel(pending.message.operationId) } }
                }
                state.transfer?.let { transfer ->
                    item {
                        val status = when (transfer.status.phase) {
                            WirePhase.ACCEPT -> stringResource(R.string.waiting)
                            WirePhase.RECEIVING -> stringResource(
                                if (transfer.own) R.string.downloading else R.string.receiving, (transfer.status.progress * 100).toInt())
                            WirePhase.VERIFYING -> stringResource(R.string.verifying)
                            else -> stringResource(R.string.installing)
                        }
                        Note(stringResource(R.string.app_version, appName(transfer.offer.packageName), status),
                            progress = transfer.status.progress.takeIf { transfer.status.phase == WirePhase.RECEIVING })
                    }
                    item { CancelButton(transfer.offer.packageName) { cancel(transfer.offer.operationId) } }
                }
            }
            // Una conferma in attesa si vede da ogni pagina: la notifica può non esserci, o essere già stata tolta.
            for (active in state.sessions.filter { it.phase.active && it.offer != state.transfer?.offer }) {
                if (!operations && !active.needsAction()) continue
                val name = active.offer.packageName
                item {
                    val label = stringResource(R.string.app_version, appName(name), active.version)
                    if (active.needsAction()) {
                        Action(label, stringResource(R.string.confirm_needed), primary = true) {
                            selected = name
                            page = Page.CONFIRM
                        }
                    } else Note("$label · ${stringResource(R.string.installing)}")
                }
                // Altrove la riga compare sotto il dito di chi sta facendo altro: «Annulla» sta nella pagina della conferma.
                if (operations) item { CancelButton(name) { cancel(active.offer.operationId) } }
            }
            when (page) {
                Page.HOME, Page.CONFIRM -> {
                    item { Action(stringResource(R.string.catalog), primary = true) { page = Page.CATALOG } }
                    for (name in state.notices.keys) notice(name, state, dismiss)
                    if (state.installed.none { it.packageName != BuildConfig.APPLICATION_ID }) {
                        item { Note(stringResource(R.string.no_apps)) }
                    }
                    for (app in state.installed) {
                        val update = state.catalog?.apps?.find { it.packageName == app.packageName && it.versionCode > app.versionCode }
                        item {
                            val label = if (update == null) stringResource(R.string.version, app.versionName)
                            else stringResource(R.string.update_to, update.version)
                            Action(appName(app.packageName), label, icon = update?.iconUrl.orEmpty()) { detail(app.packageName) }
                        }
                    }
                    item { Action(stringResource(R.string.news)) { page = Page.NEWS } }
                    item { Action(stringResource(R.string.settings)) { page = Page.SETTINGS } }
                }
                Page.CATALOG -> {
                    val catalog = state.catalog
                    if (catalog == null || catalog.apps.isEmpty()) item { Note(stringResource(R.string.waiting_catalog)) }
                    if (catalog != null) {
                        // Zero se le app le ha trovate il polso e il telefono non ha mai mandato il suo catalogo.
                        if (state.updated > 0) item { Note(stringResource(R.string.last_updated, DateFormat.getDateTimeInstance(
                            DateFormat.SHORT, DateFormat.SHORT).format(Date(state.updated)))) }
                        for (app in catalog.apps) {
                            item { Action(appName(app.packageName), app.version, icon = app.iconUrl) { detail(app.packageName) } }
                        }
                    }
                }
                Page.DETAIL -> {
                    installed?.let { item { Note(stringResource(R.string.installed_version, it.versionName)) } }
                    if (entry != null) {
                        item {
                            val version = stringResource(R.string.version, entry.version)
                            Note(stringResource(R.string.app_version, version, stringResource(entry.channel.label())))
                        }
                        item { Note(stringResource(R.string.download_size, Formatter.formatShortFileSize(context, entry.sizeBytes))) }
                    }
                    if (selected in state.notices) notice(selected, state, dismiss)
                    if (entry != null) when {
                        selected !in installable -> item { Note(stringResource(R.string.show_only)) }
                        installed != null && installed.versionCode >= entry.versionCode -> item { Note(stringResource(R.string.latest)) }
                        state.allowed && session?.phase?.active != true && state.request == null && state.transfer == null ->
                            item {
                                val action = stringResource(if (installed == null) R.string.install else R.string.update)
                                val override = state.channels[selected]?.takeIf { it != entry.channel }
                                val target = if (override == null) null else stringResource(override.label())
                                val label = "$action ${appName(selected)}" +
                                    if (target == null) " ${entry.version}" else " · $target"
                                Action(action, target, primary = true, label = label) { request(entry) }
                            }
                    }
                    if (entry != null && entry.description.isNotBlank()) item { Note(entry.description) }
                    if (selected in installable) item {
                        Action(stringResource(R.string.channel), stringResource(state.channels[selected].label())) {
                            page = Page.CHANNEL
                        }
                    }
                    state.news.find { it.packageName == selected }?.let { news ->
                        item { Heading(stringResource(R.string.news)) }
                        item { Note(news.notes.ifBlank { stringResource(R.string.no_notes) }) }
                    }
                }
                Page.SETTINGS -> {
                    item {
                        val enabled = state.automatic
                        Control(stringResource(R.string.automatic), stringResource(if (enabled) R.string.enabled else R.string.disabled),
                            Modifier.toggleable(enabled, role = Role.Switch, onValueChange = automatic))
                    }
                    item {
                        val enabled = state.alone
                        Control(stringResource(R.string.alone), stringResource(if (enabled) R.string.alone_on else R.string.alone_off),
                            Modifier.toggleable(enabled, role = Role.Switch, onValueChange = alone))
                    }
                    item { Note(stringResource(R.string.alone_hint)) }
                    if (!state.notificationsAllowed) {
                        item { Action(stringResource(R.string.notification_setting), click = notifications) }
                    }
                    item { Heading(stringResource(R.string.channel)) }
                    for (name in apps.distinct().filter { it in installable }) item {
                        Action(appName(name), stringResource(state.channels[name].label())) {
                            selected = name
                            origin = Page.SETTINGS
                            page = Page.CHANNEL
                        }
                    }
                    item { Note(stringResource(R.string.version, BuildConfig.VERSION_NAME)) }
                    item { Action(stringResource(R.string.licenses)) { page = Page.LICENSES } }
                }
                Page.CHANNEL -> {
                    item { Note(stringResource(R.string.channel)) }
                    for (choice in listOf(null, ReleaseChannel.STABLE, ReleaseChannel.BETA)) item {
                        Control(stringResource(choice.label()), null,
                            Modifier.selectable(state.channels[selected] == choice, role = Role.RadioButton) {
                                channel(selected, choice)
                                back()
                            }, primary = state.channels[selected] == choice)
                    }
                }
                Page.NEWS -> {
                    if (state.news.isEmpty()) item { Note(stringResource(R.string.no_news)) }
                    for (news in state.news) {
                        item { Heading(stringResource(R.string.app_version, appName(news.packageName), news.versionName)) }
                        item { Note(news.notes.ifBlank { stringResource(R.string.no_notes) }) }
                    }
                }
                Page.LICENSES -> licenses()
            }
            if (page != Page.HOME) item { Action(stringResource(R.string.back)) { back() } }
        }
    }
}

private fun FluidWearListScope.notice(name: String, state: StoreState, dismiss: (String) -> Unit) {
    item {
        val message = stringResource(state.troubles[name]?.text() ?: state.notices[name]?.text() ?: R.string.cancelled)
        Note(stringResource(R.string.app_version, appName(name), message), alert = true)
    }
    item {
        Action(stringResource(R.string.dismiss), label = stringResource(R.string.dismiss_app, appName(name))) {
            dismiss(name)
        }
    }
}

private fun FluidWearListScope.licenses() {
    item { Note(stringResource(R.string.engine_terms)) }
    item { Note("github.com/Casual76/Pampa-store-src") }
    item { Note("github.com/Casual76/fluid-engine") }
    item { Note(stringResource(R.string.google_terms)) }
    item { Note("developer.android.com/studio/terms") }
    item { Note("AndroidX · Jetpack Compose · Kotlin · Apache-2.0") }
    for (license in FluidEngineLicenses) {
        item { Heading(license.name) }
        item { Note("${license.author}\n${license.licence}") }
        item { Note(license.sourceUrl ?: license.url) }
    }
}

private fun InstallSession.needsAction() = phase == Phase.CONFIRM || phase == Phase.RESUMABLE

@Composable
internal fun ConfirmationScreen(name: String, version: String, kind: InstallKind, resume: Boolean,
    confirm: () -> Unit, cancel: () -> Unit, notifications: (() -> Unit)? = null,
    permission: (() -> Unit)? = null) {
    val action = stringResource(if (resume) R.string.resume else R.string.continue_android)
    val context = stringResource(when (kind) {
        InstallKind.FIRST -> R.string.first
        InstallKind.ADOPTION -> R.string.adopt
        InstallKind.UPDATE -> R.string.updating
    })
    FluidWearList(title = null) {
        item { Heading(stringResource(R.string.confirmation)) }
        item { Heading(name) }
        item { Note(stringResource(R.string.version, version)) }
        item { Note(context) }
        if (permission == null) {
            item { Action(action, primary = true, label = "$action · $name · $version · $context", click = confirm) }
        } else {
            item { Note(stringResource(R.string.grant_hint)) }
            item { Action(stringResource(R.string.permissions), click = permission) }
        }
        item { Action(stringResource(R.string.cancel), label = stringResource(R.string.cancel_app, name), click = cancel) }
        if (notifications != null) {
            item { Note(stringResource(R.string.notification_hint)) }
            item { Action(stringResource(R.string.notification_setting), click = notifications) }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(FluidWearDimens.TransportGap).semantics { heading() },
        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
        textAlign = TextAlign.Center)
}

@Composable
private fun Note(text: String, alert: Boolean = false, progress: Float? = null) {
    Text(text, Modifier.fillMaxWidth().padding(FluidWearDimens.TransportGap).semantics {
        if (alert) liveRegion = LiveRegionMode.Polite
        if (progress != null) progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
    }, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
        color = if (alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun CancelButton(name: String, click: () -> Unit) {
    Action(stringResource(R.string.cancel), label = stringResource(R.string.cancel_app, appName(name)), click = click)
}

@Composable
private fun Action(text: String, subtitle: String? = null, primary: Boolean = false,
    icon: String? = null, label: String? = null, click: () -> Unit) {
    Control(text, subtitle, Modifier.clickable(role = Role.Button, onClick = click)
        .semantics { if (label != null) contentDescription = label }, primary, icon)
}

@Composable
private fun Control(text: String, subtitle: String?, modifier: Modifier, primary: Boolean = false, icon: String? = null) {
    val colors = MaterialTheme.colorScheme
    val space = FluidWearDimens.TransportGap
    Row(Modifier.fillMaxWidth().padding(vertical = FluidWearDimens.RingInset)
        .clip(MaterialTheme.shapes.medium)
        .background(if (primary) colors.primary else colors.surfaceContainer)
        .then(modifier).heightIn(min = FluidWearDimens.MinTouchTarget).padding(space),
        horizontalArrangement = Arrangement.spacedBy(space, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null && LocalDensity.current.fontScale < 1.5f) {
            Box(Modifier.clearAndSetSemantics {}) { CatalogIcon(text, icon) }
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, color = if (primary) colors.onPrimary else colors.onSurface,
                style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            if (subtitle != null) Text(subtitle, color = if (primary) colors.onPrimary else colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
    }
}

private fun ReleaseChannel?.label() = when (this) {
    ReleaseChannel.STABLE -> R.string.stable
    ReleaseChannel.BETA -> R.string.beta
    null -> R.string.phone_default
}

private fun Reason.text() = when (this) {
    Reason.BUSY -> R.string.busy
    Reason.EXPIRED -> R.string.expired
    Reason.PERMISSION -> R.string.grant_hint
    Reason.AUTO_UPDATE_OFF -> R.string.auto_off
    Reason.ALREADY_INSTALLED -> R.string.latest
    Reason.DOWNGRADE -> R.string.downgrade
    Reason.SPACE -> R.string.space
    Reason.BATTERY -> R.string.battery
    Reason.NETWORK -> R.string.nearby
    Reason.STALLED -> R.string.stalled
    Reason.PACKAGE -> R.string.invalid_package
    Reason.SIGNERS -> R.string.invalid_signature
    Reason.SHA256, Reason.SIZE, Reason.VERSION -> R.string.invalid_bytes
    Reason.SDK, Reason.ABI, Reason.NOT_WEAR -> R.string.unsupported
    Reason.POLICY -> R.string.policy
    Reason.USER_DECLINED -> R.string.declined
    Reason.INSTALLER -> R.string.failed
    Reason.UNAVAILABLE -> R.string.unavailable
}

private fun Trouble.text() = when (this) {
    Trouble.NO_WIFI -> R.string.no_wifi
    Trouble.LOST -> R.string.wifi_lost
    Trouble.UNREACHABLE -> R.string.unreachable
    Trouble.MANIFEST -> R.string.bad_manifest
    Trouble.NOT_PUBLISHED -> R.string.not_published
    Trouble.WITHDRAWN -> R.string.withdrawn
    Trouble.STALLED -> R.string.wifi_stalled
    Trouble.STOPPED -> R.string.stopped
}
