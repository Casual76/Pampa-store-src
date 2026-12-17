package com.pampa.store.wear

import android.os.BatteryManager
import android.os.Build
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Phase as WirePhase
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

internal const val ALONE_AFTER = 7 * 24 * 60 * 60_000L
internal const val ROUND_EVERY = 24 * 60 * 60_000L

/** Al posto del telefono nelle operazioni del polso: nessun nodo ha questo nome, nessuno riceve i loro stati. */
internal const val NOBODY = ""

/**
 * Da quanto tace il telefono, contato solo con il tempo trascorso dall'accensione. L'ora di sistema non c'entra: un suo
 * salto non avvicina né allontana i 7 giorni. Dopo un riavvio si riparte da dove si era: il tempo da spento o non
 * osservato si perde, quindi il conto può solo restare indietro.
 */
@Serializable
internal data class Quiet(val spent: Long = 0, val mark: Long? = null, val next: Long = ALONE_AFTER) {
    val due get() = spent >= next

    fun at(uptime: Long) = copy(spent = spent + when {
        mark == null -> 0
        uptime < mark -> uptime
        else -> uptime - mark
    }, mark = uptime)

    /** Comincia un giro: il prossimo non prima di un giorno. */
    fun round() = copy(next = spent + ROUND_EVERY)
}

/**
 * Ciò che il polso fa senza telefono: quello che l'utente chiede con un gesto e, col suo consenso, un giro di
 * aggiornamenti. Trova la release e ne scarica i byte. Da lì in poi lavorano [Transfers] e l'installer di sempre.
 */
