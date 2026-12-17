package com.pampa.store.wear

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.AtomicFile
import androidx.core.util.writeText
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Phase as WirePhase
import java.io.File
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

private val unsuccessful = setOf(WirePhase.DECLINE, WirePhase.FAILED, WirePhase.CANCELLED)

@Serializable
internal data class PendingRequest(
    val message: InstallRequest,
    val packageName: String,
    val expires: Long,
    /** Il telefono non c'era: aspetta il Wi-Fi e [InstallRequest] non è partita per nessuno. */
    val own: Boolean = false,
    /** Il limite di un download già cominciato e interrotto. Ripartire da zero non lo allunga. */
    val deadline: Long? = null,
)

@Serializable
internal data class Receipt(
    val node: String,
    val status: Status,
    val expires: Long,
    val sent: Boolean = false,
    /** Annullata dall'utente su questo orologio: il telefono deve saperlo anche se il Cancel si è perso. */
    val byUser: Boolean = false,
)

@Serializable
internal data class StoreRecord(
    val watch: String,
    val node: String? = null,
    val common: Set<String> = emptySet(),
    val catalog: Catalog? = null,
    val updated: Long = 0,
    /** Gli aggiornamenti portati dal telefono vicino, accesi di serie. Un'app non ancora gestita chiede sempre una conferma. */
    val automatic: Boolean = true,
    val channels: Map<String, ReleaseChannel> = emptyMap(),
    val request: PendingRequest? = null,
    val transfer: Transfer? = null,
    val receipts: Map<String, Receipt> = emptyMap(),
    val news: Map<String, Offer> = emptyMap(),
    val notices: Map<String, Reason?> = emptyMap(),
    val schema: Int = 1,
    /** Motivi che il protocollo non ha, accanto a [notices]. Si scrivono solo con [withNotice] e [withoutNotice]. */
    val troubles: Map<String, Trouble> = emptyMap(),
    /** Il consenso ad aggiornare senza telefono. Distinto da [automatic] e, al contrario, spento di serie. */
    val alone: Boolean = false,
    val quiet: Quiet = Quiet(),
    /** Le app ancora da guardare in un giro cominciato. */
    val round: List<String>? = null,
    /** Aggiornamenti trovati dal polso che aspettano un gesto. Valgono fino al prossimo catalogo del telefono. */
    val found: Map<String, CatalogEntry> = emptyMap(),
)

internal fun StoreRecord.withNotice(name: String, reason: Reason?, trouble: Trouble? = null) = copy(
    notices = notices + (name to reason), troubles = if (trouble == null) troubles - name else troubles + (name to trouble))

internal fun StoreRecord.withoutNotice(name: String) = copy(notices = notices - name, troubles = troubles - name)

/** Il catalogo del telefono con le versioni più nuove trovate intanto dal polso. */
internal fun StoreRecord.shown(): Catalog? {
    if (found.isEmpty()) return catalog
    val known = catalog?.apps.orEmpty()
    val apps = known.map { app -> found[app.packageName]?.takeIf { it.versionCode > app.versionCode } ?: app } +
        found.values.filter { app -> known.none { it.packageName == app.packageName } }
    return (catalog ?: Catalog()).copy(apps = apps)
}

internal data class StoreState(
    val catalog: Catalog? = null,
    val updated: Long = 0,
    val allowed: Boolean = false,
    val notificationsAllowed: Boolean = false,
    val automatic: Boolean = true,
    val channels: Map<String, ReleaseChannel> = emptyMap(),
    val installed: List<InventoryEntry> = emptyList(),
    val request: PendingRequest? = null,
    val transfer: Transfer? = null,
    val sessions: List<InstallSession> = emptyList(),
    val news: List<Offer> = emptyList(),
    val notices: Map<String, Reason?> = emptyMap(),
    val troubles: Map<String, Trouble> = emptyMap(),
    val alone: Boolean = false,
)

