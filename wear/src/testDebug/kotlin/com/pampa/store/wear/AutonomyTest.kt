package com.pampa.store.wear

import android.app.Application
import android.content.pm.Signature
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Phase as WirePhase
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val ALTRA = "dev.pampa.fluidify.e4"

/** Un'app chiesta dal polso quando il telefono non c'è. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
internal class AutonomyTest : WatchFixture() {
    private val name = entry.packageName

    private suspend fun WatchStore.ask(app: CatalogEntry = entry): String {
        link.online = false
        forget()
        request(app)
        val pending = checkNotNull(state.value.request) { "nessuna richiesta, avvisi ${state.value.notices}" }
        assertTrue(pending.own)
        return pending.message.operationId
    }
    /** I due lavori di Android, uno dopo l'altro. */
    private suspend fun WatchStore.download(id: String) {
        autonomy.runDownload(id)
        runInstall(id)
    }
    private fun WatchStore.trouble() = state.value.troubles[name]
    private fun WatchStore.reason() = state.value.notices[name]
    private suspend fun assertClean(store: WatchStore) {
        assertNull(store.state.value.request)
        assertNull(store.state.value.transfer)
        assertEquals(emptyList<String>(), partials())
        until { wifi.held == 0 }
    }
    private suspend fun WatchStore.halfway(id: String): Job = halfway { download(id) }

    @Test fun conIlTelefonoVicinoConsegnaLui() = scenario {
        request(entry)
        waitFor<InstallRequest>()
        assertFalse(checkNotNull(state.value.request).own)
        assertTrue(wifi.uses.isEmpty())
        assertTrue(jobs().isEmpty())
    }

    @Test fun unTelefonoVicinoMaVecchioNonDiventaUnDownload() = scenario {
        send(HelloRequest(listOf(Capabilities.CATALOG)))
        request(entry)
        assertNull(state.value.request)
        assertEquals(Reason.NETWORK, reason())
        assertTrue(wifi.uses.isEmpty())
    }

    @Test fun senzaTelefonoScaricaEInstallaPerLaStradaDiSempre() = scenario {
        publish(name)
        serve()
        val id = ask()
        assertEquals(listOf(id), jobs().map { it.extras.getString("operationId") })
        download(id)
        val session = state.value.sessions.single()
        assertEquals(Phase.COMMITTED, session.phase)
        assertEquals(InstallKind.FIRST, session.kind)
        assertTrue(session.offer.manual)
        assertEquals(listOf("https://github.com/Casual76/FluidWeather/releases/download/v2/app-2.apk"), wifi.urls)
        assertTrue(wifi.uses.none { it })
        assertClean(this)
        applied(session)
        assertEquals(2L, state.value.installed.single { it.packageName == name }.versionCode)
        assertEquals("Novità 2", state.value.news.single().notes)
        assertTrue(state.value.notices.isEmpty())
        flush()
        // Al telefono lontano si prova a dire soltanto che cosa c'è sul polso.
        assertTrue(sent().toString(), sent().all { it is Inventory })
    }

    @Test fun ilTelefonoCheTornaVedeSoloIlRisultato() = scenario {
        publish(name)
        serve()
        val id = ask()
        download(id)
        link.online = true
        forget()
        send(hello)
        flush()
        assertTrue(sent().none { it is Status || it is Cancel })
        applied(state.value.sessions.single())
        forget()
        send(hello)
        flush()
        assertTrue(sent().none { it is Status })
        assertEquals(2L, sent().filterIsInstance<Inventory>().last().apps.single { it.packageName == name }.versionCode)
    }

    @Test fun unDownloadFallitoNonArrivaAlTelefono() = scenario {
        publish(name)
        serve { MockResponse().setResponseCode(404) }
        download(ask())
        assertEquals(Trouble.WITHDRAWN, trouble())
        link.online = true
        forget()
        send(hello)
        store().start()
        flush()
        assertTrue(sent().none { it is Status })
    }

    @Test fun duranteUnGestoIlTelefonoTrovaOccupato() = scenario { offer ->
        publish(name)
        val id = ask()
        link.online = true
        send(hello)
        send(offer.copy(operationId = id, manual = true))
        assertEquals(id, state.value.request?.message?.operationId)
        for (manual in listOf(true, false)) {
            val other = offer.copy(operationId = WearIds.newOperationId(), packageName = ALTRA, manual = manual)
            send(other)
            assertEquals(Reason.BUSY, waitFor<Status> { it.operationId == other.operationId }.reason)
        }
        val job = halfway(id)
        forget()
        send(hello)
        send(offer.copy(operationId = id))
        send(Cancel(offer.watchInstallId, id))
        send(offer)
        assertEquals(Reason.BUSY, waitFor<Status> { it.operationId == offer.operationId }.reason)
        flush()
        assertTrue(sent().filterIsInstance<Status>().none { it.operationId == id })
        assertEquals("accanto al progresso non serve un errore", emptyMap<String, Reason?>(), state.value.notices)
        assertEquals(id, state.value.transfer?.offer?.operationId)
        cancel(id)
        job.join()
        assertClean(this)
    }

    /** Dopo «occupato» il telefono rinuncia e manda sempre il suo annullo, che riguarda solo la sua offerta. */
    @Test fun occupatoEPoiAnnullatoNonToccaIlGesto() = scenario { offer ->
        publish(name)
        serve()
        val id = ask()
        link.online = true
        for (app in listOf(name, OTHER)) {
            val other = offer.copy(operationId = WearIds.newOperationId(), packageName = app)
            send(other)
            assertEquals(Reason.BUSY, waitFor<Status> { it.operationId == other.operationId }.reason)
            send(Cancel(saved.watch, other.operationId))
            assertEquals(id, saved.request?.message?.operationId)
        }
        download(id)
        assertEquals(Phase.COMMITTED, state.value.sessions.single().phase)
    }

    @Test fun laConfermaDelGestoFermaLaStessaApp() = scenario { offer ->
        publish(name)
        serve()
        val id = ask()
        download(id)
        state.value.sessions.single().run { seal(); result(this, -1, confirm = true) }
        link.online = true
        send(offer)
        assertEquals(Reason.BUSY, waitFor<Status> { it.operationId == offer.operationId }.reason)
        assertEquals(id to Phase.CONFIRM, state.value.sessions.single().let { it.offer.operationId to it.phase })
        assertTrue(state.value.notices.isEmpty())
    }

    /** Il telefono era lento, l'utente ha fatto dal polso, poi il telefono arriva: è tutto a posto, e si dice così. */
    @Test fun lOffertaInRitardoPerUnAppGiaAggiornataNonEUnErrore() = scenario { offer ->
        publish(name)
        serve()
        download(ask())
        applied(state.value.sessions.single())
        link.online = true
        forget()
        send(offer)
        flush()
        assertEquals(Reason.ALREADY_INSTALLED, (sent().first() as Status).reason)
        assertEquals(2L, (sent().last() as Inventory).apps.single { it.packageName == name }.versionCode)
        assertTrue(state.value.notices.isEmpty())
    }

    @Test fun unTelefonoNuovoSiAssociaAncheDuranteUnDownloadDelPolso() = scenario { offer ->
        publish(name)
        val id = ask()
        link.phone = "nuovo"
        link.online = true
        link.catalogs.clear()
        send(hello, "nuovo")
        assertEquals("nuovo", saved.node)
        assertEquals(id, state.value.request?.message?.operationId)
        send(offer, "nuovo")
        assertEquals(Reason.BUSY, waitFor<Status> { it.operationId == offer.operationId }.reason)
        cancel(id)
    }

    @Test fun neTelefonoNeWifi() = scenario {
        wifi.available = false
        ask()
        until { state.value.request == null }
        assertEquals(Reason.NETWORK, reason())
        assertEquals(Trouble.NO_WIFI, trouble())
        assertTrue(jobs().isEmpty())
        assertClean(this)
    }

    /** Col telefono che torna c'è già il suo Bluetooth: il lavoro parte e chiede il Wi-Fi insieme a chi lo aspettava. */
    @Test fun ilLavoroPuoPartirePrimaDelWifi() = scenario {
        wifi.available = false
        val first = ask()
        download(first)
        until { state.value.request == null }
        assertEquals(Trouble.NO_WIFI, trouble())
        assertClean(this)
        publish(name)
        serve()
        wifi.available = true
        val ready = CompletableDeferred<Unit>()
        wifi.opening = { ready.await() }
        val asked = wifi.uses.size
        val id = ask()
        val job = scope.launch { download(id) }
        until { wifi.uses.size == asked + 2 }
        assertEquals(id, state.value.request?.message?.operationId)
        ready.complete(Unit)
        job.join()
        assertEquals(Phase.COMMITTED, state.value.sessions.single().phase)
        until { wifi.held == 0 }
    }

    @Test fun seIlWifiCadeAMetaLoDiceEButtaIlParziale() = scenario {
        publish(name)
        // Un server vero che si ferma a metà della risposta.
        serve { apk().throttleBody(source.length() / 2, 10, TimeUnit.SECONDS) }
        val id = ask()
        val job = scope.launch { download(id) }
        until { partials().isNotEmpty() && wifi.server.requestCount == 1 }
        wifi.drop()
        job.join()
        assertEquals(Trouble.LOST, trouble())
        assertClean(this)
        // Riprovare riparte da zero, anche se il catalogo non è cambiato.
        serve()
        download(ask())
        assertEquals(Phase.COMMITTED, state.value.sessions.single().phase)
    }

    @Test fun ogniGuastoDelServerHaIlSuoMotivo() = scenario {
        publish(name)
        fun redirect(to: String) = MockResponse().setResponseCode(302).setHeader("Location", to)
        val cases = listOf<Triple<() -> MockResponse, Reason, Trouble?>>(
            Triple({ redirect("http://github.com/x.apk") }, Reason.POLICY, null),
            Triple({ redirect("https://example.com/x.apk") }, Reason.POLICY, null),
            Triple({ redirect("https://github.com/ancora.apk") }, Reason.POLICY, null),
            Triple({ MockResponse().setBody("corto") }, Reason.SIZE, null),
            Triple({ MockResponse().setChunkedBody("x".repeat(source.length().toInt() + 1), 100) }, Reason.SIZE, null),
            Triple({ MockResponse().setBody("x".repeat(source.length().toInt())) }, Reason.SHA256, null),
            Triple({ MockResponse().setResponseCode(404) }, Reason.UNAVAILABLE, Trouble.WITHDRAWN),
            // A pezzi: con una lunghezza dichiarata la JVM, a differenza di Android, scambia il taglio per una fine.
            Triple({ MockResponse().setChunkedBody(okio.Buffer().write(source.readBytes()), 200)
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) }, Reason.NETWORK, Trouble.STOPPED),
            Triple({ MockResponse().setResponseCode(410) }, Reason.UNAVAILABLE, Trouble.WITHDRAWN),
            // Un guasto passeggero non vuol dire che la versione è stata ritirata.
            Triple({ MockResponse().setResponseCode(503) }, Reason.NETWORK, Trouble.STOPPED),
            Triple({ MockResponse().setResponseCode(429) }, Reason.NETWORK, Trouble.STOPPED),
            Triple({ apk().setBodyDelay(4, TimeUnit.SECONDS) }, Reason.STALLED, Trouble.STALLED),
        )
        for ((answer, reason, trouble) in cases) {
            serve { answer() }
            download(ask())
            assertEquals(reason, reason())
            assertEquals(trouble, trouble())
            assertClean(this)
            assertTrue(state.value.sessions.none { it.phase.active })
        }
    }

    /** A CPU sospesa i timer non scattano: torna il Wi-Fi e il lavoro parte, ma il gesto era di tre ore fa. */
    @Test fun unaRichiestaScadutaNonSiScarica() = scenario {
        publish(name)
        serve()
        val start = System.currentTimeMillis()
        this@AutonomyTest.now = start
        val id = ask()
        delay(100)
        this@AutonomyTest.now = start + 3 * 60 * 60_000
        download(id)
        assertEquals(Reason.EXPIRED, reason())
        assertTrue(published.reads.isEmpty())
        assertTrue(state.value.sessions.isEmpty())
        assertTrue(jobs().isEmpty())
        assertClean(this)
    }

    @Test fun seAndroidRifiutaIlLavoroLoSiDice() = scenario {
        link.online = false
        // Il 2 è il lavoro del gesto, in ogni forma in cui si prova a programmarlo.
        shadowOf(app.getSystemService(android.app.job.JobScheduler::class.java)).failOnJob(2)
        request(entry)
        assertNull(state.value.request)
        assertEquals(Reason.INSTALLER, reason())
        assertTrue(wifi.uses.isEmpty())
    }

    @Test fun cioCheLaFonteNonHaNonSiScarica() = scenario {
        publish(name)
        for (trouble in listOf(Trouble.UNREACHABLE, Trouble.MANIFEST)) {
            published.failure = OwnFailure(trouble)
            download(ask())
            assertEquals(trouble, trouble())
            published.failure = null
            published.troubles[name] = trouble
            download(ask())
            assertEquals(trouble, trouble())
            published.troubles.clear()
        }
        published.apps.clear()
        download(ask())
        assertEquals(Trouble.NOT_PUBLISHED, trouble())
        // Il catalogo prometteva la 2. La fonte ha ancora la 1: la 2 è stata ritirata.
        publish(name, 1)
        download(ask())
        assertEquals(Trouble.WITHDRAWN, trouble())
        for ((change, reason) in listOf<Pair<WearRelease.() -> WearRelease, Reason>>(
            Pair({ copy(minSdk = 36) }, Reason.SDK), Pair({ copy(abis = listOf("x86_64", "x86")) }, Reason.ABI))) {
            publish(name, change = change)
            download(ask())
            assertEquals(reason, reason())
            assertNull(trouble())
        }
        assertTrue(wifi.urls.isEmpty())
        assertClean(this)
    }

    @Test fun unAppConUnaFirmaEstraneaNonSiTocca() = scenario {
        publish(name)
        shadowOf(app.packageManager).installPackage(watchPackageInfo(name, 1, Signature(byteArrayOf(9))))
        download(ask())
        assertEquals(Reason.SIGNERS, reason())
        assertTrue(wifi.urls.isEmpty())
    }

    @Test fun laPresaInCaricoConUnGestoChiedeConferma() = scenario {
        publish(name)
        serve()
        install(name, 1, managed = false)
        download(ask())
        assertEquals(InstallKind.ADOPTION, state.value.sessions.single().kind)
    }

    @Test fun annullareFermaOgniFase() = scenario {
        publish(name)
        serve()
        // In attesa del Wi-Fi.
        var id = ask()
        cancel(id)
        assertTrue(jobs().isEmpty())
        // Mentre legge l'indice.
        val entered = CountDownLatch(1)
        published.reading = { check -> entered.countDown(); while (true) { check(); Thread.sleep(5) } }
        id = ask()
        var job = scope.launch { download(id) }
        until { entered.count == 0L }
        cancel(id)
        withTimeout(2_000) { job.join() }
        published.reading = {}
        assertClean(this)
        // Mentre scarica: la lettura è ferma e l'annullamento chiude la connessione senza aspettare il server.
        id = ask()
        wifi.stuck = StuckConnection("http://localhost")
        job = scope.launch { download(id) }
        until { wifi.stuck?.waiting?.count == 0L }
        cancel(id)
        assertNull(state.value.transfer)
        withTimeout(2_000) { job.join() }
        assertClean(this)
        wifi.stuck = null
        // Mentre scrive la sessione, con abbastanza byte da coglierla.
        source.heavier(40 * 1024 * 1024)
        publish(name)
        id = ask()
        autonomy.runDownload(id)
        job = scope.launch { runInstall(id) }
        state.first { now -> now.sessions.any { it.phase == Phase.WRITING } }
        cancel(id)
        job.join()
        assertTrue(state.value.sessions.none { it.phase.active })
        assertClean(this)
        // In attesa di conferma.
        id = ask()
        download(id)
        result(state.value.sessions.single { it.phase.active }, -1, confirm = true)
        cancel(id)
        assertTrue(state.value.sessions.none { it.phase.active })
        assertEquals(setOf<Reason?>(null), state.value.notices.values.toSet())
        assertTrue(state.value.troubles.isEmpty())
        flush()
        assertTrue(sent().none { it is Status || it is Cancel })
    }

    @Test fun annullareUnAppInAttesaDiConfermaNonFermaIlDownloadDiUnAltra() = scenario {
        val other = entry.copy(id = "registro", packageName = OTHER)
        data(phone, Endpoint.CATALOG.path, checkNotNull(WearCodec.encode(Catalog(listOf(entry, other)))))
        for (app in listOf(name, OTHER)) publish(app)
        serve()
        val first = ask()
        download(first)
        result(state.value.sessions.single(), -1, confirm = true)
        val second = ask(other)
        cancel(first)
        assertTrue(downloadScheduled(app, second))
        val job = halfway(second)
        assertEquals(second, state.value.transfer?.offer?.operationId)
        cancel(first)
        assertEquals(second, state.value.transfer?.offer?.operationId)
        cancel(second)
        job.join()
        assertClean(this)
    }

    @Test fun ilLavoroCheDeveRipartireRiaccendeIlWifi() = scenario {
        publish(name)
        val id = ask()
        val job = halfway(id)
        job.cancel()
        autonomy.downloadStopped(id, lost = false)
        job.join()
        // Da solo il lavoro aspetterebbe una rete che nessuno chiede.
        until { wifi.held == 1 }
        val next = reborn()
        assertEquals(id, next.state.value.request?.message?.operationId)
        until { wifi.held == 1 }
        wifi.available = false
        val last = next.reborn()
        until { last.state.value.request == null }
        assertEquals(Trouble.NO_WIFI, last.state.value.troubles[name])
        assertTrue(jobs().none { it.service.className == DownloadJob::class.java.name })
    }

    @Test fun unProcessoNuovoRiprendeIlGestoDaOgniFase() = scenario {
        publish(name)
        val id = ask()
        // In attesa: il lavoro è ancora di Android.
        var next = reborn()
        assertEquals(id, next.state.value.request?.message?.operationId)
        // A metà: i byte si buttano e il lavoro, che riparte, trova la stessa richiesta.
        next.halfway(id)
        val deadline = next.saved.transfer?.deadline
        next = next.reborn()
        assertNull(next.state.value.transfer)
        assertEquals(id, next.state.value.request?.message?.operationId)
        assertEquals(deadline, next.state.value.request?.expires)
        assertEquals(emptyList<String>(), partials())
        // Completo e non ancora installato: si riusa, senza un altro download.
        serve()
        var downloads = 0
        published.arriving = { _, release, target ->
            downloads++
            shadowOf(app.packageManager).setPackageArchiveInfo(java.io.File(app.noBackupFilesDir, "verified-$id.apk").path,
                watchPackageInfo(name, release.versionCode, signature))
        }
        whileWriting = { throw CancellationException("processo chiuso") }
        runCatching { next.download(id) }
        assertEquals(1, downloads)
        next = next.reborn()
        assertTrue(next.saved.transfer?.status?.phase in listOf(WirePhase.VERIFYING, WirePhase.INSTALLING))
        assertTrue(jobs().any { it.service.className == InstallJob::class.java.name })
        next.runInstall(id)
        assertEquals(1, downloads)
        val session = next.state.value.sessions.single()
        assertEquals(Phase.COMMITTED, session.phase)
        // Dopo il commit resta solo l'esito di Android.
        session.seal()
        next = next.reborn()
        next.applied(next.state.value.sessions.single())
        assertEquals(Phase.INSTALLED, next.state.value.sessions.single().phase)
        assertClean(next)
    }

    @Test fun seIlSistemaHaToltoIlLavoroIlGestoNonRipartiDaSolo() = scenario {
        publish(name)
        val id = ask()
        halfway(id)
        kill()
        cancelDownload(app)
        val next = store()
        next.start()
        assertNull(next.state.value.request)
        assertNull(next.state.value.transfer)
        assertEquals(Trouble.STOPPED, next.state.value.troubles[name])
        assertEquals(emptyList<String>(), partials())
    }

    @Test fun ilLavoroFermatoTornaInAttesaSalvoSeECadutaLaRete() = scenario {
        publish(name)
        val id = ask()
        var job = halfway(id)
        job.cancel()
        autonomy.downloadStopped(id, lost = false)
        assertEquals(id, state.value.request?.message?.operationId)
        assertNull(state.value.transfer)
        job.join()
        job = halfway(id)
        job.cancel()
        autonomy.downloadStopped(id, lost = true)
        job.join()
        assertEquals(Trouble.LOST, trouble())
        assertClean(this)
    }

    @Test fun conIByteCompletiLaReteNonServePiu() = scenario {
        publish(name)
        serve()
        val id = ask()
        autonomy.runDownload(id)
        assertEquals(WirePhase.VERIFYING, state.value.transfer?.status?.phase)
        assertTrue(jobs().any { it.service.className == InstallJob::class.java.name })
        // Rilasciato il Wi-Fi, Android può fermare il lavoro proprio perché la rete non c'è più.
        autonomy.downloadStopped(id, lost = true)
        assertEquals(id, state.value.transfer?.offer?.operationId)
        runInstall(id)
        assertEquals(Phase.COMMITTED, state.value.sessions.single().phase)
        assertTrue(state.value.notices.isEmpty())
    }

    @Test fun ripartireDaZeroNonAllungaIlLimite() = scenario {
        publish(name)
        val start = System.currentTimeMillis()
        this@AutonomyTest.now = start
        val id = ask()
        for (minutes in listOf(0, 10, 20)) {
            this@AutonomyTest.now = start + minutes * 60_000
            val job = halfway(id)
            assertEquals(start + 30 * 60_000, state.value.transfer?.deadline)
            job.cancel()
            autonomy.downloadStopped(id, lost = false)
            job.join()
        }
        this@AutonomyTest.now = start + 30 * 60_000
        refresh()
        assertEquals(Reason.EXPIRED, reason())
        assertTrue(jobs().isEmpty())
        assertClean(this)
    }

    @Test fun loStalloVistoDalTimerParlaDelWifi() = scenario {
        publish(name)
        val job = halfway(ask())
        refresh()
        sleep(31)
        refresh()
        assertEquals(Trouble.STALLED, trouble())
        job.join()
        assertClean(this)
    }

    @Test fun unaRichiestaCheNonParteScade() = scenario {
        val start = System.currentTimeMillis()
        this@AutonomyTest.now = start
        val id = ask()
        this@AutonomyTest.now = start + 15 * 60_000
        refresh()
        assertNull(state.value.request)
        assertEquals(Reason.EXPIRED, reason())
        assertTrue(jobs().isEmpty())
        download(id)
        assertTrue(published.reads.isEmpty())
    }

    @Test fun ilCanaleSceltoValeAnchePerIlPolso() = scenario {
        publish(name)
        published.apps[name] = published.apps.getValue(name).copy(beta = release(3))
        serve()
        channel(name, ReleaseChannel.BETA)
        download(ask())
        assertEquals(3L, state.value.sessions.single().offer.versionCode)
    }

    @Test fun ilDoppioToccoEUnaSolaRichiesta() = scenario {
        val id = ask()
        request(entry)
        assertEquals(id, state.value.request?.message?.operationId)
        assertTrue(state.value.notices.isEmpty())
        assertEquals(1, jobs().size)
        cancel(id)
    }

    @Test fun senzaPermessoNonSiChiedeNemmenoIlWifi() = scenario {
        link.online = false
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        request(entry)
        assertEquals(Reason.PERMISSION, reason())
        assertTrue(wifi.uses.isEmpty())
    }
}
