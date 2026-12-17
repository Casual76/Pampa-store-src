package com.pampa.store.wear

import android.app.Application
import android.content.Intent
import android.content.pm.*
import android.content.pm.PackageInstaller.SessionParams
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.wear.protocol.Offer
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.WatchTrust
import com.pampa.store.wear.protocol.WearIds
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowPackageInstaller
import org.robolectric.util.ReflectionHelpers

// Robolectric 4.17 copia packageSource ma perde questi due campi di SessionParams.
@Implements(PackageInstaller::class)
class SessionFlagsShadow : ShadowPackageInstaller() {
    @Implementation
    override fun createSession(params: SessionParams): Int {
        val id = super.createSession(params)
        val info = requireNotNull(getSessionInfo(id))
        for (field in listOf("requireUserAction", "installFlags")) {
            ReflectionHelpers.setField(info, field, ReflectionHelpers.getField<Int>(params, field))
        }
        return id
    }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class SigningShadow : org.robolectric.shadows.ShadowApplicationPackageManager() {
    @Implementation
    fun hasSigningCertificate(name: String, digest: ByteArray, type: Int): Boolean {
        val installed = getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
        val current = installed?.signingInfo?.apkContentsSigners?.singleOrNull() ?: return false
        return type == PackageManager.CERT_INPUT_SHA256 &&
            java.security.MessageDigest.getInstance("SHA-256").digest(current.toByteArray()).contentEquals(digest)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [SessionFlagsShadow::class])
class InstallComponentsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.packageManager.packageInstaller
    private val a = "dev.pampa.fluidweather.debug"
    private val b = "dev.pampa.pampai.debug"
    private val key = Signature(byteArrayOf(1))
    private val trust = WatchTrust.testing(setOf(".debug"), listOf(a, b, "com.pampa.store.debug")
        .associateWith { setOf(key.sha256()) })
    private val events = mutableListOf<InstallSession>()
    private fun installer() = WearPackageInstaller(app, trust, events::add)
    private val phone = "telefono"
    private val watch = WearIds.newOperationId()

    private fun info(name: String, code: Long, signature: Signature = key) = watchPackageInfo(name, code, signature)

    private fun apk(name: String = a, expires: Long = System.currentTimeMillis() + 60_000): VerifiedApk {
        val file = File(app.cacheDir, "$name.apk")
        file.writeWatchApk()
        shadowOf(app.packageManager).apply {
            setCanRequestPackageInstalls(true)
            setPackageArchiveInfo(file.absolutePath, info(name, 2))
        }
        val offer = Offer(watch, WearIds.newOperationId(), name, 2, file.digest(), file.length(),
            expires, manual = true)
        return VerifiedApk.verify(app, file, offer, trust)
    }

    private fun result(status: Int) = Intent().putExtra(PackageInstaller.EXTRA_STATUS, status)
    /** Come lo costruisce Android: azione, pacchetto dell'installatore di sistema e numero della sessione. */
    private fun pending(id: Int = 0) = result(-1).putExtra(Intent.EXTRA_INTENT, Intent(CONFIRM_ACTION)
        .setPackage("com.google.android.packageinstaller").putExtra(PackageInstaller.EXTRA_SESSION_ID, id))
    private fun WearPackageInstaller.confirmation(name: String = a) = sessions.getValue(name).confirmationIntent(app)
    private fun seal(id: Int) = ReflectionHelpers.setField(requireNotNull(manager.getSessionInfo(id)), "sealed", true)

    @Test fun ilCommitHaUnDestinatarioEsplicitoMutabileLegatoAllaSessione() {
        val token = InstallResultReceiver.callback(app, 42)
        val intent = shadowOf(token).savedIntent
        assertTrue(token.isBroadcast)
        assertFalse(token.isImmutable)
        assertEquals(InstallResultReceiver::class.java.name, intent.component?.className)
        assertEquals(42, InstallResultReceiver.sessionId(intent))
        intent.putExtra(PackageInstaller.EXTRA_SESSION_ID, 38)
        assertNull(InstallResultReceiver.sessionId(intent))
    }

    @Test @Config(sdk = [33, 34, 35, 36])
    fun confermaDaUnGestoSoloSulTokenGiusto() = runBlocking {
        val store = installer()
        store.install(apk(), phone)
        val session = events.last()
        assertEquals(Phase.COMMITTED, session.phase)
        val id = session.sessionId
        val params = requireNotNull(manager.getSessionInfo(id))
        assertEquals(PackageInstaller.PACKAGE_SOURCE_STORE, params.packageSource)
        assertNotEquals(SessionParams.USER_ACTION_NOT_REQUIRED, params.requireUserAction)
        if (android.os.Build.VERSION.SDK_INT >= 34) assertTrue(params.isRequestUpdateOwnership)
        store.onResult(id + 1, pending(id + 1))
        assertEquals(Phase.COMMITTED, store.sessions.getValue(a).phase)
        assertNull(store.confirmation())
        store.onResult(id, pending(id))
        assertEquals(Phase.CONFIRM, events.last().phase)
        assertNull(shadowOf(app).nextStartedActivity)
        val confirmation = checkNotNull(store.confirmation())
        assertEquals(CONFIRM_ACTION, confirmation.action)
        assertEquals("com.google.android.packageinstaller", confirmation.`package`)
        assertEquals(id, confirmation.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))
        store.onResult(id, result(3))
        assertEquals(Phase.ABORTED, events.last().phase)
    }

