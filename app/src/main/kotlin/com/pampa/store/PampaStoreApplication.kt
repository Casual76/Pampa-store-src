package com.pampa.store

import android.app.Application
import androidx.work.Configuration

/**
 * Punto di ingresso del processo di Pampa Store.
 *
 * Implementa [Configuration.Provider] per garantire l'inizializzazione deterministica di
 * WorkManager anche quando il processo viene avviato in sottofondo (aggiornamenti periodici,
 * trasferimenti, backup, coda persone/chat). Nelle fasi successive ospiterà gli hook
 * `FluidTransferHost`, `AccountHostOwner`, `PeopleWorkHost` e `PampaPushHost`.
 */
class PampaStoreApplication : Application(), Configuration.Provider {

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()
}
