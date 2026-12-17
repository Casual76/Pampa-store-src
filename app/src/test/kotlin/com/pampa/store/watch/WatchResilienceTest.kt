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
    /** Il processo muore: resta solo ciò che era già su disco. */
    private suspend fun crash(work: Job) {
        val file = folder.root.resolve("watch-queue-v1.json")
        val saved = file.readText()
        work.cancelAndJoin()
        file.writeText(saved)
    }
    /** Come il polso vero, che a un ID con l'offerta scaduta non risponde più accept. */
    private suspend fun answerUnlessExpired(offer: Offer) {
        val expires = offers.first { it.operationId == offer.operationId }.expiresAtEpochMs
        if (now >= expires) answer(offer, Phase.FAILED, Reason.EXPIRED) else answer(offer, Phase.ACCEPT)
    }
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
        onCancel = { receive(Status(id, it.operationId, Phase.CANCELLED)) }
        phone.refresh()
        assertEquals("senza risposta si ripete ancora", 3, cancels.size)
        phone.refresh()
        assertEquals(3, cancels.size)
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
        phone.refresh()
        assertEquals("il vecchio invio si annulla quando il polso torna", offers.single().operationId, cancels.single().operationId)
        answer(offers.single(), Phase.FAILED, Reason.NETWORK)
        assertEquals(Step.QUEUED, last().step)
        phone.install(id, app.id)
        assertTrue(last().manual)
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
        val work = launch { phone.runNext(id) }
        runCurrent()
        crash(work)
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

    @Test fun ilCancelPersoInSilenzioSiRipete() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        onCancel = {}
        runOne()
        phone.cancel(id, app.id)
        now += 15_001
        phone.expire()
        phone.dismiss(id, app.id)
        answer(offers.single(), Phase.AWAITING_CONFIRMATION)
        onCancel = { receive(Status(id, it.operationId, Phase.CANCELLED)) }
        phone.refresh()
        assertEquals("la conferma ancora aperta non chiude l'annullamento", 2, cancels.size)
        assertEquals(Phase.CANCELLED, last().phase)
        assertTrue("un esito già chiuso non torna", last().dismissed)
    }

    @Test fun dopoUnAnnulloPersoIlNuovoGestoTrovaIlPolsoLibero() = runTest {
        for (lose in listOf<suspend (Cancel) -> Unit>({ throw IOException() }, {})) {
            onOffer = { answer(it, Phase.ACCEPT) }
            onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
            onCancel = lose
            folder.root.listFiles().orEmpty().forEach { it.delete() }
            runOne()
            phone.cancel(id, app.id)
            now += 15_001
            phone.expire()
            val old = offers.last().operationId
            var free = false
            onCancel = { free = free || it.operationId == old; receive(Status(id, it.operationId, Phase.CANCELLED)) }
            onOffer = { if (free) answer(it, Phase.ACCEPT) else answer(it, Phase.DECLINE, Reason.BUSY) }
            onSend = { answer(it, Phase.INSTALLED) }
            phone.install(id, app.id)
            phone.refresh()
            phone.runNext(id)
            assertEquals("${last().reason}", Phase.INSTALLED, last().phase)
        }
    }

    @Test fun ancheUnaConfermaPersaNonOccupaIlNuovoGesto() = runTest {
        onSend = { report(1f) }
        runOne()
        assertTrue(last().awaitingReceipt)
        phone.install(id, app.id)
        phone.refresh()
        assertEquals(offers.single().operationId, cancels.single().operationId)
    }

    @Test fun unRifiutoChiudeLAnnullamento() = runTest {
        onOffer = {}
        onCancel = {}
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        advanceTimeBy(2_000)
        phone.cancel(id, app.id)
        work.join()
        onCancel = { receive(Status(id, it.operationId, Phase.DECLINE, Reason.BATTERY)) }
        repeat(3) { phone.refresh() }
        assertEquals(2, cancels.size)
        assertEquals(Reason.BATTERY, last().reason)
    }

    @Test fun ancheLAnnulloDelLimiteDiTempoSiRipete() = runTest {
        onSend = { answer(it, Phase.VERIFYING) }
        onCancel = {}
        start()
        phone.install(id, app.id)
        phone.runNext(id, budget = 60_000)
        assertTrue(last().timeLimit)
        phone.refresh()
        assertEquals(2, cancels.size)
    }

    @Test fun piuAnnullamentiPersiSiRipetonoTutti() = runTest {
        data = releases(app, meteo)
        onPrepare = { throw DeliveryFailure(Reason.UNAVAILABLE) }
        onCancel = { throw IOException() }
        start()
        val wishes = listOf(wish(), wish().copy(appId = meteo.id))
        wishes.forEach { receive(it) }
        repeat(2) { phone.runNext(id) }
        cancels.clear()
        onCancel = {}
        phone.refresh()
        assertEquals(wishes.map { it.operationId }.toSet(), cancels.map { it.operationId }.toSet())
    }

    @Test fun lAnnullamentoDiUnAltroOrologioAspettaIlSuo() = runTest {
        val second = hello.copy(watchInstallId = other)
        watches = mapOf("a" to hello, "b" to second)
        onPrepare = { throw DeliveryFailure(Reason.UNAVAILABLE) }
        onCancel = { throw IOException() }
        start()
        val wish = InstallRequest(id, WearIds.newOperationId(), app.id,
            catalogRevision = catalogs.getValue(WearPaths.catalog(id)).revision)
        receive(wish)
        phone.runNext(id)
        cancels.clear()
        receive("b", second)
        assertTrue(cancels.isEmpty())
        receive("a", hello)
        assertEquals(Cancel(id, wish.operationId), cancels.single())
    }

    @Test fun fermatoDuranteLOffertaNonRiusaUnOffertaScaduta() = runTest {
        onOffer = { awaitCancellation() }
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals(Step.OFFER, last().step)
        work.cancelAndJoin()
        now += 60_000
        onOffer = ::answerUnlessExpired
        phone.refresh()
        phone.runNext(id)
        assertEquals("${last().reason}", Phase.INSTALLED, last().phase)
    }

    @Test fun mortoNelSecondoDownloadNonRiusaUnOffertaScaduta() = runTest {
        onOffer = { throw IOException() }
        onPrepare = { if (it == 2) awaitCancellation() }
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        advanceTimeBy(5_000)
        assertEquals(Step.DOWNLOAD, last().step)
        crash(work)
        now += 60_000
        onPrepare = {}
        onOffer = ::answerUnlessExpired
        start()
        phone.runNext(id)
        assertEquals("${last().reason}", Phase.INSTALLED, last().phase)
    }

    @Test fun seIlPolsoHaChiusoLIdIlTentativoNuovoNeUsaUnAltro() = runTest {
        var closed: String? = null
        onOffer = {
            if (closed == null) closed = it.operationId
            if (it.operationId == closed) answer(it, Phase.FAILED, Reason.NETWORK) else answer(it, Phase.ACCEPT)
        }
        runOne()
        assertEquals("${last().reason}", Phase.INSTALLED, last().phase)
    }

    @Test fun laRichiestaDelPolsoSopravviveAlTelefonoMortoInOfferta() = runTest {
        onOffer = { awaitCancellation() }
        start()
        val wish = wish()
        receive(wish)
        val work = launch { phone.runNext(id) }
        runCurrent()
        crash(work)
        now += 30_000
        onOffer = { answer(it, Phase.ACCEPT) }
        start()
        phone.runNext(id)
        assertTrue("annullare quell'ID chiude la richiesta sul polso", cancels.none { it.operationId == wish.operationId })
        assertEquals(Phase.INSTALLED, last().phase)
        assertEquals(2, offers.map { it.operationId }.toSet().size)
    }

    @Test fun laRichiestaArrivataDuranteUnaRicercaNonSiPerde() = runTest {
        start()
        val wish = wish()
        silent = true
        launch { phone.refresh() }
        runCurrent()
        val request = launch { receive(wish) }
        runCurrent()
        receive(hello)
        receive(Inventory(id, emptyList()))
        request.join()
        assertTrue(cancels.isEmpty())
        assertEquals(wish.operationId, last().operationId)
    }

    @Test fun unProcessoNuovoNonMostraUnInvioInCorso() = runTest {
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        onSend = { awaitCancellation() }
        start(true)
        val work = launch { phone.runNext(id, manual = false) }
        runCurrent()
        assertEquals(Step.SENDING, last().step)
        crash(work)
        start()
        assertEquals(Step.QUEUED, last().step)
        assertEquals("il polso aveva accettato", offers.single().operationId, cancels.single().operationId)
        phone.install(id, app.id)
        assertTrue("senza Wi-Fi il gesto deve contare lo stesso", last().manual)
    }

    @Test fun unEsitoNuovoSiVedeAncheSeQuelloVecchioEraChiuso() = runTest {
        onSend = { answer(it, Phase.VERIFYING) }
        runOne()
        phone.dismiss(id, app.id)
        answer(offers.single(), Phase.AWAITING_CONFIRMATION)
        assertFalse(last().dismissed)
        now += 86_400_001
        phone.expire()
        phone.dismiss(id, app.id)
        answer(offers.single(), Phase.INSTALLED)
        assertFalse(last().dismissed)
    }

    @Test fun interrottoDopoLUltimoByteLaConfermaSiVede() = runTest {
        onSend = { report(1f); answer(it, Phase.VERIFYING) }
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        runCurrent()
        work.cancelAndJoin()
        answer(offers.single(), Phase.AWAITING_CONFIRMATION)
        assertEquals(Phase.AWAITING_CONFIRMATION, last().phase)
    }

    @Test fun chiAnnullaDuranteLInvioNonLeggeUnErroreDiRete() = runTest {
        onSend = { awaitCancellation() }
        onCancel = { answer(offers.single(), Phase.FAILED, Reason.NETWORK) }
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        runCurrent()
        phone.cancel(id, app.id)
        work.join()
        assertEquals(Phase.CANCELLED, last().phase)
        assertNull(last().reason)
    }
}
