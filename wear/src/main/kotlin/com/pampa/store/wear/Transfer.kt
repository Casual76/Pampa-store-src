package com.pampa.store.wear

import android.os.BatteryManager
import android.os.SystemClock
import android.util.Log
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Phase as WirePhase
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable

internal const val MAX_DURATION = 30 * 60_000L
private const val STALL = 30_000L

@Serializable
internal data class Transfer(
    val offer: Offer,
    val status: Status,
    val deadline: Long = System.currentTimeMillis() + MAX_DURATION,
    val elapsedDeadline: Long = SystemClock.elapsedRealtime() + MAX_DURATION,
    /** Scaricata dal polso. Il telefono non ne sa niente: non si interroga e non riceve stati. */
    val own: Boolean = false,
) {
    fun remaining(now: Long): Long {
        val remaining = minOf(deadline - now, elapsedDeadline - SystemClock.elapsedRealtime())
        return if (status.phase == WirePhase.ACCEPT) minOf(remaining, offer.expiresAtEpochMs - now) else remaining
    }
}

internal class Transfers(private val store: WatchStore) {
    private val saved get() = store.saved
    private val directory get() = store.context.noBackupFilesDir
    private val installer get() = store.installer
    private var timer: Job? = null
    private var closeChannel: (() -> Unit)? = null
    private var channelKey: Any? = null
    private var refused: Any? = null
    private var lastBytes = 0L
    private var lastProgress = SystemClock.elapsedRealtime()
    private var worker: Job? = null

    private fun Transfer.peer() = if (own) NOBODY else checkNotNull(saved.node)
    private fun Offer.partial() = File(directory, "${operationId}-part.apk")
    private fun Offer.copyFile() = File(directory, "verified-$operationId.apk")

    fun restore() {
        val current = saved.transfer
        val offer = current?.offer
        if (offer != null) {
            // L'ultima versione usava il nome del pacchetto e l'impronta come chiave.
            val old = File(directory, "verified-${offer.packageName}-${offer.sha256.lowercase()}.apk")
            if (!offer.copyFile().exists() && old.isFile) old.renameTo(offer.copyFile())
        }
        directory.listFiles().orEmpty().filter {
            (it.name.endsWith("-part.apk") || it.name.startsWith("verified-") && it.extension == "apk") &&
                (it != offer?.partial() && it != offer?.copyFile())
        }.forEach { it.delete() }
        if (current == null || offer == null) return
        val session = installer.sessions[offer.packageName]
        when {
            session?.offer?.operationId == offer.operationId -> store.installedEvent(session)
            current.remaining(store.now) <= 0 -> fail(offer, Reason.EXPIRED)
            current.own && current.status.phase == WirePhase.RECEIVING -> Unit // [Autonomy.restore]
            current.status.phase == WirePhase.ACCEPT -> {
                offer.partial().delete()
                schedule()
            }
            current.status.phase == WirePhase.RECEIVING -> monitor()
            current.status.phase in listOf(WirePhase.VERIFYING, WirePhase.INSTALLING) -> queue(offer)
            else -> fail(offer, Reason.NETWORK)
        }
    }

    fun accept(node: String, offer: Offer) {
        val id = offer.operationId
        // Il telefono ripete l'offerta quando ha perso la risposta.
        store.known(node, id)?.let { return store.send(node, it) }
        if (id in saved.receipts || saved.ownId(id)) return
        val pending = saved.request
        val name = offer.packageName
        if (saved.receipts.size >= 256 && saved.receipts.values.none { it.expires <= store.now }) {
            store.send(node, Status(saved.watch, id, WirePhase.DECLINE, Reason.BUSY))
            return
        }
        val matches = pending != null && !pending.own && offer.manual && pending.packageName == name &&
            pending.message.channel == offer.channel && pending.message.catalogRevision == offer.catalogRevision
        if (!matches && pending?.message?.operationId == id) return
        val own = saved.transfer?.takeIf { it.own }
        // Un gesto sul polso finisce. Un download automatico no: il telefono ha la precedenza.
        // Il telefono può riprovare fra poco: nessuna ricevuta, nessun avviso, e la richiesta dell'utente resta aperta.
        if (pending?.own == true || own?.offer?.manual == true || saved.transfer != null && own == null ||
            installer.sessions[name]?.let { it.phase.active && it.offer != own?.offer } == true)
            return store.send(node, Status(saved.watch, id, WirePhase.DECLINE, Reason.BUSY))
        if (name !in installable) return store.finish(offer, WirePhase.DECLINE, Reason.PACKAGE)
        policy(name, own = false).decline(offer)?.let {
            store.finish(offer, WirePhase.DECLINE, it, replaceRequest = matches)
            return
        }
        if (own != null) store.autonomy.giveWay()
        val accepted = Status(saved.watch, id, WirePhase.ACCEPT)
        val base = if (matches) store.replacingRequest(id) else saved
        val next = base.copy(transfer = Transfer(offer, accepted, store.now + MAX_DURATION)).withoutNotice(name)
        if (!store.save(next, durable = true)) {
            store.finish(offer, WirePhase.DECLINE, Reason.SPACE, replaceRequest = matches)
            return
        }
        schedule()
        store.send(node, accepted)
    }

