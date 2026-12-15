package com.pampa.store.wear

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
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
        val store = app as O1Application
        store.state.value = ProbeState(active = session)
        val intent = Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(Intent.EXTRA_INTENT, Intent("conferma"))
        store.installer.onResult(31, intent)
        assertEquals(session, store.state.value.active)
        assertNull(InstallConfirmationActivity.find(app, 31))
        assertEquals(session, Json.decodeFromString<InstallSession>(registry.readText()))
        assertTrue("Esito scartato", File(app.getExternalFilesDir("prova"), "esito.json").exists())
        val event = events().getJSONObject(0)
        assertEquals("esito di altra sessione", event.getString("step"))
        assertEquals(31, event.getInt("sessionId"))
        assertEquals(-1, event.getInt("status"))
        assertFalse(event.has("phase"))
        assertFalse(event.getJSONObject("extras").has(Intent.EXTRA_INTENT))
    }

    private fun events() = JSONObject(File(app.getExternalFilesDir("prova"), "esito.json").readText())
        .getJSONArray("events")

    @Test
    @Config(sdk = [33, 34, 35, 36])
    fun laCreazioneRiportaIValoriDiSessionInfoDistintiDalleRichieste() {
        val store = app as O1Application
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        val file = File(app.cacheDir, "v1.apk").apply { writeText("prova") }
        val before = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        store.installer.install(file, WearApk(file.name, PROBE, 1, "firma"))
        val after = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        val created = events().getJSONObject(0)
        assertEquals("creazione", created.getString("step"))
        assertTrue("Manca SessionInfo", created.has("sessionInfo"))
        val received = created.getJSONObject("sessionInfo")
        val info = checkNotNull(app.packageManager.packageInstaller.getSessionInfo(created.getInt("sessionId")))
        assertEquals(PackageInstaller.PACKAGE_SOURCE_STORE, received.getInt("packageSource"))
        assertEquals(info.requireUserAction, received.getInt("requireUserAction"))
        if (Build.VERSION.SDK_INT >= 34) {
            assertTrue(created.getBoolean("requestUpdateOwnership"))
            assertEquals(info.isRequestUpdateOwnership, received.getBoolean("isRequestUpdateOwnership"))
        } else {
            assertTrue(received.isNull("isRequestUpdateOwnership"))
        }
        val registry = JSONObject(File(app.noBackupFilesDir, "install-session.json").readText())
        val window = (before - 1)..(after + 1)
        assertTrue(registry.getLong("bootEpoch") in window)
        assertTrue(created.getLong("bootEpoch") in window)
    }

    @Test fun laProvenienzaInstallataIncludeLaFonteDelSistema() {
        val store = app as O1Application
        val pm = shadowOf(app.packageManager)
        pm.installPackage(PackageInfo().apply { packageName = PROBE })
        pm.setInstallSourceInfo(PROBE, app.packageName, null, null, app.packageName, null,
            PackageInstaller.PACKAGE_SOURCE_STORE)
        store.onEvent(InstallEvent("lettura", installed = store.installer.installed(PROBE)))
        assertEquals(PackageInstaller.PACKAGE_SOURCE_STORE, events().getJSONObject(0).optInt("packageSource", -1))
    }

    @Test fun annullaSoloLaSessioneAttivaELasciaTracciaAncheDiUnEsitoTardivo() {
        val store = app as O1Application
        val manager = app.packageManager.packageInstaller
        val id = manager.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        val session = InstallSession(id, WearApk("v1.apk", PROBE, 1, "firma"), InstallFlags(true, false),
            0, Phase.COMMITTED)
        val registry = File(app.noBackupFilesDir, "install-session.json")
        registry.writeText(Json.encodeToString(session))
        store.installer.cancel(id + 1)
        assertEquals(session, Json.decodeFromString<InstallSession>(registry.readText()))
        store.installer.cancel(id)
        assertNull(manager.getSessionInfo(id))
        assertEquals(Phase.ABORTED, Json.decodeFromString<InstallSession>(registry.readText()).phase)
        assertNull(store.state.value.active)
        store.installer.cancel(id)
        store.installer.onResult(id, Intent().putExtra(PackageInstaller.EXTRA_STATUS, 3).putExtra("tardivo", true))
        assertEquals("ABORTED", events().getJSONObject(0).getString("phase"))
        assertEquals("esito tardivo", events().getJSONObject(1).getString("step"))
        assertEquals("true", events().getJSONObject(1).getJSONObject("extras").getString("tardivo"))
    }

    @Test fun ancheUnaConfermaSenzaIntentMantieneGliExtra() {
        val store = app as O1Application
        val session = InstallSession(44, WearApk("v1.apk", PROBE, 1, "firma"), InstallFlags(true, false),
            0, Phase.COMMITTED)
        File(app.noBackupFilesDir, "install-session.json").writeText(Json.encodeToString(session))
        store.installer.onResult(44, Intent().putExtra(PackageInstaller.EXTRA_STATUS, -1).putExtra("motivo", 8))
        val event = events().getJSONObject(0)
        assertEquals("FAILED", event.getString("phase"))
        assertEquals("8", event.optJSONObject("extras")?.optString("motivo"))
    }

    @Test fun ilRapportoMantieneLaRichiestaDiConfermaAncheDopoUnAborto() {
        val store = app as O1Application
        val session = InstallSession(
            33, WearApk("v2.apk", PROBE, 2, "firma"), InstallFlags(false, true), 0, Phase.COMMITTED,
        )
        File(store.noBackupFilesDir, "install-session.json").writeText(Json.encodeToString(session))
        store.installer.onResult(33, Intent()
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra("motivo", 7)
            .putExtra("valori", intArrayOf(1, 2))
            .putExtra(Intent.EXTRA_INTENT, Intent("conferma")))
        assertEquals(Phase.CONFIRM, store.state.value.active?.phase)
        assertNull(shadowOf(app).nextStartedActivity)
        store.installer.onResult(33, Intent()
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED)
            .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "interruzione"))
        assertNull(store.state.value.active)
        assertNull(InstallConfirmationActivity.find(app, 33))
        val events = events()
        assertEquals(-1, events.getJSONObject(0).getInt("status"))
        assertTrue(events.getJSONObject(0).getBoolean("userActionNotRequired"))
        assertEquals(3, events.getJSONObject(1).getInt("status"))
        assertEquals("interruzione", events.getJSONObject(1).getString("message"))
        assertEquals("ABORTED", events.getJSONObject(1).getString("phase"))
        assertTrue("Mancano gli extra", events.getJSONObject(0).has("extras"))
        val extras = events.getJSONObject(0).getJSONObject("extras")
        assertEquals("7", extras.getString("motivo"))
        assertEquals("[1, 2]", extras.getString("valori"))
        assertFalse(extras.has(Intent.EXTRA_INTENT))
        assertEquals("-1", extras.getString(PackageInstaller.EXTRA_STATUS))
        assertEquals("interruzione", events.getJSONObject(1).getJSONObject("extras")
            .getString(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
