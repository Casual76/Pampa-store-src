package com.pampa.store.watch

import com.pampa.store.data.*
import com.pampa.store.wear.protocol.*
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class WatchDeliveryTest {
    @get:Rule val folder = TemporaryFolder()
    private val app = watchFixture()
    private val id = WearIds.newOperationId()
    private val other = WearIds.newOperationId()
    private val caps = listOf("catalog", "inventory", "install-request")
    private val hello = Hello(id, "2", 2, 36, listOf("arm64-v8a"), true, capabilities = caps)
    private val installed = InventoryEntry(app.packageName, 1, "1", listOf(PUBLIC_SIGNER))
    private val store = StoreReleaseChannels(wear = watchFixture(WatchTrust.STORE_PACKAGE).wear)
    private var data = WatchReleases(CachedCatalog(listOf(app)), WatchTrust.published)
    private var now = 1_000L
    private val scheduled = mutableListOf<String>()
    private lateinit var phone: WatchDelivery
    private val offers = mutableListOf<Offer>()
    private val files = mutableListOf<String>()
    private val catalogs = mutableMapOf<String, Catalog>()
    private var published = 0
    private var watches = mapOf("a" to hello)
    private var peers: List<WatchNode>? = null
    private var noServices = false
    private var silent = false
    private var inventory = listOf<InventoryEntry>()
    private var onOffer: suspend (Offer) -> Unit = { answer(it, Phase.ACCEPT) }
    private var onSend: suspend (Offer) -> Unit = { answer(it, Phase.INSTALLED) }
    private var onCancel: suspend (Cancel) -> Unit = { receive("a", Status(id, it.operationId, Phase.CANCELLED)) }
    private val link = object : WatchLink {
        override suspend fun nodes() = if (noServices) throw IOException() else peers ?: watches.keys.map { WatchNode(it, "Watch $it", true, true) }
        override suspend fun nearby(node: String) = node in watches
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
                is Cancel -> onCancel(message)
                else -> fail("Messaggio inatteso")
            }
        }
        override suspend fun publish(path: String, bytes: ByteArray) {
            catalogs[path] = (WearCodec.decode(Endpoint.CATALOG.path, bytes) as Decoded.Valid).message as Catalog
            published++
        }
        override suspend fun transfer(node: String, path: String, file: File, progress: (Float) -> Unit) {
            val offer = offers.single { it.operationId == WearPaths.apkOperationId(path) }
            assertEquals(node, watches.entries.single { it.value.watchInstallId == offer.watchInstallId }.key)
            assertEquals("apk", file.readText())
            files += node
            progress(.5f)
            onSend(offer)
        }
    }

    private suspend fun start(auto: Boolean = false) {
        phone = WatchDelivery(folder.root, link, { data }, { _, _ ->
            folder.root.resolve("test.apk").apply { writeText("apk") }
        }, { scheduled += it }, { now })
        phone.refresh(auto)
    }

    private suspend fun receive(node: String, message: WearMessage) =
        phone.receive(node, message.endpoint.path, requireNotNull(WearCodec.encode(message)))

    private suspend fun answer(offer: Offer, phase: Phase, reason: Reason? = null, node: String = "a") =
        receive(node, Status(offer.watchInstallId, offer.operationId, phase, reason))

    private fun last() = phone.state.value.operations.single { it.watchId == id && it.appId == app.id }

    private suspend fun runOne() {
        start()
        phone.install(id, app.id)
        phone.runNext(id)
    }

    @Test fun `successo solo dopo accept e ricevuta con UUID e nodo esatti`() = runTest {
        onOffer = {
            answer(it, Phase.INSTALLED)
            answer(it, Phase.DECLINE, Reason.BATTERY, "b")
            receive("a", Status(other, it.operationId, Phase.ACCEPT))
            answer(it, Phase.ACCEPT)
            answer(it, Phase.ACCEPT)
        }
        runOne()
        assertEquals(listOf("a"), files)
        assertEquals(Phase.INSTALLED, last().phase)
        answer(offers.single(), Phase.FAILED, Reason.NETWORK)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun `rifiuto senza invio né nuovi tentativi`() = runTest {
        onOffer = { answer(it, Phase.DECLINE, Reason.BATTERY) }
        runOne()
        assertEquals(Reason.BATTERY, last().reason)
        assertTrue(files.isEmpty())
        assertEquals(1, offers.size)
    }

    @Test fun `accept scaduto non apre il canale`() = runTest {
        onOffer = { now = it.expiresAtEpochMs + 1; answer(it, Phase.ACCEPT) }
        runOne()
        assertEquals(Reason.EXPIRED, last().reason)
        assertTrue(files.isEmpty())
    }

    @Test fun `annulla dal telefono prevale la ricevuta dopo il commit`() = runTest {
        onSend = { phone.cancel(id, app.id); awaitCancellation() }
        onCancel = { receive("a", Status(id, it.operationId, Phase.INSTALLED)) }
        runOne()
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun `annulla dal polso attende lo stato e non riprova`() = runTest {
        onSend = {
            receive("a", Cancel(id, it.operationId))
            answer(it, Phase.CANCELLED)
        }
        runOne()
        assertEquals(Phase.CANCELLED, last().phase)
        assertEquals(1, offers.size)
    }

    @Test fun `canale interrotto riparte da zero con un altro id`() = runTest {
        onSend = { if (files.size == 1) throw IOException() else answer(it, Phase.INSTALLED) }
        runOne()
        assertEquals(2, offers.distinctBy { it.operationId }.size)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun `stallo di scrittura con limite anche ai tentativi`() = runTest {
        onSend = { awaitCancellation() }
        runOne()
        assertEquals(Reason.STALLED, last().reason)
        assertTrue(files.size in 2..3)
    }

    @Test fun `conferma mai data libera la coda senza un secondo invio`() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        runOne()
        assertEquals(Reason.EXPIRED, last().reason)
        assertEquals(1, offers.size)
    }

    @Test fun `dopo la morte del processo la testa riparte e il vecchio esito non conta`() = runTest {
        start()
        phone.install(id, app.id)
        onSend = { awaitCancellation() }
        val worker = launch { phone.runNext(id) }
        runCurrent()
        worker.cancelAndJoin()
        val previous = offers.single()
        start()
        onSend = { answer(previous, Phase.FAILED, Reason.SIZE); answer(it, Phase.INSTALLED) }
        phone.runNext(id)
        assertNotEquals(previous.operationId, offers.last().operationId)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun `due orologi indipendenti un solo invio per identità`() = runTest {
        watches = watches + ("b" to hello.copy(watchInstallId = other))
        onOffer = { answer(it, Phase.ACCEPT, node = if (it.watchInstallId == id) "a" else "b") }
        onSend = { delay(10); answer(it, Phase.INSTALLED, node = files.first { n -> watches[n]?.watchInstallId == it.watchInstallId }) }
        start()
        for (watch in listOf(id, other)) {
            phone.install(watch, app.id)
            repeat(2) { launch { phone.runNext(watch) } }
        }
        advanceUntilIdle()
        assertEquals(listOf("a", "b"), files.sorted())
        assertEquals(2, catalogs.size)
    }

    @Test fun `identità cambiata richiede conferma e non eredita la coda`() = runTest {
        start()
        phone.install(id, app.id)
        watches = mapOf("a" to hello.copy(watchInstallId = other))
        start()
        assertEquals(Connection.CONFIRM, phone.state.value.devices.single().connection)
        phone.runNext(id)
        phone.confirm("a", other)
        phone.runNext(other)
        assertTrue(offers.isEmpty())
        assertEquals(Connection.READY, phone.state.value.devices.single().connection)
    }

    @Test fun `identità rigenerata anche senza un nodo noto`() = runTest {
        watches = mapOf("a" to hello.copy(identityRegenerated = true))
        start()
        assertEquals(Connection.CONFIRM, phone.state.value.devices.single().connection)
    }

    @Test fun `solo richieste del nodo per app e revisione conosciute una sola volta`() = runTest {
        start()
        val request = InstallRequest(id, WearIds.newOperationId(), app.id, catalogRevision = catalogs.values.single().revision)
        receive("b", request)
        receive("a", request.copy(watchInstallId = other))
        receive("a", request.copy(appId = "altra"))
        receive("a", request.copy(catalogRevision = "vecchia"))
        assertTrue(scheduled.isEmpty())
        receive("a", request)
        phone.runNext(id)
        receive("a", request)
        phone.runNext(id)
        assertEquals(request.operationId, offers.single().operationId)
        assertEquals(app.wear!!.stable!!.sha256, offers.single().sha256)
    }

    @Test fun `prima lo Store poi aggiornamenti solo se accesi e mai app nuove`() = runTest {
        data = WatchReleases(CachedCatalog(listOf(app), store), WatchTrust.published)
        inventory = listOf(installed)
        start(auto = true)
        assertTrue(scheduled.isEmpty())
        watches = mapOf("a" to hello.copy(autoUpdate = true))
        phone.refresh(true)
        repeat(2) { phone.runNext(id) }
        assertEquals(listOf(WatchTrust.STORE_PACKAGE, app.packageName), offers.map { it.packageName })
        assertTrue(offers.none { it.manual })
    }

    @Test fun `anteprima non si installa né si pubblica`() = runTest {
        data = WatchReleases(CachedCatalog(listOf(app), store), WatchTrust.preview)
        runOne()
        assertTrue(offers.isEmpty())
        assertTrue(catalogs.values.single().apps.isEmpty())
    }

    @Test fun `nessuna ripubblicazione identica né APK incompatibile`() = runTest {
        watches = mapOf("a" to hello.copy(abis = listOf("x86")))
        start()
        phone.refresh(false)
        assertEquals(1, published)
        assertTrue(catalogs.values.single().apps.isEmpty())
    }

    @Test fun `catalogo oltre 64 KiB accorcia testo e poi icone senza perdere app`() {
        val rows = List(64) {
            CatalogEntry("id$it", "com.pampa.app$it", "Nome", "1", 1, 25, "字".repeat(512),
                "https://github.com/" + "a".repeat(1500))
        }
        assertNull(WearCodec.encode(Catalog(rows)))
        val bytes = requireNotNull(compactCatalog(rows))
        assertTrue(bytes.size <= 65536)
        val decoded = (WearCodec.decode(Endpoint.CATALOG.path, bytes) as Decoded.Valid).message as Catalog
        assertEquals(rows.map { it.id }, decoded.apps.map { it.id })
        assertTrue(decoded.revision.isNotBlank())
    }

    @Test fun `nessuna richiesta prima di controllare origine iniziale e ciascun redirect`() {
        val safe = "https://github.com/Casual76/Fluidify/releases/download/tag/file.apk"
        val cdn = "https://release-assets.githubusercontent.com/file.apk"
        val seen = mutableListOf<String>()
        val forbidden = "https://raw.githubusercontent.com/file"
        for (initial in listOf(forbidden, safe)) {
            assertThrows(DeliveryFailure::class.java) {
                followApk(initial) { url ->
                    seen += url
                    if (url == safe) cdn else forbidden
                }
            }
        }
        assertEquals(listOf(safe, cdn), seen)
    }

    @Test fun `assenza lontananza timeout vecchio futuro e Play services distinti`() = runTest {
        peers = listOf(WatchNode("a", "A", true, false), WatchNode("b", "B", false, true))
        start()
        assertEquals(listOf(Connection.ABSENT, Connection.FAR), phone.state.value.devices.map { it.connection })
        peers = null
        silent = true
        phone.refresh()
        assertEquals(Connection.TIMEOUT, phone.state.value.devices.single().connection)
        phone.receive("a", "/pampa-store/v2/hello", byteArrayOf())
        assertEquals(Connection.FUTURE, phone.state.value.devices.single().connection)
        silent = false
        watches = mapOf("a" to hello.copy(versionCode = 1, capabilities = emptyList()))
        phone.refresh()
        assertEquals(Connection.OLD, phone.state.value.devices.single().connection)
        noServices = true
        phone.refresh()
        assertTrue(phone.state.value.unavailable)
    }

    @Test fun `un saluto rigenerato resta da confermare anche se il processo muore`() = runTest {
        watches = mapOf("a" to hello.copy(identityRegenerated = true))
        start()
        watches = mapOf("a" to hello)
        start()
        assertEquals(Connection.CONFIRM, phone.state.value.devices.single().connection)
        phone.confirm("a", id)
        start()
        assertEquals(Connection.READY, phone.state.value.devices.single().connection)
    }

    @Test fun `la scelta beta è persistente e distinta tra gli orologi`() = runTest {
        val info = requireNotNull(app.wear)
        val beta = info.stable!!.copy(version = "3", versionCode = 5_000_000_000)
        data = WatchReleases(CachedCatalog(listOf(app.copy(wear = info.copy(beta = beta)))), WatchTrust.published)
        watches = watches + ("b" to hello.copy(watchInstallId = other))
        start()
        phone.channel(other, app.id, Channel.BETA)
        start()
        assertEquals(listOf(info.stable, beta), phone.state.value.devices.map { it.apps.last().available?.release })
        assertEquals(3, published)
    }

    @Test fun `una ricevuta di installazione impedisce nuove offerte identiche prima del prossimo inventario`() = runTest {
        runOne()
        phone.install(id, app.id)
        phone.runNext(id)
        assertEquals(1, offers.size)
    }

    @Test fun `un annullamento senza ricevuta non diventa annullato e non genera tentativi`() = runTest {
        onSend = { phone.cancel(id, app.id); awaitCancellation() }
        onCancel = {}
        runOne()
        assertEquals(Reason.STALLED, last().reason)
        assertEquals(1, offers.size)
    }

    @Test fun `una nuova operazione non può usare un id già apparso in una offerta del telefono`() = runTest {
        onOffer = { answer(it, Phase.DECLINE, Reason.BATTERY) }
        runOne()
        val offer = offers.single()
        receive("a", InstallRequest(id, offer.operationId, app.id, catalogRevision = catalogs.values.single().revision))
        phone.runNext(id)
        assertEquals(1, offers.size)
    }

    @Test fun `ogni orologio riceve il proprio catalogo con il canale mostrato`() = runTest {
        watches = mapOf("a" to hello, "b" to hello.copy(watchInstallId = other, sdkInt = 32))
        val beta = app.wear!!.stable!!.copy(version = "3", versionCode = 5_000_000_000, sha256 = "c".repeat(64))
        data = WatchReleases(CachedCatalog(listOf(app.copy(wear = app.wear!!.copy(beta = beta)))), WatchTrust.published,
            inherited = mapOf(app.id to Channel.BETA))
        start()
        assertEquals(setOf(WearPaths.catalog(id), WearPaths.catalog(other)), catalogs.keys)
        val shown = catalogs.getValue(WearPaths.catalog(id)).apps.single()
        assertEquals(beta.versionCode to ReleaseChannel.BETA, shown.versionCode to shown.channel)
        assertTrue(catalogs.getValue(WearPaths.catalog(other)).apps.isEmpty())
    }

    @Test fun `la riduzione delle descrizioni precede la rimozione delle icone`() {
        val rows = List(64) {
            CatalogEntry("id$it", "com.pampa.app$it", "Nome", "1", 1, 25, "字".repeat(512),
                "https://github.com/app.png")
        }
        val bytes = requireNotNull(compactCatalog(rows))
        val decoded = (WearCodec.decode(Endpoint.CATALOG.path, bytes) as Decoded.Valid).message as Catalog
        assertTrue(decoded.apps.all { it.iconUrl.isNotBlank() && it.description.length in 1..511 })
        assertArrayEquals(bytes, compactCatalog(rows))
        assertNull(compactCatalog(rows + rows.first()))
    }

    @Test fun `il cambio di revisione invalida la richiesta del polso ancora in coda`() = runTest {
        start()
        val request = InstallRequest(id, WearIds.newOperationId(), app.id, catalogRevision = catalogs.values.single().revision)
        receive("a", request)
        data = WatchReleases(CachedCatalog(listOf(app.copy(name = "Altro"))), WatchTrust.published)
        phone.refresh()
        phone.runNext(id)
        assertTrue(offers.isEmpty())
        assertEquals(Reason.UNAVAILABLE, last().reason)
    }

    @Test fun `una conferma ripristinata si annulla solo con ricevuta`() = runTest {
        start()
        phone.install(id, app.id)
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        val worker = launch { phone.runNext(id) }
        runCurrent()
        worker.cancelAndJoin()
        start()
        var sent = false
        onCancel = {
            sent = true
            receive("a", Status(id, it.operationId, Phase.INSTALLED))
        }
        val resumed = launch { phone.runNext(id) }
        runCurrent()
        phone.cancel(id, app.id)
        resumed.join()
        assertTrue(sent)
        assertEquals(Phase.INSTALLED, last().phase)
        assertEquals(1, offers.size)
    }

    @Test fun `il nuovo id non può rispondere alla vecchia offerta`() = runTest {
        onSend = {
            receive("a", hello.copy(watchInstallId = other))
            answer(it, Phase.INSTALLED)
        }
        runOne()
        assertNotEquals(Phase.INSTALLED, last().phase)
        assertEquals(Connection.CONFIRM, phone.state.value.devices.single().connection)
    }

    @Test fun `dopo il timeout della conferma conta ancora la ricevuta definitiva`() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        runOne()
        answer(offers.single(), Phase.INSTALLED)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun `annullamento dal polso prima che il worker abbia offerto il file`() = runTest {
        start()
        val request = InstallRequest(id, WearIds.newOperationId(), app.id, catalogRevision = catalogs.values.single().revision)
        receive("a", request)
        receive("a", Cancel(id, request.operationId))
        receive("a", Status(id, request.operationId, Phase.CANCELLED))
        phone.runNext(id)
        assertTrue(offers.isEmpty())
        assertEquals(Phase.CANCELLED, last().phase)
    }

    @Test fun `una revisione pubblicata non autorizza una diversa identità sullo stesso nodo`() = runTest {
        start()
        val request = InstallRequest(id, WearIds.newOperationId(), app.id, catalogRevision = catalogs.values.single().revision)
        receive("a", hello.copy(watchInstallId = other))
        receive("a", request)
        assertTrue(scheduled.isEmpty())
    }

    @Test fun `la nuova esecuzione del worker nello stesso processo cambia id dopo interruzione`() = runTest {
        start()
        phone.install(id, app.id)
        onSend = { awaitCancellation() }
        val worker = launch { phone.runNext(id) }
        runCurrent()
        worker.cancelAndJoin()
        val first = offers.single().operationId
        onSend = { answer(it, Phase.INSTALLED) }
        phone.runNext(id)
        assertNotEquals(first, offers.last().operationId)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun `nessuna offerta automatica se manca il permesso o manca l'app`() = runTest {
        watches = mapOf("a" to hello.copy(autoUpdate = true))
        start(auto = true)
        inventory = listOf(installed)
        watches = mapOf("a" to hello.copy(autoUpdate = true, canRequestPackageInstalls = false))
        phone.refresh(true)
        assertTrue(scheduled.isEmpty())
    }

    @Test fun `la richiesta GitHub è vincolata al repository e a segmenti sicuri`() {
        val release = app.wear!!.stable!!
        assertEquals("https://github.com/Casual76/Fluidify/releases/download/stable-v2.1/app-wear.apk",
            apkUrl(app.packageName, app.repository, release))
        assertThrows(DeliveryFailure::class.java) {
            apkUrl(app.packageName, app.repository.copy(repoOwner = "altro"), release)
        }
        assertThrows(DeliveryFailure::class.java) {
            apkUrl(app.packageName, app.repository, release.copy(apkAsset = "../altro.apk"))
        }
        val seen = mutableListOf<String>()
        followApk("https://github.com/release") { url ->
            seen += url
            if (seen.size == 1) "/file" else null
        }
        assertEquals(listOf("https://github.com/release", "https://github.com/file"), seen)
    }

    @Test fun `il primo saluto spontaneo non perde la rigenerazione prima della scoperta`() = runTest {
        peers = emptyList()
        start()
        receive("a", hello.copy(identityRegenerated = true))
        peers = null
        phone.refresh()
        assertEquals(Connection.CONFIRM, phone.state.value.devices.single().connection)
    }

    @Test fun `beta locale raggiungibile anche senza una versione pubblicata`() = runTest {
        val pkg = "${app.packageName}.dev"
        val trust = WatchTrust.testing(setOf(".dev"), mapOf(pkg to setOf("b".repeat(64))))
        val source = object : LocalReleases {
            override val packages = setOf(pkg)
            override fun select(catalog: CachedCatalog, pkg: String, channel: Channel) =
                if (channel == Channel.BETA) WatchReleaseResult.Valid(app.wear!!.stable!!)
                else WatchReleaseResult.NotPublished
            override fun verifiedApk(catalog: CachedCatalog, pkg: String, channel: Channel): File? = null
        }
        data = WatchReleases(CachedCatalog(listOf(app.copy(wear = null))), trust, local = source)
        start()
        assertTrue(catalogs.values.single().apps.isEmpty())
        phone.channel(id, app.id, Channel.BETA)
        assertEquals(pkg, catalogs.values.single().apps.single().packageName)
    }

    @Test fun `la nuova offerta non eredita la revisione precedente`() = runTest {
        watches = mapOf("a" to hello.copy(autoUpdate = true))
        inventory = listOf(installed)
        start(auto = true)
        phone.runNext(id)
        assertEquals(catalogs.values.single().revision, offers.single().catalogRevision)
    }

    @Test fun `una vecchia release firmata da altri non si aggiorna automaticamente`() = runTest {
        watches = mapOf("a" to hello.copy(autoUpdate = true))
        inventory = listOf(installed.copy(signers = listOf("c".repeat(64))))
        start(auto = true)
        assertTrue(scheduled.isEmpty())
        assertTrue(catalogs.values.single().apps.isEmpty())
        assertEquals(Reason.SIGNERS, phone.state.value.devices.single().apps.last().problem)
    }

    @Test fun `il cambio di nodo conserva una sola riga per la stessa installazione`() = runTest {
        start()
        watches = mapOf("nuovo" to hello)
        phone.refresh()
        assertEquals(listOf("nuovo"), phone.state.value.devices.map { it.node.id })
        assertEquals(1, published)
    }
}
