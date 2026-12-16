package com.pampa.store.watch

import com.pampa.store.data.*
import com.pampa.store.wear.protocol.*
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
internal open class WatchPhoneFixture {
    @get:Rule val folder = TemporaryFolder()
    protected val app = watchFixture()
    protected val id = WearIds.newOperationId()
    protected val other = WearIds.newOperationId()
    protected val caps = listOf("catalog", "inventory", "install-request")
    protected var hello = Hello(id, "2", 2, 36, listOf("arm64-v8a"), true, capabilities = caps)
    protected val installed = InventoryEntry(app.packageName, 1, "1", listOf(PUBLIC_SIGNER))
    protected val store = StoreReleaseChannels(wear = watchFixture(WatchTrust.STORE_PACKAGE).wear)
    protected var data = WatchReleases(CachedCatalog(listOf(app)), WatchTrust.published)
    protected var now = 1_000L
    protected val scheduled = mutableListOf<String>()
    protected lateinit var phone: WatchDelivery
    protected val offers = mutableListOf<Offer>()
    protected val files = mutableListOf<String>()
    protected val catalogs = mutableMapOf<String, Catalog>()
    protected var published = 0
    private var replies: Map<String, Hello>? = null
    protected var watches: Map<String, Hello>
        get() = replies ?: mapOf("a" to hello)
        set(value) { replies = value }
    protected var prepared = 0
    protected var onPrepare: suspend (Int) -> Unit = {}
    protected var onDownload: (suspend ((Float) -> Unit) -> Unit)? = null
    protected val cancels = mutableListOf<Cancel>()
    protected val deleted = mutableListOf<String>()
    protected lateinit var report: (Float) -> Unit
    protected var peers: List<WatchNode>? = null
    protected var noServices = false
    protected var silent = false
    protected var inventory = listOf<InventoryEntry>()
    protected var onOffer: suspend (Offer) -> Unit = { answer(it, Phase.ACCEPT) }
    protected var onSend: suspend (Offer) -> Unit = { answer(it, Phase.INSTALLED) }
    protected var onCancel: suspend (Cancel) -> Unit = { receive("a", Status(id, it.operationId, Phase.CANCELLED)) }
    protected val link = object : WatchLink {
        override suspend fun nodes() = if (noServices) throw IOException() else peers ?: watches.keys.map { WatchNode(it, "Watch $it", true, true) }
        override suspend fun nearby(node: String) = nodes().any { it.id == node && it.nearby }
        override suspend fun send(node: String, path: String, bytes: ByteArray) {
            when (val message = (WearCodec.decode(path, bytes) as Decoded.Valid).message) {
                is HelloRequest -> {
                    if (silent) return
                    val reply = watches.getValue(node)
                    receive(node, reply)
                    receive(node, Inventory(reply.watchInstallId, inventory))
                }
                is Offer -> {
                    assertEquals(watches.getValue(node).watchInstallId, message.watchInstallId)
                    offers += message
                    onOffer(message)
                }
                is Cancel -> { cancels += message; onCancel(message) }
                else -> fail("Messaggio inatteso")
            }
        }
        override suspend fun publish(path: String, bytes: ByteArray) {
            catalogs[path] = (WearCodec.decode(Endpoint.CATALOG.path, bytes) as Decoded.Valid).message as Catalog
            published++
        }
        override suspend fun delete(path: String) {
            catalogs.remove(path)
            deleted += path
        }
        override suspend fun transfer(node: String, path: String, file: File, openWithinMs: Long, progress: (Float) -> Unit) {
            assertTrue(openWithinMs in 1..30_000)
            val offer = offers.last { it.operationId == WearPaths.apkOperationId(path) }
            assertEquals(node, watches.entries.single { it.value.watchInstallId == offer.watchInstallId }.key)
            assertEquals("apk", file.readText())
            files += node
            report = progress
            progress(.01f)
            onSend(offer)
        }
    }

    protected suspend fun start(auto: Boolean = false) {
        phone = WatchDelivery(folder.root, link, { data }, { _, report ->
            onPrepare(++prepared)
            onDownload?.invoke(report)
            PreparedApk(folder.root.resolve("test.apk").apply { writeText("apk") })
        }, { scheduled += it.watchId }, { now })
        phone.refresh(auto)
    }

    protected suspend fun receive(node: String, message: WearMessage) =
        phone.receive(node, message.endpoint.path, requireNotNull(WearCodec.encode(message)))

    protected suspend fun receive(message: WearMessage) = receive("a", message)

    protected fun wish(channel: ReleaseChannel = ReleaseChannel.STABLE) =
        InstallRequest(id, WearIds.newOperationId(), app.id, channel, catalogs.values.single().revision)

    protected suspend fun answer(offer: Offer, phase: Phase, reason: Reason? = null, node: String = "a") =
        receive(node, Status(offer.watchInstallId, offer.operationId, phase, reason))

    protected fun last() = phone.state.value.operations.single { it.watchId == id && it.appId == app.id }

    protected suspend fun runOne() {
        start()
        phone.install(id, app.id)
        phone.runNext(id)
    }

}
