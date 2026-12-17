package com.pampa.store.wear

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.BatteryManager
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Phase as WirePhase
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
internal class WatchStoreTest : WatchFixture() {
    @Test fun ambientRichiedeIlPermessoNelManifest() {
        val info = app.packageManager.getPackageInfo(app.packageName,
            android.content.pm.PackageManager.PackageInfoFlags.of(android.content.pm.PackageManager.GET_PERMISSIONS.toLong()))
        assertTrue(android.Manifest.permission.WAKE_LOCK in info.requestedPermissions.orEmpty())
    }

    @Test fun accettazioneRipristinataEStatoRimandatoAlSaluto() = scenario { offer ->
        send(offer)
        waitFor<Status> { it.phase == WirePhase.ACCEPT }
        synchronized(link.messages) { link.messages.clear() }
        val next = store()
        next.start()
        assertEquals(offer, next.state.value.transfer?.offer)
        next.send(hello)
        next.flush()
        assertEquals(WirePhase.ACCEPT, waitFor<Status>().phase)
    }

    /** Senza questo il telefono mostrava insieme «Installata» e «Aggiorna» per lo Store dell'orologio. */
    @Test fun dopoIlProprioAggiornamentoSiRipresentaSubitoAlTelefono() = scenario {
        flush()
        synchronized(link.messages) { link.messages.clear() }
        val next = store()
        next.start()
        next.flush()
        assertTrue(synchronized(link.messages) { link.messages.filterIsInstance<Hello>() }.isEmpty())
        next.replaced()
        next.flush()
        assertEquals(BuildConfig.VERSION_CODE.toLong(), waitFor<Hello>().versionCode)
        waitFor<Inventory>()
    }

    private suspend fun WatchStore.waiting(offer: Offer): InstallSession {
        val session = committed(offer)
        session.seal()
        result(session, -1, confirm = true)
        assertEquals(Phase.CONFIRM, state.value.sessions.single().phase)
        forget()
        return session
    }

    /** Finestra di Android davanti, lo Store dietro muore, «Annulla»: la sessione non c'è più, e l'esito arriva per secondo. */
    @Test fun unRifiutoColProcessoMortoSiChiamaRifiuto() = scenario { offer ->
        val session = waiting(offer)
        kill()
        app.packageManager.packageInstaller.abandonSession(session.sessionId)
        val next = store()
        next.start()
        next.flush()
        assertEquals(listOf(Reason.USER_DECLINED), statuses().map { it.reason })
        next.result(session, PackageInstaller.STATUS_FAILURE_ABORTED)
        next.flush()
        assertEquals(Reason.USER_DECLINED, next.state.value.notices[entry.packageName])
        assertTrue(statuses().all { it.reason == Reason.USER_DECLINED })
    }

    /** Sparita per altri motivi: nessuno ha rifiutato niente. */
    @Test fun unaSessioneSparitaSenzaConfermaNonEUnRifiuto() = scenario { offer ->
        val session = committed(offer)
        kill()
        app.packageManager.packageInstaller.abandonSession(session.sessionId)
        val next = store()
        next.start()
        assertEquals(Phase.INTERRUPTED, next.state.value.sessions.single().phase)
        assertEquals(Reason.INSTALLER, next.state.value.notices[entry.packageName])
    }

    /** Il registro della versione prima non ha l'intent: la sessione si chiude e il posto si libera. */
    @Test fun unaConfermaSenzaIntentNonRestaOfferta() = scenario { offer ->
        waiting(offer)
        kill()
        val file = File(app.noBackupFilesDir, "session-${entry.packageName}.json")
        file.writeText(org.json.JSONObject(file.readText()).apply { remove("confirmation") }.toString())
        val next = store()
        next.start()
        assertEquals(Phase.INTERRUPTED, next.state.value.sessions.single().phase)
        assertEquals(Reason.INSTALLER, next.state.value.notices[entry.packageName])
        assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
    }

    /** Android ferma un'installazione senza aver mai chiesto niente. */
    @Test fun unoStopDiAndroidSenzaConfermaNonEUnRifiuto() = scenario { offer ->
        val session = committed(offer)
        forget()
        result(session, PackageInstaller.STATUS_FAILURE_ABORTED)
        flush()
        assertEquals(listOf(Reason.INSTALLER), statuses().map { it.reason })
    }

    @Test fun unaConfermaPersaConIlRiavvioNonEUnRifiuto() = scenario { offer ->
        val key = android.provider.Settings.Global.BOOT_COUNT
        android.provider.Settings.Global.putInt(app.contentResolver, key, 1)
        val session = waiting(offer)
        kill()
        android.provider.Settings.Global.putInt(app.contentResolver, key, 2)
        app.packageManager.packageInstaller.abandonSession(session.sessionId)
        val next = store()
        next.start()
        next.flush()
        assertEquals(listOf(Reason.INSTALLER), statuses().map { it.reason })
    }

    /** Il registro della versione prima, e la sessione sparita: dell'utente non si sa niente. */
    @Test fun unaConfermaSenzaIntentSparitaNonEUnRifiuto() = scenario { offer ->
        val session = waiting(offer)
        kill()
        val file = File(app.noBackupFilesDir, "session-${entry.packageName}.json")
        file.writeText(org.json.JSONObject(file.readText()).apply { remove("confirmation") }.toString())
        app.packageManager.packageInstaller.abandonSession(session.sessionId)
        val next = store()
        next.start()
        next.flush()
        assertEquals(listOf(Reason.INSTALLER), statuses().map { it.reason })
    }

    /** `protocollo.md`: a ogni saluto gli stati, e prima dell'inventario. */
    @Test fun ancheIlSalutoSpontaneoPortaGliStatiPersi() = scenario { offer ->
        val session = waiting(offer)
        link.loseStatus = true
        app.packageManager.packageInstaller.abandonSession(session.sessionId)
        result(session, PackageInstaller.STATUS_FAILURE_ABORTED)
        flush()
        link.loseStatus = false
        kill()
        forget()
        val next = store()
        next.start()
        next.flush()
        synchronized(link.messages) { link.messages.clear() }
        next.replaced()
        next.flush()
        val sent = sent()
        assertTrue(sent.first() is Hello)
        assertTrue(sent.any { it is Status && it.reason == Reason.USER_DECLINED })
        assertTrue(sent.indexOfLast { it is Status } < sent.indexOfFirst { it is Inventory })
    }

    @Test fun unRegistroIllegibileNonRiaccendeGliAutomatici() = scenario {
        assertTrue(state.value.automatic)
        automatic(false)
        kill()
        File(app.noBackupFilesDir, "watch-store.json").writeText("{")
        val next = store()
        next.start()
        assertFalse(next.state.value.automatic)
    }

    /** Il registro è di un'identità di prima, ma la scelta c'è scritta. */
    @Test fun conUnIdentitaNuovaRestaLaSceltaSugliAutomatici() = scenario {
        for (chosen in listOf(true, false)) {
            val file = File(app.noBackupFilesDir, "watch-store.json")
            file.writeText(diskJson.encodeToString(StoreRecord.serializer(),
                StoreRecord(WearIds.newOperationId(), "altro", automatic = chosen)))
            val next = store()
            next.start()
            assertEquals(chosen, next.state.value.automatic)
            assertNull(next.saved.node)
        }
    }