    /** Il caso visto sull'orologio vero: il processo muore fra la richiesta e il tocco. */
    @Test fun laConfermaSopravviveAllaMorteDelProcesso() = runBlocking {
        val store = installer()
        store.install(apk(), phone)
        val id = events.last().sessionId
        seal(id)
        store.onResult(id, pending(id))
        val recovered = installer()
        recovered.reconcile()
        assertEquals(Phase.CONFIRM, recovered.sessions.getValue(a).phase)
        assertEquals(id, recovered.confirmation()?.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))
        assertNotNull(manager.getSessionInfo(id))
    }

    @Test fun unaConfermaAlterataNelRegistroNonSiApre() = runBlocking {
        val store = installer()
        store.install(apk(), phone)
        store.onResult(events.last().sessionId, pending(events.last().sessionId))
        val session = store.sessions.getValue(a)
        for (other in listOf(Intent("altro"), Intent(app, MainActivity::class.java).setAction(CONFIRM_ACTION),
            Intent(CONFIRM_ACTION).setPackage(app.packageName))) {
            assertNull(session.copy(confirmation = other.toUri(Intent.URI_INTENT_SCHEME)).confirmationIntent(app))
        }
        assertNull(session.copy(confirmation = null).confirmationIntent(app))
    }

    @Test fun dueAppAnnullamentoPerOperazioneECallbackTardivo() = runBlocking {
        val store = installer()
        store.install(apk(), phone)
        val first = events.last()
        store.onResult(first.sessionId, pending(first.sessionId))
        store.install(apk(b), phone)
        val second = events.last()
        assertEquals(Phase.COMMITTED, second.phase)
        store.cancel(second.offer.operationId)
        assertEquals(Phase.ABORTED, events.last().phase)
        assertNotNull(store.confirmation())
        store.onResult(second.sessionId, pending())
        assertEquals(Phase.ABORTED, events.last().phase)
        store.cancel(first.offer.operationId)
        assertEquals(Phase.ABORTED, store.sessions.getValue(a).phase)
        assertTrue(manager.mySessions.isEmpty())
    }

    @Test fun copiaMutataNonArrivaAlCommit() = runBlocking {
        val verified = apk()
        verified.file.writeBytes(ByteArray(verified.file.length().toInt()))
        installer().install(verified, phone)
        assertEquals(Reason.SHA256, events.last().reason)
        assertTrue(manager.mySessions.isEmpty())
    }

    @Test fun registroDellaSessioneNonScrivibileRifiutaPrimaDelCommit() {
        val verified = apk()
        assertTrue(File(app.noBackupFilesDir, "session-$a.json.new").mkdir())
        val error = assertThrows(Rejected::class.java) { runBlocking { installer().install(verified, phone) } }
        assertEquals(Reason.SPACE, error.reason)
        assertTrue(manager.mySessions.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test fun successoSenzaFirmaOVersioneCorrettaNonBasta() = runBlocking {
        for (installed in listOf(info(a, 2, Signature(byteArrayOf(7))), info(a, 3))) {
            shadowOf(app.packageManager).removePackage(a)
            val store = installer()
            store.install(apk(), phone)
            val session = events.last()
            shadowOf(app.packageManager).installPackage(installed)
            store.onResult(session.sessionId, result(0))
            assertEquals(Phase.FAILED, events.last().phase)
        }
    }

    @Test fun laScadenzaNonInterrompeUnApkGiaVerificato() = runBlocking {
        installer().install(apk(expires = 1), phone)
        assertEquals(Phase.COMMITTED, events.last().phase)
    }

    @Test fun unaFirmaInstallataEstraneaNonCompareNellaStoriaDelNuovoApk() {
        val verified = apk()
        shadowOf(app.packageManager).installPackage(info(a, 1, Signature(byteArrayOf(8))))
        val error = assertThrows(Rejected::class.java) { runBlocking { installer().install(verified, phone) } }
        assertEquals(Reason.SIGNERS, error.reason)
        assertTrue(manager.mySessions.isEmpty())
    }

    @Test @Config(shadows = [SigningShadow::class])
    fun laRotazioneRichiedeIlCertificatoInstallatoNellaStoriaDelFirmatarioAmmesso() = runBlocking {
        val initial = apk()
        val previous = Signature(byteArrayOf(8))
        val rotated = info(a, 2)
        shadowOf(requireNotNull(rotated.signingInfo)).setPastSigningCertificates(arrayOf(previous, key))
        shadowOf(app.packageManager).apply {
            installPackage(info(a, 1, previous))
            setPackageArchiveInfo(initial.file.path, rotated)
        }
        val update = VerifiedApk.verify(app, initial.file, initial.offer, trust)
        assertTrue(previous.sha256() in update.lineage)
        installer().install(update, phone)
        assertEquals(Phase.COMMITTED, events.last().phase)
    }

    @Test fun ricontrollaLaDestinazioneFraScritturaECommit() = runBlocking {
        val store = WearPackageInstaller(app, trust) {
            events += it
            if (it.phase == Phase.WRITING) shadowOf(app.packageManager).installPackage(info(a, 3))
        }
        store.install(apk(), phone)
        assertEquals(listOf(Phase.WRITING, Phase.FAILED), events.map { it.phase })
        assertEquals(Reason.DOWNGRADE, events.last().reason)
        assertTrue(manager.mySessions.isEmpty())
    }

    @Test fun unSaltoIndietroNonBloccaGliAggiornamentiSilenziosi() = runBlocking {
        val pm = shadowOf(app.packageManager)
        pm.installPackage(info(a, 1))
        pm.setInstallSourceInfo(a, app.packageName, null, null, app.packageName, null, PackageInstaller.PACKAGE_SOURCE_STORE)
        val store = installer()
        store.install(apk(), phone)
        store.cancel(events.last().offer.operationId)
        val future = events.last().copy(lastSilent = System.currentTimeMillis() + 86_400_000)
        File(app.noBackupFilesDir, "session-$a.json").writeText(diskJson.encodeToString(InstallSession.serializer(), future))
        installer().install(apk(), phone)
        val params = requireNotNull(manager.getSessionInfo(events.last().sessionId))
        assertEquals(SessionParams.USER_ACTION_NOT_REQUIRED, params.requireUserAction)
        assertTrue(events.last().lastSilent <= System.currentTimeMillis())
    }

    @Test fun registraFlagEdEsitoSenzaCopiareGliExtraPrivati() = runBlocking {
        val store = installer()
        store.install(apk(), phone)
        val id = events.last().sessionId
        store.onResult(id, result(4).putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "INSTALL_FAILED_INVALID_APK")
            .putExtra("altro", "dato riservato"))
        val log = ShadowLog.getLogsForTag("PampaStore").joinToString { it.msg }
        for (field in listOf("id=$id", "FIRST", "requireUserAction=", "ownership=", "status=4", "INSTALL_FAILED_INVALID_APK")) {
            assertTrue(field, log.contains(field))
        }
        assertFalse(log.contains("dato riservato"))
    }

    @Test fun ilManifestMancanteOSplitObbligatoriBloccanoLaVerifica() {
        val verified = apk()
        val info = info(a, 2)
        requireNotNull(info.applicationInfo).metaData!!.putBoolean("com.android.vending.splits.required", true)
        shadowOf(app.packageManager).setPackageArchiveInfo(verified.file.path, info)
        fun checkRejected() {
            val offer = verified.offer.copy(sizeBytes = verified.file.length(), sha256 = verified.file.digest())
            assertEquals(Reason.PACKAGE, assertThrows(Rejected::class.java) {
                VerifiedApk.verify(app, verified.file, offer, trust)
            }.reason)
        }
        checkRejected()
        shadowOf(app.packageManager).setPackageArchiveInfo(verified.file.path, info(a, 2))
        ZipOutputStream(verified.file.outputStream()).use { it.putNextEntry(ZipEntry("classes.dex")) }
        checkRejected()
    }

    @Test fun fermareIlJobDuranteWritingPermetteUnaNuovaSessione() = runBlocking {
        val verified = apk()
        val interrupted = kotlinx.coroutines.Job()
        val store = WearPackageInstaller(app, trust) {
            events += it
            if (it.phase == Phase.WRITING) interrupted.cancel()
        }
        try {
            kotlinx.coroutines.withContext(interrupted) { store.install(verified, phone) }
            fail("Il job era stato fermato")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertTrue(manager.mySessions.isEmpty())
            assertTrue(verified.file.exists())
        }
        assertEquals(listOf(Phase.WRITING), events.map { it.phase })
        installer().install(verified, phone)
        assertEquals(Phase.COMMITTED, events.last().phase)
    }

    @Test fun nonSostituisceUnaVersioneSuperiore() {
        val verified = apk()
        shadowOf(app.packageManager).installPackage(info(a, 3))
        val error = assertThrows(Rejected::class.java) { runBlocking { installer().install(verified, phone) } }
        assertEquals(Reason.DOWNGRADE, error.reason)
        assertTrue(manager.mySessions.isEmpty())
    }

    @Test fun registroDanneggiatoEOrfaneNonPerdonoLeAltreApp() = runBlocking {
        val store = installer()
        store.install(apk(), phone)
        val id = events.last().sessionId
        manager.abandonSession(id)
        val orphan = manager.createSession(SessionParams(SessionParams.MODE_FULL_INSTALL))
        File(app.noBackupFilesDir, "session-$b.json").writeText("{")
        val recovered = installer()
        recovered.reconcile()
        assertNull(manager.getSessionInfo(orphan))
        assertEquals(Phase.INTERRUPTED, recovered.sessions.getValue(a).phase)
    }

    @Test fun dopoAutoaggiornamentoContaLaVersioneOsservata() = runBlocking {
        val self = "com.pampa.store.debug"
        shadowOf(app.packageManager).installPackage(info(self, 1))
        installer().install(apk(self), phone)
        val session = events.last()
        assertEquals(Phase.COMMITTED, session.phase)
        shadowOf(app.packageManager).installPackage(info(self, 2))
        installer().reconcile()
        assertEquals(session.offer.operationId, events.last().offer.operationId)
        assertEquals(Phase.INSTALLED, events.last().phase)
    }

    @Test fun rifiutaIntentMancanteOEstraneo() = runBlocking {
        for (intent in listOf(result(-1), result(-1).putExtra(Intent.EXTRA_INTENT, Intent("altro")),
            result(-1).putExtra(Intent.EXTRA_INTENT, Intent(app, MainActivity::class.java).setAction(CONFIRM_ACTION)))) {
            val store = installer()
            store.install(apk(), phone)
            store.onResult(events.last().sessionId, intent)
            assertEquals(Phase.FAILED, events.last().phase)
        }
    }

    @Test fun dopoIlRiavvioRiusaLaStessaSessioneEAttendeUnaNuovaConferma() = runBlocking {
        val store = installer()
        store.install(apk(), phone)
        val session = events.last()
        val path = File(app.noBackupFilesDir, "session-$a.json")
        seal(session.sessionId)
        val old = session.copy(bootCount = 0, bootEpoch = 0, phase = Phase.CONFIRM,
            confirmation = Intent(CONFIRM_ACTION).toUri(Intent.URI_INTENT_SCHEME))
        android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 1)
        path.writeText(diskJson.encodeToString(InstallSession.serializer(), old))
        val recovered = installer()
        recovered.reconcile()
        assertEquals(Phase.RESUMABLE, events.last().phase)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        recovered.resume(session.sessionId)
        assertEquals(Phase.RESUMABLE, recovered.sessions.getValue(a).phase)
        assertNotNull(manager.getSessionInfo(session.sessionId))
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        recovered.resume(session.sessionId)
        assertEquals(Phase.COMMITTED, events.last().phase)
        assertEquals(1, events.last().bootCount)
        assertNull(recovered.confirmation())
        recovered.onResult(session.sessionId, pending())
        assertEquals(Phase.CONFIRM, events.last().phase)
        assertEquals(session.sessionId, events.last().sessionId)
    }

    @Test fun confermaScadutaRilasciaTokenESessione() = runBlocking {
        val original = installer()
        original.install(apk(), phone)
        val id = events.last().sessionId
        original.onResult(id, pending())
        val expired = events.last().copy(expires = 1)
        File(app.noBackupFilesDir, "session-$a.json").writeText(
            diskJson.encodeToString(InstallSession.serializer(), expired))
        installer().reconcile()
        assertEquals(Reason.EXPIRED, events.last().reason)
        assertNull(manager.getSessionInfo(id))
    }

    @Test fun lAggiornamentoDiUnAppDiAltriMantieneIDatiEChiedeConferma() = runBlocking {
        shadowOf(app.packageManager).installPackage(info(a, 1))
        val store = installer()
        store.install(apk(), phone)
        assertEquals(InstallKind.ADOPTION, events.last().kind)
        val params = requireNotNull(manager.getSessionInfo(events.last().sessionId))
        assertEquals(SessionParams.USER_ACTION_REQUIRED, params.requireUserAction)
        assertFalse(params.isRequestUpdateOwnership)
        assertEquals(0L, events.last().lastSilent)
        store.onResult(events.last().sessionId, pending())
        assertEquals(Phase.CONFIRM, events.last().phase)
    }

    @Test fun dopoTentativoSilenziosoLaConfermaNonEUnErrore() = runBlocking {
        shadowOf(app.packageManager).installPackage(info(a, 1))
        shadowOf(app.packageManager).setInstallSourceInfo(a, app.packageName, null, null, app.packageName,
            null, PackageInstaller.PACKAGE_SOURCE_STORE)
        val store = installer()
        store.install(apk(), phone)
        assertEquals(InstallKind.UPDATE, events.last().kind)
        val params = requireNotNull(manager.getSessionInfo(events.last().sessionId))
        assertEquals(SessionParams.USER_ACTION_NOT_REQUIRED, params.requireUserAction)
        assertFalse(params.isRequestUpdateOwnership)
        val whenSilent = events.last().lastSilent
        assertTrue(whenSilent > 0)
        store.onResult(events.last().sessionId, pending())
        assertEquals(Phase.CONFIRM, events.last().phase)
        store.cancel(events.last().offer.operationId)
        store.install(apk(), phone)
        assertEquals(whenSilent, events.last().lastSilent)
    }

    @Test fun ilSuccessoVerificatoPrevaleSuUnAnnullamentoDuranteIlCommit() = runBlocking {
        val store = installer()
        store.install(apk(), phone)
        val session = events.last()
        store.cancel(session.offer.operationId)
        shadowOf(app.packageManager).installPackage(info(a, 2))
        store.onResult(session.sessionId, result(0))
        assertEquals(Phase.INSTALLED, events.last().phase)
        assertEquals(com.pampa.store.wear.protocol.Phase.INSTALLED, events.last().status().phase)
    }

    @Test fun esitoVerificatoPrevaleAncheDopoUnErrore() = runBlocking {
        val store = installer()
        store.install(apk(), phone)
        val session = events.last()
        store.onResult(session.sessionId, result(PackageInstaller.STATUS_FAILURE))
        assertEquals(Phase.FAILED, events.last().phase)
        store.onResult(session.sessionId, result(PackageInstaller.STATUS_SUCCESS))
        assertEquals(Phase.FAILED, events.last().phase)
        shadowOf(app.packageManager).installPackage(info(a, 2))
        store.onResult(session.sessionId, result(PackageInstaller.STATUS_SUCCESS))
        assertEquals(Phase.INSTALLED, events.last().phase)
    }

    @Test fun ilCertificatoCorrenteDeveEssereAmmessoAncheConUnAntenatoValido() {
        val verified = apk()
        val rotated = info(a, 2, Signature(byteArrayOf(7)))
        shadowOf(requireNotNull(rotated.signingInfo)).setPastSigningCertificates(arrayOf(key))
        shadowOf(app.packageManager).setPackageArchiveInfo(verified.file.path, rotated)
        val error = assertThrows(Rejected::class.java) {
            VerifiedApk.verify(app, verified.file, verified.offer, trust)
        }
        assertEquals(Reason.SIGNERS, error.reason)
    }

    @Test fun nonBastaUnArchivioConFeatureFacoltativaONomeSplit() {
        val verified = apk()
        val optional = info(a, 2).apply { reqFeatures!![0].flags = 0 }
        val split = info(a, 2).apply { splitNames = arrayOf("config.it") }
        val installer = info(a, 2).apply {
            requestedPermissions = arrayOf(android.Manifest.permission.REQUEST_INSTALL_PACKAGES)
        }
        for ((archive, reason) in listOf(optional to Reason.NOT_WEAR, split to Reason.PACKAGE, installer to Reason.POLICY)) {
            shadowOf(app.packageManager).setPackageArchiveInfo(verified.file.path, archive)
            val error = assertThrows(Rejected::class.java) {
                VerifiedApk.verify(app, verified.file, verified.offer, trust)
            }
            assertEquals(reason, error.reason)
        }
    }
}

