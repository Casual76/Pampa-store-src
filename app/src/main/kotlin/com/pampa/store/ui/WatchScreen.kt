package com.pampa.store.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.pampa.store.R
import com.pampa.store.data.Channel
import com.pampa.store.watch.*
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.WatchTrust
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidListGroup

private const val RECHECK_MS = 15_000L

/**
 * Cerca l'orologio entrando nella pagina e tornandoci. Non se un controllo è in corso, né pochi secondi dopo l'ultimo: ogni
 * controllo toglie per un momento «Installa» e «Aggiorna», e con un orologio muto dura otto secondi. La prima volta sempre:
 * a processo nuovo risulta occupato anche chi sta solo leggendo il proprio registro.
 */
@Composable
internal fun WatchRecheck(checking: () -> Boolean, refresh: () -> Unit) {
    val busy by rememberUpdatedState(checking)
    val check by rememberUpdatedState(refresh)
    var last by remember { mutableLongStateOf(-1) }
    LifecycleResumeEffect(Unit) {
        val now = SystemClock.elapsedRealtime()
        if (last < 0 || now - last >= RECHECK_MS && !busy()) {
            last = now
            check()
        }
        onPauseOrDispose {}
    }
}

@Composable
internal fun WatchScreen(
    state: WatchState,
    focus: String?,
    name: String?,
    onBack: () -> Unit,
    refresh: () -> Unit,
    setup: () -> Unit,
    associate: (String, String) -> Unit,
    install: (String, String) -> Unit,
    updateAll: (String) -> Unit,
    cancel: (String, String) -> Unit,
    choose: (String, String, Channel) -> Unit,
    dismiss: (String, String) -> Unit = { _, _ -> },
) {
    FluidScreen(title = stringResource(R.string.wrist_title), onBack = onBack) {
        if (focus != null) item {
            if (name == null) WatchStatus(R.string.wrist_unknown) else WatchHeading(name)
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    state.unavailable -> WatchStatus(R.string.wrist_services)
                    state.checking -> WatchStatus(R.string.wrist_checking)
                    state.devices.isEmpty() -> WatchStatus(R.string.wrist_empty)
                }
                FluidButton(stringResource(R.string.wrist_refresh), refresh, style = FluidButtonStyle.Tinted,
                    fillWidth = true, enabled = !state.checking, grip = FluidPressGrip.YieldsToScroll)
            }
        }
        for (device in state.devices) {
            val node = device.node
            val watch = if (state.devices.count { it.node.name == node.name } > 1) {
                "${node.name} · ${node.id.takeLast(6)}"
            } else node.name
            val hello = device.hello
            item("node-${node.id}") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    WatchHeading(watch)
                    when (device.connection) {
                        Connection.READY -> Text(stringResource(R.string.wrist_ready, hello?.versionName.orEmpty()))
                        Connection.CHECKING -> WatchStatus(R.string.wrist_checking)
                        Connection.TIMEOUT -> WatchStatus(R.string.wrist_timeout)
                        Connection.FAR -> WatchStatus(R.string.wrist_far)
                        Connection.ABSENT -> WatchStatus(R.string.wrist_absent)
                        Connection.OLD -> WatchStatus(R.string.wrist_old)
                        Connection.FUTURE -> WatchStatus(R.string.wrist_future)
                        Connection.CONFIRM -> {
                            WatchStatus(R.string.wrist_confirm)
                            if (hello != null) WatchButton(R.string.wrist_associate, watch, hello.versionName) {
                                associate(node.id, hello.watchInstallId)
                            }
                        }
                    }
                    if (device.catalogError) WatchStatus(R.string.wrist_catalog_error)
                }
            }
            if (hello == null || device.connection in setOf(Connection.CONFIRM, Connection.FUTURE, Connection.ABSENT)) continue
            val id = hello.watchInstallId
            val ready = hello.canRequestPackageInstalls && (device.connection == Connection.OLD ||
                device.connection == Connection.READY && device.freshInventory)
            val apps = device.apps.filter { focus == null || it.packageName == focus ||
                WatchTrust.published.catalogPackageName(focus) != null &&
                    com.pampa.store.data.currentWatchTrust.catalogPackageName(it.packageName) == focus }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (hello.autoUpdate) R.string.wrist_auto else R.string.wrist_manual))
                    if (!hello.canRequestPackageInstalls) WatchStatus(Reason.PERMISSION.text())
                    if (ready && focus == null && apps.count { it.update } > 1) {
                        WatchButton(R.string.action_update_all, watch, stringResource(R.string.wrist_installed)) {
                            updateAll(id)
                        }
                    }
                    if (apps.isEmpty() && name != null) WatchStatus(R.string.wrist_none)
                }
            }
            for (installed in listOf(true, false)) {
                val section = apps.filter { (it.installed != null) == installed }
                if (section.isEmpty()) continue
                item { WatchHeading(stringResource(if (installed) R.string.wrist_installed else R.string.wrist_available)) }
                for (app in section) {
                    val op = state.operations.firstOrNull { it.watchId == id && it.appId == app.id }
                    item("app-${node.id}-$id-${app.id}") {
                        FluidListGroup(glass = true) {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                WatchHeading(app.name)
                                app.installed?.let { code ->
                                    val version = device.inventory?.find { it.packageName == app.packageName && it.versionCode == code }
                                        ?.versionName ?: when {
                                            app.id == com.pampa.store.data.STORE_APP_ID && code == hello.versionCode -> hello.versionName
                                            op?.release?.versionCode == code -> op.release.version
                                            else -> code.toString()
                                        }
                                    Text(stringResource(R.string.wrist_build, version.ifBlank { code.toString() }))
                                }
                                app.available?.let { Text(stringResource(R.string.version_title, it.release.version)) }
                                app.problem?.let { WatchStatus(it.text(), error = true) }
                                if (app.available != null && !app.actionable && app.problem == null) {
                                    Text(stringResource(R.string.wrist_current))
                                }
                                if (op != null && !op.dismissed) {
                                    WatchStatus(op.watchMessage(), error = op.reason != null)
                                    if (!op.pending && op.reason != null) {
                                        WatchButton(R.string.wrist_dismiss, app.name, watch) { dismiss(id, app.id) }
                                    }
                                    if (op.step == Step.SENDING || op.step == Step.DOWNLOAD) {
                                        FluidProgressBar({ op.progress }, Modifier.progressSemantics(op.progress))
                                    }
                                }
                                if (op?.pending == true) {
                                    if (op.step != Step.CANCELLING) {
                                        WatchButton(R.string.action_cancel, app.name, watch) { cancel(id, app.id) }
                                    }
                                }
                            }
                            if (op?.pending != true) {
                                val beta = stringResource(R.string.wrist_beta)
                                val description = stringResource(R.string.wrist_action, beta, app.name, watch)
                                FluidToggleRow(title = beta, checked = app.channel == Channel.BETA,
                                    modifier = Modifier.semantics { contentDescription = description },
                                    enabled = device.connection == Connection.READY || device.connection == Connection.OLD,
                                    onCheckedChange = { choose(id, app.id, if (it) Channel.BETA else Channel.STABLE) })
                                if (ready && app.actionable) Box(Modifier.padding(16.dp)) {
                                    WatchButton(if (installed) R.string.wrist_update else R.string.wrist_install,
                                        app.name, watch) { install(id, app.id) }
                                }
                            }
                        }
                    }
                }
            }
        }
        item { FluidButton(stringResource(R.string.watch_title), setup, style = FluidButtonStyle.Tinted,
            fillWidth = true, grip = FluidPressGrip.YieldsToScroll) }
    }
}

@Composable
private fun WatchHeading(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun WatchStatus(message: Int, error: Boolean = false) {
    Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified)
}

@Composable
private fun WatchButton(label: Int, app: String, watch: String, onClick: () -> Unit) {
    val text = stringResource(label)
    val description = stringResource(R.string.wrist_action, text, app, watch)
    // La pagina è quasi tutta pulsanti larghi: se tenessero il dito non ci sarebbe da dove scorrere.
    FluidButton(text, onClick, Modifier.semantics { contentDescription = description }, fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll)
}
