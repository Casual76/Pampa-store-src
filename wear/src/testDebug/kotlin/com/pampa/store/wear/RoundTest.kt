package com.pampa.store.wear

import android.app.Application
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Phase as WirePhase
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val HOUR = 60 * 60_000L
private const val DAY = 24 * HOUR

/** Il giro di aggiornamenti senza telefono. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
internal class RoundTest : WatchFixture() {
    private val name = entry.packageName
    private val self = app.packageName

    /** Un polso col consenso, due app gestite da aggiornare e il telefono appena andato via. */
    private fun alone(consent: Boolean = true, check: suspend WatchStore.(Offer) -> Unit) {
        uptime = 3 * HOUR
        scenario { offer ->
            for (app in listOf(name, OTHER)) {
                install(app)
                publish(app)
            }
            serve()
            charging()
            if (consent) autonomy.consent(true)
            link.online = false
            forget()
            check(offer)
        }
    }

    /** Il lavoro in carica. Android applica ogni sessione appena la riceve, salvo che [apply] dica altro. */
    private suspend fun WatchStore.round(apply: suspend WatchStore.(InstallSession) -> Unit = { applied(it) }) = coroutineScope {
        val answers = launch(start = CoroutineStart.UNDISPATCHED) {
            val done = mutableSetOf<Int>()
            state.collect { now ->
                now.sessions.filter { it.phase == Phase.COMMITTED && done.add(it.sessionId) }.forEach { apply(it) }
            }
        }
        autonomy.runRound()
        answers.cancel()
    }
    private fun WatchStore.version(app: String) = installer.installed(app)?.versionCode
    private fun due() = jobs().any { it.service.className == RoundJob::class.java.name }
    private fun downloads() = wifi.urls.count { it.startsWith("https://github.com/") }

    @Test fun senzaConsensoNonSuccedeNiente() = alone(consent = false) {
        assertFalse(state.value.alone)
        later(30 * DAY)
        refresh()
        round()
        assertTrue(jobs().isEmpty())
        assertTrue(wifi.uses.isEmpty())
        assertEquals(1L, version(name))
        // È un consenso a parte: quello del telefono non lo accende.
        automatic(true)
        refresh()
        assertFalse(state.value.alone)
        assertTrue(jobs().isEmpty())
    }

    @Test fun dopoSetteGiorniAggiornaTutteConUnControlloSolo() = alone {
        assertEquals(listOf(CountJob::class.java.name), jobs().map { it.service.className })
        later(7 * DAY - 1)
        refresh()
        assertFalse(due())
        round()
        assertTrue(wifi.uses.isEmpty())
        later(1)
        refresh()
        assertTrue(due())
        round()
        assertEquals(listOf(2L, 2L), listOf(name, OTHER).map { version(it) })
        assertEquals(1, published.reads.size)
        assertTrue(wifi.uses.all { it })
        assertEquals(0, wifi.held)
        assertNull(saved.round)
        assertTrue(state.value.notices.isEmpty())
        flush()
        assertTrue(sent().all { it is Inventory })
    }

    @Test fun unGiroAlGiornoAlMassimo() = alone {
        later(7 * DAY)
        round()
        later(DAY - 1)
        refresh()
        round()
        assertEquals(1, published.reads.size)
        later(1)
        refresh()
        assertTrue(due())
        round()
        assertEquals(2, published.reads.size)
    }

    @Test fun lOraDiSistemaEIRiavviiNonFannoScattareNiente() = alone {
        val start = System.currentTimeMillis()
        for (jump in listOf(400 * DAY, -400 * DAY, 0)) {
            this@RoundTest.now = start + jump
            refresh()
            round()
            assertFalse(due())
        }
        later(6 * DAY)
        refresh()
        // Riavvio: il conteggio di Android riparte da zero, il silenzio no.
        reboot(2 * HOUR)
        val next = reborn()
        next.round()
        assertTrue(published.reads.isEmpty())
        later(21 * HOUR)
        next.refresh()
        assertFalse(due())
        later(2 * HOUR)
        next.refresh()
        assertTrue(due())
    }
    private fun reboot(value: Long) { uptime = value }

    @Test fun contaSoloUnMessaggioValidoDelTelefonoAssociato() = alone { offer ->
        later(6 * DAY)
        refresh()
        val quiet = saved.quiet
        // Vicino ma zitto, illeggibile, estraneo, lontano: nessuno di questi è un contatto.
        link.online = true
        message(phone, Endpoint.OFFER.path, byteArrayOf(1))
        send(offer.copy(watchInstallId = WearIds.newOperationId()))
        send(offer, "estraneo")
        link.online = false
        send(offer)
        assertEquals(quiet, saved.quiet)
        link.online = true
        send(Cancel(saved.watch, WearIds.newOperationId()))
        assertEquals(0, saved.quiet.spent)
        link.online = false
        later(6 * DAY)
        refresh()
        assertFalse(due())
        later(DAY)
        refresh()
        assertTrue(due())
        // Il telefono torna prima della ricarica: il giro preparato non serve più.
        link.online = true
        send(hello)
        assertFalse(due())
        assertTrue(jobs().isNotEmpty())
    }

    @Test fun unTelefonoMaiVistoContaDalPrimoAvvio() = runBlocking(scope.coroutineContext.minusKey(Job)) {
        try {
            ready()
            reboot(HOUR)
            val store = store()
            store.start()
            install(name)
            publish(name)
            serve()
            charging()
            store.autonomy.consent(true)
            later(7 * DAY)
            store.round()
            assertNull(store.saved.node)
            assertEquals(2L, store.version(name))
            assertNull(store.state.value.transfer)
        } finally {
            scope.cancel()
            wifi.close()
        }
    }

    @Test fun soloInCaricaEConIlWifi() = alone {
        later(7 * DAY)
        charging(false)
        round()
        assertTrue(wifi.uses.isEmpty())
        charging()
        wifi.available = false
        round()
        assertEquals(1, wifi.uses.size)
        assertTrue(published.reads.isEmpty())
        assertTrue(state.value.notices.isEmpty())
        // Il giro di oggi non è cominciato: si riprova appena c'è la rete.
        refresh()
        assertTrue(due())
        wifi.available = true
        round()
        assertEquals(2L, version(name))
    }

    @Test fun loStorePerPrimoEIlGiroRiprendeDalleAppRimaste() = alone {
        install(self, managed = false)
        publish(self)
        later(7 * DAY)
        val order = mutableListOf<String>()
        val job = scope.launch {
            round { session ->
                order += session.offer.packageName
                // Android chiude lo Store per sostituirlo: nessuno continua il giro.
                awaitCancellation()
            }
        }
        until { order.isNotEmpty() }
        assertEquals(listOf(self), order)
        state.value.sessions.single().seal()
        job.cancelAndJoin()
        kill()
        install(self, 2, managed = false)
        val next = store()
        next.start()
        assertEquals(Phase.INSTALLED, next.state.value.sessions.single().phase)
        assertEquals(setOf(name, OTHER), next.saved.round?.toSet())
        assertTrue(due())
        next.round()
        assertEquals(listOf(2L, 2L), listOf(name, OTHER).map { next.version(it) })
        assertEquals(3, downloads())
        assertNull(next.saved.round)
    }

    @Test fun uccisoMentreScaricaRicominciaQuellAppEPoiLeAltre() = alone {
        busy()
        val next = reborn()
        assertNull(next.state.value.transfer)
        assertEquals(emptyList<String>(), partials())
        assertTrue(next.state.value.notices.isEmpty())
        assertEquals(2, next.saved.round?.size)
        next.round()
        assertEquals(listOf(2L, 2L), listOf(name, OTHER).map { next.version(it) })
    }

    @Test fun uccisoDopoIlDownloadFinisceQuellAppUnaVoltaSola() = alone {
        later(7 * DAY)
        whileWriting = { throw CancellationException("processo chiuso") }
        val first = scope.launch { round() }
        until { whileWriting == null }
        val current = checkNotNull(saved.transfer).offer
        kill()
        first.join()
        val next = store()
        next.start()
        assertEquals(current, next.saved.transfer?.offer)
        assertFalse(current.packageName in next.saved.round.orEmpty())
        // Il giro aspetta l'installazione rimasta, che finisce il suo lavoro di sempre.
        val round = next.scope.launch { next.round() }
        next.runInstall(current.operationId)
        round.join()
        assertNull(next.saved.transfer)
        assertEquals(listOf(2L, 2L), listOf(name, OTHER).map { next.version(it) })
        assertEquals(2, downloads())
    }

    @Test fun soloLeAppInstallateESoloQuelleGestite() = alone {
        shadowOf(app.packageManager).removePackage(name)
        install(OTHER, managed = false)
        shadowOf(app.packageManager).setInstallSourceInfo(OTHER, "adb", null, null, "adb", null, 0)
        later(7 * DAY)
        round()
        assertNull(version(name))
        assertEquals(1L, version(OTHER))
        assertEquals(0, downloads())
        assertEquals(setOf(self, OTHER), published.reads.single())
        // Non sparisce: è un aggiornamento che aspetta un gesto.
        val found = checkNotNull(state.value.catalog).apps.single { it.packageName == OTHER }
        assertEquals(2L, found.versionCode)
        request(found)
        val id = checkNotNull(state.value.request).message.operationId
        autonomy.runDownload(id)
        runInstall(id)
        assertEquals(InstallKind.ADOPTION, state.value.sessions.single().kind)
        // Il catalogo nuovo del telefono ha l'ultima parola.
        data(phone, Endpoint.CATALOG.path, checkNotNull(WearCodec.encode(Catalog(listOf(entry.copy(name = "Altro"))))))
        assertTrue(saved.found.isEmpty())
    }

    @Test fun nessunaAppRottaFermaLeAltre() = alone {
        fun answer(broken: () -> MockResponse) = serve { if ("/FluidWeather/" in it.path!!) broken() else apk() }
        // Di notte si tace, salvo quando i byte pubblicati non sono quelli promessi.
        val silence = emptyMap<String, Reason?>()
        for ((expected, broken) in listOf<Pair<Map<String, Reason?>, () -> Unit>>(
            silence to { published.troubles[name] = Trouble.UNREACHABLE },
            silence to { published.troubles[name] = Trouble.MANIFEST },
            silence to { published.apps -= name },
            silence to { publish(name) { copy(minSdk = 36) } },
            silence to { answer { MockResponse().setResponseCode(404) } },
            mapOf(name to Reason.SIZE) to { answer { MockResponse().setBody("x") } },
            silence to { answer { apk().setBodyDelay(3, TimeUnit.SECONDS) } },
        )) {
            broken()
            install(OTHER)
            later(8 * DAY)
            round()
            assertEquals(1L, version(name))
            assertEquals(2L, version(OTHER))
            assertEquals(expected, state.value.notices)
            assertTrue(state.value.troubles.isEmpty())
            published.troubles.clear()
            publish(name)
            serve()
        }
    }

    @Test fun unImprontaSbagliataSiDiceENonFermaLAltra() = alone {
        publish(name) { copy(sha256 = "a".repeat(64)) }
        later(7 * DAY)
        round()
        assertEquals(1L, version(name))
        assertEquals(2L, version(OTHER))
        assertEquals(Reason.SHA256, state.value.notices[name])
        flush()
        assertTrue(sent().all { it is Inventory })
    }

    @Test fun unIndiceIrraggiungibileChiudeIlGiroFinoADomani() = alone {
        published.failure = OwnFailure(Trouble.UNREACHABLE)
        later(7 * DAY)
        round()
        assertNull(saved.round)
        refresh()
        assertFalse(due())
        assertTrue(state.value.notices.isEmpty())
        published.failure = null
        later(DAY)
        round()
        assertEquals(2L, version(name))
    }

    @Test fun seIlWifiCadeIlGiroRiprendeDaLi() = alone {
        later(7 * DAY)
        val job = halfway({ it == OTHER }) { round() }
        wifi.drop()
        job.join()
        assertNull(state.value.transfer)
        assertEquals(emptyList<String>(), partials())
        assertTrue(state.value.notices.isEmpty())
        assertTrue(OTHER in saved.round.orEmpty())
        refresh()
        assertTrue(due())
        round()
        assertEquals(listOf(2L, 2L), listOf(name, OTHER).map { version(it) })
    }

    @Test fun unAppSuCuiCadeSempreLaReteNonBloccaLeAltre() = alone {
        later(7 * DAY)
        repeat(2) {
            val job = halfway({ it == name }) { round() }
            wifi.drop()
            job.join()
            assertEquals(name, saved.round?.last())
        }
        assertEquals(listOf(1L, 2L), listOf(name, OTHER).map { version(it) })
    }

    @Test fun unAppCheNonFinisceMaiNonFermaIGiorniDopo() = alone {
        later(7 * DAY)
        for (version in 2L..3L) {
            publish(OTHER, version)
            repeat(2) {
                val job = halfway({ it == name }) { round() }
                wifi.drop()
                job.join()
            }
            assertEquals(listOf(1L, version), listOf(name, OTHER).map { version(it) })
            later(DAY)
        }
    }

    @Test fun unaCaricaSempreCortaNonFermaLeAltre() = alone {
        later(7 * DAY)
        repeat(2) {
            val job = halfway({ it == name }) { round() }
            job.cancel()
            autonomy.roundStopped(late = false)
            job.join()
            later(DAY)
        }
        assertEquals(listOf(1L, 2L), listOf(name, OTHER).map { version(it) })
    }

    @Test fun seIlTelefonoETornatoLaReteCheCadeNonRiapreIlGiro() = alone {
        val job = busy()
        link.online = true
        send(hello)
        wifi.drop()
        job.join()
        assertNull(saved.round)
    }

    @Test fun unAppCheAspettaGiaLaConfermaNonSiRiscarica() = alone {
        later(7 * DAY)
        request(entry)
        val id = checkNotNull(state.value.request).message.operationId
        autonomy.runDownload(id)
        runInstall(id)
        state.value.sessions.single().run { seal(); result(this, -1, confirm = true) }
        round()
        assertEquals(1, wifi.urls.count { "/FluidWeather/" in it })
        assertEquals(Phase.CONFIRM, state.value.sessions.single { it.offer.packageName == name }.phase)
        assertTrue(state.value.notices.isEmpty())
        assertEquals(2L, version(OTHER))
    }

    @Test fun ilGiroUsaIlCanaleSceltoSulPolso() = alone {
        published.apps[name] = published.apps.getValue(name).copy(beta = release(3))
        channel(name, ReleaseChannel.BETA)
        later(7 * DAY)
        round()
        assertEquals(3L, version(name))
        // Tornare a stabile non porta indietro.
        channel(name, ReleaseChannel.STABLE)
        later(DAY)
        round()
        assertEquals(3L, version(name))
        assertEquals(2, downloads())
    }

    @Test fun senzaPermessoIlGiroNonAccendeIlWifi() = alone {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        later(7 * DAY)
        round()
        assertTrue(wifi.uses.isEmpty())
    }

    /** Riprogrammare un lavoro periodico fa ripartire da capo le sue 6 ore. */
    @Test fun aprireLoStoreNonRimandaIlConteggio() = alone {
        val count = jobs().single()
        refresh()
        assertSame(count, jobs().single())
    }

    private suspend fun WatchStore.busy(): Job {
        later(7 * DAY)
        return halfway { round() }
    }

    @Test fun unOffertaDelTelefonoHaLaPrecedenzaSulGiro() = alone { offer ->
        val job = busy()
        val mine = checkNotNull(state.value.transfer).offer
        link.online = true
        send(hello)
        // Il giro non prosegue, ma l'app in corso non è un errore e non si ferma per un saluto: il suo lavoro resta.
        assertTrue(due())
        assertEquals(mine, state.value.transfer?.offer)
        assertNull(saved.round)
        val refused = offer.copy(operationId = WearIds.newOperationId(), expiresAtEpochMs = 1)
        send(refused)
        assertEquals(Reason.EXPIRED, waitFor<Status> { it.operationId == refused.operationId }.reason)
        assertEquals(mine, state.value.transfer?.offer)
        send(offer)
        assertEquals(offer, state.value.transfer?.offer)
        assertEquals(WirePhase.ACCEPT, waitFor<Status> { it.operationId == offer.operationId }.phase)
        withTimeout(3_000) { job.join() }
        assertEquals(offer, state.value.transfer?.offer)
        assertTrue(state.value.notices.isEmpty())
        assertFalse(mine.operationId in saved.receipts)
        assertEquals(emptyList<String>(), partials())
        flush()
        assertTrue(statuses().none { it.operationId == mine.operationId })
        assertEquals(1, downloads())
    }

    @Test fun lOffertaVinceAncheMentreIlPolsoScriveLaSessione() = alone { offer ->
        // Abbastanza byte perché l'offerta arrivi a scrittura in corso.
        source.heavier(40 * 1024 * 1024)
        for (app in listOf(name, OTHER)) publish(app)
        later(7 * DAY)
        val job = scope.launch { round() }
        state.first { now -> now.sessions.any { it.phase == Phase.WRITING } }
        val mine = state.value.sessions.single().offer
        link.online = true
        send(offer.copy(packageName = mine.packageName))
        assertEquals(offer.operationId, state.value.transfer?.offer?.operationId)
        job.join()
        assertTrue(state.value.sessions.none { it.phase.active })
        assertEquals(offer.operationId, state.value.transfer?.offer?.operationId)
        assertTrue(state.value.notices.isEmpty())
        flush()
        assertTrue(statuses().none { it.operationId == mine.operationId })
    }

    @Test fun unOffertaArrivataMentreSiAccendeIlWifiNonSiPerde() = alone { offer ->
        later(7 * DAY)
        wifi.opening = {
            // Il primo è per l'indice, il secondo per i byte.
            if (wifi.uses.size == 2) {
                link.online = true
                send(offer)
            }
        }
        round()
        assertEquals(offer, state.value.transfer?.offer)
        assertFalse(checkNotNull(state.value.transfer).own)
        assertEquals(0, downloads())
    }

    @Test fun annullareUnAppFermaIlGiroFinoADomani() = alone {
        val job = busy()
        val offer = checkNotNull(state.value.transfer).offer
        cancel(offer.operationId)
        withTimeout(3_000) { job.join() }
        assertNull(saved.round)
        assertEquals(1, downloads())
        assertEquals(setOf(offer.packageName), state.value.notices.keys)
        refresh()
        assertFalse(due())
        later(DAY)
        round()
        assertEquals(listOf(2L, 2L), listOf(name, OTHER).map { version(it) })
    }

    @Test fun togliereIlConsensoFermaTutto() = alone {
        val job = busy()
        autonomy.consent(false)
        assertNull(state.value.transfer)
        assertFalse(state.value.alone)
        assertTrue(jobs().none { it.service.className != InstallJob::class.java.name })
        withTimeout(3_000) { job.join() }
        assertTrue(state.value.notices.isEmpty())
        assertEquals(emptyList<String>(), partials())
        assertEquals(1, downloads())
    }

    @Test fun togliereIlConsensoMentreSiScriveNonLasciaAvvisi() = alone {
        later(7 * DAY)
        whileWriting = { autonomy.consent(false) }
        round()
        assertNull(whileWriting)
        assertTrue(state.value.notices.isEmpty())
        // Nemmeno dopo: la sessione annullata resta su disco un giorno.
        assertTrue(reborn().state.value.notices.isEmpty())
    }

    @Test fun ilConsensoTelefonicoNonValePerIlPolsoENemmenoIlContrario() = alone { offer ->
        link.online = true
        send(offer.copy(manual = false))
        assertEquals(Reason.AUTO_UPDATE_OFF, waitFor<Status> { it.operationId == offer.operationId }.reason)
        forget()
        automatic(true)
        autonomy.consent(false)
        assertTrue(waitFor<Hello>().autoUpdate)
        assertFalse(saved.alone)
    }

    private fun takenByOthers() = shadowOf(app.packageManager).setInstallSourceInfo(name, "altro", null, null, "altro", null, 0)

    @Test fun cambiareProprietarioPrimaDelCommitFermaLAutomatico() = alone {
        shadowOf(app.packageManager).removePackage(OTHER)
        later(7 * DAY)
        whileWriting = ::takenByOthers
        round()
        assertEquals(1L, version(name))
        assertTrue(state.value.sessions.none { it.phase.active })
    }

    /** Qui la sessione non esiste ancora: senza un controllo partirebbe una presa in carico, con la sua conferma. */
    @Test fun cambiareProprietarioDuranteIlDownloadNonApreUnaConferma() = alone {
        shadowOf(app.packageManager).removePackage(OTHER)
        later(7 * DAY)
        val arrived = published.arriving
        published.arriving = { app, release, target ->
            arrived(app, release, target)
            takenByOthers()
        }
        round()
        assertEquals(1, downloads())
        assertEquals(1L, version(name))
        assertTrue(state.value.sessions.isEmpty())
    }

    @Test fun ilLavoroFermatoLasciaIlGiroDaRiprendere() = alone {
        val job = busy()
        job.cancel()
        autonomy.roundStopped(late = false)
        job.join()
        assertNull(state.value.transfer)
        assertTrue(state.value.notices.isEmpty())
        assertEquals(2, saved.round?.size)
        round()
        assertEquals(listOf(2L, 2L), listOf(name, OTHER).map { version(it) })
    }

    @Test fun unAppTroppoLentaAspettaDomaniELasciaIlPosto() = alone {
        val job = busy()
        val slow = checkNotNull(state.value.transfer).offer.packageName
        job.cancel()
        autonomy.roundStopped(late = true)
        job.join()
        assertEquals(listOf(name, OTHER) - slow, saved.round)
        round()
        assertEquals(1L, version(slow))
        assertEquals(2L, version((listOf(name, OTHER) - slow).single()))
        later(DAY)
        round()
        assertEquals(2L, version(slow))
    }

    @Test fun unaRichiestaInAttesaPassaPrimaDelGiro() = alone {
        request(entry)
        val id = checkNotNull(state.value.request).message.operationId
        later(7 * DAY)
        val job = scope.launch { round() }
        delay(100)
        assertTrue(published.reads.isEmpty())
        cancel(id)
        job.join()
        assertEquals(2L, version(name))
    }
}