    /** Le stesse condizioni per un'offerta del telefono e per un download del polso, che ha un consenso suo. */
    fun policy(name: String, own: Boolean): OfferPolicy {
        val battery = checkNotNull(store.context.getSystemService(BatteryManager::class.java))
        val replaceable = saved.transfer?.takeIf { it.own }?.offer
        val reclaimed = if (replaceable == null) 0 else replaceable.partial().length() + replaceable.copyFile().length()
        return OfferPolicy(store.now, installer.allowed, if (own) saved.alone else saved.automatic,
            directory.usableSpace + reclaimed, battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            battery.isCharging, installer.installed(name)?.versionCode, saved.channels[name])
    }

    /** Comincia un download del polso e dice dove scriverlo. [stop] lo interrompe, come si chiude un canale. */
    fun download(offer: Offer, stop: () -> Unit): File? {
        val file = offer.partial()
        file.delete()
        val started = saved.request?.takeIf { it.message.operationId == offer.operationId }?.deadline
        val receiving = Transfer(offer, Status(saved.watch, offer.operationId, WirePhase.RECEIVING),
            started ?: (store.now + MAX_DURATION), own = true)
        val request = saved.request?.takeUnless { it.message.operationId == offer.operationId }
        if (!store.save(saved.copy(request = request, transfer = receiving).withoutNotice(offer.packageName), durable = true)) {
            store.save(saved.copy(request = request).withNotice(offer.packageName, Reason.SPACE))
            return null
        }
        closeChannel = stop
        channelKey = null
        monitor()
        return file
    }

    /** I byte ci sono tutti: da qui la strada è quella di un APK arrivato dal telefono. */
    fun downloaded(offer: Offer): Boolean {
        val current = saved.transfer?.takeIf { it.offer == offer && it.status.phase == WirePhase.RECEIVING } ?: return false
        closeChannel = null
        if (current.remaining(store.now) <= 0) fail(offer, Reason.EXPIRED) else received(offer)
        return saved.transfer?.offer == offer
    }

    private fun schedule() {
        timer?.cancel()
        val time = saved.transfer?.remaining(store.now) ?: return
        val wait = if (saved.transfer?.status?.phase == WirePhase.RECEIVING) minOf(time, 1000L) else time
        timer = store.scope.launch {
            delay(wait.coerceAtLeast(1))
            checkTime()
            schedule()
        }
    }

    fun checkTime() {
        val current = saved.transfer ?: return
        val offer = current.offer
        if (current.remaining(store.now) <= 0) {
            stop()
            if (installer.sessions[offer.packageName]?.let { it.offer == offer && it.phase == Phase.WRITING } == true)
                installer.cancel(offer.operationId, Reason.EXPIRED)
            else fail(offer, Reason.EXPIRED)
            return
        }
        if (current.status.phase != WirePhase.RECEIVING) return
        val bytes = offer.partial().length()
        when {
            bytes > offer.sizeBytes -> fail(offer, Reason.SIZE)
            bytes > lastBytes -> {
                lastBytes = bytes
                lastProgress = SystemClock.elapsedRealtime()
                val status = current.status.copy(progress = bytes.toFloat() / offer.sizeBytes)
                store.state.value = store.state.value.copy(transfer = current.copy(status = status))
                store.send(current.peer(), status)
            }
            SystemClock.elapsedRealtime() - lastProgress < STALL -> Unit
            // La chiusura del canale si può perdere. Se i byte ci sono tutti decide l'impronta.
            bytes == offer.sizeBytes -> received(offer)
            else -> fail(offer, Reason.STALLED)
        }
    }

    private fun monitor() {
        lastProgress = SystemClock.elapsedRealtime()
        lastBytes = 0
        checkTime()
        schedule()
    }

    fun open(node: String, path: String, key: Any?, receive: (File) -> Unit, close: () -> Unit) {
        val offer = saved.claim(node, path, store.now)
        if (offer == null) return refuse(key, close)
        closeChannel = close
        channelKey = key
        val file = offer.partial()
        file.delete()
        if (!update(offer, WirePhase.RECEIVING)) return
        monitor()
        if (saved.transfer?.offer != offer) return
        try {
            receive(file)
        } catch (_: Exception) {
            fail(offer, Reason.NETWORK)
        }
    }

    /** Dopo un riavvio la chiave del canale vero non è nota: la chiusura di quello rifiutato non la sostituisce. */
    fun refuse(key: Any?, close: () -> Unit) {
        refused = key
        runCatching(close)
    }