    @Test fun unNuovoIdManualeSostituisceSoloLaStessaRichiesta() = scenario { offer ->
        request(entry)
        val pending = waitFor<InstallRequest>()
        send(offer)
        assertEquals(WirePhase.ACCEPT, waitFor<Status> { it.operationId == offer.operationId }.phase)
        assertNull(state.value.request)
        send(Cancel(offer.watchInstallId, pending.operationId))
        assertEquals(offer, state.value.transfer?.offer)
    }

    @Test fun w1_unaRicezioneVivaNonScadeConLOfferta() = scenario { original ->
        val offer = original.copy(sizeBytes = 40, expiresAtEpochMs = System.currentTimeMillis() + 2000)
        send(offer)
        val path = WearPaths.apk(offer.operationId)
        channel(phone, path, { it.createNewFile() }, {})
        repeat(40) {
            delay(100)
            offer.partial().appendBytes(byteArrayOf(1))
        }
        inputClosed(phone, path, true)
        runInstall(offer.operationId)
        assertEquals(Reason.SHA256, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
    }

    @Test fun w2_laRichiestaPendenteNonBloccaUnaOffertaDelTelefonoConIdNuovo() = scenario { offer ->
        request(entry)
        val pending = waitFor<InstallRequest>()
        for (different in listOf(offer.copy(channel = ReleaseChannel.BETA), offer.copy(catalogRevision = "altra"),
            offer.copy(packageName = "dev.pampa.fluidify.e4"))) {
            val other = different.copy(operationId = WearIds.newOperationId())
            send(other)
            assertEquals(WirePhase.ACCEPT, waitFor<Status> { it.operationId == other.operationId }.phase)
            assertEquals(pending, state.value.request?.message)
            cancel(other.operationId)
            assertEquals(pending, state.value.request?.message)
        }
        automatic(false)
        send(offer.copy(manual = false))
        assertEquals(Reason.AUTO_UPDATE_OFF, waitFor<Status> { it.operationId == offer.operationId }.reason)
        assertEquals(pending, state.value.request?.message)
    }

    @Test fun w3_laPrimaRichiestaPortaIlCanaleDellaVoceMostrata() = scenario {
        val beta = entry.copy(version = "3-beta", versionCode = 3, channel = ReleaseChannel.BETA)
        data(phone, Endpoint.CATALOG.path, checkNotNull(WearCodec.encode(Catalog(listOf(beta), "rev"))))
        val next = store()
        next.start()
        next.request(beta)
        val first = waitFor<InstallRequest>()
        assertEquals(ReleaseChannel.BETA, first.channel)
        next.cancel(first.operationId)
        next.channel(beta.packageName, ReleaseChannel.STABLE)
        next.request(beta)
        assertEquals(ReleaseChannel.STABLE, waitFor<InstallRequest> { it.operationId != first.operationId }.channel)
    }

    @Test fun loStessoIdNonPuoCambiareIlPacchettoRichiesto() = scenario { offer ->
        request(entry)
        val pending = waitFor<InstallRequest>()
        send(offer.copy(operationId = pending.operationId, packageName = "dev.pampa.fluidify.e4"))
        assertNull(state.value.transfer)
        assertEquals(pending, state.value.request?.message)
        send(offer.copy(operationId = pending.operationId))
        assertEquals(pending.operationId, state.value.transfer?.offer?.operationId)
    }

    @Test fun laScadenzaDelTrasferimentoNonCancellaLaRichiesta() = scenario { original ->
        request(entry)
        val pending = waitFor<InstallRequest>()
        val other = original.copy(packageName = "dev.pampa.fluidify.e4",
            expiresAtEpochMs = System.currentTimeMillis() + 700)
        send(other)
        assertEquals(WirePhase.ACCEPT, waitFor<Status>().phase)
        delay(1000)
        assertNull(state.value.transfer)
        assertEquals(Reason.EXPIRED, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
        assertEquals(pending, state.value.request?.message)
        send(original.copy(operationId = pending.operationId))
        assertEquals(pending.operationId, state.value.transfer?.offer?.operationId)
    }

    @Test fun ilTimerDellaRichiestaRestaAttivoAncheDopoIlRiavvioConUnAltraOfferta() = scenario { original ->
        request(entry)
        val pending = waitFor<InstallRequest>()
        val other = original.copy(packageName = "dev.pampa.fluidify.e4")
        send(other)
        assertEquals(other, state.value.transfer?.offer)
        val record = File(app.noBackupFilesDir, "watch-store.json")
        val json = org.json.JSONObject(record.readText())
        json.getJSONObject("request").put("expires", System.currentTimeMillis() + 600)
        record.writeText(json.toString())
        val next = store()
        next.start()
        assertEquals(pending, next.state.value.request?.message)
        delay(900)
        assertNull(next.state.value.request)
        assertEquals(pending.operationId, waitFor<Cancel>().operationId)
        assertEquals(other, next.state.value.transfer?.offer)
        next.cancel(other.operationId)
    }

    @Test fun chiudereIlCanaleDiUnAltraAppNonFermaLaRichiesta() = scenario { offer ->
        request(entry)
        val pending = waitFor<InstallRequest>()
        val other = offer.copy(packageName = "dev.pampa.fluidify.e4")
        send(other)
        var closed = false
        channel(phone, WearPaths.apk(other.operationId), { it.writeBytes(byteArrayOf(1)) }, { closed = true })
        assertEquals(WirePhase.RECEIVING, state.value.transfer?.status?.phase)
        cancel(other.operationId)
        assertTrue(closed)
        assertFalse(other.partial().exists())
        assertEquals(pending, state.value.request?.message)
    }

    @Test fun rinunciaDelTelefonoDuranteUnAltroTrasferimento() = scenario { offer ->
        request(entry)
        val pending = waitFor<InstallRequest>()
        val other = offer.copy(operationId = WearIds.newOperationId(), packageName = "dev.pampa.fluidify.e4")
        send(other)
        send(Cancel(pending.watchInstallId, pending.operationId))
        assertNull(state.value.request)
        assertEquals(Reason.UNAVAILABLE, state.value.notices[entry.packageName])
        assertEquals(other, state.value.transfer?.offer)
        send(offer)
        assertEquals(Reason.BUSY, waitFor<Status> { it.operationId == offer.operationId }.reason)
    }

    @Test fun operazioneInCorsoNonSovrascrittaDaUnaSecondaOfferta() = scenario { offer ->
        send(offer)
        val other = offer.copy(operationId = WearIds.newOperationId())
        send(other)
        assertEquals(Reason.BUSY, waitFor<Status> { it.operationId == other.operationId }.reason)
        assertEquals(offer, state.value.transfer?.offer)
    }

    @Test fun pacchettoNonInstallabileRifiutatoPrimaDelCanale() = scenario { offer ->
        send(offer.copy(packageName = "dev.pampa.fluidweather"))
        assertEquals(Reason.PACKAGE, waitFor<Status>().reason)
        assertNull(state.value.transfer)
    }

    @Test fun w4_ilCancelDelTelefonoChiudeLaRichiestaPendente() = scenario { offer ->
        request(entry)
        val request = waitFor<InstallRequest>()
        send(Cancel(offer.watchInstallId, request.operationId))
        assertEquals(WirePhase.CANCELLED, waitFor<Status> { it.operationId == request.operationId }.phase)
        assertNull(state.value.request)
        assertEquals(Reason.UNAVAILABLE, state.value.notices[entry.packageName])
    }

    @Test fun unRifiutoAutomaticoNonDiventaUnAvviso() = scenario { offer ->
        automatic(false)
        send(offer.copy(manual = false))
        assertEquals(Reason.AUTO_UPDATE_OFF, waitFor<Status>().reason)
        assertNull(state.value.notices[entry.packageName])
    }

    @Test fun salutoRecuperaLaRicevutaNonConsegnata() = scenario { offer ->
        automatic(false)
        link.loseStatus = true
        send(offer.copy(manual = false))
        flush()
        link.loseStatus = false
        val next = store()
        next.start()
        next.send(hello)
        next.flush()
        assertEquals(Reason.AUTO_UPDATE_OFF, synchronized(link.messages) {
            link.messages.filterIsInstance<Status>().singleOrNull()?.reason
        })
    }

    @Test fun cancelNonSuperaUnOffertaInAttesaDelNodo() = scenario { offer ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        link.checkNearby = {
            link.checkNearby = {}
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        coroutineScope {
            val first = launch(start = CoroutineStart.UNDISPATCHED) { send(offer) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val second = launch(start = CoroutineStart.UNDISPATCHED) { send(Cancel(offer.watchInstallId, offer.operationId)) }
            delay(100)
            release.countDown()
            joinAll(first, second)
        }
        assertNull(state.value.transfer)
        assertEquals(WirePhase.CANCELLED, waitFor<Status> { it.phase == WirePhase.CANCELLED }.phase)
    }

    @Test fun registroNonScrivibileRispondeSenzaAccettare() = scenario { offer ->
        val file = File(app.noBackupFilesDir, "watch-store.json.new")
        assertTrue(file.mkdir())
        send(offer)
        assertEquals(Reason.SPACE, waitFor<Status>().reason)
        assertNull(state.value.transfer)
    }

    @Test fun scadenzaPrimaDelCanale() = scenario { offer ->
        send(offer.copy(expiresAtEpochMs = System.currentTimeMillis() + 500))
        waitFor<Status> { it.phase == WirePhase.ACCEPT }
        delay(700)
        assertNull(state.value.transfer)
        assertEquals(Reason.EXPIRED, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
    }

    @Test fun unaRicezioneLentaPuoSuperareLaScadenza() = scenario { offer ->
        val slow = offer.complete().copy(expiresAtEpochMs = System.currentTimeMillis() + 1_000)
        send(slow)
        receive(slow)
        delay(3000)
        inputClosed(phone, WearPaths.apk(slow.operationId), true)
        runInstall(slow.operationId)
        assertEquals(Phase.COMMITTED, state.value.sessions.single().phase)
        assertEquals(WirePhase.INSTALLING, waitFor<Status> { it.phase == WirePhase.INSTALLING }.phase)
    }

    @Test fun richiestaScadutaDuranteIlSonnoNonRestaOccupata() = scenario { offer ->
        request(entry)
        val pending = waitFor<InstallRequest>()
        val record = File(app.noBackupFilesDir, "watch-store.json")
        val json = org.json.JSONObject(record.readText())
        json.getJSONObject("request").put("expires", 1)
        record.writeText(json.toString())
        val next = store()
        next.start()
        next.refresh()
        assertNull(next.state.value.request)
        assertEquals(Reason.EXPIRED, next.state.value.notices[entry.packageName])
        assertEquals(pending.operationId, waitFor<Cancel>().operationId)
        next.send(offer)
        assertEquals(offer, next.state.value.transfer?.offer)
    }

    @Test fun canaleInEccessoAnnullaSubitoEButtaIlParziale() = scenario { offer ->
        send(offer)
        var closed = false
        channel(phone, WearPaths.apk(offer.operationId), { it.writeBytes(ByteArray(124)) }, { closed = true })
        assertEquals(Reason.SIZE, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
        assertTrue(closed)
        assertFalse(File(app.noBackupFilesDir, "${offer.operationId}-part.apk").exists())
    }

    @Test fun dopoLaMorteDelProcessoRiparteDaVerifyingAncheSeLOffertaEScaduta() = scenario { original ->
        val source = File(app.cacheDir, "verificato.apk").apply { writeWatchApk() }
        val offer = original.copy(sizeBytes = source.length(), sha256 = source.digest())
        send(offer)
        val cache = File(app.noBackupFilesDir, "verified-${offer.packageName}-${offer.sha256}.apk")
        source.copyTo(cache)
        val record = File(app.noBackupFilesDir, "watch-store.json")
        val json = org.json.JSONObject(record.readText())
        val transfer = json.getJSONObject("transfer")
        transfer.getJSONObject("status").put("phase", "verifying")
        transfer.getJSONObject("offer").put("expiresAtEpochMs", 1)
        record.writeText(json.toString())
        val next = store()
        next.start()
        assertEquals(WirePhase.VERIFYING, next.state.value.transfer?.status?.phase)
        assertTrue(app.getSystemService(android.app.job.JobScheduler::class.java)!!.allPendingJobs.isNotEmpty())
    }

    @Test fun ilProcessoRinasceDaInputClosedEVerificaUnaCopiaPrivata() = scenario { original ->
        val offer = original.complete()
        send(offer)
        receive(offer)
        val next = store()
        next.start()
        val path = WearPaths.apk(offer.operationId)
        next.inputClosed("estraneo", path, true)
        next.inputClosed(phone, WearPaths.apk(WearIds.newOperationId()), true)
        assertTrue(offer.partial().exists())
        assertEquals(WirePhase.RECEIVING, next.state.value.transfer?.status?.phase)
        java.io.FileOutputStream(offer.partial(), true).use { writer ->
            var closed = false
            next.inputClosed(phone, path, true) { closed = true }
            assertTrue(closed)
            assertEquals(WirePhase.VERIFYING, next.state.value.transfer?.status?.phase)
            next.runInstall(offer.operationId) {
                writer.write(2)
                assertFalse(offer.copied().canWrite())
                assertEquals(source.digest(), offer.copied().digest())
            }
        }
        assertFalse(offer.partial().exists())
        assertFalse(offer.copied().exists())
        assertEquals(Phase.COMMITTED, next.state.value.sessions.single().phase)
        val id = next.state.value.sessions.single().sessionId
        next.installer.onResult(id, Intent().putExtra(PackageInstaller.EXTRA_STATUS, -1)
            .putExtra(Intent.EXTRA_INTENT, Intent(CONFIRM_ACTION)))
        next.installer.onResult(id, Intent().putExtra(PackageInstaller.EXTRA_STATUS, 3))
    }

    @Test fun riparteDaVerifyingConOffertaScaduta() = scenario { original ->
        val offer = original.complete()
        send(offer)
        receive(offer)
        inputClosed(phone, WearPaths.apk(offer.operationId), true)
        val record = File(app.noBackupFilesDir, "watch-store.json")
        val json = org.json.JSONObject(record.readText())
        json.getJSONObject("transfer").getJSONObject("offer").put("expiresAtEpochMs", 1)
        record.writeText(json.toString())
        val scheduler = app.getSystemService(android.app.job.JobScheduler::class.java)!!
        scheduler.cancelAll()
        val next = store()
        next.start()
        assertTrue(scheduler.allPendingJobs.single().isExpedited)
        next.runInstall(offer.operationId)
        assertEquals(Phase.COMMITTED, next.state.value.sessions.single().phase)
    }

    @Test fun laScritturaInterrottaRiparteDaiByteVerificati() = scenario { original ->
        val offer = original.complete()
        send(offer)
        receive(offer)
        inputClosed(phone, WearPaths.apk(offer.operationId), true)
        val record = File(app.noBackupFilesDir, "watch-store.json")
        val verifying = org.json.JSONObject(record.readText())
        runInstall(offer.operationId)
        val session = state.value.sessions.single()
        // Il processo è morto prima del commit: la copia verificata c'è ancora.
        source.copyTo(offer.copied())
        val writing = session.copy(phase = Phase.WRITING)
        File(app.noBackupFilesDir, "session-${entry.packageName}.json")
            .writeText(diskJson.encodeToString(InstallSession.serializer(), writing))
        verifying.getJSONObject("transfer").getJSONObject("status").put("phase", "installing")
        record.writeText(verifying.toString())
        val next = store()
        next.start()
        next.runInstall(offer.operationId)
        assertNull(app.packageManager.packageInstaller.getSessionInfo(session.sessionId))
        val recovered = next.state.value.sessions.single()
        assertEquals(offer, recovered.offer)
        assertNotEquals(session.sessionId, recovered.sessionId)
        assertEquals(Phase.COMMITTED, recovered.phase)
    }

    @Test fun gliAutomaticiSonoAccesiDiSerieEUnNoResta() = scenario { offer ->
        assertTrue(waitFor<Hello>().autoUpdate)
        shadowOf(app.packageManager).installPackage(watchPackageInfo(entry.packageName, 1, signature))
        send(offer.copy(manual = false))
        assertEquals(WirePhase.ACCEPT, waitFor<Status> { it.operationId == offer.operationId }.phase)
        // Acceso di serie non vuol dire anche senza telefono.
        assertFalse(state.value.alone)
        automatic(false)
        val next = store()
        next.start()
        assertFalse(next.state.value.automatic)
    }

    @Test fun gliAggiornamentiAutomaticiSpentiPrimaDelJobFermanoLaSessione() = scenario { original ->
        val offer = original.complete().copy(manual = false)
        shadowOf(app.packageManager).installPackage(watchPackageInfo(entry.packageName, 1, signature))
        automatic(true)
        send(offer)
        receive(offer)
        inputClosed(phone, WearPaths.apk(offer.operationId), true)
        automatic(false)
        runInstall(offer.operationId)
        assertEquals(Reason.AUTO_UPDATE_OFF, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
        assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
        assertFalse(offer.copied().exists())
        assertFalse(offer.partial().exists())
    }

    @Test fun esauritaLaQuotaIlJobOrdinarioRestaProgrammato() = scenario { original ->
        val scheduler = app.getSystemService(android.app.job.JobScheduler::class.java)!!
        shadowOf(scheduler).failExpeditedJob(true)
        val offer = original.complete()
        send(offer)
        receive(offer)
        inputClosed(phone, WearPaths.apk(offer.operationId), true)
        val job = scheduler.allPendingJobs.single()
        assertFalse(job.isExpedited)
        assertTrue(job.isPersisted)
        assertEquals(InstallJob::class.java.name, job.service.className)
        assertEquals(offer.operationId, job.extras.getString("operationId"))
    }

    @Test fun stalloAncheNelSonnoProfondoDopoLultimoByte() = scenario { offer ->
        send(offer)
        val path = WearPaths.apk(offer.operationId)
        var closed = false
        channel(phone, path, { it.writeBytes(ByteArray(2)) }, { closed = true })
        refresh()
        val progress = checkNotNull(state.value.transfer).status.progress
        assertTrue(progress > 0)
        org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofSeconds(29))
        offer.partial().appendBytes(byteArrayOf(1))
        refresh()
        assertTrue(checkNotNull(state.value.transfer).status.progress > progress)
        org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofSeconds(30))
        refresh()
        assertEquals(Reason.STALLED, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
        assertTrue(closed)
        assertFalse(offer.partial().exists())
    }

    @Test fun eccessoAllaChiusuraPrecedeIlMotivoDelCanale() = scenario { offer ->
        send(offer)
        val path = WearPaths.apk(offer.operationId)
        channel(phone, path, { it.writeBytes(ByteArray(124)) }, {})
        inputClosed(phone, path, false)
        assertEquals(Reason.SIZE, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
        assertFalse(offer.partial().exists())
    }

    @Test fun ilCanaleDuplicatoNonChiudeIlPrimoEIlPolsoPuoAnnullare() = scenario { offer ->
        send(offer)
        val path = WearPaths.apk(offer.operationId)
        var closed = false
        var duplicate = false
        channel(phone, path, { it.writeBytes(ByteArray(2)) }, { closed = true }, key = "primo")
        channel(phone, path, { error("duplicato") }, { duplicate = true }, key = "secondo")
        inputClosed(phone, path, false, "secondo")
        assertTrue(duplicate)
        assertFalse(closed)
        assertTrue(offer.partial().exists())
        cancel(offer.operationId)
        assertTrue(closed)
        assertFalse(offer.partial().exists())
        assertEquals(offer.operationId, waitFor<Cancel>().operationId)
        inputClosed(phone, path, true, "primo")
        assertNull(state.value.transfer)
    }

    @Test fun ilLimiteLocaleParteDaAcceptERestaAncheDopoIlRiavvio() = scenario { original ->
        val offer = original.complete()
        val start = System.currentTimeMillis()
        this@WatchStoreTest.now = start
        send(offer)
        receive(offer)
        inputClosed(phone, WearPaths.apk(offer.operationId), true)
        this@WatchStoreTest.now = start + 30 * 60_000
        val next = store()
        next.start()
        assertNull(next.state.value.transfer)
        assertEquals(Reason.EXPIRED, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
        assertFalse(offer.partial().exists())
        next.runInstall(offer.operationId)
        assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
    }

    @Test fun ilRisveglioControllaLaRichiestaSenzaAttendereIlTimer() = scenario {
        val start = System.currentTimeMillis()
        this@WatchStoreTest.now = start
        request(entry)
        val request = waitFor<InstallRequest>()
        this@WatchStoreTest.now = start + 15 * 60_000
        refresh()
        assertNull(state.value.request)
        assertEquals(Reason.EXPIRED, state.value.notices[entry.packageName])
        assertEquals(request.operationId, waitFor<Cancel>().operationId)
        dismiss(entry.packageName)
        val next = store()
        next.start()
        assertTrue(next.state.value.notices.isEmpty())
    }

    @Test fun laChiusuraAnomalaNonConsegnaUnApkAncheSeHaLaLunghezzaGiusta() = scenario { original ->
        val offer = original.complete()
        send(offer)
        receive(offer)
        inputClosed(phone, WearPaths.apk(offer.operationId), false)
        assertEquals(Reason.NETWORK, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
        assertFalse(offer.partial().exists())
        assertNull(state.value.transfer)
    }

    @Test fun ilVecchioIdDellaRichiestaNonSiRiattivaDopoIlNuovoTentativo() = scenario { offer ->
        request(entry)
        val old = waitFor<InstallRequest>()
        send(offer)
        cancel(offer.operationId)
        flush()
        val next = store()
        next.start()
        next.send(offer.copy(operationId = old.operationId))
        assertNull(next.state.value.transfer)
    }

    @Test fun laChiusuraTardivaPulisceSoloIlVecchioParziale() = scenario { offer ->
        send(offer)
        val path = WearPaths.apk(offer.operationId)
        channel(phone, path, {}, {})
        cancel(offer.operationId)
        val next = offer.copy(operationId = WearIds.newOperationId())
        send(next)
        channel(phone, WearPaths.apk(next.operationId), { it.writeBytes(byteArrayOf(2)) }, {})
        offer.partial().writeBytes(byteArrayOf(1))
        inputClosed(phone, path, false)
        assertFalse(offer.partial().exists())
        assertArrayEquals(byteArrayOf(2), next.partial().readBytes())
        assertEquals(next, state.value.transfer?.offer)
    }

    @Test fun archivioRottoNonVieneScambiatoPerSpazioEsaurito() = scenario { original ->
        val invalid = File(app.cacheDir, "rotto.apk").apply { writeText("rotto") }
        val offer = original.copy(sizeBytes = invalid.length(), sha256 = invalid.digest())
        shadowOf(app.packageManager).setPackageArchiveInfo(offer.copied().path,
            watchPackageInfo(entry.packageName, 2, signature))
        send(offer)
        val path = WearPaths.apk(offer.operationId)
        channel(phone, path, { invalid.copyTo(it) }, {})
        inputClosed(phone, path, true)
        runInstall(offer.operationId)
        assertEquals(Reason.PACKAGE, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
        assertFalse(offer.copied().exists())
    }

    @Test fun unFileCompletoSenzaChiusuraSiVerificaInveceDiFermarsi() = scenario { original ->
        val offer = original.complete()
        send(offer)
        var closed = false
        shadowOf(app.packageManager).setPackageArchiveInfo(offer.copied().path,
            watchPackageInfo(entry.packageName, 2, signature))
        val path = WearPaths.apk(offer.operationId)
        channel(phone, path, { source.copyTo(it, overwrite = true) }, { closed = true })
        refresh()
        assertEquals(1f, state.value.transfer!!.status.progress)
        sleep(31)
        refresh()
        assertEquals(WirePhase.VERIFYING, state.value.transfer?.status?.phase)
        assertTrue(closed)
        inputClosed(phone, path, false)
        runInstall(offer.operationId)
        assertEquals(Phase.COMMITTED, state.value.sessions.single().phase)
    }

    @Test fun congelatoConUnaParteERisvegliatoAFileCompleto() = scenario { original ->
        val offer = original.complete()
        send(offer)
        val path = WearPaths.apk(offer.operationId)
        channel(phone, path, { it.writeBytes(byteArrayOf(1, 2)) }, {})
        refresh()
        sleep(600)
        source.copyTo(offer.partial(), overwrite = true)
        refresh()
        inputClosed(phone, path, true)
        assertEquals(WirePhase.VERIFYING, state.value.transfer?.status?.phase)
    }

    @Test fun unGiornoDopoLInstallazioneNonSiRipete() = scenario { original ->
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        @Suppress("DEPRECATION")
        shadowOf(app.getSystemService(android.os.PowerManager::class.java)).turnScreenOn(false)
        val session = committed(original)
        shadowOf(app.packageManager).installPackage(watchPackageInfo(entry.packageName, 2, signature))
        result(session, 0)
        waitFor<Status> { it.phase == WirePhase.INSTALLED }
        flush()
        delay(100)
        assertEquals(1, notifications.activeNotifications.size)
        notifications.cancelAll()
        synchronized(link.messages) { link.messages.clear() }
        this@WatchStoreTest.now = System.currentTimeMillis() + 25 * 3_600_000L
        val next = store()
        next.start()
        next.flush()
        delay(100)
        assertEquals(emptyList<Status>(), statuses())
        assertEquals(0, notifications.activeNotifications.size)
        assertEquals(entry.packageName, next.state.value.news.single().packageName)
    }

    @Test fun unAvvisoSuperatoOToltoNonTornaIlGiornoDopo() = scenario { original ->
        val session = committed(original)
        result(session, 4)
        assertEquals(Reason.INSTALLER, state.value.notices[entry.packageName])
        dismiss(entry.packageName)
        for (hours in listOf(0, 25)) {
            this@WatchStoreTest.now = System.currentTimeMillis() + hours * 3_600_000L
            val next = store()
            next.start()
            assertEquals(emptyMap<String, Reason?>(), next.state.value.notices)
        }
    }

    @Test fun laNotificaDiConfermaToltaNonTornaConUnNuovoProcesso() = scenario { original ->
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val session = committed(original)
        result(session, -1, confirm = true)
        assertEquals(1, notifications.activeNotifications.size)
        session.seal()
        notifications.cancelAll()
        val next = store()
        next.start()
        assertEquals(Phase.CONFIRM, next.state.value.sessions.single().phase)
        assertEquals(0, notifications.activeNotifications.size)
    }

    @Test fun dareIlPermessoMostraLaConfermaInAttesa() = scenario { original ->
        shadowOf(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        refresh()
        val session = committed(original)
        result(session, -1, confirm = true)
        session.seal()
        assertEquals(0, notifications.activeNotifications.size)
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        refresh()
        assertEquals(1, notifications.activeNotifications.size)
    }

    @Test fun alSalutoIlTelefonoRitrovaLaConfermaCheSiEraPersa() = scenario { original ->
        val session = committed(original)
        session.seal()
        result(session, -1, confirm = true)
        waitFor<Status> { it.phase == WirePhase.AWAITING_CONFIRMATION }
        flush()
        synchronized(link.messages) { link.messages.clear() }
        send(hello)
        assertEquals(session.offer.operationId, waitFor<Status> { it.phase == WirePhase.AWAITING_CONFIRMATION }.operationId)
        flush()
        assertEquals(1, statuses().size)
    }

    @Test fun alSalutoIlTelefonoRitrovaIlRifiutoCheSiEraPerso() = scenario { original ->
        val session = committed(original)
        session.seal()
        result(session, -1, confirm = true)
        installer.onResult(session.sessionId, Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED))
        waitFor<Status> { it.reason == Reason.USER_DECLINED }
        flush()
        synchronized(link.messages) { link.messages.clear() }
        send(hello)
        waitFor<Inventory>()
        flush()
        assertEquals(Reason.USER_DECLINED, statuses().single().reason)
        val order = synchronized(link.messages) { link.messages.toList() }
        assertTrue("con l'inventario il telefono decide gli automatici: prima deve sapere del rifiuto",
            order.indexOfFirst { it is Status } in 1 until order.indexOfFirst { it is Inventory })

        this@WatchStoreTest.now = System.currentTimeMillis() + CONFIRM_WINDOW + 1
        synchronized(link.messages) { link.messages.clear() }
        send(hello)
        waitFor<Inventory>()
        flush()
        assertTrue("dopo un giorno è storia", statuses().isEmpty())
    }

    @Test fun alSalutoTornaAncheUnRifiutoSenzaInstallazione() = scenario { offer ->
        shadowOf(checkNotNull(app.getSystemService(BatteryManager::class.java)))
            .setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 5)
        send(offer)
        waitFor<Status> { it.phase == WirePhase.DECLINE }
        flush()
        synchronized(link.messages) { link.messages.clear() }
        send(hello)
        waitFor<Inventory>()
        flush()
        assertEquals(listOf(Reason.BATTERY), statuses().map { it.reason })
    }

    @Test fun alSalutoTornaAncheUnErroreDiVerifica() = scenario { original ->
        val offer = original.complete()
        send(offer)
        receive(offer)
        inputClosed(phone, WearPaths.apk(offer.operationId), true)
        finish(offer, WirePhase.FAILED, Reason.SIGNERS)
        waitFor<Status> { it.phase == WirePhase.FAILED }
        flush()
        synchronized(link.messages) { link.messages.clear() }
        send(hello)
        waitFor<Inventory>()
        flush()
        assertEquals(listOf(Reason.SIGNERS), statuses().map { it.reason })
    }

    private suspend fun WatchStore.greeting(): List<WearMessage> {
        flush()
        synchronized(link.messages) { link.messages.clear() }
        send(hello)
        waitFor<Inventory>()
        flush()
        return synchronized(link.messages) { link.messages.filter { it is Status || it is Cancel } }
    }
    private fun userCancelled(offer: Offer) = listOf(Cancel(offer.watchInstallId, offer.operationId),
        Status(offer.watchInstallId, offer.operationId, WirePhase.CANCELLED))

    @Test fun alSalutoTornaAncheLAnnulloFattoSulPolso() = scenario { offer ->
        send(offer)
        waitFor<Status> { it.phase == WirePhase.ACCEPT }
        cancel(offer.operationId)
        waitFor<Status> { it.phase == WirePhase.CANCELLED }
        assertEquals("lo stato da solo non dice chi ha annullato", userCancelled(offer), greeting())
        val next = store()
        next.start()
        assertEquals(userCancelled(offer), next.greeting())
    }

    @Test fun alSalutoTornaAncheLAnnulloDiUnaRichiesta() = scenario { offer ->
        request(entry)
        val wish = waitFor<InstallRequest>()
        cancel(wish.operationId)
        assertEquals(userCancelled(offer.copy(operationId = wish.operationId)), greeting())
    }

    @Test fun alSalutoTornaAncheLAnnulloDiUnaConferma() = scenario { original ->
        val session = committed(original)
        session.seal()
        result(session, -1, confirm = true)
        cancel(session.offer.operationId)
        assertEquals(userCancelled(session.offer), greeting())
    }

    @Test fun alSalutoTornanoTuttiGliAnnulliDellUtente() = scenario { offer ->
        val ids = List(3) { WearIds.newOperationId() }
        for (id in ids) {
            send(offer.copy(operationId = id))
            waitFor<Status> { it.operationId == id && it.phase == WirePhase.ACCEPT }
            cancel(id)
        }
        assertEquals(ids, greeting().filterIsInstance<Cancel>().map { it.operationId })
    }

    @Test fun unaRichiestaScadutaNonTornaComeAnnullo() = scenario {
        val start = System.currentTimeMillis()
        this@WatchStoreTest.now = start
        request(entry)
        val wish = waitFor<InstallRequest>()
        this@WatchStoreTest.now = start + 15 * 60_000
        refresh()
        assertEquals(Reason.EXPIRED, state.value.notices[entry.packageName])
        assertEquals("fermerebbe l'aggiornamento automatico",
            listOf(Status(wish.watchInstallId, wish.operationId, WirePhase.CANCELLED)), greeting())
    }

    @Test fun occupatoNonChiudeLaRichiestaENonLasciaTraccia() = scenario { offer ->
        request(entry)
        val wish = waitFor<InstallRequest>()
        send(offer.copy(packageName = OTHER))
        waitFor<Status> { it.phase == WirePhase.ACCEPT }
        for (id in List(3) { WearIds.newOperationId() } + wish.operationId) {
            send(offer.copy(operationId = id))
            assertEquals(Reason.BUSY, waitFor<Status> { it.operationId == id }.reason)
        }
        assertEquals("si può ancora annullare", wish, state.value.request?.message)
        assertNull(state.value.notices[entry.packageName])
        assertEquals(emptyMap<String, Receipt>(), saved.receipts)
    }

    @Test fun lAnnulloDelTelefonoNonGliTornaIndietro() = scenario { offer ->
        send(offer)
        waitFor<Status> { it.phase == WirePhase.ACCEPT }
        send(Cancel(offer.watchInstallId, offer.operationId))
        waitFor<Status> { it.phase == WirePhase.CANCELLED }
        assertEquals(listOf(WirePhase.CANCELLED), greeting().map { (it as Status).phase })
    }

    @Test fun laRichiestaSostituitaNonSembraAnnullataDallUtente() = scenario { offer ->
        request(entry)
        waitFor<InstallRequest>()
        send(offer)
        waitFor<Status> { it.phase == WirePhase.ACCEPT }
        assertTrue("il telefono annullerebbe l'offerta appena accettata", greeting().none { it is Cancel })
    }

    @Test fun alSalutoTornanoGliUltimiSediciRifiuti() = scenario { offer ->
        shadowOf(checkNotNull(app.getSystemService(BatteryManager::class.java)))
            .setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 5)
        val ids = List(20) { WearIds.newOperationId() }
        for (id in ids) {
            send(offer.copy(operationId = id))
            waitFor<Status> { it.operationId == id }
        }
        flush()
        // Le ricevute non ancora segnate come partite si ripetono tutte.
        withTimeout(5_000) { while (saved.receipts.values.any { !it.sent }) delay(5) }
        assertEquals(ids.takeLast(16), greeting().map { (it as Status).operationId })
    }

    @Test fun alSalutoTornaUnInstallazioneMaiAnnunciata() = scenario { original ->
        val session = committed(original)
        flush()
        link.loseStatus = true
        shadowOf(app.packageManager).installPackage(watchPackageInfo(entry.packageName, 2, signature))
        result(session, 0)
        flush()
        link.loseStatus = false
        synchronized(link.messages) { link.messages.clear() }
        send(hello)
        waitFor<Inventory>()
        flush()
        assertEquals(listOf(WirePhase.INSTALLED), statuses().map { it.phase })
    }

    @Test fun unAltroTelefonoNonRiceveGliEsitiDelPrimo() = scenario { original ->
        result(committed(original), PackageInstaller.STATUS_FAILURE_ABORTED)
        waitFor<Status> { it.phase == WirePhase.FAILED }
        flush()
        greetAnotherPhone()
    }

    @Test fun unAltroTelefonoNonRiceveLaConfermaDelPrimo() = scenario { original ->
        val session = committed(original)
        session.seal()
        result(session, -1, confirm = true)
        waitFor<Status> { it.phase == WirePhase.AWAITING_CONFIRMATION }
        flush()
        greetAnotherPhone()
    }

    private suspend fun greetAnotherPhone() {
        val sent = mutableListOf<String>()
        val next = WatchStore(app, scope, object : PhoneLink {
            override fun nearby(node: String) = node == "nuovo"
            override fun catalog(node: String, path: String): ByteArray? = null
            override fun send(node: String, path: String, bytes: ByteArray) { synchronized(sent) { sent += path } }
        }, trust)
        next.start()
        next.send(hello, "nuovo")
        withTimeout(5_000) { while (synchronized(sent) { Endpoint.INVENTORY.path !in sent }) delay(5) }
        next.flush()
        assertTrue(synchronized(sent) { Endpoint.STATUS.path !in sent })
    }

    @Test fun unaInstallazioneRiuscitaNonSiAnnunciaDiNuovo() = scenario { original ->
        val session = committed(original)
        shadowOf(app.packageManager).installPackage(watchPackageInfo(entry.packageName, 2, signature))
        result(session, 0)
        waitFor<Status> { it.phase == WirePhase.INSTALLED }
        flush()
        // flush aspetta l'invio. Che sia partito lo si annota subito dopo, sulla stessa coda di questa prova.
        yield()
        synchronized(link.messages) { link.messages.clear() }
        // L'utente la toglie e la chiede di nuovo: un «installata» vecchio chiuderebbe l'invio nuovo.
        shadowOf(app.packageManager).removePackage(entry.packageName)
        send(hello)
        waitFor<Inventory>()
        flush()
        assertTrue(statuses().isEmpty())
    }

    @Test fun unAnnullamentoRiceveSempreUnaRisposta() = scenario { original ->
        send(Cancel(original.watchInstallId, original.operationId))
        assertEquals(WirePhase.CANCELLED, waitFor<Status>().phase)
        assertEquals("un ID sconosciuto non è un avviso per l'utente", emptyMap<String, Reason?>(), state.value.notices)
        flush()
        synchronized(link.messages) { link.messages.clear() }
        // L'offerta superata dal suo annullamento non occupa l'orologio.
        send(original)
        assertEquals(WirePhase.CANCELLED, waitFor<Status>().phase)
        assertNull(state.value.transfer)

        val session = committed(original.copy(operationId = WearIds.newOperationId()))
        shadowOf(app.packageManager).installPackage(watchPackageInfo(entry.packageName, 2, signature))
        result(session, 0)
        waitFor<Status> { it.phase == WirePhase.INSTALLED }
        flush()
        synchronized(link.messages) { link.messages.clear() }
        send(Cancel(original.watchInstallId, session.offer.operationId))
        assertEquals(WirePhase.INSTALLED, waitFor<Status>().phase)
    }

    @Test fun ilDoppioToccoNonDiventaUnAvviso() = scenario {
        link.checkNearby = { Thread.sleep(150) }
        coroutineScope {
            launch { request(entry) }
            launch { request(entry) }
        }
        assertNotNull(state.value.request)
        assertEquals(emptyMap<String, Reason?>(), state.value.notices)
    }

    @Test fun unaOffertaRipetutaRiceveLoStatoNoto() = scenario { offer ->
        send(offer)
        flush()
        synchronized(link.messages) { link.messages.clear() }
        send(offer.copy(expiresAtEpochMs = offer.expiresAtEpochMs + 30_000))
        assertEquals(WirePhase.ACCEPT, waitFor<Status>().phase)
        assertEquals(offer, state.value.transfer?.offer)
        send(Cancel(offer.watchInstallId, offer.operationId))
        flush()
        synchronized(link.messages) { link.messages.clear() }
        send(offer)
        assertEquals(WirePhase.CANCELLED, waitFor<Status>().phase)
        assertNull(state.value.transfer)
    }

    @Test fun dopoIlRiavvioIlCanaleDoppioNonChiudeQuelloVero() = scenario { offer ->
        send(offer)
        val path = WearPaths.apk(offer.operationId)
        channel(phone, path, { it.writeBytes(byteArrayOf(1)) }, {}, key = "primo")
        val next = store()
        next.start()
        var duplicate = false
        next.channel(phone, path, { error("doppio") }, { duplicate = true }, key = "secondo")
        assertTrue(duplicate)
        repeat(2) { next.inputClosed(phone, path, false, "secondo") }
        assertEquals(WirePhase.RECEIVING, next.state.value.transfer?.status?.phase)
        next.inputClosed(phone, path, false, "primo")
        assertNull(next.state.value.transfer)
    }

    @Test fun laCopiaVerificataNonRestaDuranteLaConferma() = scenario { original ->
        val session = committed(original)
        result(session, -1, confirm = true)
        assertEquals(Phase.CONFIRM, state.value.sessions.single().phase)
        assertTrue(app.noBackupFilesDir.listFiles().orEmpty().none { it.extension == "apk" })
    }

    @Test fun seIlLavoroNonParteIlMotivoRestaNelLog() = scenario { original ->
        val offer = original.complete()
        send(offer)
        receive(offer)
        shadowOf(app.getSystemService(android.app.job.JobScheduler::class.java)).failOnJob(1)
        org.robolectric.shadows.ShadowLog.clear()
        inputClosed(phone, WearPaths.apk(offer.operationId), true)
        assertEquals(Reason.INSTALLER, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
        assertTrue(org.robolectric.shadows.ShadowLog.getLogsForTag("PampaStore").isNotEmpty())
    }

    @Test @Config(sdk = [33, 34, 35, 36]) fun ilLavoroEAmmessoDaTutteLeVersioni() {
        val scheduler = checkNotNull(app.getSystemService(android.app.job.JobScheduler::class.java))
        assertTrue(scheduleInstall(app, "uno"))
        assertTrue(scheduler.allPendingJobs.single().isExpedited)
        scheduler.cancelAll()
        shadowOf(scheduler).failExpeditedJob(true)
        assertTrue(scheduleInstall(app, "due"))
        assertTrue(scheduleInstall(app, "tre"))
        val job = scheduler.allPendingJobs.single()
        assertFalse(job.isExpedited)
        assertTrue(job.isPersisted)
        assertEquals("tre", job.extras.getString("operationId"))
    }

    @Test fun dueAvviiInsiemeInstallanoUnaVoltaSola() = scenario { original ->
        val offer = original.complete()
        send(offer)
        receive(offer)
        inputClosed(phone, WearPaths.apk(offer.operationId), true)
        coroutineScope { repeat(2) { launch { runInstall(offer.operationId) } } }
        assertEquals(Phase.COMMITTED, state.value.sessions.single().phase)
        assertEquals(1, app.packageManager.packageInstaller.mySessions.size)
        assertTrue(statuses().none { it.phase == WirePhase.FAILED })
    }

    @Test fun unParzialeVecchioNonSiMescola() = scenario { original ->
        val offer = original.complete()
        send(offer)
        offer.partial().writeBytes(ByteArray(offer.sizeBytes.toInt() - 1))
        channel(phone, WearPaths.apk(offer.operationId), { assertFalse(it.exists()); source.copyTo(it) }, {})
        assertEquals(WirePhase.RECEIVING, state.value.transfer?.status?.phase)
    }

    @Test fun conLOrologioTornatoIndietroIlLimiteRestaTrentaMinuti() = scenario { original ->
        val offer = original.complete()
        val start = System.currentTimeMillis()
        this@WatchStoreTest.now = start
        send(offer)
        receive(offer)
        inputClosed(phone, WearPaths.apk(offer.operationId), true)
        this@WatchStoreTest.now = start - 3_600_000
        sleep(31 * 60)
        refresh()
        assertNull(state.value.transfer)
    }

    @Test fun gliAutomaticiSpentiDuranteLaScritturaFermanoIlCommit() = scenario { original ->
        val offer = original.complete().copy(manual = false)
        shadowOf(app.packageManager).installPackage(watchPackageInfo(entry.packageName, 1, signature))
        automatic(true)
        send(offer)
        receive(offer)
        inputClosed(phone, WearPaths.apk(offer.operationId), true)
        runInstall(offer.operationId) { automatic(false) }
        assertEquals(Reason.AUTO_UPDATE_OFF, state.value.sessions.single().reason)
        assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
    }

    @Test fun laCapabilityDichiarataCoincideConIlProtocollo() {
        assertEquals(listOf(WearPaths.CAPABILITY), app.resources.getStringArray(R.array.android_wear_capabilities).toList())
    }

    @Test fun catalogoPersistenteRichiestaRispostaEAnnullamento() = runBlocking(scope.coroutineContext.minusKey(Job)) {
        try {
            ready()
            val first = store()
            first.start()
            first.send(hello)
            val id = waitFor<Hello>().watchInstallId
            assertEquals(id, waitFor<Inventory>().watchInstallId)
            first.data(phone, Endpoint.CATALOG.path, checkNotNull(WearCodec.encode(catalog)))
            val second = store()
            second.start()
            assertEquals(catalog, second.state.value.catalog)
            second.request(entry)
            val request = waitFor<InstallRequest>()
            assertEquals("rev", request.catalogRevision)
            val offer = Offer(id, request.operationId, entry.packageName, 2, "f".repeat(64), 123,
                System.currentTimeMillis() + 60_000, manual = true, catalogRevision = "rev")
            second.send(offer, "estraneo")
            second.send(offer)
            second.send(offer)
            assertEquals(WirePhase.ACCEPT, waitFor<Status>().phase)
            second.send(Cancel(id, request.operationId), "estraneo")
            assertEquals(offer, second.state.value.transfer?.offer)
            second.cancel(request.operationId)
            assertEquals(request.operationId, waitFor<Cancel>().operationId)
            waitFor<Status> { it.phase == WirePhase.CANCELLED }
            second.send(offer)
            assertNull(second.state.value.transfer)
            second.flush()
            assertEquals(WirePhase.CANCELLED, synchronized(link.messages) { link.messages.filterIsInstance<Status>().last() }.phase)
        } finally {
            scope.cancel()
        }
    }

    @Test fun ilPolsoLeggeSoloIlProprioCatalogo() = runBlocking(scope.coroutineContext.minusKey(Job)) {
        try {
            ready()
            val store = store()
            store.start()
            store.send(hello)
            val shared = Endpoint.CATALOG.path
            val mine = WearPaths.catalog(waitFor<Hello>().watchInstallId)
            val other = WearPaths.catalog(WearIds.newOperationId())
            assertEquals(listOf(mine), link.reads)
            link.catalogs += mapOf(shared to catalog.copy(revision = "comune"),
                other to catalog.copy(revision = "altrui"), mine to catalog)
            store.catalogChanged(phone, shared)
            store.catalogChanged(phone, other)
            store.catalogChanged("estraneo", mine)
            assertNull(store.state.value.catalog)
            store.catalogChanged(phone, mine)
            assertEquals(catalog, store.state.value.catalog)
            assertEquals(listOf(mine, mine), link.reads)
        } finally {
            scope.cancel()
        }
    }

    @Test fun senzaPermessoRifiutaPrimaDelCanale() = runBlocking(scope.coroutineContext.minusKey(Job)) {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        try {
            val store = store()
            store.start()
            store.send(hello)
            val id = waitFor<Hello>().watchInstallId
            store.send(Offer(id, WearIds.newOperationId(), entry.packageName, 2, "f".repeat(64), 123,
                System.currentTimeMillis() + 60_000, manual = true))
            val declined = waitFor<Status>()
            assertEquals(WirePhase.DECLINE, declined.phase)
            assertEquals(Reason.PERMISSION, declined.reason)
        } finally {
            scope.cancel()
        }
    }

    @Test fun ilCanaleCortoNonRestaSulDiscoEIlRiavvioNonRiaccettaLaStessaOfferta() = runBlocking(scope.coroutineContext.minusKey(Job)) {
        try {
            ready()
            val store = store()
            store.start()
            store.send(hello)
            val offer = Offer(waitFor<Hello>().watchInstallId, WearIds.newOperationId(), entry.packageName,
                2, "f".repeat(64), 123, System.currentTimeMillis() + 60_000, manual = true)
            store.send(offer)
            waitFor<Status> { it.phase == WirePhase.ACCEPT }
            val path = WearPaths.apk(offer.operationId)
            var closed = false
            store.channel("estraneo", path, { error("lettura dal nodo estraneo") }, { closed = true })
            assertTrue(closed)
            store.channel(phone, path, { it.writeBytes(ByteArray(9)) }, {})
            store.inputClosed(phone, path, true)
            assertEquals(Reason.NETWORK, waitFor<Status> { it.phase == WirePhase.FAILED }.reason)
            assertFalse(app.noBackupFilesDir.listFiles().orEmpty().any { it.name.endsWith("-part.apk") })
            val next = store()
            next.start()
            next.send(offer)
            assertNull(next.state.value.transfer)
        } finally {
            scope.cancel()
        }
    }

    @Test fun ilTelefonoPuoAnnullareAncheSeLaLetturaNonRitorna() = runBlocking(scope.coroutineContext.minusKey(Job)) {
        try {
            ready()
            val store = store()
            store.start()
            store.send(hello)
            val offer = Offer(waitFor<Hello>().watchInstallId, WearIds.newOperationId(), entry.packageName,
                2, "f".repeat(64), 123, System.currentTimeMillis() + 60_000, manual = true)
            store.send(offer)
            val closed = java.util.concurrent.CountDownLatch(1)
            store.channel(phone, WearPaths.apk(offer.operationId), { it.writeBytes(ByteArray(2)) }, { closed.countDown() })
            waitFor<Status> { it.phase == WirePhase.RECEIVING }
            store.send(Cancel(offer.watchInstallId, offer.operationId))
            waitFor<Status> { it.phase == WirePhase.CANCELLED }
            assertTrue(closed.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertNull(store.state.value.transfer)
        } finally {
            scope.cancel()
        }
    }

    @Test fun dalCanaleAlleNovitaSenzaPermessoNotifiche() = runBlocking(scope.coroutineContext.minusKey(Job)) {
        try {
            ready()
            shadowOf(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
            val watch = store()
            watch.start()
            watch.send(hello)
            val id = waitFor<Hello>().watchInstallId
            val file = source
            val offer = Offer(id, WearIds.newOperationId(), entry.packageName, 2, file.digest(), file.length(),
                System.currentTimeMillis() + 60_000, manual = true, notes = "Pioggia e vento")
            val partial = offer.partial()
            val pm = shadowOf(app.packageManager)
            watch.send(offer)
            waitFor<Status> { it.phase == WirePhase.ACCEPT }
            watch.receive(offer)
            watch.inputClosed(phone, WearPaths.apk(offer.operationId), true)
            watch.runInstall(offer.operationId)
            waitFor<Status> { it.phase == WirePhase.INSTALLING }
            withTimeout(5_000) { watch.state.first { it.sessions.singleOrNull()?.phase == Phase.COMMITTED } }
            val session = watch.state.value.sessions.single()
            assertEquals(Phase.COMMITTED, session.phase)
            assertFalse(partial.exists())
            assertFalse(app.noBackupFilesDir.listFiles().orEmpty().any { it.extension == "apk" })
            watch.installer.onResult(session.sessionId, Intent().putExtra(PackageInstaller.EXTRA_STATUS, -1)
                .putExtra(Intent.EXTRA_INTENT, Intent(CONFIRM_ACTION)))
            waitFor<Status> { it.phase == WirePhase.AWAITING_CONFIRMATION }
            assertEquals(Phase.CONFIRM, watch.state.value.sessions.single().phase)
            pm.installPackage(watchPackageInfo(entry.packageName, 2, signature))
            watch.installer.onResult(session.sessionId, Intent().putExtra(PackageInstaller.EXTRA_STATUS, 0))
            assertEquals(offer.operationId, waitFor<Status> { it.phase == WirePhase.INSTALLED }.operationId)
            waitFor<Inventory> { inventory -> inventory.apps.any { it.packageName == entry.packageName } }
            val next = WatchStore(app, scope, link, trust)
            next.start()
            assertEquals(offer.notes, next.state.value.news.single().notes)
            assertFalse(app.noBackupFilesDir.listFiles().orEmpty().any { it.extension == "apk" })
        } finally {
            scope.cancel()
        }
    }
}
