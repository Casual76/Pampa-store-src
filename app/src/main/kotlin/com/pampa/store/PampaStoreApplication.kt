package com.pampa.store

import android.app.Application
import androidx.work.Configuration
import com.pampa.store.account.StoreAccountHost
import com.pampa.store.platform.StoreNotifyChannels
import dev.antigravity.fluidengine.account.host.backup.AccountHostOwner
import dev.antigravity.fluidengine.account.host.backup.StoreBackupJob
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyConfig
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.transfer.FluidTransferHost
import dev.antigravity.fluidengine.transfer.FluidTransfers
import dev.antigravity.fluidengine.transfer.LiveTransferNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Punto di ingresso del processo di Pampa Store.
 *
 * Implementa [Configuration.Provider] per garantire l'inizializzazione deterministica di
 * WorkManager anche quando il processo viene avviato in sottofondo (aggiornamenti periodici,
 * trasferimenti, backup, coda persone/chat).
 */
open class PampaStoreApplication : Application(), Configuration.Provider, FluidTransferHost, AccountHostOwner {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _accountHostState = MutableStateFlow<StoreAccountHost?>(null)

    internal open val accountHost: StoreAccountHost by lazy { StoreAccountHost.create(this) }
    internal open val accountHostState: StateFlow<StoreAccountHost?> get() = _accountHostState.asStateFlow()
    val appLock: FluidAppLock by lazy { FluidAppLock(this) }

    internal fun ensureAccountHostAsync() {
        if (_accountHostState.value != null) return
        appScope.launch {
            _accountHostState.value = accountHost
        }
    }

    internal fun onForegroundResume() {
        appScope.launch {
            val host = accountHost
            _accountHostState.value = host
            host.controller.resume()
        }
    }

    override fun storeBackupJob(): StoreBackupJob = accountHost.storeBackupJob

    override fun onCreate() {
        super.onCreate()
        FluidNotify.install(
            this,
            FluidNotifyConfig(
                channels = StoreNotifyChannels.all,
                smallIcon = R.drawable.ic_stat_update,
                launchActivity = MainActivity::class.java,
            ),
        )
    }

    override val fluidTransfers: FluidTransfers by lazy {
        val live = FluidNotify.get(this).liveUpdates
        FluidTransfers.open(
            context = this,
            notifications = LiveTransferNotifications(
                live = live,
                foreground = live::foreground,
                open = StoreDeepLinks.UPDATES,
            ),
        )
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()
}