internal fun watchPackageInfo(name: String, code: Long, signature: Signature) = PackageInfo().apply {
    packageName = name
    longVersionCode = code
    versionName = "v$code"
    signingInfo = SigningInfo().also { shadowOf(it).setSignatures(arrayOf(signature)) }
    reqFeatures = arrayOf(FeatureInfo().apply {
        this.name = PackageManager.FEATURE_WATCH
        flags = FeatureInfo.FLAG_REQUIRED
    })
    applicationInfo = ApplicationInfo().apply {
        packageName = name
        minSdkVersion = 33
        targetSdkVersion = 36
        metaData = Bundle().apply { putBoolean("com.pampa.store.WEAR_APK", true) }
    }
}

// Il parser di Android vuole XML binario. Usiamo il manifest compilato da AGP per questi test.
internal fun File.writeWatchApk() {
    val config = java.util.Properties()
    requireNotNull(InstallComponentsTest::class.java.getResourceAsStream("/com/android/tools/test_config.properties"))
        .use(config::load)
    java.util.zip.ZipFile(config.getProperty("android_resource_apk")).use { archive ->
        ZipOutputStream(outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            archive.getInputStream(archive.getEntry("AndroidManifest.xml")).use { it.copyTo(zip) }
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write(1)
        }
    }
}