    fun inputClosed(node: String, path: String, normal: Boolean, key: Any?, closeAfterRestart: () -> Unit) {
        if (key != null && key == refused) return
        val offer = saved.channelOffer(node, path, WirePhase.RECEIVING) ?: run {
            val id = WearPaths.apkOperationId(path) ?: return
            if (saved.transfer?.offer?.operationId != id && saved.receipts[id]?.node == node) {
                File(directory, "$id-part.apk").delete()
            }
            return
        }
        if (channelKey != null && key != channelKey) return
        val bytes = offer.partial().length()
        if (closeChannel == null) closeChannel = closeAfterRestart
        close()
        when {
            bytes > offer.sizeBytes -> fail(offer, Reason.SIZE)
            bytes < offer.sizeBytes || !normal -> fail(offer, Reason.NETWORK)
            checkNotNull(saved.transfer).remaining(store.now) <= 0 -> fail(offer, Reason.EXPIRED)
            else -> received(offer)
        }
    }

    private fun received(offer: Offer) {
        close()
        if (update(offer, WirePhase.VERIFYING)) queue(offer)
    }

    private fun queue(offer: Offer) {
        schedule()
        val scheduled = runCatching { scheduleInstall(store.context, offer.operationId) }
        if (scheduled.getOrDefault(false)) return
        Log.w("PampaStore", "Lavoro di installazione non avviato " +
            "(${scheduled.exceptionOrNull()?.javaClass?.simpleName ?: "rifiutato"})")
        fail(offer, Reason.INSTALLER)
    }

    fun update(offer: Offer, phase: WirePhase): Boolean {
        val current = saved.transfer?.takeIf { it.offer == offer } ?: return false
        val status = Status(saved.watch, offer.operationId, phase)
        // Un'app del giro ne esce quando i suoi byte ci sono: se qualcosa muore dopo, il giro riprende da quelle rimaste.
        val round = if (current.own) saved.round?.minus(offer.packageName) else saved.round
        if (!store.save(saved.copy(transfer = current.copy(status = status), round = round), durable = true)) {
            fail(offer, Reason.SPACE)
            return false
        }
        store.send(current.peer(), status)
        return true
    }

    suspend fun runInstall(id: String) {
        val current = saved.transfer ?: return
        if (current.offer.operationId != id || current.status.phase !in listOf(WirePhase.VERIFYING, WirePhase.INSTALLING)) return
        val offer = current.offer
        checkTime()
        if (saved.transfer?.offer != offer) return
        worker?.join()
        if (saved.transfer?.offer != offer) return
        worker = currentCoroutineContext().job
        try {
            val apk = withContext(Dispatchers.IO) {
                val file = offer.copyFile()
                val partial = offer.partial()
                // Play Services può avere ancora un descrittore aperto. La copia privata ha un altro inode.
                if (partial.exists()) {
                    file.delete()
                    if (!file.createNewFile()) throw Rejected(Reason.SPACE)
                    file.outputStream().use { output ->
                        if (!file.setReadOnly()) throw Rejected(Reason.SPACE)
                        partial.inputStream().use { input -> writeChecked(input, output, offer) { isActive } }
                        output.fd.sync()
                    }
                    partial.delete()
                }
                try {
                    VerifiedApk.verify(store.context, file, offer, store.trust)
                } catch (_: IOException) {
                    throw Rejected(Reason.PACKAGE)
                }
            }
            if (saved.transfer?.offer != offer) return
            installer.install(apk, current.peer()) {
                if (current.remaining(store.now) <= 0) throw Rejected(Reason.EXPIRED)
                if (!offer.manual && !(if (current.own) saved.alone else saved.automatic)) throw Rejected(Reason.AUTO_UPDATE_OFF)
                // Da solo il polso aggiorna ciò che gestisce già. Una prima installazione la rifiuta l'installer.
                if (current.own && !offer.manual && !installer.managed(offer.packageName)) throw Rejected(Reason.POLICY)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (saved.transfer?.offer == offer) fail(offer, when (error) {
                is Rejected -> error.reason
                is IOException -> Reason.SPACE
                else -> Reason.PACKAGE
            })
        } finally {
            if (saved.transfer?.offer != offer) removeCopy(offer)
            if (worker == currentCoroutineContext().job) worker = null
        }
    }

    private fun fail(offer: Offer, reason: Reason) = store.finish(offer, WirePhase.FAILED, reason)

    private fun close() {
        closeChannel?.let { runCatching(it) }
        closeChannel = null
        channelKey = null
    }

    fun removeCopy(offer: Offer) {
        offer.copyFile().delete()
    }

    fun stop() {
        worker?.cancel()
    }

    fun end(offer: Offer) {
        timer?.cancel()
        close()
        offer.partial().delete()
    }
}
