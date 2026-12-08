package com.pampa.store

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pampa.store.ui.PampaStoreApp
import com.pampa.store.viewmodel.StoreViewModel
import com.pampa.store.work.UpdateCheckWorker
import dev.antigravity.fluidengine.notify.FluidNotify

class MainActivity : ComponentActivity() {
    private val viewModel by viewModels<StoreViewModel>()

    /**
     * La rotta che un intent esterno ha chiesto di aprire, finché qualcuno non la consuma.
     *
     * Non è un parametro di navigazione: l'intent può arrivare quando l'app è già in piedi
     * ([onNewIntent]), quindi deve essere uno stato osservabile e non un valore letto una volta
     * durante [onCreate].
     */
    internal var pendingRoute by mutableStateOf<StoreDestination?>(null)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        FluidNotify.get(this).handleIntent(intent)
        if (savedInstanceState == null) {
            pendingRoute = StoreDeepLinks.destination(intent)
        }
        val store = application as PampaStoreApplication
        store.ensureAccountHostAsync()
        UpdateCheckWorker.schedule(this)
        lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) store.onForegroundStop()
                if (event == Lifecycle.Event.ON_RESUME) {
                    store.onForegroundResume()
                    viewModel.refreshInstalledApps()
                    // Il permesso notifiche si revoca dalle impostazioni di sistema, cioè fuori da
                    // qui: l'unico momento in cui possiamo accorgercene è tornando in primo piano.
                    viewModel.refreshNotificationPermission()
                }
            },
        )
        setContent {
            val accountHost by store.accountHostState.collectAsStateWithLifecycle()
            PampaStoreApp(
                viewModel = viewModel,
                accountHost = accountHost,
                appLock = store.appLock,
                pendingRoute = pendingRoute,
                onRouteConsumed = { pendingRoute = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readRoute(intent)
    }

    private fun readRoute(intent: Intent) {
        FluidNotify.get(this).handleIntent(intent)
        pendingRoute = StoreDeepLinks.destination(intent) ?: pendingRoute
    }
}
