package com.pampa.store.wear

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstallComponentsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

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

    @Test fun laConfermaNonSiApreDaSolaESiRecuperaSoloPerLaSuaSessione() {
        InstallConfirmationActivity.save(app, 17, Intent("conferma"))
        assertNull(shadowOf(app).nextStartedActivity)
        assertNull(InstallConfirmationActivity.find(app, 18))
        val token = checkNotNull(InstallConfirmationActivity.find(app, 17))
        assertTrue(token.isActivity)
        assertTrue(token.isImmutable)
        assertEquals(InstallConfirmationActivity::class.java.name, shadowOf(token).savedIntent.component?.className)
        token.cancel()
        assertNull(InstallConfirmationActivity.find(app, 17))
    }

    @Test fun ilRegistroPrivatoSopravviveAlProcessoELaSessioneSparitaNonBlocca() {
        val session = InstallSession(
            31, WearApk("v1.apk", PROBE, 1, "firma"), InstallFlags(true, false), 0, Phase.CONFIRM,
        )
        File(app.noBackupFilesDir, "install-session.json").writeText(Json.encodeToString(session))
        InstallConfirmationActivity.save(app, 31, Intent("conferma"))
        val events = mutableListOf<InstallEvent>()
        val restored = WearPackageInstaller(app, events::add).reconcile()
        assertEquals(Phase.INTERRUPTED, restored?.phase)
        assertEquals(restored, events.single().session)
        assertNull(InstallConfirmationActivity.find(app, 31))
        assertEquals(restored, WearPackageInstaller(app, events::add).reconcile())
    }

    @Test fun unEsitoDiUnAltraSessioneNonApreUnDialogoENonCambiaIlRegistro() {
        val session = InstallSession(
            32, WearApk("v1.apk", PROBE, 1, "firma"), InstallFlags(true, false), 0, Phase.COMMITTED,
        )
        val registry = File(app.noBackupFilesDir, "install-session.json")
        registry.writeText(Json.encodeToString(session))
        val installer = WearPackageInstaller(app) { error("Evento inatteso") }
        val intent = Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(Intent.EXTRA_INTENT, Intent("conferma"))
        installer.onResult(31, intent)
        assertNull(InstallConfirmationActivity.find(app, 31))
        assertEquals(session, Json.decodeFromString<InstallSession>(registry.readText()))
    }

    @Test fun ilRapportoMantieneLaRichiestaDiConfermaAncheDopoUnAborto() {
        val store = app as O1Application
        val session = InstallSession(
            33, WearApk("v2.apk", PROBE, 2, "firma"), InstallFlags(false, true), 0, Phase.COMMITTED,
        )
        File(store.noBackupFilesDir, "install-session.json").writeText(Json.encodeToString(session))
        store.installer.onResult(33, Intent()
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(Intent.EXTRA_INTENT, Intent("conferma")))
        assertEquals(Phase.CONFIRM, store.state.value.active?.phase)
        assertNull(shadowOf(app).nextStartedActivity)
        store.installer.onResult(33, Intent()
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED)
            .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "interruzione"))
        assertNull(store.state.value.active)
        assertNull(InstallConfirmationActivity.find(app, 33))
        val report = File(store.getExternalFilesDir("prova"), "esito.json")
        val events = JSONObject(report.readText()).getJSONArray("events")
        assertEquals(-1, events.getJSONObject(0).getInt("status"))
        assertTrue(events.getJSONObject(0).getBoolean("userActionNotRequired"))
        assertEquals(3, events.getJSONObject(1).getInt("status"))
        assertEquals("interruzione", events.getJSONObject(1).getString("message"))
        assertEquals("ABORTED", events.getJSONObject(1).getString("phase"))
    }
}
