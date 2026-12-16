package com.pampa.store.wear

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.util.AtomicFile
import androidx.core.util.writeText
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Phase as WirePhase
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
internal data class Transfer(val offer: Offer, val status: Status)

@Serializable
internal data class PendingRequest(val message: InstallRequest, val packageName: String, val expires: Long)

@Serializable
private data class Receipt(val node: String, val status: Status, val expires: Long, val sent: Boolean = false)

@Serializable
private data class StoreRecord(
    val watch: String,
    val node: String? = null,
    val common: Set<String> = emptySet(),
    val catalog: Catalog? = null,
    val updated: Long = 0,
    val automatic: Boolean = false,
    val channels: Map<String, ReleaseChannel> = emptyMap(),
    val inherited: Map<String, ReleaseChannel> = emptyMap(),
    val request: PendingRequest? = null,
    val transfer: Transfer? = null,
    val receipts: Map<String, Receipt> = emptyMap(),
    val news: Map<String, Offer> = emptyMap(),
    val notices: Map<String, Reason?> = emptyMap(),
    val dismissed: Map<String, String> = emptyMap(),
    val schema: Int = 1,
)

internal data class StoreState(
    val catalog: Catalog? = null,
    val updated: Long = 0,
    val allowed: Boolean = false,
    val notificationsAllowed: Boolean = false,
    val automatic: Boolean = false,
    val channels: Map<String, ReleaseChannel> = emptyMap(),
    val inherited: Map<String, ReleaseChannel> = emptyMap(),
    val installed: List<InventoryEntry> = emptyList(),
    val request: PendingRequest? = null,
    val transfer: Transfer? = null,
    val sessions: List<InstallSession> = emptyList(),
    val news: List<Offer> = emptyList(),
    val notices: Map<String, Reason?> = emptyMap(),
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
    private val context: Context,
    private val scope: CoroutineScope,
    private val link: PhoneLink,
    private val trust: WatchTrust = watchTrust,
) {
    val state = MutableStateFlow(StoreState())
    val installer by lazy { WearPackageInstaller(context, trust, ::installedEvent) }
    private val directory get() = context.noBackupFilesDir
    private val identity by lazy { WearIds.watchInstallId(directory) }
    private val registry by lazy { AtomicFile(File(directory, "watch-store.json")) }
    private lateinit var saved: StoreRecord
    private lateinit var delivery: Delivery
    private val outgoing = Dispatchers.IO.limitedParallelism(1)
    private var sent: Job? = null
    private var timeout: Job? = null
    private var confirmations: Job? = null
    private var receiving: Job? = null
    private var fetch = 0
    private val now get() = System.currentTimeMillis()

    fun start() {
        saved = runCatching { diskJson.decodeFromString<StoreRecord>(registry.readFully().decodeToString()) }
            .getOrNull()?.takeIf { it.watch == identity.id && it.schema == 1 } ?: StoreRecord(identity.id)
        delivery = Delivery(identity, saved.node, saved.common, saved.catalog)
        installer.sessions.values.filter { it.phase.active && it.offer.watchInstallId != identity.id }
            .forEach { installer.cancel(it.offer.operationId) }
        directory.listFiles().orEmpty().filter { it.name.endsWith("-part.apk") }.forEach { it.delete() }
        refresh()
        val previous = saved.transfer
        if (previous != null) {
            val offer = previous.offer
            val session = installer.sessions[offer.packageName]
            when {
                session?.offer?.operationId == offer.operationId -> installedEvent(session)
                offer.expiresAtEpochMs <= now -> finish(offer, WirePhase.FAILED, Reason.EXPIRED)
                previous.status.phase in listOf(WirePhase.VERIFYING, WirePhase.INSTALLING) &&
                    offer.watchInstallId == identity.id && WearCodec.encode(offer) != null &&
                    offer.packageName in installable && cached(offer).isFile && saved.node != null -> {
                    delivery.restoreVerified(offer)
                    schedule(offer.expiresAtEpochMs)
                    receiving = scope.launch { verifyAndInstall(offer, cached(offer)) }
                }
                else -> finish(offer, WirePhase.FAILED, Reason.NETWORK)
            }
        }
        saved.request?.let { schedule(it.expires) }
        for (session in installer.sessions.values) {
            if (session.offer.watchInstallId == identity.id && saved.receipts[session.offer.operationId]?.status != session.status()) {
                installedEvent(session)
            }
        }
    }

    private fun save(record: StoreRecord) {
        registry.writeText(diskJson.encodeToString(record))
        saved = record
        state.value = state.value.copy(
            catalog = saved.catalog, updated = saved.updated, automatic = saved.automatic,
            channels = saved.channels, inherited = saved.inherited,
            notices = saved.notices, request = saved.request, transfer = state.value.transfer?.takeIf {
                it.offer == saved.transfer?.offer && saved.transfer?.status?.phase == WirePhase.ACCEPT
            } ?: saved.transfer,
            news = saved.news.values.filter { offer ->
                state.value.installed.any { it.packageName == offer.packageName && it.versionCode == offer.versionCode }
            },
        )
    }

    fun refresh(announcePermission: Boolean = false) {
        installer.reconcile()
        val changed = state.value.allowed != installer.allowed
        val installed = visiblePackages.mapNotNull(installer::installed)
        state.value = state.value.copy(allowed = installer.allowed, installed = installed,
            notificationsAllowed = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
            sessions = installer.sessions.values.filter { it.offer.watchInstallId == identity.id })
        save(saved.copy(receipts = saved.receipts.filterValues { it.expires > now }))
        if (changed && announcePermission) saved.node?.let(::greet)
        scheduleConfirmations()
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

    private fun schedule(expires: Long) {
        timeout?.cancel()
        timeout = scope.launch {
            delay((expires - now).coerceAtLeast(1))
            saved.request?.let { cancel(it.message.operationId, reason = Reason.EXPIRED) }
            saved.transfer?.offer?.let { offer ->
                receiving?.cancel()
                finish(offer, WirePhase.FAILED, Reason.EXPIRED)
            }
        }
    }

    private fun send(node: String, message: WearMessage) {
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

    suspend fun message(node: String, path: String, bytes: ByteArray) {
        if (path == Endpoint.HELLO_REQUEST.path && saved.node != null && saved.node != node &&
            (saved.request != null || saved.transfer != null || nearby(checkNotNull(saved.node)))) return
        when (val message = delivery.message(node, path, bytes, nearby(node))) {
            is HelloRequest -> {
                save(saved.copy(node = node, common = delivery.common, catalog = delivery.catalog,
                    updated = if (delivery.catalog == null) 0 else saved.updated))
                refresh()
                greet(node)
                saved.receipts.values.filter { it.node == node && !it.sent }.forEach { send(node, it.status) }
                fetchCatalog(node)
            }
            is Offer -> accept(node, message)
            is Cancel -> cancel(message.operationId, from = node)
            else -> Unit
        }
    }

    private fun greet(node: String) {
        send(node, Hello(identity.id, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(),
            Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.toList(), installer.allowed, saved.automatic,
            capabilities, identityRegenerated = identity.regenerated))
        inventory(node)
    }

    private fun inventory(node: String) {
        if (Capabilities.INVENTORY in saved.common) {
            send(node, Inventory(identity.id, state.value.installed.filter {
                it.signers.isNotEmpty() && it.versionCode > 0
            }))
        }
    }

    private val catalogPath get() = WatchCatalogPath.forWatch(identity.id, saved.common)

    suspend fun catalogChanged(node: String, path: String) {
        if (Capabilities.CATALOG in saved.common && path == catalogPath) fetchCatalog(node)
    }

    private suspend fun fetchCatalog(node: String) {
        if (node != saved.node || Capabilities.CATALOG !in saved.common) return
        val ticket = ++fetch
        val path = catalogPath
        val bytes = withContext(Dispatchers.IO) { runCatching { link.catalog(node, path) }.getOrNull() } ?: return
        if (ticket == fetch) data(node, Endpoint.CATALOG.path, bytes)
    }

    fun data(node: String, path: String, bytes: ByteArray) {
        val catalog = delivery.data(node, path, bytes) ?: return
        val visible = catalog.apps.filter { it.packageName in installable || it.packageName in appNames }
        delivery.catalog = catalog.copy(apps = visible)
        if (saved.catalog != delivery.catalog) save(saved.copy(catalog = delivery.catalog, updated = now))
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
        val completed = installer.sessions[name]?.takeUnless { it.phase.active }
        val dismissed = if (completed == null) saved.dismissed else saved.dismissed + (name to completed.offer.operationId)
        save(saved.copy(notices = saved.notices - name, dismissed = dismissed))
    }

    /** Punto di scelta della fonte. O7 potrà offrire qui il download autonomo. */
    suspend fun request(app: CatalogEntry) {
        fun problem(reason: Reason) {
            save(saved.copy(notices = saved.notices + (app.packageName to reason)))
        }
        val node = saved.node
        if (app !in saved.catalog?.apps.orEmpty() || app.packageName !in installable) return problem(Reason.POLICY)
        if (!installer.allowed) return problem(Reason.PERMISSION)
        if (node == null || Capabilities.INSTALL_REQUEST !in saved.common || !nearby(node)) return problem(Reason.NETWORK)
        if (node != saved.node || app !in saved.catalog?.apps.orEmpty()) return problem(Reason.UNAVAILABLE)
        if (saved.request != null || saved.transfer != null || busy(app.packageName)) return problem(Reason.BUSY)
        val channel = saved.channels[app.packageName] ?: saved.inherited[app.packageName] ?: ReleaseChannel.STABLE
        val message = InstallRequest(identity.id, WearIds.newOperationId(), app.id, channel, saved.catalog?.revision.orEmpty())
        val pending = PendingRequest(message, app.packageName, now + 15 * 60_000)
        save(saved.copy(request = pending, notices = saved.notices - app.packageName))
        schedule(pending.expires)
        send(node, message)
    }

    private fun busy(name: String) = installer.sessions[name]?.phase?.active == true

    private fun accept(node: String, offer: Offer) {
        val id = offer.operationId
        if (saved.transfer?.offer?.operationId == id || id in saved.receipts ||
            installer.sessions.values.any { it.offer.operationId == id }) return
        val pending = saved.request
        if (saved.receipts.size >= 256 && saved.receipts.values.none { it.expires <= now }) {
            send(node, Status(identity.id, id, WirePhase.DECLINE, Reason.BUSY))
            return
        }
        val name = offer.packageName
        if (pending?.message?.operationId == id && (!offer.manual || pending.packageName != name ||
                pending.message.channel != offer.channel || pending.message.catalogRevision != offer.catalogRevision)) return
        if (name !in installable) return finish(offer, WirePhase.DECLINE, Reason.PACKAGE)
        val battery = checkNotNull(context.getSystemService(BatteryManager::class.java))
        val policy = OfferPolicy(now, installer.allowed, saved.automatic, directory.usableSpace,
            battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), battery.isCharging,
            installer.installed(name)?.versionCode, saved.channels[name])
        val reason = when {
            saved.transfer != null || busy(name) || pending != null && pending.message.operationId != id -> Reason.BUSY
            pending != null && pending.expires <= now -> Reason.EXPIRED
            else -> policy.decline(offer)
        }
        if (reason != null) {
            finish(offer, WirePhase.DECLINE, reason)
            return
        }
        val accepted = Status(identity.id, id, WirePhase.ACCEPT)
        save(saved.copy(transfer = Transfer(offer, accepted), request = null,
            inherited = saved.inherited + (name to offer.channel)))
        dismiss(name)
        delivery.offer = offer
        schedule(offer.expiresAtEpochMs)
        send(node, accepted)
    }

    private fun update(offer: Offer, phase: WirePhase, progress: Float = 0f) {
        val current = saved.transfer ?: return
        if (offer != current.offer || phase == WirePhase.RECEIVING &&
            current.status.phase !in listOf(WirePhase.ACCEPT, WirePhase.RECEIVING)) return
        val status = Status(identity.id, offer.operationId, phase, progress = progress)
        val next = current.copy(status = status)
        if (phase != WirePhase.RECEIVING) save(saved.copy(transfer = next))
        else state.value = state.value.copy(transfer = next)
        send(checkNotNull(saved.node), status)
    }

    suspend fun channel(node: String, path: String, open: () -> InputStream, close: () -> Unit) {
        val offer = if (nearby(node)) delivery.claim(node, path, now) else null
        if (offer == null) {
            runCatching(close)
            return
        }
        val file = File(directory, "${offer.operationId}-part.apk")
        receiving = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                update(offer, WirePhase.RECEIVING)
                receiveApk(file, offer.sizeBytes, open, close) { progress ->
                    scope.launch { update(offer, WirePhase.RECEIVING, progress) }
                }
                verifyAndInstall(offer, file)
            } catch (error: Exception) {
                if (isActive && saved.transfer?.offer == offer)
                    finish(offer, WirePhase.FAILED, (error as? Rejected)?.reason ?: Reason.NETWORK)
            } finally {
                file.delete()
            }
        }
    }

    private fun cached(offer: Offer) = File(directory, "verified-${offer.packageName}-${offer.sha256.lowercase()}.apk")

    private suspend fun verifyAndInstall(offer: Offer, file: File) {
        try {
            update(offer, WirePhase.VERIFYING)
            val apk = withContext(Dispatchers.IO) {
                VerifiedApk.verify(context, file, offer, trust)
            }
            if (saved.transfer?.offer != offer) return
            val verified = if (file == cached(offer)) apk else apk.keep(cached(offer))
            directory.listFiles().orEmpty().filter {
                it.name.startsWith("verified-${offer.packageName}-") && it != verified.file
            }.forEach { it.delete() }
            if (!offer.manual && !saved.automatic) throw Rejected(Reason.AUTO_UPDATE_OFF)
            installer.install(verified, checkNotNull(saved.node))
        } catch (error: Exception) {
            if (currentCoroutineContext().isActive && saved.transfer?.offer == offer)
                finish(offer, WirePhase.FAILED, (error as? Rejected)?.reason ?: Reason.PACKAGE)
        }
    }

    private fun finish(offer: Offer, phase: WirePhase, reason: Reason? = null) {
        val node = saved.node ?: return
        val status = Status(identity.id, offer.operationId, phase, reason)
        val show = offer.packageName in installable && (offer.manual || phase != WirePhase.DECLINE)
        val notices = if (show) saved.notices + (offer.packageName to reason) else saved.notices
        remember(node, status, offer.expiresAtEpochMs, notices)
        send(node, status)
    }

    private fun remember(node: String, status: Status, expires: Long, notices: Map<String, Reason?>) {
        val id = status.operationId
        val request = saved.request?.takeUnless { it.message.operationId == id }
        val transfer = saved.transfer?.takeUnless { it.offer.operationId == id }
        if (request == null && transfer == null) timeout?.cancel()
        if (delivery.offer?.operationId == id) delivery.offer = null
        val receipt = Receipt(node, status, maxOf(expires, now + CONFIRM_WINDOW))
        save(saved.copy(transfer = transfer, request = request, notices = notices,
            receipts = saved.receipts.filterValues { it.expires > now } + (id to receipt)))
    }

    private fun installedEvent(session: InstallSession) {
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
            timeout?.cancel()
            update(offer, WirePhase.INSTALLING)
            return
        }
        val old = saved.receipts[status.operationId]?.status
        if (status != old) {
            val announced = saved.transfer?.status == status
            val notices = when {
                session.phase.active || session.phase == Phase.INSTALLED -> saved.notices - offer.packageName
                saved.dismissed[offer.packageName] == offer.operationId -> saved.notices
                else -> saved.notices + (offer.packageName to session.reason)
            }
            remember(session.node, status, offer.expiresAtEpochMs, notices)
            if (!announced) send(session.node, status)
            if (session.phase == Phase.INSTALLED) inventory(session.node)
        }
        scheduleConfirmations()
        runCatching { notifyInstall(context, session) }
    }

    fun cancel(id: String, from: String? = null, reason: Reason? = null) {
        val session = installer.sessions.values.find { it.offer.operationId == id && it.phase.active }
        val node = session?.node ?: saved.node ?: return
        if (from != null && from != node) return
        val transfer = saved.transfer?.offer?.takeIf { it.operationId == id }
        val request = saved.request?.takeIf { it.message.operationId == id }
        if (session == null && transfer == null && request == null) return
        if (session != null && session.offer.watchInstallId != identity.id) return
        if (from == null) send(node, Cancel(identity.id, id))
        when {
            session != null -> {
                if (session.phase == Phase.WRITING) receiving?.cancel()
                installer.cancel(id)
            }
            transfer != null -> {
                receiving?.cancel()
                finish(transfer, WirePhase.CANCELLED)
            }
            request != null -> {
                val status = Status(identity.id, id, WirePhase.CANCELLED)
                val cause = reason ?: if (from != null) Reason.UNAVAILABLE else null
                val notices = if (cause == null) saved.notices else saved.notices + (request.packageName to cause)
                remember(node, status, request.expires, notices)
                send(node, status)
            }
        }
    }
}
