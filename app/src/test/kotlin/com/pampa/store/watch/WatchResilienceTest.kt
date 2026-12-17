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

    /** Tutti i byte sono arrivati, il polso verifica e il processo del telefono muore. */
    private suspend fun TestScope.diedWhileVerifying(): Offer {
        onSend = { report(1f); answer(it, Phase.VERIFYING) }
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals(Step.WAITING, last().step)
        crash(work)
        start()
        return offers.single()
    }

    @Test fun mortoInVerificaLaConfermaRestaViva() = runTest {
        val offer = diedWhileVerifying()
        answer(offer, Phase.AWAITING_CONFIRMATION)
        phone.refresh()
        phone.runNext(id)
        assertTrue("l'utente ha la conferma davanti", cancels.isEmpty())
        assertEquals(1, offers.size)
        assertEquals(Phase.AWAITING_CONFIRMATION, last().phase)
    }

    @Test fun mortoInVerificaIlRifiutoSulPolsoConta() = runTest {
        val offer = diedWhileVerifying()
        answer(offer, Phase.AWAITING_CONFIRMATION)
        answer(offer, Phase.FAILED, Reason.USER_DECLINED)
        phone.refresh()
        phone.runNext(id)
        assertEquals("rifiutata, non deve tornare", 1, offers.size)
        assertEquals(Reason.USER_DECLINED, last().reason)
    }

    @Test fun unaConfermaNonTornaInCodaAllAvvio() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        runOne()
        start()
        assertEquals(Phase.AWAITING_CONFIRMATION, last().phase)
        assertTrue(cancels.isEmpty())
    }

    /** Una richiesta del polso con l'offerta persa. Alla ripresa il telefono usa un ID nuovo, il polso aspetta con il vecchio. */
    private suspend fun TestScope.renewedRequest(): InstallRequest {
        onOffer = { awaitCancellation() }
        start()
        val wish = wish()
        receive(wish)
        val work = launch { phone.runNext(id) }
        runCurrent()
        crash(work)
        now += 40_000
        onOffer = { answer(it, Phase.ACCEPT) }
        start()
        assertNotEquals(wish.operationId, last().operationId)
        assertTrue("annullarla qui chiuderebbe la richiesta", cancels.isEmpty())
        return wish
    }
    private suspend fun cancelOnWatch(wish: InstallRequest) {
        receive(Cancel(id, wish.operationId))
        receive(Status(id, wish.operationId, Phase.CANCELLED))
    }

    @Test fun lAnnulloDelPolsoValeAncheDopoIlCambioDiId() = runTest {
        val wish = renewedRequest()
        cancelOnWatch(wish)
        assertTrue("con l'ID nuovo non è partito niente", phone.book.cancels.isEmpty())
        phone.runNext(id)
        assertEquals(1, offers.size)
        assertEquals(Phase.CANCELLED, last().phase)
    }

    @Test fun lAnnulloDelPolsoFermaAncheUnInvioRipreso() = runTest {
        val wish = renewedRequest()
        onPrepare = { cancelOnWatch(wish) }
        phone.runNext(id)
        assertEquals(1, offers.size)
        assertEquals(Phase.CANCELLED, last().phase)
    }

    @Test fun lAnnulloDiUnaRichiestaChiusaNonToccaUnGestoNuovo() = runTest {
        start()
        val wish = wish()
        receive(wish)
        onPrepare = { throw DeliveryFailure(Reason.UNAVAILABLE) }
        onCancel = {}
        phone.runNext(id)
        assertEquals(Phase.FAILED, last().phase)
        // L'utente ritenta dal telefono. Sul polso la vecchia richiesta scade solo adesso.
        phone.install(id, app.id)
        receive(Cancel(id, wish.operationId))
        assertEquals("il gesto è più recente", Step.QUEUED, last().step)
        assertFalse(last().fromWatch)
    }

    @Test fun ilGestoEProtettoDaTuttiGliIdDiPrima() = runTest {
        val wish = renewedRequest()
        onPrepare = { throw DeliveryFailure(Reason.UNAVAILABLE) }
        phone.runNext(id)
        phone.install(id, app.id)
        for (old in listOf(wish.operationId) + last().previousIds) receive(Cancel(id, old))
        assertEquals(Step.QUEUED, last().step)
    }

    @Test fun ilGestoRestaProtettoAncheDopoUnCambioDiId() = runTest {
        start()
        val wish = wish()
        receive(wish)
        onPrepare = { throw DeliveryFailure(Reason.UNAVAILABLE) }
        onCancel = {}
        phone.runNext(id)
        onPrepare = {}
        onOffer = { awaitCancellation() }
        phone.install(id, app.id)
        val gesture = last().operationId
        val work = launch { phone.runNext(id) }
        runCurrent()
        work.cancelAndJoin()
        assertNotEquals(gesture, last().operationId)
        receive(Cancel(id, wish.operationId))
        assertEquals(Step.QUEUED, last().step)
    }

    /** Il polso ripete il suo annullo a ogni saluto per un giorno: non deve fermare ciò che l'utente ha voluto dopo. */
    @Test fun ilRitentativoAutomaticoDiUnGestoRestaProtetto() = runTest {
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        start()
        val wish = wish()
        receive(wish)
        receive(Cancel(id, wish.operationId))
        receive(Status(id, wish.operationId, Phase.CANCELLED))
        phone.install(id, app.id)
        onOffer = { answer(it, Phase.DECLINE, Reason.BATTERY) }
        phone.runNext(id)
        assertEquals(Reason.BATTERY, last().reason)
        now += 31 * 60_000
        phone.refresh(true)
        assertFalse(last().manual)
        receive(Cancel(id, wish.operationId))
        assertEquals(Step.QUEUED, last().step)
    }

    @Test fun lAnnulloDiUnaConfermaIncertaFermaAncheIlRitentativoAutomatico() = runTest {
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        onSend = { report(1f) }
        start(true)
        phone.runNext(id, manual = false)
        val old = offers.single()
        now += 31 * 60_000
        phone.refresh(true)
        assertNotEquals(old.operationId, last().operationId)
        receive(Cancel(id, old.operationId))
        assertEquals("l'utente non la vuole", Phase.CANCELLED, last().phase)
    }

    @Test fun seIlTelefonoRinunciaLiberaLaRichiesta() = runTest {
        val wish = renewedRequest()
        onPrepare = { throw DeliveryFailure(Reason.UNAVAILABLE) }
        phone.runNext(id)
        assertEquals(Reason.UNAVAILABLE, last().reason)
        assertTrue(cancels.any { it.operationId == wish.operationId })
    }

    @Test fun chiAnnullaDalTelefonoLiberaLaRichiesta() = runTest {
        val wish = renewedRequest()
        phone.cancel(id, app.id)
        assertEquals(Phase.CANCELLED, last().phase)
        assertTrue(cancels.any { it.operationId == wish.operationId })
    }

    @Test fun chiAnnullaUnInvioRipresoLiberaLaRichiesta() = runTest {
        val wish = renewedRequest()
        onPrepare = { awaitCancellation() }
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals(Step.DOWNLOAD, last().step)
        phone.cancel(id, app.id)
        work.join()
        assertEquals(Phase.CANCELLED, last().phase)
        assertTrue(cancels.any { it.operationId == wish.operationId })
    }

    @Test fun dopoDueCambiDiIdSiLiberaAncoraLaRichiesta() = runTest {
        val wish = renewedRequest()
        val second = last().operationId
        onOffer = { awaitCancellation() }
        val work = launch { phone.runNext(id) }
        runCurrent()
        work.cancelAndJoin()
        assertEquals("entro 30 secondi la stessa offerta vale ancora", second, last().operationId)
        now += 40_000
        onPrepare = { throw DeliveryFailure(Reason.UNAVAILABLE) }
        phone.runNext(id)
        assertNotEquals("l'offerta è scaduta mentre era in coda", second, last().operationId)
        assertTrue(cancels.any { it.operationId == wish.operationId })
    }

    @Test fun unAnnulloTardivoNonToccaUnaAppInstallata() = runTest {
        val wish = renewedRequest()
        phone.runNext(id)
        assertEquals(Phase.INSTALLED, last().phase)
        receive(Cancel(id, wish.operationId))
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun seIlTelefonoMuoreMentreAnnullaLaRichiestaSiLiberaDopo() = runTest {
        val wish = renewedRequest()
        onCancel = { awaitCancellation() }
        val work = launch { phone.cancel(id, app.id) }
        runCurrent()
        crash(work)
        cancels.clear()
        onCancel = {}
        start()
        phone.refresh()
        assertTrue(cancels.any { it.operationId == wish.operationId })
    }

    @Test fun lAnnulloDelPolsoNonSiPerdeSeIlTelefonoMuoreSubitoDopo() = runTest {
        val wish = renewedRequest()
        onPrepare = { awaitCancellation() }
        onCancel = { awaitCancellation() }
        val work = launch { phone.runNext(id) }
        runCurrent()
        receive(Cancel(id, wish.operationId))
        crash(work)
        onCancel = {}
        start()
        assertNotEquals(Step.QUEUED, last().step)
    }

    @Test fun lAnnulloDelPolsoDuranteLInvioFermaSoloLInvio() = runTest {
        val wish = renewedRequest()
        onSend = { awaitCancellation() }
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals(Step.SENDING, last().step)
        val operation = last().operationId
        receive(Cancel(id, wish.operationId))
        work.join()
        assertEquals(Phase.CANCELLED, last().phase)
        assertEquals(listOf(operation), cancels.map { it.operationId })
        assertTrue(phone.book.cancels.isEmpty())
    }

    @Test fun lAnnulloDelPolsoFraDueTentativiLiberaAncheLOffertaNuova() = runTest {
        val wish = renewedRequest()
        onOffer = { throw IOException() }
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals(Step.QUEUED, last().step)
        receive(Cancel(id, wish.operationId))
        work.join()
        assertEquals(Phase.CANCELLED, last().phase)
        assertTrue("l'offerta può essere arrivata", last().operationId in phone.book.cancels)
    }

    @Test fun lAnnulloDalTelefonoFraDueTentativiLiberaAncheLOfferta() = runTest {
        onOffer = { throw IOException() }
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals(Step.QUEUED, last().step)
        phone.cancel(id, app.id)
        work.join()
        assertEquals(Phase.CANCELLED, last().phase)
        assertTrue("l'offerta può essere arrivata", offers.single().operationId in phone.book.cancels)
    }

    @Test fun unAnnulloVecchioNonToccaUnaConferma() = runTest {
        val wish = renewedRequest()
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        phone.runNext(id)
        receive(Cancel(id, wish.operationId))
        assertEquals(Phase.AWAITING_CONFIRMATION, last().phase)
        assertTrue(cancels.isEmpty())
    }

    @Test fun laRichiestaSiDimenticaDopoAccept() = runTest {
        val wish = renewedRequest()
        onSend = { awaitCancellation() }
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals(Step.SENDING, last().step)
        crash(work)
        start()
        cancels.clear()
        onPrepare = { throw DeliveryFailure(Reason.UNAVAILABLE) }
        phone.runNext(id)
        assertEquals(Reason.UNAVAILABLE, last().reason)
        assertTrue("l'offerta accettata l'ha già sostituita", cancels.none { it.operationId == wish.operationId })
    }

    @Test fun dopoAcceptLaRichiestaNonSiAnnullaPiu() = runTest {
        val wish = renewedRequest()
        onSend = { awaitCancellation() }
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals(Step.SENDING, last().step)
        phone.cancel(id, app.id)
        work.join()
        assertEquals(listOf(last().operationId), cancels.map { it.operationId })
        assertTrue(cancels.none { it.operationId == wish.operationId })
    }

    @Test fun unaRinunciaNonToccaUnInstallazionePassata() = runTest {
        runOne()
        val installed = offers.single()
        phone.refresh()
        receive(wish())
        onPrepare = { throw DeliveryFailure(Reason.UNAVAILABLE) }
        onCancel = {
            if (it.operationId == installed.operationId) answer(installed, Phase.INSTALLED)
            else receive(Status(id, it.operationId, Phase.CANCELLED))
        }
        phone.runNext(id)
        phone.refresh()
        assertEquals(Phase.FAILED, last().phase)
        assertTrue(cancels.none { it.operationId == installed.operationId })
    }

    @Test fun lEsitoDiUnAnnullatoNonChiudeUnInvioNuovo() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        onCancel = {}
        runOne()
        val old = offers.single()
        phone.cancel(id, app.id)
        now += 15_001
        phone.expire()
        // Sul polso l'utente ha confermato lo stesso, poi ha tolto l'app. Il telefono non ha saputo niente.
        phone.install(id, app.id)
        onCancel = {
            if (it.operationId == old.operationId) answer(old, Phase.INSTALLED)
            else receive(Status(id, it.operationId, Phase.CANCELLED))
        }
        onSend = { answer(it, Phase.INSTALLED) }
        phone.refresh()
        assertEquals("«Installata» senza averla mandata", Step.QUEUED, last().step)
        phone.runNext(id)
        assertEquals(2, offers.size)
    }

    @Test fun unInstallataRipetutaNonChiudeUnInvioNuovo() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        onCancel = {}
        runOne()
        val old = offers.single()
        phone.cancel(id, app.id)
        now += 15_001
        phone.expire()
        phone.install(id, app.id)
        // Il polso la manda con il saluto, perché sa di non averla consegnata, e poi in risposta al cancel.
        repeat(2) { answer(old, Phase.INSTALLED) }
        assertEquals("«Installata» senza averla mandata", Step.QUEUED, last().step)
    }

    @Test fun unInstallataToglieSoloIlSuoId() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        onCancel = {}
        runOne()
        val first = offers.single()
        phone.cancel(id, app.id)
        now += 15_001
        phone.expire()
        onOffer = { awaitCancellation() }
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        runCurrent()
        val second = last().operationId
        work.cancelAndJoin()
        answer(first, Phase.INSTALLED)
        assertEquals(listOf(second), last().previousIds)
    }

    @Test fun installataChiudeLAnnullamento() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        onCancel = {}
        runOne()
        phone.cancel(id, app.id)
        now += 15_001
        phone.expire()
        onCancel = { answer(offers.single(), Phase.INSTALLED) }
        repeat(3) { phone.refresh() }
        assertEquals(2, cancels.size)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun fermatoPrimaDellOffertaTieneLId() = runTest {
        onPrepare = { awaitCancellation() }
        start()
        phone.install(id, app.id)
        val operation = last().operationId
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals(Step.DOWNLOAD, last().step)
        work.cancelAndJoin()
        assertEquals(Step.QUEUED, last().step)
        assertEquals(operation, last().operationId)
        assertTrue("il polso non ne sa niente", phone.book.cancels.isEmpty())
    }

    @Test fun fermatoConUnOffertaSenzaRispostaLiberaIlPolso() = runTest {
        onOffer = { awaitCancellation() }
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        runCurrent()
        work.cancelAndJoin()
        var free = false
        onCancel = {
            free = it.operationId == offers.first().operationId
            receive(Status(id, it.operationId, Phase.CANCELLED))
        }
        onOffer = { if (free) answer(it, Phase.ACCEPT) else answer(it, Phase.DECLINE, Reason.BUSY) }
        phone.refresh()
        phone.runNext(id)
        assertEquals("${last().reason}", Phase.INSTALLED, last().phase)
    }

    @Test fun fermatoFraDueTentativiLiberaIlPolso() = runTest {
        onOffer = { throw IOException() }
        start()
        phone.install(id, app.id)
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals("aspetta prima di riprovare", Step.QUEUED, last().step)
        work.cancelAndJoin()
        phone.refresh()
        assertEquals("l'offerta può essere arrivata", offers.single().operationId, cancels.single().operationId)
        assertNotEquals(offers.single().operationId, last().operationId)
    }

    @Test fun fermatoDopoUnCambioDiIdTornaInCoda() = runTest {
        onOffer = { awaitCancellation() }
        start()
        val wish = wish()
        receive(wish)
        val first = launch { phone.runNext(id) }
        runCurrent()
        first.cancelAndJoin()
        now += 40_000
        onPrepare = { awaitCancellation() }
        val second = launch { phone.runNext(id) }
        runCurrent()
        assertNotEquals(wish.operationId, last().operationId)
        assertEquals(Step.DOWNLOAD, last().step)
        second.cancelAndJoin()
        assertEquals("la barra non resta a metà", Step.QUEUED, last().step)
    }

    @Test fun unAutomaticoMortoInVerificaNonRiparteSubito() = runTest {
        now = 10_000_000
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        onSend = { report(1f); answer(it, Phase.VERIFYING) }
        start(true)
        val work = launch { phone.runNext(id, manual = false) }
        runCurrent()
        val operation = last().operationId
        crash(work)
        start(true)
        assertEquals(operation, last().operationId)
        assertEquals(Reason.STALLED, last().reason)
    }

    @Test fun unAcceptPersoEScadutoSulPolsoNonChiudeLaRichiesta() = runTest {
        start()
        val wish = wish()
        receive(wish)
        // Il polso accetta, ma la risposta si perde e intanto l'offerta scade.
        onOffer = { awaitCancellation() }
        val work = launch { phone.runNext(id) }
        runCurrent()
        work.cancelAndJoin()
        onOffer = { if (it.operationId == wish.operationId) answer(it, Phase.FAILED, Reason.EXPIRED) else answer(it, Phase.ACCEPT) }
        phone.refresh()
        phone.runNext(id)
        assertEquals("${last().reason}", Phase.INSTALLED, last().phase)
        assertEquals(3, offers.size)
    }

    @Test fun unOffertaAccettataEScadutaNonRiparteDaSola() = runTest {
        onSend = { answer(it, Phase.FAILED, Reason.EXPIRED) }
        runOne()
        assertEquals(Reason.EXPIRED, last().reason)
        assertEquals(1, offers.size)
    }

    @Test fun unOrologioAvantiRifiutaDueVolteENonSiInsiste() = runTest {
        onOffer = { answer(it, Phase.DECLINE, Reason.EXPIRED) }
        runOne()
        assertEquals(Reason.EXPIRED, last().reason)
        assertEquals(2, offers.size)
    }

    /** Due app in coda. La prima è arrivata e il polso la verifica quando il processo del telefono muore. */
    private suspend fun TestScope.secondWhileVerifying(): Offer {
        data = WatchReleases(CachedCatalog(listOf(app, second)), WatchTrust.published)
        onSend = { report(1f); answer(it, Phase.VERIFYING) }
        start()
        phone.install(id, app.id)
        phone.install(id, second.id)
        val work = launch { phone.runNext(id) }
        runCurrent()
        assertEquals(Step.WAITING, last().step)
        crash(work)
        start()
        onSend = { answer(it, Phase.INSTALLED) }
        return offers.single()
    }
    private val second = watchFixture("dev.pampa.fluidweather").copy(repository = RepositoryRef("Casual76", "FluidWeather"))
    private fun second() = phone.state.value.operations.single { it.appId == second.id }

    @Test fun laSecondaAppAspettaCheIlPolsoFinisca() = runTest {
        val first = secondWhileVerifying()
        onOffer = {
            if (offers.size < 4) answer(it, Phase.DECLINE, Reason.BUSY)
            else {
                answer(first, Phase.INSTALLED)
                answer(it, Phase.ACCEPT)
            }
        }
        phone.runNext(id)
        assertEquals(Phase.INSTALLED, last().phase)
        assertEquals("${second().reason}", Phase.INSTALLED, second().phase)
        assertEquals(4, offers.size)
    }

    @Test fun laRicevutaArrivataDopoOccupatoNonChiudeLaSeconda() = runTest {
        val first = secondWhileVerifying()
        onOffer = {
            if (offers.size == 2) {
                answer(it, Phase.DECLINE, Reason.BUSY)
                answer(first, Phase.INSTALLED)
            } else answer(it, Phase.ACCEPT)
        }
        phone.runNext(id)
        assertEquals("${second().reason}", Phase.INSTALLED, second().phase)
    }

    /** Come il polso vero: a un ID già rifiutato risponde con lo stesso rifiuto. Deve bastare per una verifica di cento secondi. */
    @Test fun lAttesaDuraQuantoLaVerificaEOgniOffertaHaUnIdNuovo() = runTest {
        val first = secondWhileVerifying()
        val declined = mutableSetOf<String>()
        val begin = currentTime
        onOffer = {
            if (it.operationId in declined || currentTime - begin < 100_000) {
                declined += it.operationId
                answer(it, Phase.DECLINE, Reason.BUSY)
            } else {
                answer(first, Phase.INSTALLED)
                answer(it, Phase.ACCEPT)
            }
        }
        phone.runNext(id)
        assertEquals("${second().reason}", Phase.INSTALLED, second().phase)
        assertEquals(offers.size, offers.map { it.operationId }.toSet().size)
        assertTrue("offerte: ${offers.size}", offers.size in 10..14)
    }

    /** Il polso rifiuta perché intanto ha fatto da solo, e manda subito l'inventario. */
    @Test fun seIlPolsoLHaGiaInstallataNonEUnErrore() = runTest {
        onOffer = {
            answer(it, Phase.DECLINE, Reason.ALREADY_INSTALLED)
            receive(Inventory(id, listOf(installed.copy(versionCode = it.versionCode))))
        }
        runOne()
        assertEquals(Phase.INSTALLED, last().phase)
        assertNull(last().reason)
    }

    @Test fun lAttesaDelPolsoOccupatoNonConsumaIlTentativo() = runTest {
        secondWhileVerifying()
        onOffer = {
            when (offers.size) {
                2 -> answer(it, Phase.DECLINE, Reason.BUSY)
                3 -> throw IOException()
                else -> answer(it, Phase.ACCEPT)
            }
        }
        phone.runNext(id)
        assertEquals("${second().reason}", Phase.INSTALLED, second().phase)
    }

    @Test fun laRicevutaDiUnAltroOrologioNonFaAspettare() = runTest {
        secondWhileVerifying()
        phone.save(phone.book.copy(operations = phone.book.operations.map { if (it.appId == app.id) it.copy(watchId = other) else it }))
        onOffer = { answer(it, Phase.DECLINE, Reason.BUSY) }
        phone.runNext(id)
        assertEquals(Reason.BUSY, second().reason)
        assertEquals(2, offers.size)
    }

    @Test fun lAttesaDelPolsoOccupatoFinisce() = runTest {
        secondWhileVerifying()
        onOffer = { answer(it, Phase.DECLINE, Reason.BUSY) }
        phone.runNext(id)
        assertEquals(Reason.BUSY, second().reason)
        assertEquals(20, offers.size)
    }

    @Test fun unaRicevutaVecchiaNonFaAspettare() = runTest {
        secondWhileVerifying()
        now += 180_000
        onOffer = { answer(it, Phase.DECLINE, Reason.BUSY) }
        phone.runNext(id)
        assertEquals(Reason.BUSY, second().reason)
        assertEquals(2, offers.size)
    }

    @Test fun gliAnnullamentiRimastiPartonoPrimaDellOfferta() = runTest {
        data = WatchReleases(CachedCatalog(listOf(app, second)), WatchTrust.published)
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        var held: String? = null
        onOffer = {
            if (offers.size == 1) {
                held = it.operationId
                awaitCancellation()
            } else if (held == null) answer(it, Phase.ACCEPT) else answer(it, Phase.DECLINE, Reason.BUSY)
        }
        onCancel = {
            if (it.operationId == held) held = null
            receive(Status(id, it.operationId, Phase.CANCELLED))
        }
        start(true)
        val automatic = launch { phone.runNext(id, manual = false) }
        runCurrent()
        // Il gesto saluta prima che l'automatico si fermi.
        phone.refresh()
        phone.install(id, second.id)
        automatic.cancelAndJoin()
        phone.runNext(id, manual = true)
        assertEquals("${second().reason}", Phase.INSTALLED, second().phase)
    }

    @Test fun ancheUnAutomaticoLiberaPrimaIlPolso() = runTest {
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        start(true)
        val old = WearIds.newOperationId()
        phone.save(phone.book.remember(old, id))
        var free = false
        onOffer = {
            free = cancels.any { cancel -> cancel.operationId == old }
            answer(it, Phase.ACCEPT)
        }
        phone.runNext(id, manual = false)
        assertEquals("${last().reason}", Phase.INSTALLED, last().phase)
        assertTrue(free)
    }

    @Test fun senzaOrologioNonSiAspettaOgniAnnullamento() = runTest {
        onCancel = { throw IOException() }
        start()
        val ids = List(5) { WearIds.newOperationId() }
        ids.fold(phone.book) { book, operation -> book.remember(operation, id) }.save(folder.root)
        start()
        assertEquals(1, cancels.size)
        assertEquals(ids, phone.book.cancels.keys.toList())
    }

    @Test fun unAutomaticoNonAnnullaUnaConfermaIncerta() = runTest {
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        onSend = { report(1f) }
        start(true)
        phone.runNext(id, manual = false)
        assertTrue(last().awaitingReceipt)
        now += 31 * 60_000
        phone.refresh(true)
        assertEquals(Step.QUEUED, last().step)
        assertFalse(last().manual)
        assertTrue(cancels.isEmpty())
        assertTrue(phone.book.cancels.isEmpty())
    }

    @Test fun ilRegistroTieneGliUltimiAnnullamenti() {
        val ids = List(70) { WearIds.newOperationId() }
        ids.fold(WatchBook()) { book, operation -> book.remember(operation, id) }.save(folder.root)
        assertEquals(ids.takeLast(64), WatchBook.read(folder.root).cancels.keys.toList())
    }

    @Test fun unPolsoDaConfermareNonRiceveAnnullamenti() = runTest {
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        onCancel = {}
        runOne()
        phone.cancel(id, app.id)
        now += 15_001
        phone.expire()
        cancels.clear()
        val known = hello
        hello = known.copy(identityRegenerated = true)
        phone.refresh()
        assertTrue(cancels.isEmpty())
        hello = known.copy(watchInstallId = other)
        phone.refresh()
        phone.confirm("a", other)
        phone.refresh()
        assertTrue("gli annullamenti del vecchio orologio non vanno al nuovo", cancels.isEmpty())
    }
}
