package com.pampa.store

import android.app.Application
import androidx.work.Configuration
import com.pampa.store.platform.StoreNotifyChannels
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyConfig
import dev.antigravity.fluidengine.transfer.FluidTransferHost
import dev.antigravity.fluidengine.transfer.FluidTransfers
import dev.antigravity.fluidengine.transfer.LiveTransferNotifications

/**
 * Punto di ingresso del processo di Pampa Store.
 *
 * Implementa [Configuration.Provider] per garantire l'inizializzazione deterministica di
 * WorkManager anche quando il processo viene avviato in sottofondo (aggiornamenti periodici,
 * trasferimenti, backup, coda persone/chat).
 */
class PampaStoreApplication : Application(), Configuration.Provider, FluidTransferHost {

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
