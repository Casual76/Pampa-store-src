package com.pampa.store.wear

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Text
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicyProvider
import dev.antigravity.fluidengine.wear.ambient.LocalFluidWearAmbient
import dev.antigravity.fluidengine.wear.ambient.fluidBurnInShift
import dev.antigravity.fluidengine.wear.ambient.rememberFluidAmbientState
import dev.antigravity.fluidengine.wear.theme.FluidWearTheme

class MainActivity : ComponentActivity() {
    private val app get() = application as WearApplication
    private var operation by mutableStateOf<String?>(null)
    private var confirmed = -1000L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) operation = intent.getStringExtra(OPEN_OPERATION)
        setContent {
            val ambient = rememberFluidAmbientState(this)
            val pages = rememberSaveableStateHolder()
            val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                app.enqueue { app.store.refresh() }
            }
            FluidWearTheme {
                CompositionLocalProvider(LocalFluidWearAmbient provides ambient) {
                    if (ambient.isAmbient) {
                        Box(Modifier.fillMaxSize().fluidBurnInShift(ambient), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.app_name))
                        }
                    } else pages.SaveableStateProvider("store") {
                        val state by app.store.state.collectAsStateWithLifecycle()
                        FluidMotionPolicyProvider {
                            AppScaffold {
                                StoreContent(state, operation, { operation = null },
                                    request = { entry -> app.enqueue { app.store.request(entry) } },
                                    cancel = { id -> app.enqueue { app.store.cancel(id) } },
                                    automatic = { enabled -> app.enqueue { app.store.automatic(enabled) } },
                                    channel = { name, channel -> app.enqueue { app.store.channel(name, channel) } },
                                    confirm = { session ->
                                        if (session.phase == Phase.RESUMABLE) app.enqueue { app.installer.resume(session.sessionId) }
                                        else if (System.currentTimeMillis() < session.expires) confirm(session)
                                        else app.enqueue { app.store.refresh() }
                                    },
                                    dismiss = { name -> app.enqueue { app.store.dismiss(name) } },
                                    permission = ::allowInstalls,
                                    notifications = { notify.launch(Manifest.permission.POST_NOTIFICATIONS) },
                                    alone = { enabled -> app.enqueue { app.store.autonomy.consent(enabled) } },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        operation = intent.getStringExtra(OPEN_OPERATION)
    }

    override fun onResume() {
        super.onResume()
        app.enqueue { app.store.refresh(announcePermission = true) }
    }

    private fun confirm(session: InstallSession) {
        val now = SystemClock.elapsedRealtime()
        if (now - confirmed < 1000) return
        confirmed = now
        try {
            startActivity(checkNotNull(session.confirmationIntent(this)))
        } catch (error: Exception) {
            app.enqueue { app.installer.confirmationFailed(session.sessionId, error) }
        }
    }

    private fun allowInstalls() {
        val uri = Uri.fromParts("package", packageName, null)
        for (action in listOf(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)) {
            if (runCatching { startActivity(Intent(action, uri)) }.isSuccess) return
        }
    }
}
