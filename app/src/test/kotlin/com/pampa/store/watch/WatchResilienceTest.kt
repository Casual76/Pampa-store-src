package com.pampa.store.watch

import com.pampa.store.data.*
import com.pampa.store.wear.protocol.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

/** Messaggi persi, esiti tardivi e lavori interrotti. In gran parte dal ricontrollo di O5. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class WatchResilienceTest : WatchPhoneFixture() {
    private val meteo = watchFixture("dev.pampa.fluidweather").copy(repository = RepositoryRef("Casual76", "FluidWeather"))
    private fun newer(code: Long = 5_000_000_000) =
        app.wear!!.stable!!.copy(version = "3", versionCode = code, sha256 = "c".repeat(64))
    private fun releases(vararg apps: AppEntry, inherited: Map<String, Channel> = emptyMap()) =
        WatchReleases(CachedCatalog(apps.toList()), WatchTrust.published, inherited = inherited)

    @Test fun alLimiteDiTempoIlPolsoVieneAvvisato() = runTest {
        onSend = { while (true) { delay(5_000); report(.02f + currentTime / 5_000 / 1000f) } }
        start()
        phone.install(id, app.id)
        phone.runNext(id, budget = 60_000)
        assertTrue(last().timeLimit)
        assertEquals(1, cancels.size)
    }

    @Test fun unaRichiestaBocciataPrimaDelDownloadLiberaIlPolso() = runTest {
        start()
        receive(wish())
        hello = hello.copy(canRequestPackageInstalls = false)
        phone.refresh()
        phone.runNext(id)
        assertEquals(Reason.PERMISSION, last().reason)
        assertEquals(0, prepared)
        assertEquals(1, cancels.size)
    }

    @Test fun dopoLUltimoByteNonSiRimandaTutto() = runTest {
        onSend = { report(1f) }
        runOne()
        assertEquals(1, offers.size)
        assertEquals(Reason.STALLED, last().reason)
        assertTrue(last().awaitingReceipt)
    }

    @Test fun dopoLAccettazioneIlSilenzioNonAnnullaIlPolso() = runTest {
        onSend = { report(1f); answer(it, Phase.VERIFYING) }
        runOne()
        assertEquals(Reason.STALLED, last().reason)
        assertTrue(cancels.isEmpty())
    }

    @Test fun unOffertaSenzaRispostaSiRipeteUnaVoltaEPoiSiRitira() = runTest {
        onOffer = {}
        runOne()
        assertEquals(listOf(offers.first(), offers.first()), offers)
        assertEquals(1, cancels.size)
    }

    @Test fun unaRispostaPersaNonFaFallireLaConsegna() = runTest {
        onOffer = { if (offers.size == 2) answer(it, Phase.ACCEPT) }
        runOne()
        assertEquals(Phase.INSTALLED, last().phase)
        assertEquals(1, offers.map { it.operationId }.toSet().size)
    }

    @Test fun ilCanaleSceltoSulPolsoArrivaInFondo() = runTest {
        data = releases(app.copy(wear = app.wear!!.copy(beta = newer())))
        start()
        receive(wish(ReleaseChannel.BETA))
        phone.refresh()
        phone.runNext(id)
        assertEquals("${last().reason}", Phase.INSTALLED, last().phase)
        assertEquals(5_000_000_000, offers.single().versionCode)
    }

    @Test fun installareDalPolsoNonFissaIlCanaleEreditato() = runTest {
        val entry = app.copy(wear = app.wear!!.copy(beta = newer()))
        data = releases(entry, inherited = mapOf(app.id to Channel.BETA))
        start()
        receive(wish(catalogs.values.single().apps.single().channel))
        phone.runNext(id)
        data = releases(entry, inherited = mapOf(app.id to Channel.STABLE))
        phone.refresh()
        assertEquals(Channel.STABLE, phone.state.value.devices.single().apps.single { it.id == app.id }.channel)
    }

    @Test fun laRichiestaInCodaReggeSeCambiaSoloIlCatalogo() = runTest {
        start()
        receive(wish())
        data = releases(app.copy(description = "testo nuovo"))
        phone.refresh()
        phone.runNext(id)
        assertEquals("${last().reason}", Phase.INSTALLED, last().phase)
    }

    @Test fun ilMotivoDopoIlCommitEDiverso() = runTest {
        onSend = { report(1f); answer(it, Phase.INSTALLING) }
        runOne()
        assertEquals(Reason.EXPIRED, last().reason)
    }

    @Test fun laRicevutaTardivaCorreggeLoStato() = runTest {
        onSend = { report(1f) }
        runOne()
        assertEquals(Phase.FAILED, last().phase)
        answer(offers.single(), Phase.FAILED, Reason.SHA256)
        assertEquals(Reason.SHA256, last().reason)
    }

    @Test fun laConfermaTardivaRiapreLoStato() = runTest {
        onSend = { answer(it, Phase.VERIFYING) }
        runOne()
        assertEquals(Reason.STALLED, last().reason)
        answer(offers.single(), Phase.AWAITING_CONFIRMATION)
        assertEquals(Phase.AWAITING_CONFIRMATION, last().phase)
        assertNull(last().reason)
        assertEquals(now + 86_400_000, last().deadline)
        phone.cancel(id, app.id)
        assertEquals(Phase.CANCELLED, last().phase)
    }

    @Test fun laConfermaDiUnInvioAnnullatoNonLoRiapre() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        onCancel = {}
        runOne()
        phone.cancel(id, app.id)
        now += 15_001
        phone.expire()
        answer(offers.single(), Phase.AWAITING_CONFIRMATION)
        assertEquals(Step.DONE, last().step)
    }

    @Test fun ilCancelPersoSiRipeteQuandoIlPolsoTorna() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        onCancel = { throw IOException() }
        runOne()
        phone.cancel(id, app.id)
        now += 15_001
        phone.expire()
        assertEquals(Phase.FAILED, last().phase)
        onCancel = { receive(Status(id, it.operationId, Phase.CANCELLED)) }
        phone.refresh()
        assertEquals(2, cancels.size)
        assertEquals(Phase.CANCELLED, last().phase)
        phone.refresh()
        assertEquals(2, cancels.size)
    }

    @Test fun laRichiestaFallitaLiberaIlPolsoAncheSeIlCancelSiPerde() = runTest {
        onPrepare = { throw DeliveryFailure(Reason.UNAVAILABLE) }
        onCancel = { throw IOException() }
        start()
        val wish = wish()
        receive(wish)
        phone.runNext(id)
        onCancel = {}
        start()
        assertEquals(listOf(wish.operationId, wish.operationId), cancels.map { it.operationId })
        phone.refresh()
        assertEquals(2, cancels.size)
    }

    @Test fun chiHaAnnullatoNonLeggeUnErroreDiRete() = runTest {
        onSend = { awaitCancellation() }
        onCancel = { throw IOException() }
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        runCurrent()
        phone.cancel(id, app.id)
        work.join()
        assertEquals("senza risposta l'esito resta incerto", Phase.FAILED, last().phase)
        answer(offers.single(), Phase.FAILED, Reason.NETWORK)
        assertEquals(Phase.CANCELLED, last().phase)
        assertNull(last().reason)
    }

    @Test fun annullareInCodaUnaRichiestaDelPolsoLoLibera() = runTest {
        start()
        receive(wish())
        phone.cancel(id, app.id)
        assertEquals(1, cancels.size)
        assertEquals(Phase.CANCELLED, last().phase)
    }

    @Test fun duranteLaRicercaNonSiAccodaSuInventariVecchi() = runTest {
        start()
        silent = true
        val search = launch { phone.refresh() }
        runCurrent()
        receive(hello)
        phone.install(id, app.id)
        assertTrue(phone.state.value.operations.isEmpty())
        search.join()
    }

    @Test fun unAppEstraneaConLoStessoNomeNonContaComeInstallata() = runTest {
        onSend = { report(1f) }
        runOne()
        inventory = listOf(installed.copy(versionCode = 9_000_000_000, signers = listOf("d".repeat(64))))
        phone.refresh()
        assertNotEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun seLInventarioDiceInstallataLaCodaRiparte() = runTest {
        onSend = {
            report(1f)
            inventory = listOf(installed.copy(versionCode = it.versionCode))
            phone.refresh()
            awaitCancellation()
        }
        start()
        phone.install(id, app.id)
        val began = currentTime
        phone.runNext(id)
        assertEquals(Phase.INSTALLED, last().phase)
        assertTrue("${currentTime - began} ms", currentTime - began < 20_000)
    }

    @Test fun ilRifiutoDopoLeVentiquattroOreConta() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        runOne()
        now += 86_400_001
        phone.expire()
        assertEquals(Reason.EXPIRED, last().reason)
        answer(offers.single(), Phase.FAILED, Reason.USER_DECLINED)
        assertEquals(Reason.USER_DECLINED, last().reason)
    }

    @Test fun lInstallataDelTentativoVecchioConta() = runTest {
        var turn = 0
        onSend = { if (++turn == 1) throw IOException(); awaitCancellation() }
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        advanceTimeBy(10_000)
        assertEquals(2, offers.size)
        answer(offers.first(), Phase.INSTALLED)
        work.join()
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun unaVersioneNuovaNonSostituisceLaRichiestaDelPolso() = runTest {
        data = releases(app, meteo)
        start()
        phone.install(id, meteo.id)
        val wish = wish()
        receive(wish)
        data = releases(app.copy(wear = app.wear!!.copy(stable = newer())), meteo)
        phone.refresh()
        phone.install(id, app.id)
        assertEquals(wish.operationId, last().operationId)
    }

    @Test fun unAutomaticoInterrottoTornaInCodaELasciaPassareIlGesto() = runTest {
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        onSend = { awaitCancellation() }
        start(true)
        val work = launch { phone.runNext(id, manual = false) }
        runCurrent()
        work.cancelAndJoin()
        assertEquals(Step.QUEUED, last().step)
        answer(offers.single(), Phase.FAILED, Reason.NETWORK)
        assertEquals(Step.QUEUED, last().step)
        phone.install(id, app.id)
        assertTrue(last().manual)
        phone.refresh()
        assertEquals("il vecchio invio si annulla quando il polso torna", offers.single().operationId, cancels.single().operationId)
    }

    @Test fun unLavoroInterrottoDopoLUltimoByteAspettaLaRicevuta() = runTest {
        onSend = { report(1f); answer(it, Phase.VERIFYING) }
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals(Step.WAITING, last().step)
        work.cancelAndJoin()
        assertEquals(Step.DONE, last().step)
        phone.runNext(id)
        assertEquals(1, offers.size)
        answer(offers.single(), Phase.INSTALLED)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun unOffertaScadutaPrimaDelRiavvioRiparteConUnNuovoId() = runTest {
        onOffer = { awaitCancellation() }
        start()
        phone.install(id, app.id)
        val saved = folder.root.resolve("watch-queue-v1.json")
        val work = launch { phone.runNext(id) }
        runCurrent()
        val crashed = saved.readText()
        work.cancelAndJoin()
        saved.writeText(crashed)
        now += 30_000
        start()
        onOffer = { answer(it, Phase.ACCEPT) }
        phone.runNext(id)
        assertEquals(2, offers.map { it.operationId }.toSet().size)
        assertEquals(offers.first().operationId, cancels.single().operationId)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun unAutomaticoCedeIlPassoAlGesto() = runTest {
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        data = releases(app, meteo)
        start(true)
        phone.install(id, meteo.id)
        assertFalse(phone.runNext(id, manual = false))
        assertTrue(offers.isEmpty())
        assertTrue(phone.runNext(id, manual = true))
        assertEquals(meteo.packageName, offers.single().packageName)
        assertTrue(phone.runNext(id, manual = false))
        assertEquals(app.packageName, offers.last().packageName)
    }
}
