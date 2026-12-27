package com.pampa.store.data

/**
 * Una voce della coda di aggiornamento.
 *
 * Lo stato è quello che una singola app ha già, [DownloadState]: la coda non ha bisogno di un
 * vocabolario proprio, e averne due significa tradurre l'uno nell'altro in ogni riga che li mostra
 * — cioè avere due posti in cui "sta scaricando" può voler dire cose diverse.
 */
data class QueueEntry(
    val appId: String,
    val name: String,
    val channel: Channel,
    val targetVersion: String,
    val state: DownloadState = DownloadState.Queued,
    /**
     * La release esatta da installare, quando non è semplicemente "l'ultima del canale".
     *
     * Serve alle installazioni scelte dalla cronologia: il canale sa dire qual è l'ultima versione,
     * non quale delle vecchie hai chiesto. Quando è null la voce si risolve come sempre, dal canale,
     * così il caso normale non porta in giro una copia della release che potrebbe invecchiare fra
     * l'accodamento e il turno.
     */
    val explicitVersion: VersionInfo? = null,
    internal val started: Boolean = false,
    /** «Scarica comunque» detto per tutta la coda: vale anche quando arriva il suo turno. */
    internal val forceDownload: Boolean = false,
) {
    val isPausedOrWaiting: Boolean
        get() = state is DownloadState.Paused || state is DownloadState.Waiting

    /** In volo: ha già cominciato e non si richiama indietro. */
    val isRunning: Boolean
        get() = (started && !isFinished && !isPausedOrWaiting) ||
            state is DownloadState.Downloading ||
            state is DownloadState.Verifying ||
            state is DownloadState.AwaitingUser ||
            state is DownloadState.Installing

    val isWaiting: Boolean get() = state is DownloadState.Queued && !started

    /** Ferma ad aspettare la rete o il suo turno: è a queste che si rivolge «Scarica comunque tutte». */
    val isHeld: Boolean get() = state is DownloadState.Queued || state is DownloadState.Waiting

    val isFailed: Boolean get() = state is DownloadState.Error

    /** Ferma perché Android non lascia ancora installare app allo Store. */
    val needsPermission: Boolean get() = (state as? DownloadState.Error)?.code == INSTALL_PERMISSION

    val isDone: Boolean get() = state is DownloadState.Installed

    val isFinished: Boolean get() = isDone || isFailed
}

/**
 * Accoda quello che non c'è già.
 *
 * Un'app che è ancora in attesa o già in volo non si accoda una seconda volta: due voci per lo
 * stesso pacchetto sono due download dello stesso APK e due prompt di sistema identici. Una voce
 * *finita* invece si sostituisce, perché quello è il caso di chi riprova dopo un errore o aggiorna
 * di nuovo dopo che è uscita un'altra versione.
 */
fun List<QueueEntry>.enqueue(candidates: List<QueueEntry>): List<QueueEntry> {
    val pending = filterNot(QueueEntry::isFinished).map(QueueEntry::appId).toSet()
    val fresh = candidates.filterNot { it.appId in pending }
    val freshIds = fresh.map(QueueEntry::appId).toSet()
    // Le voci finite dello stesso id se ne vanno: quella nuova le rimpiazza invece di lasciare in
    // lista un "installata" o un "non riuscito" del giro precedente.
    return filterNot { it.appId in freshIds } + fresh
}

/** Rimette in attesa quello che è fallito, e lascia stare tutto il resto. */
fun List<QueueEntry>.retryFailed(): List<QueueEntry> =
    map { if (it.isFailed) it.copy(state = DownloadState.Queued, started = false) else it }

/**
 * Toglie dalla coda tutto quello che non è ancora partito, più i resti dei giri precedenti.
 *
 * Chi è in volo ci resta: un APK già consegnato al PackageInstaller non si richiama indietro da
 * qui, e fingere il contrario lascerebbe l'installazione a metà con la riga sparita dallo schermo.
 */
fun List<QueueEntry>.clearPending(): List<QueueEntry> = filter(QueueEntry::isRunning)

/** Aggiorna lo stato di una voce, se la voce c'è. */
fun List<QueueEntry>.withState(appId: String, state: DownloadState): List<QueueEntry> =
    map {
        when {
            it.appId != appId -> it
            state is DownloadState.Error || state is DownloadState.Installed ->
                it.copy(state = state, forceDownload = false)
            else -> it.copy(state = state)
        }
    }

/**
 * Un fatto che vale un avviso a schermo, e nient'altro.
 *
 * Vive nello strato dati con un tono suo invece di prendere quello dell'engine: il ViewModel decide
 * *cosa* è successo, la composizione decide come si disegna. Il giorno in cui l'engine rinomina i
 * propri toni, questo file non se ne accorge.
 */
data class StoreEvent(
    val id: String,
    val title: String,
    val message: String,
    val tone: StoreEventTone = StoreEventTone.Info,
    /** Il tasto dentro l'avviso, quando chi legge può fare qualcosa subito. */
    val action: StoreEventAction? = null,
)

enum class StoreEventAction { InstallSettings }

internal const val INSTALL_PERMISSION = "permission"

enum class StoreEventTone { Info, Success, Warning, Error }
