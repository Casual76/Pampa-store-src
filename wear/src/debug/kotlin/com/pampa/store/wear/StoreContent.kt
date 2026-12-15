package com.pampa.store.wear

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import dev.antigravity.fluidengine.wear.components.FluidWearList
import dev.antigravity.fluidengine.wear.components.noticeItem

@Composable
internal fun StoreContent() {
    val app = LocalContext.current.applicationContext as O1Application
    val state by app.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(app) {
        app.refresh()
        onPauseOrDispose {}
    }

    FluidWearList(title = "Prova installatore") {
        noticeItem(if (state.allowed) "Origine autorizzata" else "Origine non autorizzata")
        noticeItem(state.installed?.let { "Installata v$it" } ?: "Prova assente")
        state.error?.let { noticeItem(it) }
        val pending = state.active
        val action = pending?.takeIf { it.phase == Phase.CONFIRM || it.phase == Phase.RESUMABLE }
        // La conferma appartiene alla sessione anche se il file esterno è stato rimosso.
        if (action != null && state.files.none { it.name == action.apk.name }) {
            item { PendingAction(app, action) }
        }
        if (state.files.isEmpty()) noticeItem("Nessun APK in prova")
        for (apk in state.files) {
            noticeItem(apk.name)
            val status = apk.error ?: state.results[apk.name]
            if (status != null) {
                item {
                    Text(
                        status,
                        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item(key = apk.name) {
                if (action != null && action.apk.name == apk.name) {
                    PendingAction(app, action)
                    return@item
                }
                val version = apk.versionCode
                val installed = state.installed
                val label = when {
                    version == null -> "Non valido"
                    installed == null -> "Installa v$version"
                    installed == version -> "Già installata"
                    installed > version -> "Più vecchia"
                    else -> "Aggiorna a v$version"
                }
                Button(
                    onClick = { app.install(apk) },
                    enabled = state.allowed && pending == null && version != null && (installed == null || version > installed),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(label) }
            }
        }
        if (pending != null) {
            item {
                Button(
                    onClick = { app.enqueue { app.installer.cancel(pending.sessionId) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Annulla sessione") }
            }
        }
        item {
            Button(onClick = app::refresh, modifier = Modifier.fillMaxWidth()) { Text("Rileggi") }
        }
    }
}

@Composable
private fun PendingAction(app: O1Application, session: InstallSession) {
    val activity = checkNotNull(LocalActivity.current)
    val confirm = session.phase == Phase.CONFIRM
    Button(
        onClick = {
            if (confirm) {
                app.enqueue { app.installer.confirmationStep(session.sessionId, "tocco conferma") }
                InstallConfirmationActivity.open(activity, session.sessionId)
            } else {
                app.enqueue { app.installer.resume(session.sessionId) }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        val action = if (confirm) "Conferma" else "Riprendi"
        Text("$action v${session.apk.versionCode}")
    }
}