internal fun InstallSession.status(): Status {
    val step = when (phase) {
        Phase.WRITING, Phase.COMMITTED -> WirePhase.INSTALLING
        Phase.CONFIRM, Phase.RESUMABLE -> WirePhase.AWAITING_CONFIRMATION
        Phase.INSTALLED -> WirePhase.INSTALLED
        Phase.ABORTED -> if (reason == null) WirePhase.CANCELLED else WirePhase.FAILED
        Phase.SUPERSEDED, Phase.INTERRUPTED, Phase.FAILED -> WirePhase.FAILED
    }
    return Status(offer.watchInstallId, offer.operationId, step,
        if (step == WirePhase.FAILED) reason ?: Reason.INSTALLER else null,
        progress = if (step == WirePhase.INSTALLED) 1f else 0f)
}

/** Tutte le transizioni passano sulla coda IO seriale dell'Application, anche ad app chiusa. */
internal class WatchStore(
    val context: Context,
    val scope: CoroutineScope,
    private val link: PhoneLink,
    val trust: WatchTrust = watchTrust,
    source: ReleaseSource = releaseSource(context),
    wifi: Wifi = AndroidWifi(context),
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val state = MutableStateFlow(StoreState())
    val installer by lazy { WearPackageInstaller(context, trust, ::installedEvent) }
    private val directory get() = context.noBackupFilesDir
    private val identity by lazy { WearIds.watchInstallId(directory) }
    private val registry by lazy { AtomicFile(File(directory, "watch-store.json")) }
    lateinit var saved: StoreRecord
        private set
    private val transfers = Transfers(this)
    val autonomy = Autonomy(this, transfers, source, wifi)
    private val incoming = Mutex()
    private val outgoing = Dispatchers.IO.limitedParallelism(1)
    private var sent: Job? = null
    private var requestTimer: Job? = null
    private var confirmations: Job? = null
    private var fetch = 0
    val now get() = clock()
    val uptime get() = elapsed()

    fun start() {
        val read = runCatching { diskJson.decodeFromString<StoreRecord>(registry.readFully().decodeToString()) }.getOrNull()
        saved = read?.takeIf { it.watch == identity.id && it.schema == 1 }
            // Un registro che c'è ma non si legge non riaccende ciò che l'utente può aver spento.
            ?: StoreRecord(identity.id, automatic = read?.automatic ?: !registry.baseFile.exists())
        saved.transfer?.let { current ->
            val offer = current.offer
            if (saved.node == null && !current.own || offer.watchInstallId != identity.id || WearCodec.encode(offer) == null ||
                offer.packageName !in installable || current.status.operationId != offer.operationId ||
                current.status.watchInstallId != identity.id) saved = saved.copy(transfer = null)
        }
        installer.sessions.values.filter { it.phase.active && it.offer.watchInstallId != identity.id }
            .forEach { installer.cancel(it.offer.operationId) }
        // Un processo nuovo non è un permesso appena dato.
        state.value = state.value.copy(notificationsAllowed = notificationsGranted())
        refresh()
        transfers.restore()
        autonomy.restore()
        scheduleRequest()
        for (session in installer.sessions.values) {
            // La ricevuta di una sessione conclusa scade dopo un giorno: senza non va annunciata di nuovo.
            if (!session.phase.active && session.expires <= now) continue
            if (session.offer.watchInstallId == identity.id && saved.receipts[session.offer.operationId]?.status != session.status()) {
                installedEvent(session)
            }
        }
    }

    fun save(record: StoreRecord, durable: Boolean = false): Boolean {
        try {
            registry.writeText(diskJson.encodeToString(record))
        } catch (error: IOException) {
            android.util.Log.w("PampaStore", "Registro non scrivibile (${error.javaClass.simpleName})")
            if (durable) return false
        }
        val requestChanged = saved.request != record.request
        saved = record
        if (requestChanged) scheduleRequest()
        state.value = state.value.copy(
            catalog = saved.shown(), updated = saved.updated, automatic = saved.automatic, alone = saved.alone,
            channels = saved.channels,
            notices = saved.notices, troubles = saved.troubles, request = saved.request, transfer = state.value.transfer?.takeIf {
                it.offer == saved.transfer?.offer && it.status.phase == WirePhase.RECEIVING &&
                    saved.transfer?.status?.phase == WirePhase.RECEIVING
            } ?: saved.transfer,
            news = saved.news.values.filter { offer ->
                state.value.installed.any { it.packageName == offer.packageName && it.versionCode == offer.versionCode }
            },
        )
        return true
    }

    fun refresh(announcePermission: Boolean = false) {
        installer.reconcile(retry = saved.transfer?.offer)
        checkDeadlines()
        val changed = state.value.allowed != installer.allowed
        val installed = visiblePackages.mapNotNull(installer::installed)
        val notifications = notificationsGranted()
        val newlyGranted = notifications && !state.value.notificationsAllowed
        state.value = state.value.copy(allowed = installer.allowed, installed = installed, notificationsAllowed = notifications,
            sessions = installer.sessions.values.filter { it.offer.watchInstallId == identity.id })
        if (newlyGranted) state.value.sessions.filter { it.phase == Phase.CONFIRM || it.phase == Phase.RESUMABLE }
            .forEach { runCatching { notifyInstall(context, it) } }
        save(saved.copy(receipts = saved.receipts.filterValues { it.expires > now }, quiet = saved.quiet.at(uptime)))
        autonomy.arm()
        if (changed && announcePermission) saved.node?.let(::greet)
        scheduleConfirmations()
    }

    /** Dopo il proprio aggiornamento: il telefono ha ancora la versione di prima. */
    fun replaced() {
        refresh()
        saved.node?.let(::greet)
    }

    private fun notificationsGranted() =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun scheduleRequest() {
        requestTimer?.cancel()
        val pending = saved.request ?: return
        requestTimer = scope.launch {
            while (saved.request == pending) {
                val remaining = pending.expires - now
                if (remaining <= 0) {
                    cancel(pending.message.operationId, reason = Reason.EXPIRED)
                    return@launch
                }
                delay(remaining)
            }
        }
    }

    private fun checkDeadlines() {
        saved.request?.takeIf { it.expires <= now }?.let { cancel(it.message.operationId, reason = Reason.EXPIRED) }
        transfers.checkTime()
    }

    private fun scheduleConfirmations() {
        confirmations?.cancel()
        val deadline = installer.sessions.values.filter { it.phase.active && it.phase != Phase.WRITING }
            .minOfOrNull { it.expires } ?: return
        confirmations = scope.launch {
            delay((deadline - now).coerceAtLeast(100))
            refresh()
        }
    }

    fun send(node: String, message: WearMessage) {
        if (node == NOBODY) return
        val bytes = WearCodec.encode(message) ?: return
        sent = scope.launch(outgoing) {
            val ok = runCatching { link.send(node, message.endpoint.path, bytes) }.isSuccess
            if (!ok && message is InstallRequest) scope.launch {
                if (saved.request?.message == message) cancel(message.operationId, reason = Reason.NETWORK)
            }
            if (message is Status && message.phase != WirePhase.RECEIVING) scope.launch {
                val receipt = saved.receipts[message.operationId]
                val transfer = saved.transfer
                if (ok && receipt?.status == message && !receipt.sent) {
                    save(saved.copy(receipts = saved.receipts + (message.operationId to receipt.copy(sent = true))))
                } else if (!ok && message.phase == WirePhase.ACCEPT && transfer?.status == message &&
                    state.value.transfer?.status == message) {
                    finish(transfer.offer, WirePhase.FAILED, Reason.NETWORK)
                }
            }
        }
    }

    suspend fun flush() {
        withTimeoutOrNull(4000) { sent?.join() }
    }

    private suspend fun nearby(node: String) = withContext(Dispatchers.IO) {
        runCatching { link.nearby(node) }.getOrDefault(false)
    }

    suspend fun message(node: String, path: String, bytes: ByteArray): Unit = incoming.withLock {
        if (path == Endpoint.HELLO_REQUEST.path && saved.node != null && saved.node != node &&
            (saved.serving || nearby(checkNotNull(saved.node)))) return
        val near = nearby(node)
        checkDeadlines()
        val message = saved.message(node, path, bytes, near) ?: return
        autonomy.contact()
        when (message) {
            is HelloRequest -> {
                val same = saved.node == node
                save(saved.copy(node = node, common = Capabilities.negotiate(capabilities, message.capabilities),
                    catalog = if (same) saved.catalog else null, updated = if (same) saved.updated else 0))
                refresh()
                greet(node)
                fetchCatalog(node)
            }
            is Offer -> transfers.accept(node, message)
            is Cancel -> cancel(message.operationId, from = node)
            else -> Unit
        }
    }

    private fun greet(node: String) {
        hello(node)
        states(node)
        // Per ultimo: con l'inventario il telefono decide gli aggiornamenti automatici.
        inventory(node)
    }

    /** Ciò che il polso crede consegnato può essersi perso. Un'installazione riuscita la dice l'inventario: ripeterla
     *  farebbe tornare «installata» un'app che intanto l'utente ha tolto e sta installando di nuovo. */
    private fun states(node: String) {
        val active = installer.sessions.values.filter { it.phase.active && it.node == node &&
            it.offer.watchInstallId == identity.id }.map { it.status() }
        val receipts = saved.receipts.values.filter { it.node == node }
        val unsent = receipts.filterNot { it.sent }
        val closed = receipts.filter { it.status.phase in unsuccessful }.takeLast(16)
        // Lo stato da solo non dice chi ha annullato, e il telefono può aver già cambiato ID.
        closed.filter { it.byUser }.forEach { send(node, Cancel(identity.id, it.status.operationId)) }
        (listOfNotNull(state.value.transfer?.takeIf { !it.own }?.status) + active + (unsent + closed).map { it.status }).distinct()
            .forEach { send(node, it) }
    }

    private fun hello(node: String) {
        send(node, Hello(identity.id, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(),
            Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.toList(), installer.allowed, saved.automatic,
            capabilities, identityRegenerated = identity.regenerated))
    }

    private fun inventory(node: String) {
        if (Capabilities.INVENTORY in saved.common) {
            send(node, Inventory(identity.id, state.value.installed.filter {
                it.signers.isNotEmpty() && it.versionCode > 0
            }))
        }
    }

    suspend fun catalogChanged(node: String, path: String) {
        if (path == WearPaths.catalog(identity.id)) fetchCatalog(node)
    }

    private suspend fun fetchCatalog(node: String) {
        if (node != saved.node || Capabilities.CATALOG !in saved.common) return
        val ticket = ++fetch
        val path = WearPaths.catalog(identity.id)
        val bytes = withContext(Dispatchers.IO) { runCatching { link.catalog(node, path) }.getOrNull() } ?: return
        if (ticket == fetch) data(node, Endpoint.CATALOG.path, bytes)
    }

    fun data(node: String, path: String, bytes: ByteArray) {
        val catalog = saved.data(node, path, bytes) ?: return
        val visible = catalog.apps.filter { it.packageName in installable || it.packageName in appNames }
        val next = catalog.copy(apps = visible)
        if (saved.catalog != next) save(saved.copy(catalog = next, updated = now, found = emptyMap()))
    }

    fun automatic(enabled: Boolean) {
        save(saved.copy(automatic = enabled))
        saved.node?.let(::greet)
    }

    fun channel(name: String, value: ReleaseChannel?) {
        if (name !in installable) return
        val channels = if (value == null) saved.channels - name else saved.channels + (name to value)
        save(saved.copy(channels = channels))
    }

    fun dismiss(name: String) {
        save(saved.withoutNotice(name))
    }

    /** Con il telefono vicino consegna lui. Altrimenti il polso scarica da sé. */
    suspend fun request(app: CatalogEntry) {
        fun problem(reason: Reason) {
            save(saved.withNotice(app.packageName, reason))
        }
        checkDeadlines()
        val node = saved.node
        if (app !in saved.shown()?.apps.orEmpty() || app.packageName !in installable) return problem(Reason.POLICY)
        if (!installer.allowed) return problem(Reason.PERMISSION)
        val near = node != null && nearby(node)
        if (near && Capabilities.INSTALL_REQUEST !in saved.common) return problem(Reason.NETWORK)
        if (node != saved.node || app !in saved.shown()?.apps.orEmpty()) return problem(Reason.UNAVAILABLE)
        if (saved.request?.packageName == app.packageName) return
        if (saved.request != null || saved.transfer != null || installer.sessions[app.packageName]?.phase?.active == true) return problem(Reason.BUSY)
        val channel = saved.channels[app.packageName] ?: app.channel
        if (node == null || !near) return autonomy.request(app, channel)
        val message = InstallRequest(identity.id, WearIds.newOperationId(), app.id, channel, saved.catalog?.revision.orEmpty())
        val pending = PendingRequest(message, app.packageName, now + 15 * 60_000)
        if (!save(saved.copy(request = pending).withoutNotice(app.packageName), durable = true))
            return problem(Reason.SPACE)
        send(node, message)
    }

    suspend fun channel(node: String, path: String, receive: (File) -> Unit, close: () -> Unit, key: Any? = null) {
        if (!nearby(node)) return transfers.refuse(key, close)
        checkDeadlines()
        transfers.open(node, path, key, receive, close)
    }

    fun inputClosed(node: String, path: String, normal: Boolean, key: Any? = null, close: () -> Unit = {}) =
        transfers.inputClosed(node, path, normal, key, close)

    suspend fun runInstall(id: String) = transfers.runInstall(id)

    fun replacingRequest(id: String): StoreRecord {
        val pending = saved.request ?: return saved
        val old = pending.message.operationId
        if (old == id) return saved.copy(request = null)
        // Il telefono ha già sostituito il tentativo. Conserviamo l'ID solo per riconoscere messaggi tardivi.
        val cancelled = Status(saved.watch, old, WirePhase.CANCELLED)
        val receipt = Receipt(checkNotNull(saved.node), cancelled, now + CONFIRM_WINDOW, sent = true)
        return saved.copy(request = null, receipts = saved.receipts + (old to receipt))
    }

    fun finish(offer: Offer, phase: WirePhase, reason: Reason? = null, replaceRequest: Boolean = false,
        trouble: Trouble? = null) {
        val own = saved.transfer?.let { it.own && it.offer == offer } == true
        val node = if (own) NOBODY else saved.node ?: return
        val status = Status(identity.id, offer.operationId, phase, reason)
        if (saved.transfer?.offer == offer) transfers.removeCopy(offer)
        // Anche il timer vede lo stallo, e le parole del protocollo parlano del telefono.
        val why = trouble ?: Trouble.STALLED.takeIf { own && reason == Reason.STALLED }
        val show = offer.packageName in installable && when {
            // L'app c'è già: può averla scaricata il polso mentre il telefono era lontano.
            reason == Reason.ALREADY_INSTALLED -> false
            offer.manual -> true
            // Di notte nessuno aspetta: ciò che si risolve da solo al prossimo giro non diventa un avviso.
            own -> reason !in setOf(Reason.NETWORK, Reason.STALLED, Reason.UNAVAILABLE, Reason.EXPIRED, Reason.BATTERY)
            else -> phase != WirePhase.DECLINE
        }
        remember(node, status, offer.expiresAtEpochMs, replaceRequest) {
            if (show) withNotice(offer.packageName, reason, why) else this
        }
        send(node, status)
        // Con l'inventario il telefono chiude la sua riga come installata.
        if (reason == Reason.ALREADY_INSTALLED) inventory(node)
    }

    private fun remember(node: String, status: Status, expires: Long, replaceRequest: Boolean = false,
        notice: StoreRecord.() -> StoreRecord = { this }) {
        val id = status.operationId
        val base = if (replaceRequest) replacingRequest(id) else saved
        val request = base.request?.takeUnless { it.message.operationId == id }
        val transfer = base.transfer?.takeUnless { it.offer.operationId == id }
        if (transfer == null) saved.transfer?.offer?.let(transfers::end)
        val receipt = Receipt(node, status, maxOf(expires, now + CONFIRM_WINDOW), sent = node == NOBODY)
        save(base.copy(transfer = transfer, request = request,
            receipts = base.receipts.filterValues { it.expires > now } + (id to receipt)).notice())
    }

    fun installedEvent(session: InstallSession) {
        val offer = session.offer
        if (offer.watchInstallId != identity.id) return
        val status = session.status()
        val installed = if (session.phase == Phase.INSTALLED) visiblePackages.mapNotNull(installer::installed)
            else state.value.installed
        state.value = state.value.copy(
            sessions = installer.sessions.values.filter { it.offer.watchInstallId == identity.id }, installed = installed,
        )
        if (session.phase == Phase.INSTALLED) {
            save(saved.copy(news = saved.news + (offer.packageName to offer.copy(versionName = session.version))))
        }
        if (session.phase == Phase.WRITING) {
            if (!transfers.update(offer, WirePhase.INSTALLING)) throw Rejected(Reason.SPACE)
            return
        }
        val old = saved.receipts[status.operationId]?.status
        transfers.removeCopy(offer)
        if (status != old || saved.transfer?.offer == offer) {
            val announced = saved.transfer?.status == status
            remember(session.node, status, offer.expiresAtEpochMs) {
                if (session.phase.active || session.phase == Phase.INSTALLED) withoutNotice(offer.packageName)
                else withNotice(offer.packageName, session.reason)
            }
            if (!announced) send(session.node, status)
            // Di un'installazione del polso il telefono vede solo il risultato.
            if (session.phase == Phase.INSTALLED) (if (session.node == NOBODY) saved.node else session.node)?.let(::inventory)
        }
        scheduleConfirmations()
        runCatching { notifyInstall(context, session) }
    }

    /** L'ultimo stato di un'operazione, anche già chiusa. */
    fun known(node: String, id: String): Status? =
        state.value.transfer?.takeIf { !it.own }?.status?.takeIf { it.operationId == id }
        ?: saved.receipts[id]?.takeIf { it.node == node }?.status
        ?: installer.sessions.values.find { it.offer.operationId == id && it.node == node }?.status()

    fun cancel(id: String, from: String? = null, reason: Reason? = null) {
        val session = installer.sessions.values.find { it.offer.operationId == id && it.phase.active }
        val transfer = saved.transfer?.takeIf { it.offer.operationId == id }
        val request = saved.request?.takeIf { it.message.operationId == id }
        val own = session?.let { it.node == NOBODY } ?: (transfer?.own == true || request?.own == true)
        val node = if (own) NOBODY else session?.node ?: saved.node ?: return
        if (from != null && from != node) return
        if (session == null && transfer == null && request == null) {
            if (from == null) return
            // L'annullamento può superare la sua offerta: ricordarlo evita di accettarla dopo.
            val status = known(from, id) ?: if (id in saved.receipts) return else
                Status(identity.id, id, WirePhase.CANCELLED).also { remember(from, it, now) }
            return send(from, status)
        }
        if (session != null && session.offer.watchInstallId != identity.id) return
        if (own) autonomy.stopped(id, manual = (session?.offer ?: transfer?.offer)?.manual != false)
        if (from == null) send(node, Cancel(identity.id, id))
        when {
            session != null -> {
                if (session.phase == Phase.WRITING) transfers.stop()
                installer.cancel(id)
            }
            transfer != null -> {
                transfers.stop()
                finish(transfer.offer, WirePhase.CANCELLED)
            }
            request != null -> {
                val status = Status(identity.id, id, WirePhase.CANCELLED)
                val cause = reason ?: if (from != null) Reason.UNAVAILABLE else null
                remember(node, status, request.expires) {
                    if (cause == null) this else withNotice(request.packageName, cause)
                }
                send(node, status)
            }
        }
        val receipt = saved.receipts[id]
        // Una richiesta scaduta non è una scelta: ripeterla fermerebbe l'aggiornamento automatico che arriva dopo.
        if (from == null && reason == null && receipt?.status?.phase == WirePhase.CANCELLED) {
            save(saved.copy(receipts = saved.receipts + (id to receipt.copy(byUser = true))))
        }
    }
}
