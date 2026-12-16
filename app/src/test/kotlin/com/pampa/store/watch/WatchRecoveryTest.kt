package com.pampa.store.watch

import com.pampa.store.data.*
import com.pampa.store.wear.protocol.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class WatchRecoveryTest : WatchPhoneFixture() {
    @Test fun p01_laScadenzaRestaBreveAnchePerUnInvioLungo() = runTest {
        start(); phone.install(id, app.id); phone.runNext(id)
        assertTrue("validità ${offers.single().expiresAtEpochMs - now} ms", offers.single().expiresAtEpochMs - now == 30_000L)
    }

    @Test fun p02_laRichiestaDelPolsoFallitaPrimaDellOffertaVieneComunicata() = runTest {
        start()
        onPrepare = { throw DeliveryFailure(Reason.UNAVAILABLE) }
        val wish = wish(); receive(wish); phone.runNext(id)
        assertEquals(Reason.UNAVAILABLE, last().reason)
        assertEquals(listOf(wish.operationId), cancels.map { it.operationId })
    }

    @Test fun p03_ilNuovoTentativoPrimaDellOffertaConservaLIdChiestoDalPolso() = runTest {
        start()
        onPrepare = { if (it == 1) throw DeliveryFailure(Reason.NETWORK) }
        val wish = wish(); receive(wish); phone.runNext(id)
        assertEquals(wish.operationId, offers.single().operationId)
    }

    @Test fun p04_lAnnullamentoDalPolsoValeAncheDuranteIlNuovoTentativo() = runTest {
        start()
        val wish = wish()
        onPrepare = {
            if (it == 1) throw DeliveryFailure(Reason.NETWORK)
            receive(Cancel(id, wish.operationId))
            receive(Status(id, wish.operationId, Phase.CANCELLED))
        }
        receive(wish); phone.runNext(id)
        assertTrue("inviato dopo l'annullamento, esito ${last().phase}", files.isEmpty())
    }

    @Test fun p05_seIlDataItemNonCePiuIlCatalogoSiRimanda() = runTest {
        start(); catalogs.clear(); phone.refresh()
        assertFalse(catalogs.isEmpty())
    }

    @Test fun p06_unAggiornamentoAutomaticoRifiutatoPerBatteriaSiRipropone() = runTest {
        hello = hello.copy(autoUpdate = true); inventory = listOf(installed)
        onOffer = { answer(it, Phase.DECLINE, Reason.BATTERY) }
        start(auto = true); phone.runNext(id)
        assertEquals(1, offers.size)
        phone.refresh(true); phone.runNext(id)
        assertEquals(1, offers.size)
        now += 60 * 60_000
        phone.refresh(true); phone.runNext(id)
        assertTrue("offerte ${offers.size}", offers.size > 1)
    }

    @Test fun p07_unRegistroIlleggibileNonBloccaLaSezione() = runTest {
        folder.root.resolve("watch-queue-v1.json").writeText("{\"operations\":[{\"watchId\":")
        start()
        assertEquals(Connection.READY, phone.state.value.devices.single().connection)
    }

    @Test fun p08_unOrologioLontanoConservaAppEOperazioni() = runTest {
        start(); phone.install(id, app.id)
        peers = listOf(WatchNode("a", "Watch", false, true))
        phone.refresh(); phone.runNext(id)
        val device = phone.state.value.devices.single()
        assertEquals(Connection.FAR, device.connection)
        assertTrue("hello ${device.hello}, app ${device.apps.size}, esito ${last().reason}", device.hello != null)
    }

    @Test fun p09_unaRicercaInCorsoNonFaFallireLaTestaDellaCoda() = runTest {
        start(); phone.install(id, app.id)
        silent = true
        val search = launch { phone.refresh() }
        runCurrent()
        phone.runNext(id)
        val reason = last().reason
        search.cancelAndJoin()
        assertEquals(Reason.NETWORK, reason)
    }

    @Test fun p10_unAnnullamentoArrivatoPrimaDellaRichiestaLaFerma() = runTest {
        start()
        val wish = wish()
        receive(Cancel(id, wish.operationId))
        receive(Status(id, wish.operationId, Phase.CANCELLED))
        receive(wish)
        assertTrue(scheduled.isEmpty())
    }

    @Test fun p11_ilPolsoRiceveLaVersioneCheHaVistoNelCatalogo() = runTest {
        val info = requireNotNull(app.wear)
        val beta = info.stable!!.copy(version = "3", versionCode = 5_000_000_000, sha256 = "c".repeat(64))
        data = WatchReleases(CachedCatalog(listOf(app.copy(wear = info.copy(beta = beta)))), WatchTrust.published,
            inherited = mapOf(app.id to Channel.BETA))
        start()
        val seen = catalogs.values.single().apps.single()
        receive(wish(seen.channel)); phone.runNext(id)
        assertEquals(seen.versionCode, offers.single().versionCode)
    }

    @Test fun p12_annullaTraDueTentativiDiUnaRichiestaDelPolso() = runTest {
        start()
        onPrepare = { if (it == 1) throw DeliveryFailure(Reason.NETWORK) }
        receive(wish())
        val worker = launch { phone.runNext(id) }
        runCurrent()
        phone.cancel(id, app.id)
        worker.join()
        assertTrue("offerte dopo l'annullamento ${offers.size}, esito ${last().phase}", offers.isEmpty())
    }

    @Test fun p13_unInvioLentoMaVivoArrivaInFondo() = runTest {
        start(); phone.install(id, app.id)
        onSend = { offer -> repeat(41) { delay(5_000); report((it + 1) / 41f) }; answer(offer, Phase.INSTALLED) } // 25,6 MB a 1 Mbit/s
        phone.runNext(id)
        assertEquals("invii ${files.size}", Phase.INSTALLED, last().phase)
    }

    @Test fun p14_lInventarioChiudeUnEsitoRimastoIncerto() = runTest {
        start(); phone.install(id, app.id)
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        phone.runNext(id)
        assertEquals(Phase.AWAITING_CONFIRMATION, last().phase)
        inventory = listOf(installed.copy(versionCode = app.wear!!.stable!!.versionCode))
        phone.refresh()
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun p15_laConfermaPendenteResistePiuDiTreMinuti() = runTest {
        start(); phone.install(id, app.id)
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        phone.runNext(id)
        assertEquals(Phase.AWAITING_CONFIRMATION, last().phase)
    }

    @Test fun p16_lEsitoTardivoRimetteAPostoLoStatoAncheDopoUnNuovoTocco() = runTest {
        start(); phone.install(id, app.id)
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        phone.runNext(id)
        onOffer = { answer(it, Phase.DECLINE, Reason.BUSY) }
        phone.install(id, app.id); phone.runNext(id)
        answer(offers.first(), Phase.INSTALLED)
        receive(Inventory(id, listOf(installed.copy(versionCode = app.wear!!.stable!!.versionCode))))
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun p17_unaRevisioneSuperataNonLasciaIlPolsoInAttesa() = runTest {
        start()
        val wish = wish().copy(catalogRevision = "vecchia")
        receive(wish)
        assertEquals(listOf(wish.operationId), cancels.map { it.operationId })
    }

    @Test fun p19_duranteLaRicercaLeAppRestanoVisibili() = runTest {
        start()
        silent = true
        val search = launch { phone.refresh() }
        runCurrent()
        val apps = phone.state.value.devices.single().apps.size
        search.cancelAndJoin()
        assertTrue("app visibili $apps", apps > 0)
    }

    @Test fun p20_orologioCheNonRispondeNonDiceDiCambiareCanale() = runTest {
        start(); phone.install(id, app.id)
        silent = true
        phone.refresh(); phone.runNext(id)
        assertEquals(Reason.NETWORK, last().reason)
    }

    @Test fun p21_laCodaDelTelefonoNonPerdeGliAltriElementiMentreIlPolsoChiede() = runTest {
        val second = app.copy(id = "meteo", name = "Meteo", packageName = "dev.pampa.fluidweather",
            repository = RepositoryRef("Casual76", "FluidWeather"),
            wear = app.wear!!.copy(packageName = "dev.pampa.fluidweather"))
        data = WatchReleases(CachedCatalog(listOf(app, second)), WatchTrust.published)
        start(); phone.install(id, app.id)
        val wish = InstallRequest(id, WearIds.newOperationId(), "meteo", catalogRevision = catalogs.values.single().revision)
        receive(wish)
        repeat(2) { phone.runNext(id) }
        assertEquals(listOf(Phase.INSTALLED, Phase.INSTALLED), phone.state.value.operations.map { it.phase })
    }

    @Test fun p22_seAndroidHaInstallatoLAnnullamentoNonRestaScritto() = runTest {
        start(); phone.install(id, app.id)
        onSend = { answer(it, Phase.INSTALLING); phone.cancel(id, app.id); awaitCancellation() }
        onCancel = { receive(Status(id, it.operationId, Phase.CANCELLED)) }
        phone.runNext(id)
        assertEquals(Phase.CANCELLED, last().phase)
        // WearPackageInstaller.onResult: il commit era già passato ad Android (ramo «applied»).
        answer(offers.single(), Phase.INSTALLED)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun p23_seLaSecondaRicercaParteSubitoDopoQuellaDelWorkerLaCodaRegge() = runTest {
        start(); phone.install(id, app.id)
        // Pagina aperta: un refresh in più resta in attesa del Mutex e parte appena finisce quello del worker.
        val worker = launch { phone.refresh(); yield(); phone.runNext(id) }
        val page = launch { phone.refresh() }
        worker.join(); page.join()
        assertEquals("motivo ${last().reason}", Phase.INSTALLED, last().phase)
    }

    @Test fun ilDownloadCheAvanzaPuoDurarePiuDiCentoSecondi() = runTest {
        start()
        onDownload = { report -> repeat(12) { delay(10_000); report((it + 1) / 12f) } }
        phone.install(id, app.id)
        phone.runNext(id)
        assertEquals(Phase.INSTALLED, last().phase)
        assertEquals(1, prepared)
    }

    @Test fun dueDownloadFermiDuranoDueVolteTrentaSecondiPiuLaPausa() = runTest {
        start()
        onPrepare = { awaitCancellation() }
        phone.install(id, app.id)
        phone.runNext(id)
        assertEquals(2, prepared)
        assertEquals(61_500L, currentTime)
        assertEquals(Reason.STALLED, last().reason)
    }

    @Test fun laConfermaPendenteScadeInUnGiornoAncheAlRiavvio() = runTest {
        start()
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        phone.install(id, app.id)
        phone.runNext(id)
        now += 86_399_999
        start()
        assertTrue(last().pending)
        now++
        phone.refresh()
        assertEquals(Reason.EXPIRED, last().reason)
        assertFalse(last().pending)
    }

    @Test fun soloDopoAcceptSiAnnullaIlVecchioIdPrimaDiCambiarlo() = runTest {
        start()
        val request = wish()
        receive(request)
        onSend = {
            if (files.size == 1) throw IOException()
            assertEquals(listOf(request.operationId), cancels.map { it.operationId })
            answer(it, Phase.INSTALLED)
        }
        phone.runNext(id)
        assertEquals(2, offers.distinctBy { it.operationId }.size)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun ilPolsoCheCambiaCanaleLoConservaDopoIlRiavvio() = runTest {
        start()
        receive(wish(ReleaseChannel.BETA))
        start()
        assertEquals(Channel.BETA, phone.state.value.devices.single().apps.single { it.id == app.id }.channel)
    }

    @Test fun unNodoRemotoSenzaStoreNonEUnOrologio() = runTest {
        peers = link.nodes() + WatchNode("cloud", "Cloud", false, false)
        start()
        assertEquals(listOf("a"), phone.state.value.devices.map { it.node.id })
    }

    @Test fun laVicinanzaVaRicontrollataDopoLaRisposta() = runTest {
        start()
        onOffer = {
            peers = emptyList()
            answer(it, Phase.ACCEPT)
        }
        phone.install(id, app.id)
        phone.runNext(id)
        assertTrue(files.isEmpty())
        assertEquals(Reason.NETWORK, last().reason)
    }

    @Test fun nessunaFaseDiInstallazionePrimaDellInvio() = runTest {
        start()
        phone.install(id, app.id)
        onOffer = {
            answer(it, Phase.INSTALLING)
            assertEquals(Step.OFFER, last().step)
            answer(it, Phase.ACCEPT)
        }
        phone.runNext(id)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun laRicevutaTardivaDiUnAltroNodoSiIgnora() = runTest {
        start()
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        phone.install(id, app.id)
        phone.runNext(id)
        val forged = Status(id, last().operationId, Phase.INSTALLED)
        phone.receive("b", forged.endpoint.path, WearCodec.encode(forged)!!)
        assertNotEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun consensoRevocatoDopoAccodamento() = runTest {
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        start(true)
        receive(hello.copy(autoUpdate = false))
        phone.runNext(id)
        assertEquals(Reason.AUTO_UPDATE_OFF, last().reason)
        assertTrue(offers.isEmpty())
    }

    @Test fun loStoreSuperaUnaAppGiaInCoda() = runTest {
        val store = StoreReleaseChannels(wear = watchFixture(WatchTrust.STORE_PACKAGE).wear)
        data = WatchReleases(CachedCatalog(listOf(app), store), WatchTrust.published)
        start()
        phone.install(id, app.id)
        phone.install(id, STORE_APP_ID)
        phone.runNext(id)
        assertEquals(WatchTrust.STORE_PACKAGE, offers.single().packageName)
    }

    @Test fun cambioDiIdentitaDuranteInvioFermaLaScrittura() = runTest {
        start()
        phone.install(id, app.id)
        onSend = {
            receive(hello.copy(watchInstallId = WearIds.newOperationId()))
            delay(1_000)
            fail("scrittura ancora attiva")
        }
        phone.runNext(id)
        assertEquals(Connection.CONFIRM, phone.state.value.devices.single().connection)
    }

    @Test fun unaNuovaReleaseNonSostituisceQuellaGiaScelta() = runTest {
        start()
        phone.install(id, app.id)
        val info = app.wear!!
        val next = info.stable!!.copy(versionCode = 5_000_000_000)
        data = WatchReleases(CachedCatalog(listOf(app.copy(wear = info.copy(stable = next)))), WatchTrust.published)
        phone.refresh()
        phone.runNext(id)
        assertTrue(offers.isEmpty())
        assertEquals(Reason.UNAVAILABLE, last().reason)
    }

    @Test fun loStoreVecchioVedeSoloIlProprioAggiornamentoAutomatico() = runTest {
        val store = StoreReleaseChannels(wear = watchFixture(WatchTrust.STORE_PACKAGE).wear)
        data = WatchReleases(CachedCatalog(listOf(app), store), WatchTrust.published)
        hello = hello.copy(versionCode = 1, autoUpdate = true, capabilities = emptyList())
        start(true)
        assertEquals(listOf(STORE_APP_ID), phone.state.value.devices.single().apps.map { it.id })
        phone.runNext(id)
        assertEquals(WatchTrust.STORE_PACKAGE, offers.single().packageName)
    }

    @Test fun ilRifiutoDefinitivoEQuelloDellUtenteRestanoAncheIlGiornoDopo() = runTest {
        hello = hello.copy(autoUpdate = true)
        inventory = listOf(installed)
        onOffer = { answer(it, Phase.DECLINE, Reason.USER_DECLINED) }
        start(true)
        phone.runNext(id)
        now += 86_400_000
        phone.refresh(true)
        phone.runNext(id)
        assertEquals(1, offers.size)
        onOffer = { answer(it, Phase.DECLINE, Reason.SIGNERS) }
        phone.install(id, app.id)
        phone.runNext(id)
        now += 86_400_000
        phone.refresh(true)
        phone.runNext(id)
        assertEquals(2, offers.size)
    }

    @Test fun dopoUnInvioInterrottoPrimaDiAcceptSiRiusaLaRichiesta() = runTest {
        start()
        val request = wish()
        receive(request)
        onOffer = { awaitCancellation() }
        val worker = launch { phone.runNext(id) }
        runCurrent()
        worker.cancelAndJoin()
        start()
        onOffer = { answer(it, Phase.ACCEPT) }
        phone.runNext(id)
        assertEquals(listOf(request.operationId, request.operationId), offers.map { it.operationId })
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun unaRichiestaRifiutataNonSiRiesegueConLoStessoId() = runTest {
        start()
        val request = wish()
        receive(request.copy(catalogRevision = "vecchia"))
        receive(request)
        assertTrue(scheduled.isEmpty())
        assertEquals(request.operationId, cancels.single().operationId)
    }

    @Test fun annullaAncheQuandoMancaIlPermessoSenzaParlareConNodiEstranei() = runTest {
        hello = hello.copy(canRequestPackageInstalls = false)
        start()
        val request = wish()
        phone.receive("b", request.endpoint.path, WearCodec.encode(request)!!)
        receive(request.copy(watchInstallId = WearIds.newOperationId()))
        assertTrue(cancels.isEmpty())
        receive(request)
        assertEquals(request.operationId, cancels.single().operationId)
        assertTrue(scheduled.isEmpty())
    }

    @Test fun ricevereCancelTraDueTentativiBastaAncheSenzaStatus() = runTest {
        start()
        val request = wish()
        receive(request)
        onPrepare = { throw DeliveryFailure(Reason.NETWORK) }
        val worker = launch { phone.runNext(id) }
        runCurrent()
        receive(Cancel(id, request.operationId))
        worker.join()
        assertEquals(1, prepared)
        assertTrue(offers.isEmpty())
    }

    @Test fun senzaRicevutaDiConfermaSiPuoAnnullareAncheDopoTreMinuti() = runTest {
        start()
        phone.install(id, app.id)
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        onCancel = { receive(Status(id, it.operationId, Phase.CANCELLED)) }
        phone.runNext(id)
        phone.cancel(id, app.id)
        assertEquals(Phase.CANCELLED, last().phase)
        assertEquals(offers.single().operationId, cancels.single().operationId)
    }

    @Test fun ilRiavvioDopoAcceptLiberaLaVecchiaRichiestaPrimaDelNuovoId() = runTest {
        start()
        val request = wish()
        receive(request)
        onSend = { awaitCancellation() }
        val run = launch { phone.runNext(id) }
        runCurrent()
        run.cancelAndJoin()
        start()
        onSend = { answer(it, Phase.INSTALLED) }
        phone.runNext(id)
        assertEquals(listOf(request.operationId), cancels.map { it.operationId })
        assertEquals(2, offers.distinctBy { it.operationId }.size)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun laRicevutaDopoUnaNuovaRichiestaPerLaStessaVersioneContaAncora() = runTest {
        onOffer = { answer(it, Phase.DECLINE, Reason.BUSY) }
        runOne()
        val previous = offers.single()
        phone.install(id, app.id)
        assertNotEquals(previous.operationId, last().operationId)
        answer(previous, Phase.INSTALLED)
        phone.runNext(id)
        assertEquals(Phase.INSTALLED, last().phase)
        assertEquals(1, offers.size)
    }

    @Test fun unAggiornamentoAutomaticoNonUsaUnLavoroManuale() = runTest {
        inventory = listOf(installed)
        hello = hello.copy(autoUpdate = true)
        start(true)
        phone.runNext(id, manual = true)
        assertTrue(files.isEmpty())
        phone.install(id, app.id)
        phone.runNext(id, manual = false)
        assertTrue(files.isEmpty())
        phone.runNext(id, manual = true)
        assertTrue(offers.single().manual)
    }

    @Test fun laConfermaDiUnaAppNonBloccaLaSuccessiva() = runTest {
        data = WatchReleases(CachedCatalog(listOf(app), store), WatchTrust.published)
        start()
        phone.install(id, STORE_APP_ID)
        phone.install(id, app.id)
        onSend = { answer(it, Phase.AWAITING_CONFIRMATION) }
        phone.runNext(id)
        onSend = { answer(it, Phase.INSTALLED) }
        phone.runNext(id)
        assertEquals(listOf(Phase.AWAITING_CONFIRMATION, Phase.INSTALLED), phone.state.value.operations.map { it.phase })
    }

    @Test fun ilCommitNonPuoEssereConfermatoTraAcceptELInvio() = runTest {
        onOffer = {
            answer(it, Phase.ACCEPT)
            answer(it, Phase.INSTALLED)
            assertEquals(Step.OFFER, last().step)
        }
        runOne()
        assertEquals(1, files.size)
        assertEquals(Phase.INSTALLED, last().phase)
    }

    @Test fun unaConfermaArrivataDopoIlRiavvioEstendeLAttesaDelCommit() = runTest {
        start()
        phone.install(id, app.id)
        onSend = { answer(it, Phase.INSTALLING) }
        val run = launch { phone.runNext(id) }
        runCurrent()
        run.cancelAndJoin()
        start()
        answer(offers.single(), Phase.AWAITING_CONFIRMATION)
        now += 180_001
        phone.expire()
        assertEquals(Phase.AWAITING_CONFIRMATION, last().phase)
        assertTrue(last().pending)
    }
}
