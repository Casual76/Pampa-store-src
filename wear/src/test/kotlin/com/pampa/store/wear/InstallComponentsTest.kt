package com.pampa.store.wear

import android.app.ActivityOptions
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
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

    private fun apk(name: String = a): VerifiedApk {
        val file = File(app.cacheDir, "$name.apk")
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("classes.dex"))
            it.write(1)
        }
        shadowOf(app.packageManager).apply {
            setCanRequestPackageInstalls(true)
            setPackageArchiveInfo(file.absolutePath, info(name, 2))
        }
        val offer = Offer(watch, WearIds.newOperationId(), name, 2, file.digest(), file.length(),
            System.currentTimeMillis() + 60_000, manual = true)
        return VerifiedApk.verify(app, file, offer, trust)
    }

    private fun result(status: Int) = Intent().putExtra(PackageInstaller.EXTRA_STATUS, status)
    private fun pending() = result(-1).putExtra(Intent.EXTRA_INTENT, Intent(CONFIRM_ACTION))

    @Suppress("DEPRECATION")
    @Test @Config(sdk = [34, 35, 36])
    fun laFinestraSiApreConLeOpzioniDiVisibilitaDellaPiattaforma() {
        val expected = if (android.os.Build.VERSION.SDK_INT >= 36)
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
        else ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        assertEquals(expected, InstallConfirmationActivity.launchOptions().pendingIntentBackgroundActivityStartMode)
    }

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
        store.onResult(id + 1, pending())
        assertNull(InstallConfirmationActivity.find(app, id + 1))
        store.onResult(id, pending())
        assertEquals(Phase.CONFIRM, events.last().phase)
        assertNull(shadowOf(app).nextStartedActivity)
        val token = checkNotNull(InstallConfirmationActivity.find(app, id))
        assertTrue(token.isActivity)
        assertTrue(token.isImmutable)
        assertEquals(InstallConfirmationActivity::class.java.name, shadowOf(token).savedIntent.component?.className)
        store.onResult(id, result(3))
        assertEquals(Phase.ABORTED, events.last().phase)
        assertNull(InstallConfirmationActivity.find(app, id))
    }

    @Test fun dueAppAnnullamentoPerOperazioneECallbackTardivo() = runBlocking {
        val store = installer()
        store.install(apk(), phone)
        val first = events.last()
        store.onResult(first.sessionId, pending())
        store.install(apk(b), phone)
        val second = events.last()
        assertEquals(Phase.COMMITTED, second.phase)
        store.cancel(second.offer.operationId)
        assertEquals(Phase.ABORTED, events.last().phase)
        assertNotNull(InstallConfirmationActivity.find(app, first.sessionId))
        store.onResult(second.sessionId, pending())
        assertEquals(Phase.ABORTED, events.last().phase)
        store.cancel(first.offer.operationId)
        assertNull(InstallConfirmationActivity.find(app, first.sessionId))
    }

    @Test fun copiaMutataNonArrivaAlCommit() = runBlocking {
        val verified = apk()
        verified.file.writeBytes(ByteArray(verified.file.length().toInt()))
        installer().install(verified, phone)
        assertEquals(Reason.SHA256, events.last().reason)
        assertTrue(manager.mySessions.isEmpty())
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
        val info = requireNotNull(manager.getSessionInfo(session.sessionId))
        org.robolectric.util.ReflectionHelpers.setField(info, "sealed", true)
        val old = session.copy(bootCount = 0, bootEpoch = 0, phase = Phase.CONFIRM)
        android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 1)
        path.writeText(diskJson.encodeToString(InstallSession.serializer(), old))
        val recovered = installer()
        recovered.reconcile()
        assertEquals(Phase.RESUMABLE, events.last().phase)
        recovered.resume(session.sessionId)
        assertEquals(Phase.COMMITTED, events.last().phase)
        assertEquals(1, events.last().bootCount)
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
        assertNull(InstallConfirmationActivity.find(app, id))
    }

    @Test fun lAggiornamentoDiUnAppDiAltriMantieneIDatiEChiedeConferma() = runBlocking {
        shadowOf(app.packageManager).installPackage(info(a, 1))
        val store = installer()
        store.install(apk(), phone)
        assertEquals(InstallKind.ADOPTION, events.last().kind)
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