internal class Autonomy(
    private val store: WatchStore,
    private val transfers: Transfers,
    private val source: ReleaseSource,
    private val wifi: Wifi,
) {
    private val saved get() = store.saved
    private val installer get() = store.installer
    private val context get() = store.context
    private var waiting: Job? = null
    private var gesture: Job? = null
    private var tour: Job? = null

    private fun pending(id: String) = saved.request?.takeIf { it.own && it.message.operationId == id }
    private fun transfer(id: String) = saved.transfer?.takeIf { it.own && it.offer.operationId == id }
    private val automatic get() = saved.transfer?.takeIf { it.own && !it.offer.manual }

    /** Dopo un riavvio del processo un download a metà non si riprende: si ricomincia. */
    fun restore() {
        saved.transfer?.takeIf { it.own && it.status.phase == WirePhase.RECEIVING }?.let(::rewind)
        val pending = saved.request?.takeIf { it.own } ?: return
        // «Interrompi» dal sistema e l'arresto forzato tolgono il lavoro. L'ha voluto l'utente: non si ricomincia da soli.
        if (downloadScheduled(context, pending.message.operationId)) awaitWifi(pending.message.operationId)
        else close(pending, OwnFailure(Trouble.STOPPED))
    }

    /** Un gesto torna in attesa del Wi-Fi, col limite di prima. Un'app del giro resta la prossima del giro. */
    private fun rewind(current: Transfer) {
        val offer = current.offer
        discard(current)
        if (offer.manual) store.save(saved.copy(request = PendingRequest(
            InstallRequest(saved.watch, offer.operationId, offer.packageName, offer.channel), offer.packageName,
            current.deadline, own = true, deadline = current.deadline)))
    }

    /** Toglie un'operazione del polso come se non fosse mai partita: nessun avviso, niente da dire al telefono. */
    private fun discard(current: Transfer) {
        val offer = current.offer
        transfers.stop()
        if (installer.sessions[offer.packageName]?.let { it.offer == offer && it.phase == Phase.WRITING } == true)
            installer.cancel(offer.operationId)
        transfers.end(offer)
        transfers.removeCopy(offer)
        // La ricevuta di una sessione annullata resta: senza, il processo dopo la annuncerebbe. Il telefono non la vede.
        store.save(saved.copy(transfer = saved.transfer?.takeUnless { it.offer == offer }).withoutNotice(offer.packageName))
    }

    private fun close(pending: PendingRequest, failure: OwnFailure) {
        waiting?.cancel()
        store.save(saved.copy(request = saved.request?.takeUnless { it == pending })
            .withNotice(pending.packageName, failure.reason, failure.trouble))
    }

    private fun fail(id: String, failure: OwnFailure) {
        pending(id)?.let { return close(it, failure) }
        // Con tutti i byte la rete non serve più, e cade di sicuro: l'ha appena rilasciata il polso.
        transfer(id)?.takeIf { it.status.phase == WirePhase.RECEIVING }
            ?.let { store.finish(it.offer, WirePhase.FAILED, failure.reason, trouble = failure.trouble) }
    }

    fun request(app: CatalogEntry, channel: ReleaseChannel) {
        val id = WearIds.newOperationId()
        val pending = PendingRequest(InstallRequest(saved.watch, id, app.id, channel), app.packageName,
            store.now + 15 * 60_000, own = true)
        if (!store.save(saved.copy(request = pending).withoutNotice(app.packageName), durable = true)) {
            store.save(saved.withNotice(app.packageName, Reason.SPACE))
            return
        }
        if (!scheduleDownload(context, id, app.packageName, app.sizeBytes))
            return close(pending, OwnFailure(Reason.INSTALLER))
        awaitWifi(id)
    }

    /** Il lavoro parte quando c'è il Wi-Fi, ma non lo accende lui. Lo si chiede qui e lo si tiene al massimo un minuto. */
    private fun awaitWifi(id: String) {
        waiting?.cancel()
        waiting = store.scope.launch {
            try {
                wifi.use(free = false) { withTimeoutOrNull(60_000) { awaitCancellation() } }
            } catch (failure: OwnFailure) {
                pending(id)?.let {
                    cancelDownload(context)
                    close(it, failure)
                }
            }
        }
    }

    /** Dal lavoro nato da un gesto. Finisce coi byte completi: il resto lo fa [InstallJob]. Se riparte, riparte da zero. */
    suspend fun runDownload(id: String) {
        // Lo stesso lavoro può ripartire mentre il filo di prima sta ancora lasciando lo stesso file.
        gesture?.join()
        val pending = pending(id) ?: return
        // A CPU sospesa i timer non scattano, e il lavoro può partire ore dopo il gesto.
        if (pending.expires <= store.now) return store.cancel(id, reason = Reason.EXPIRED)
        val job = currentCoroutineContext().job
        gesture = job
        try {
            wifi.use(free = false) { connect ->
                waiting?.cancel()
                val name = pending.packageName
                val channel = pending.message.channel
                val listing = read(setOf(name), connect).getValue(name)
                val release = listing.release(channel)
                val offer = offer(id, name, release, channel, manual = true)
                admit(offer, release)
                if (pending(id) != null) fetch(offer, listing, release, connect)
            }
        } catch (failure: OwnFailure) {
            fail(id, failure)
        } finally {
            if (gesture == job) gesture = null
        }
    }

    /** Il sistema ha fermato il lavoro. Se non è caduta la rete lo rifarà partire lui. */
    fun downloadStopped(id: String, lost: Boolean) {
        if (lost) return fail(id, OwnFailure(Trouble.LOST))
        transfer(id)?.takeIf { it.status.phase == WirePhase.RECEIVING }?.let(::rewind)
        if (pending(id) != null) awaitWifi(id)
    }

    /** Annullato o scaduto. Fermare un'app del giro ferma il giro: è quello che l'utente sta guardando. */
    fun stopped(id: String, manual: Boolean) {
        if (!manual) store.save(saved.copy(round = null))
        // Con un'installazione già in mano ad Android, il download in corso può essere di un'altra app.
        if (!manual || pending(id) == null && transfer(id) == null) return
        waiting?.cancel()
        gesture?.cancel()
        cancelDownload(context)
    }

    private suspend fun read(packages: Set<String>, connect: Connect): Map<String, Listing> =
        blocking(connect) { tracked, check -> source.read(packages, tracked, check) }

    private fun offer(id: String, name: String, release: WearRelease, channel: ReleaseChannel, manual: Boolean): Offer {
        val offer = Offer(saved.watch, id, name, release.versionCode, release.sha256, release.sizeBytes,
            store.now + MAX_DURATION, channel, manual, release.changelog, release.version.take(128))
        // Le stesse regole, e le stesse note corte, di un'offerta arrivata dal telefono.
        val message = WearCodec.encode(offer)?.let { WearCodec.decode(Endpoint.OFFER.path, it) }
        return (message as? Decoded.Valid)?.message as? Offer ?: throw OwnFailure(Trouble.MANIFEST)
    }

    /** Ciò che si può rifiutare senza scaricare niente. */
    private fun admit(offer: Offer, release: WearRelease) {
        val name = offer.packageName
        val installed = installer.installed(name)
        if (installed != null && !store.trust.matches(name, installed.signers)) throw OwnFailure(Reason.SIGNERS)
        release.problemOn(Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.toList())?.let { throw OwnFailure(it) }
        // L'utente ha scelto la versione mostrata: se la fonte ne ha solo una più vecchia, quella è stata ritirata.
        val shown = store.state.value.catalog?.apps?.find { it.packageName == name && it.channel == offer.channel }
        if (offer.manual && shown != null && release.versionCode < shown.versionCode) throw OwnFailure(Trouble.WITHDRAWN)
        transfers.policy(name, own = true).decline(offer)?.let { throw OwnFailure(it) }
    }

    /** Vero quando i byte ci sono tutti e l'installazione è in coda. */
    private suspend fun fetch(offer: Offer, listing: Listing, release: WearRelease, connect: Connect): Boolean = supervisorScope {
        var task: Deferred<Unit>? = null
        val file = transfers.download(offer) { task?.cancel() } ?: return@supervisorScope false
        val download = async {
            blocking(connect) { tracked, check ->
                source.download(offer.packageName, listing, release, file, tracked, check)
            }
        }
        task = download
        try {
            download.await()
        } catch (failure: DeliveryFailure) {
            if (transfer(offer.operationId) == null) return@supervisorScope false
            val interrupted = OwnFailure(Reason.NETWORK, Trouble.STOPPED)
            throw when (failure.reason) {
                Reason.NETWORK -> interrupted
                Reason.STALLED -> OwnFailure(Trouble.STALLED)
                // Un server sovraccarico non ha ritirato niente.
                Reason.UNAVAILABLE -> if (failure.http in setOf(null, 404, 410)) OwnFailure(Trouble.WITHDRAWN) else interrupted
                else -> OwnFailure(failure.reason)
            }
        } catch (_: CancellationException) {
            // Fermato da fuori il download, non il lavoro: annullato dall'utente, dalle scadenze o dal telefono.
            currentCoroutineContext().ensureActive()
            return@supervisorScope false
        }
        transfers.downloaded(offer)
    }

    /** Lavoro bloccante fuori dalla coda seriale. Annullarlo chiude la connessione, o una lettura ferma resterebbe lì. */
    private suspend fun <T> blocking(connect: Connect, work: (Connect, () -> Unit) -> T): T = coroutineScope {
        val current = AtomicReference<HttpURLConnection?>()
        val task = async(Dispatchers.IO) {
            work({ url -> connect(url).also(current::set).also { ensureActive() } }, { ensureActive() })
        }
        try {
            task.await()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { runCatching { current.get()?.disconnect() } }
            throw cancelled
        }
    }

    fun consent(enabled: Boolean) {
        store.save(saved.copy(alone = enabled, round = null))
        if (!enabled) automatic?.let(::discard)
        arm()
    }

    /** Un messaggio valido del telefono associato. L'app in corso finisce; al resto del giro pensa lui. */
    fun contact() {
        val quiet = Quiet(mark = store.uptime)
        if (saved.quiet != quiet || saved.round != null) store.save(saved.copy(quiet = quiet, round = null))
        arm()
    }

    /** Il telefono propone qualcosa che il polso accetterebbe: un download automatico gli lascia il posto. */
    fun giveWay() {
        store.save(saved.copy(round = null))
        automatic?.let(::discard)
    }

    /** I due lavori del giro esistono solo col consenso: uno conta il tempo, l'altro aspetta la ricarica. */
    fun arm() {
        if (!saved.alone) return cancelRounds(context)
        scheduleCount(context)
        if (saved.round != null || saved.quiet.due) scheduleRound(context)
        else if (tour == null) cancelRound(context)
    }

    private val ready get() = saved.alone && installer.allowed && (saved.round != null || saved.quiet.due) &&
        checkNotNull(context.getSystemService(BatteryManager::class.java)).isCharging
    private val free get() = saved.request == null && saved.transfer == null

    /** Da ricontrollare dopo ogni attesa: intanto può essere arrivato il telefono, un gesto o un «basta». */
    private fun turn(name: String) = name in saved.round.orEmpty() && ready && free

    /** Dal lavoro in carica. Un indice solo per tutte le app, lo Store per primo, una installazione alla volta. */
    suspend fun runRound() {
        store.refresh()
        if (!ready) return
        // Dopo un riavvio può esserci ancora da finire l'installazione di prima.
        withTimeoutOrNull(SETTLE) { store.state.first { it.request == null && it.transfer == null } }
        val job = currentCoroutineContext().job
        tour = job
        try {
            val listings = wifi.use(free = true) { connect ->
                if (!ready || !free) return@use null
                // Dopo un giorno si ricomincia da tutte, con le rimaste in fondo e nel loro ordine: un'app che non finisce mai
                // terrebbe aperto il giro per sempre.
                if (saved.round == null || saved.quiet.due) store.save(saved.copy(quiet = saved.quiet.round(),
                    round = candidates().sortedBy { saved.round.orEmpty().indexOf(it) }))
                read(saved.round.orEmpty().toSet(), connect)
            } ?: return
            for (name in saved.round.orEmpty()) {
                if (!turn(name)) return
                try {
                    update(name, listings.getValue(name))
                } catch (failure: OwnFailure) {
                    if (failure.trouble == Trouble.NO_WIFI || failure.trouble == Trouble.LOST) throw failure
                    val current = automatic
                    if (current != null) store.finish(current.offer, WirePhase.FAILED, failure.reason, trouble = failure.trouble)
                    else if (failure.reason == Reason.SPACE) store.save(saved.withNotice(name, failure.reason))
                }
                store.save(saved.copy(round = saved.round?.minus(name)))
            }
            store.save(saved.copy(round = null))
        } catch (failure: OwnFailure) {
            automatic?.takeIf { it.status.phase == WirePhase.RECEIVING }?.let(::postpone)
            // Senza Wi-Fi il giro non comincia o riprende più tardi da dov'era. Un indice che non si legge lo chiude.
            if (failure.trouble != Trouble.NO_WIFI && failure.trouble != Trouble.LOST) store.save(saved.copy(round = null))
        } finally {
            if (tour == job) tour = null
        }
    }

    /** Se non è bastato il tempo che Android concede, quest'app si lascia a domani. */
    fun roundStopped(late: Boolean) {
        val current = automatic?.takeIf { it.status.phase == WirePhase.RECEIVING } ?: return
        postpone(current)
        if (late) store.save(saved.copy(round = saved.round?.minus(current.offer.packageName)))
    }

    /** In fondo al giro: con la rete che cade sempre su quest'app, o una carica troppo corta, le altre non la aspettano. */
    private fun postpone(current: Transfer) {
        discard(current)
        val name = current.offer.packageName
        store.save(saved.copy(round = saved.round?.let { it - name + name }))
    }

    private fun candidates(): List<String> = installable.filter { installer.installed(it) != null }
        .sortedByDescending { it == context.packageName }

    private suspend fun update(name: String, listing: Listing) {
        val installed = installer.installed(name) ?: return
        // Aspetta già una conferma: scaricarla di nuovo non servirebbe.
        if (installer.sessions[name]?.phase?.active == true) return
        val entry = store.state.value.catalog?.apps?.find { it.packageName == name }
        val channel = saved.channels[name] ?: entry?.channel ?: ReleaseChannel.STABLE
        val release = listing.release(channel)
        if (release.versionCode <= installed.versionCode) return
        val offer = offer(WearIds.newOperationId(), name, release, channel, manual = false)
        admit(offer, release)
        if (!installer.managed(name)) {
            // Una presa in carico chiede una conferma: si mostra come aggiornamento e aspetta un gesto.
            val found = CatalogEntry(entry?.id ?: name, name, entry?.name ?: appName(name), offer.versionName,
                release.versionCode, release.sizeBytes, entry?.description.orEmpty(), entry?.iconUrl.orEmpty(), channel)
            store.save(saved.copy(found = saved.found + (name to found)))
            return
        }
        if (!wifi.use(free = true) { connect -> turn(name) && fetch(offer, listing, release, connect) }) return
        // A parte: fermare l'installazione non deve fermare il giro.
        supervisorScope { launch { transfers.runInstall(offer.operationId) }.join() }
        withTimeoutOrNull(SETTLE) {
            store.state.first { state ->
                state.transfer?.offer != offer && state.sessions.none {
                    it.offer == offer && (it.phase == Phase.WRITING || it.phase == Phase.COMMITTED)
                }
            }
        }
    }
}

private const val SETTLE = 2 * 60_000L
