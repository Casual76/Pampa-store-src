package com.pampa.store.ui

import com.pampa.store.data.DownloadState
import com.pampa.store.data.StoreApp
import com.pampa.store.data.VersionInfo

/**
 * Che cosa fa il tasto principale del dettaglio, deciso dallo stato dell'app e dalla versione scelta.
 *
 * Puro e fuori dalla schermata perché è la parte che si sbaglia: un download in pausa che offre
 * «Installa» ne accoda un secondo, un'attesa forzabile che dice «In attesa» lascia la persona senza
 * strada. La schermata lo traduce nelle facce del tasto a goccia (`FluidDropletActionButton`) e nei
 * comandi accanto (Pausa, Annulla).
 */
internal sealed interface DetailAction {
    /** Il trasferimento da comandare accanto al tasto (pausa, annulla), se c'è. */
    val transferId: String? get() = null

    /** Nessuna release sul canale scelto: il tasto c'è, spento. */
    data object Unavailable : DetailAction

    /** Mai installata: «Installa x.y». */
    data class Install(val version: String) : DetailAction

    /** Installata una versione diversa da quella scelta: «Aggiorna a x.y». */
    data class Update(val version: String) : DetailAction

    /** La versione scelta è quella installata: «Apri». */
    data object Open : DetailAction

    /** Scarica: la goccia fusa con l'avanzamento, e accanto Pausa e Annulla. */
    data class Downloading(val progress: Float?, override val transferId: String?) : DetailAction

    /** In pausa: il tasto riprende, accanto Annulla. */
    data class Paused(val progress: Float?, override val transferId: String) : DetailAction

    /** Aspetta le condizioni (Wi-Fi, carica) e si può forzare: «Scarica comunque». */
    data class ForceDownload(val reason: String, override val transferId: String) : DetailAction

    /** Al lavoro senza comandi dell'app: in coda, in attesa non forzabile, verifica, conferma, installazione. */
    data class Busy(val phase: BusyPhase, val detail: String?, override val transferId: String? = null) : DetailAction

    /** Finita bene: la spunta, poi «Apri» se la versione scelta è quella installata. */
    data class Installed(val version: String, val canOpen: Boolean) : DetailAction

    /** Non riuscita: il tasto riprova con la stessa scelta. */
    data class Failed(val message: String) : DetailAction
}

internal enum class BusyPhase { Queued, Waiting, Verifying, AwaitingUser, Installing }

internal fun detailAction(app: StoreApp, selectedVersion: VersionInfo?): DetailAction {
    val targetInstalled = selectedVersion != null && app.isInstalled(selectedVersion)
    return when (val state = app.downloadState) {
        is DownloadState.Downloading -> DetailAction.Downloading(state.progress, state.transferId)
        is DownloadState.Paused -> state.transferId
            ?.let { DetailAction.Paused(state.progress, it) }
            ?: DetailAction.Busy(BusyPhase.Waiting, null)
        is DownloadState.Waiting -> if (state.canForce && state.transferId != null) {
            DetailAction.ForceDownload(state.reason, state.transferId)
        } else {
            DetailAction.Busy(BusyPhase.Waiting, state.reason, state.transferId)
        }
        DownloadState.Queued -> DetailAction.Busy(BusyPhase.Queued, null)
        is DownloadState.Verifying -> DetailAction.Busy(BusyPhase.Verifying, state.message)
        is DownloadState.AwaitingUser -> DetailAction.Busy(BusyPhase.AwaitingUser, state.message)
        is DownloadState.Installing -> DetailAction.Busy(BusyPhase.Installing, state.message)
        is DownloadState.Installed -> DetailAction.Installed(state.version, canOpen = targetInstalled)
        is DownloadState.Error -> DetailAction.Failed(state.message)
        DownloadState.Idle -> when {
            selectedVersion == null -> DetailAction.Unavailable
            // Chi ha già una versione più nuova di quella del canale la apre: non c'è niente da aggiornare.
            targetInstalled || app.isDowngrade(selectedVersion) -> DetailAction.Open
            app.installedVersion != null -> DetailAction.Update(selectedVersion.version)
            else -> DetailAction.Install(selectedVersion.version)
        }
    }
}
