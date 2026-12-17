package com.pampa.store.wear

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.wear.protocol.*
import java.io.File
import java.time.Duration
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/**
 * Il dito su «Continua su Android» e il ricevitore dell'autoaggiornamento, con l'applicazione vera e il telefono finto.
 * MainActivity non si compone sotto Robolectric, che non ha la libreria di sistema dell'ambient: si chiama il suo gesto.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = WearApplication::class, sdk = [35])
internal class ConfirmationTest {
    private val app = ApplicationProvider.getApplicationContext<WearApplication>()
    private val link = FakePhone("telefono")
    private val name = "dev.pampa.fluidweather.debug"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val manager = app.packageManager.packageInstaller
    private val session get() = app.store.state.value.sessions.single()
    private val activity by lazy { Robolectric.buildActivity(MainActivity::class.java).get() }

    @After fun close() = scope.cancel()

    private fun prepare() = runBlocking {
        app.enqueue {}.join()
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        val id = manager.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(name) })
        ReflectionHelpers.setField(checkNotNull(manager.getSessionInfo(id)), "sealed", true)
        val watch = WearIds.watchInstallId(app.noBackupFilesDir).id
        val expires = System.currentTimeMillis() + 3_600_000
        val offer = Offer(watch, WearIds.newOperationId(), name, 2, "a".repeat(64), 1024, expires, manual = true)
        val waiting = InstallSession(id, "telefono", offer, "2.0", InstallKind.FIRST, -1,
            System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime(), Phase.CONFIRM, expires, 0,
            confirmation = Intent(CONFIRM_ACTION).setPackage("com.google.android.packageinstaller")
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, id).toUri(Intent.URI_INTENT_SCHEME))
        File(app.noBackupFilesDir, "session-$name.json").writeText(diskJson.encodeToString(InstallSession.serializer(), waiting))
        File(app.noBackupFilesDir, "watch-store.json").writeText(diskJson.encodeToString(StoreRecord.serializer(),
            StoreRecord(watch, "telefono", setOf(Capabilities.CATALOG, Capabilities.INVENTORY, Capabilities.INSTALL_REQUEST))))
        val store = WatchStore(app, scope, link)
        ReflectionHelpers.setField(app, "store\$delegate", lazyOf(store))
        app.enqueue { store.start() }.join()
        assertEquals(Phase.CONFIRM, session.phase)
    }

    private fun settle() = runBlocking {
        app.enqueue {}.join()
        app.store.flush()
    }

    @Test fun ilToccoApreLaFinestraDiAndroidUnaVoltaSola() {
        prepare()
        repeat(2) { activity.confirm(session) }
        val first = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(CONFIRM_ACTION, first.action)
        assertEquals(session.sessionId, first.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))
        assertNull(shadowOf(app).nextStartedActivity)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        activity.confirm(session)
        assertEquals(CONFIRM_ACTION, shadowOf(app).nextStartedActivity?.action)
    }

    @Test fun seLaFinestraNonSiApreLoSiDice() {
        prepare()
        shadowOf(app).checkActivities(true)
        activity.confirm(session)
        settle()
        assertEquals(Phase.FAILED, session.phase)
        assertEquals(Reason.INSTALLER, app.store.state.value.notices[name])
    }

    @Test fun unaConfermaScadutaNonSiRiapre() {
        prepare()
        activity.confirm(session.copy(expires = 1))
        settle()
        assertNull(shadowOf(app).nextStartedActivity)
    }

    /** Dopo un riavvio la finestra di prima non vale: si rifà il commit, e la richiesta nuova arriva da Android. */
    @Test fun riprendereRifaIlCommitSenzaAprireLaFinestraDiPrima() {
        prepare()
        android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 7)
        val file = File(app.noBackupFilesDir, "session-$name.json")
        file.writeText(diskJson.encodeToString(InstallSession.serializer(), session.copy(bootCount = 6)))
        val store = WatchStore(app, scope, link)
        ReflectionHelpers.setField(app, "store\$delegate", lazyOf(store))
        runBlocking { app.enqueue { store.start() }.join() }
        assertEquals(Phase.RESUMABLE, session.phase)
        activity.confirm(session)
        settle()
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(Phase.COMMITTED, session.phase)
        assertNull(session.confirmation)
    }

    @Test fun ilRicevitoreDellAutoaggiornamentoRipresentaLoStore() {
        prepare()
        settle()
        synchronized(link.messages) { link.messages.clear() }
        app.registerReceiver(StoreReplacedReceiver(), IntentFilter(Intent.ACTION_MY_PACKAGE_REPLACED), Context.RECEIVER_NOT_EXPORTED)
        app.sendBroadcast(Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(app.packageName))
        shadowOf(Looper.getMainLooper()).idle()
        settle()
        assertTrue(synchronized(link.messages) { link.messages.any { it is Hello } })
    }
}
