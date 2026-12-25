package com.pampa.store.account

import android.content.BroadcastReceiver
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.Signature
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.BuildConfig
import com.pampa.store.R
import com.pampa.store.StoreEngineFixture
import com.pampa.store.data.Channel
import com.pampa.store.data.DownloadState
import com.pampa.store.fixtureApp
import com.pampa.store.platform.PackageInstallResultReceiver
import com.pampa.store.ui.placesSyncStatusMessage
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.CallResult
import dev.antigravity.fluidengine.account.KeyPurpose
import dev.antigravity.fluidengine.account.PampaAccountClient
import dev.antigravity.fluidengine.account.StoreHost
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.custody.AppKeyPurpose
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyLostException
import dev.antigravity.fluidengine.account.host.custody.CustodyVault
import dev.antigravity.fluidengine.account.host.custody.KeyClass
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.account.host.sync.StoreSyncResult
import dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault
import dev.antigravity.fluidengine.account.sync.PampaAppSync
import dev.antigravity.fluidengine.account.sync.PampaSyncAccount
import dev.antigravity.fluidengine.account.sync.SyncAlignment
import dev.antigravity.fluidengine.account.testing.FakePampaServer
import dev.antigravity.fluidengine.account.testing.FakeServerToken
import dev.antigravity.fluidengine.sync.FluidSync
import dev.antigravity.fluidengine.sync.InMemorySyncStore
import dev.antigravity.fluidengine.sync.SyncConfig
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncSpaceId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBinder
import org.robolectric.shadows.ShadowBroadcastPendingResult

/**
 * Pacchetto F10.9 (Pampa Store · R38 + `engine-account-sync` + Q-36 + E-148):
 * - avvio automatico cifratura all'ingresso (Q-36 punto 1) preservando `pendingRecoveryCode()` → `recoveryCodeSeen()`
 *   e il flusso `openWithDoor` / QR su dispositivo nuovo;
 * - `CustodyService.refreshWorkKeys()` + broadcast `AccountProtocol.What.KEYS` in tutti e 4 i casi (Q-36 punti 2–3),
 *   inclusa persistenza di `pendingWorkKeysRefresh` su telefono bloccato e gestione di `CustodyKeyLostException`;
 * - `AccountChangedBroadcaster.notifySyncData(pkg)` dal campanello FCM `sync.data` con validazione `AppPolicy` (E-148);
 * - integrazione end-to-end Store ↔ `PampaAppSync` / `AccountProtocolHandler` (`appKey`, `token`, `KEY_REJECTED_TOKEN`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = AccountTestApplication::class)
class StoreF109SyncAndKeysTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<AccountTestApplication>()

    private fun CoroutineScope.phone(server: HubTestServer) = TestPhone(app, folder.newFolder(), server, this)

    class ArchiveBinderProvider : StoreAccountHostProvider() {
        override fun compareSignatures(callingUid: Int, ownUid: Int): Int = PackageManager.SIGNATURE_MATCH

        override fun packagesForUid(uid: Int): Array<String>? = when (uid) {
            ARCHIVE_UID -> arrayOf(AppPolicy.ARCHIVE)
            KEYBOARD_UID -> arrayOf(AppPolicy.KEYBOARD)
            else -> null
        }
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            delay(15)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return condition()
    }

    @Suppress("DEPRECATION")
    private fun installReceiverPackage(pkg: String, sig: Signature) {
        val pm = shadowOf(app.packageManager)
        pm.installPackage(PackageInfo().apply {
            packageName = pkg
            signatures = arrayOf(sig)
            applicationInfo = ApplicationInfo().apply { packageName = pkg }
        })
        pm.addResolveInfoForIntent(Intent(AccountProtocol.ACTION_CHANGED), ResolveInfo().apply {
            activityInfo = ActivityInfo().apply { packageName = pkg; name = "$pkg.Receiver" }
        })
    }

    private fun sentChangedBroadcasts(): List<Intent> =
        shadowOf(app).broadcastIntents.filter { it.action == AccountProtocol.ACTION_CHANGED }

    // ── Q-36 punto 2a · PACKAGE_ADDED / PACKAGE_REPLACED ────────────────────────────────────────────────────────────

    @Test
    fun packageAddedAndReplacedForPolicyAppRefreshesWorkKeysAndBroadcastsKeysWhileExternalIsIgnored() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        app.testHost = phone.host
        phone.signIn()
        phone.host.controller.startEncryption(TestCredentials(prf = false))
        phone.notifications.clear()
        val sealsBefore = phone.custody.sealedCount[KeyClass.DELIVERY] ?: 0

        // Un pacchetto esterno fuori da AppPolicy non deve toccare la custodia né mandare `keys`.
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:com.example.external")))
        delay(120)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(sealsBefore, phone.custody.sealedCount[KeyClass.DELIVERY] ?: 0)
        assertFalse(phone.notifications.flatten().contains(AccountProtocol.What.KEYS))

        // PACKAGE_ADDED su un pacchetto della tabella AppPolicy -> refreshWorkKeys() + What.KEYS.
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:${AppPolicy.ARCHIVE}")))
        assertTrue(
            "PACKAGE_ADDED su ${AppPolicy.ARCHIVE} deve inviare What.KEYS",
            awaitUntil { phone.notifications.any { AccountProtocol.What.KEYS in it } },
        )
        val sealsAfterAdd = phone.custody.sealedCount[KeyClass.DELIVERY] ?: 0
        assertTrue("refreshWorkKeys deve riscrivere le chiavi di lavoro", sealsAfterAdd > sealsBefore)

        // PACKAGE_REPLACED su un pacchetto della tabella AppPolicy -> refreshWorkKeys() + What.KEYS.
        phone.notifications.clear()
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_REPLACED, Uri.parse("package:${AppPolicy.ARCHIVE}")))
        assertTrue(
            "PACKAGE_REPLACED su ${AppPolicy.ARCHIVE} deve inviare What.KEYS",
            awaitUntil { phone.notifications.any { AccountProtocol.What.KEYS in it } },
        )
        assertTrue((phone.custody.sealedCount[KeyClass.DELIVERY] ?: 0) > sealsAfterAdd)
    }

    // ── Q-36 punto 2a (bis) · Installazione completata dallo Store stesso ───────────────────────────────────────────

    @Test
    @Config(sdk = [32])
    fun storeEngineInstallSuccessForPolicyAppRefreshesWorkKeysAndBroadcastsKeys() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        app.testHost = phone.host
        phone.signIn()
        phone.host.controller.startEncryption(TestCredentials(prf = false))
        phone.notifications.clear()
        val sealsBefore = phone.custody.sealedCount[KeyClass.DELIVERY] ?: 0

        val archiveEntry = fixtureApp(id = "archive", packageName = AppPolicy.ARCHIVE, version = "1.2.0")
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        val apkBytes = "fake-archive-apk".encodeToByteArray()
        val web = okhttp3.mockwebserver.MockWebServer().apply {
            enqueue(okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(apkBytes)))
            start()
        }
        try {
            StoreEngineFixture(
                context = app,
                apps = listOf(archiveEntry),
                releaseUrl = web.url("/archive.apk").toString(),
                accountHost = { phone.host },
            ).use { fixture ->
                fixture.catalogReady()
                fixture.engine.installApp(archiveEntry.id, Channel.STABLE)
                val request = fixture.waitForDownload(archiveEntry.id).request
                fixture.registerArchive(request.file, AppPolicy.ARCHIVE, "1.2.0")
                fixture.transfers.runQueue()
                fixture.waitForState(archiveEntry.id) { it is DownloadState.Installed }

                assertTrue(
                    "Fine installazione dallo Store deve inviare What.KEYS",
                    awaitUntil { phone.notifications.any { AccountProtocol.What.KEYS in it } },
                )
                assertTrue((phone.custody.sealedCount[KeyClass.DELIVERY] ?: 0) > sealsBefore)
            }
        } finally {
            web.shutdown()
        }
    }

    // ── Q-36 punto 2b · Flag pendingWorkKeysRefresh persistito e retry su sblocco ──────────────────────────────────

    @Test
    fun lockedRefreshPersistsPendingFlagAcrossRestartAndRetriesOnUserPresentAndUserUnlocked() = runBlocking {
        for (unlockAction in listOf(Intent.ACTION_USER_PRESENT, Intent.ACTION_USER_UNLOCKED)) {
            val server = HubTestServer()
            val phone = phone(server)
            app.testHost = phone.host
            phone.signIn()
            phone.host.controller.startEncryption(TestCredentials(prf = false))
            phone.notifications.clear()

            // Madre chiusa: refreshWorkKeys() risponde false e salva il flag di attesa su disco.
            phone.custody.locked = true
            app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:${AppPolicy.ARCHIVE}")))
            assertTrue("Il flag di attesa va su disco", awaitUntil { java.io.File(phone.root, "pending-work-keys").exists() })
            assertFalse("A telefono bloccato non deve partire What.KEYS", phone.notifications.flatten().contains(AccountProtocol.What.KEYS))

            // Riavvio del processo con la madre ancora chiusa: il flag deve sopravvivere su disco.
            phone.restart()
            app.testHost = phone.host
            phone.notifications.clear()

            // Sblocco del telefono: il ricevitore di sistema deve riprovare refreshWorkKeys() e mandare What.KEYS.
            phone.custody.locked = false
            val sealsBeforeUnlock = phone.custody.sealedCount[KeyClass.DELIVERY] ?: 0
            app.sendBroadcast(Intent(unlockAction))
            assertTrue(
                "Su $unlockAction deve riprovare refreshWorkKeys() e inviare What.KEYS",
                awaitUntil { phone.notifications.any { AccountProtocol.What.KEYS in it } },
            )
            assertTrue((phone.custody.sealedCount[KeyClass.DELIVERY] ?: 0) > sealsBeforeUnlock)

            // Uno sblocco successivo senza lavori pendenti non deve mandare What.KEYS a vuoto.
            phone.notifications.clear()
            app.sendBroadcast(Intent(unlockAction))
            delay(120)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Senza flag pendente non deve inviare What.KEYS", phone.notifications.flatten().contains(AccountProtocol.What.KEYS))
        }
    }

    // ── Q-36 punto 2c · Cambio tabella AppPolicy / versione Store ───────────────────────────────────────────────────

    @Test
    fun policyTableChangeOnRestartTriggersWorkKeysRefreshAndBroadcastsKeys() = runBlocking {
        val server = HubTestServer()
        val root = folder.newFolder()
        val custody = dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault()
        val places = dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault()
        val chatGrants = dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault()
        val deviceKey = dev.antigravity.fluidengine.account.host.testing.SoftwareDeviceKey()

        val oldPolicy = AppPolicy(AppPolicy.DEFAULT - AppPolicy.ARCHIVE, devBuild = true)
        val firstHost = StoreAccountHost.forTesting(
            context = app,
            http = server,
            custodyVault = custody,
            placesVault = places,
            deviceKey = deviceKey,
            root = root,
            policy = oldPolicy,
            scope = this,
            chatGrantsVault = chatGrants,
        )
        firstHost.session.adopt(loginPayload(), "Test Person", app.packageName)
        firstHost.controller.startEncryption(TestCredentials(prf = false))
        assertNull("Prima dell'aggiornamento Archive non aveva chiavi di lavoro", firstHost.keyring.workKeys(AppPolicy.ARCHIVE, AppKeyPurpose.APP))

        // Riavvio dopo aggiornamento dello Store con tabella AppPolicy ampliata (include Pampa Archive).
        val notifications = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        val updatedPolicy = AppPolicy(AppPolicy.DEFAULT, devBuild = true)
        val updatedHost = StoreAccountHost.forTesting(
            context = app,
            http = server,
            custodyVault = custody,
            placesVault = places,
            deviceKey = deviceKey,
            root = root,
            policy = updatedPolicy,
            notify = { notifications += it },
            scope = this,
            chatGrantsVault = chatGrants,
        )
        assertNotNull(
            "Dopo il cambio di AppPolicy le chiavi di lavoro di Archive devono essere ricavate subito",
            updatedHost.keyring.workKeys(AppPolicy.ARCHIVE, AppKeyPurpose.APP),
        )
        assertTrue(
            "Il cambio di AppPolicy deve inviare What.KEYS",
            notifications.any { AccountProtocol.What.KEYS in it },
        )

        // Riavvio con la STESSA tabella AppPolicy ma versionCode dello Store incrementato.
        notifications.clear()
        val sealsBeforeBump = custody.sealedCount[KeyClass.DELIVERY] ?: 0
        StoreAccountHost.forTesting(
            context = app,
            http = server,
            custodyVault = custody,
            placesVault = places,
            deviceKey = deviceKey,
            root = root,
            policy = updatedPolicy,
            notify = { notifications += it },
            scope = this,
            chatGrantsVault = chatGrants,
            storeVersionCode = BuildConfig.VERSION_CODE + 1,
        )
        assertTrue("Il cambio di versionCode deve richiamare refreshWorkKeys()", (custody.sealedCount[KeyClass.DELIVERY] ?: 0) > sealsBeforeBump)
        assertTrue("Il cambio di versionCode deve inviare What.KEYS", notifications.any { AccountProtocol.What.KEYS in it })

        // Riavvio identico (stessa policy e stesso versionCode): nessun refresh o broadcast superfluo.
        notifications.clear()
        val sealsSameVersion = custody.sealedCount[KeyClass.DELIVERY] ?: 0
        StoreAccountHost.forTesting(
            context = app,
            http = server,
            custodyVault = custody,
            placesVault = places,
            deviceKey = deviceKey,
            root = root,
            policy = updatedPolicy,
            notify = { notifications += it },
            scope = this,
            chatGrantsVault = chatGrants,
            storeVersionCode = BuildConfig.VERSION_CODE + 1,
        )
        assertEquals(sealsSameVersion, custody.sealedCount[KeyClass.DELIVERY] ?: 0)
        assertFalse(notifications.flatten().contains(AccountProtocol.What.KEYS))
    }

    // ── Q-36 · Gestione pulita di CustodyKeyLostException ───────────────────────────────────────────────────────────

    @Test
    fun custodyKeyLostDuringWorkKeysRefreshDoesNotCrashReceiverAndMarksNeedsDoor() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        app.testHost = phone.host
        phone.signIn()
        phone.host.controller.startEncryption(TestCredentials(prf = false))
        phone.notifications.clear()
        assertFalse(phone.host.controller.state.value.needsDoor)

        // Il Keystore perde la chiave madre: nessun crash nel receiver, e la porta risulta da riaprire.
        phone.custody.invalidate(KeyClass.MOTHER)
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:${AppPolicy.ARCHIVE}")))
        assertTrue(
            "CustodyKeyLostException deve segnalare needsDoor = true",
            awaitUntil { phone.host.controller.state.value.needsDoor },
        )
        assertFalse(phone.notifications.flatten().contains(AccountProtocol.What.KEYS))
    }

    // ── E-148 (Q-36 punto 4) · Campanello FCM sync.data → notifySyncData(pkg) ──────────────────────────────────────

    @Test
    fun fcmSyncDataBellNotifiesAllowedPolicyAppsAndIgnoresDisallowedOrMalformedPackages() = runBlocking {
        val storeSig = Signature("cafe")
        val strangerSig = Signature("beef")
        installReceiverPackage(app.packageName, storeSig)
        installReceiverPackage(AppPolicy.ARCHIVE, storeSig)
        installReceiverPackage(AppPolicy.KEYBOARD, storeSig)
        installReceiverPackage("dev.pampa.mail", storeSig)
        installReceiverPackage("dev.pampa.mycloudgallery", storeSig)
        installReceiverPackage("com.evil.stranger", strangerSig)

        val server = HubTestServer()
        val phone = phone(server)
        app.testHost = phone.host
        phone.signIn()
        shadowOf(app).clearBroadcastIntents()

        // Pacchetti validi con scope sync.data -> broadcast esplicito con solo what=["sync.data"].
        app.onBell(mapOf("k" to "sync.data", "package" to AppPolicy.ARCHIVE, "collection" to "preferiti"))
        app.onBell(mapOf("k" to "sync.data", "app" to AppPolicy.KEYBOARD, "collection" to "keyboard.words"))

        val validBroadcasts = sentChangedBroadcasts()
        assertEquals(2, validBroadcasts.size)
        assertEquals(listOf(AppPolicy.ARCHIVE, AppPolicy.KEYBOARD), validBroadcasts.map { it.`package` })
        for (intent in validBroadcasts) {
            assertEquals(arrayListOf(AccountProtocol.What.SYNC_DATA), intent.getStringArrayListExtra(AccountProtocol.EXTRA_WHAT))
            assertEquals("Nessun dato personale o nome collezione negli extra", setOf(AccountProtocol.EXTRA_WHAT), intent.extras!!.keySet())
            assertEquals("Un'app ferma non si sveglia per sync.data", 0, intent.flags and Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        }

        // Pacchetti non ammessi a sync.data, esterni, lo Store stesso, o payload malformati -> ignorati.
        shadowOf(app).clearBroadcastIntents()
        val rejectedPayloads = listOf(
            mapOf("k" to "sync.data", "package" to "dev.pampa.mail"),
            mapOf("k" to "sync.data", "package" to "dev.pampa.mycloudgallery"),
            mapOf("k" to "sync.data", "package" to "com.evil.stranger"),
            mapOf("k" to "sync.data", "package" to AppPolicy.STORE),
            mapOf("k" to "sync.data", "package" to app.packageName),
            mapOf("k" to "sync.data", "package" to ""),
            mapOf("k" to "sync.data", "package" to "   "),
            mapOf("k" to "sync.data", "package" to "../dev.pampa.archive"),
            mapOf("k" to "sync.data"),
            mapOf("k" to "sync.data", "package" to AppPolicy.ARCHIVE, "app" to AppPolicy.KEYBOARD),
        )
        for (payload in rejectedPayloads) {
            app.onBell(payload)
        }
        assertTrue("Nessun broadcast per pacchetti non ammessi o malformati", sentChangedBroadcasts().isEmpty())

        // Fuori dall'account: nessun broadcast anche per un pacchetto valido.
        phone.host.session.signOut()
        shadowOf(app).clearBroadcastIntents()
        app.onBell(mapOf("k" to "sync.data", "package" to AppPolicy.ARCHIVE))
        assertTrue(sentChangedBroadcasts().isEmpty())
    }

    // ── Q-36 punto 1 · Avvio cifratura al login + pendingRecoveryCode + dispositivo nuovo ──────────────────────────

    @Test
    fun signInFlowsStartEncryptionAutomaticallyWhilePreservingRecoveryCodeAndNewDeviceDoorFlow() = runBlocking {
        // 1) Registrazione con passkey SENZA PRF: la cifratura parte subito con codice di recupero pendente.
        run {
            val server = HubTestServer()
            val phone = phone(server)
            val creds = TestCredentials(prf = false)
            phone.host.controller.register("Alice", 2000, creds)
            assertTrue("register senza PRF deve avviare subito la cifratura", phone.host.keyring.hasCustody)
            val pending = checkNotNull(phone.host.custody.pendingRecoveryCode())
            assertEquals(pending, phone.host.controller.state.value.activeRecoveryCode)
            assertTrue(phone.host.controller.state.value.hasPendingCode)
            assertFalse(phone.host.controller.state.value.encryptionOffer)
            assertTrue(phone.notifications.any { AccountProtocol.What.KEYS in it })
            phone.host.controller.recoveryCodeSeen()
            assertNull(phone.host.custody.pendingRecoveryCode())
            assertNull(phone.host.controller.state.value.activeRecoveryCode)
        }

        // 2) Login passkey su account esistente senza E2E avviata (con e senza PRF).
        for (withPrf in listOf(false, true)) {
            val server = HubTestServer()
            val phone = phone(server)
            val creds = TestCredentials(prf = withPrf)
            phone.host.controller.login(creds)
            assertTrue("login(prf=$withPrf) su account senza E2E deve avviare la cifratura", phone.host.keyring.hasCustody)
            assertTrue(phone.notifications.any { AccountProtocol.What.KEYS in it })
            if (!withPrf) {
                val pending = checkNotNull(phone.host.custody.pendingRecoveryCode())
                assertEquals(pending, phone.host.controller.state.value.activeRecoveryCode)
                phone.host.controller.recoveryCodeSeen()
                assertNull(phone.host.custody.pendingRecoveryCode())
            } else {
                assertNull(phone.host.custody.pendingRecoveryCode())
            }
        }

        // 3) Google login su account senza E2E -> avvia subito cifratura + preserva pendingRecoveryCode().
        run {
            val server = HubTestServer()
            val phone = phone(server)
            val ctrl = StoreAccountController(phone.host, "test-client")
            ctrl.googleLogin(TestCredentials(prf = false))
            assertTrue("googleLogin su account senza E2E deve avviare la cifratura", phone.host.keyring.hasCustody)
            val pending = checkNotNull(phone.host.custody.pendingRecoveryCode())
            assertEquals(pending, ctrl.state.value.activeRecoveryCode)
            assertTrue(phone.notifications.any { AccountProtocol.What.KEYS in it })
            ctrl.recoveryCodeSeen()
            assertNull(phone.host.custody.pendingRecoveryCode())
        }

        // 4) Google login su account CON E2E già attiva (dispositivo nuovo): NON sovrascrive, lascia needsDoor = true.
        run {
            val server = HubTestServer()
            val old = phone(server)
            old.signIn()
            val code = RecoveryCode.generate()
            old.host.custody.startEncryption(code)

            val fresh = phone(server)
            server.nextDevice = SecondDevice
            val ctrl = StoreAccountController(fresh.host, "test-client")
            ctrl.googleLogin(TestCredentials(prf = false))
            assertFalse("Su dispositivo nuovo googleLogin non deve creare una nuova custodia", fresh.host.keyring.hasCustody)
            assertTrue(ctrl.state.value.needsDoor)

            // Apertura con porta esistente (codice di recupero) -> custodia pronta + What.KEYS.
            fresh.notifications.clear()
            ctrl.openWithRecovery(code.display, TestCredentials(prf = false))
            assertTrue(fresh.host.keyring.hasCustody)
            assertFalse(ctrl.state.value.needsDoor)
            assertTrue(fresh.notifications.any { AccountProtocol.What.KEYS in it })
        }
    }

    // ── Q-36 punto 2d · Ogni nuova epoca manda What.KEYS ────────────────────────────────────────────────────────────

    @Test
    fun everyNewEpochFlowBroadcastsKeys() = runBlocking {
        val server = HubTestServer()
        val old = phone(server)
        val creds = TestCredentials(prf = true)
        old.host.controller.register("Alice", 2000, creds)
        assertTrue(old.notifications.any { AccountProtocol.What.KEYS in it })

        // Secondo dispositivo entra col QR (nuova custodia locale + porta dispositivo) -> What.KEYS.
        val tablet = phone(server)
        tablet.signIn(SecondDevice)
        tablet.notifications.clear()
        val offer = tablet.host.controller.beginTransfer()
        val confirm = old.host.controller.inspectTransfer(offer.qr)
        old.host.controller.confirmTransfer(confirm, creds)
        confirm.forget()
        tablet.host.controller.awaitTransfer(offer)
        assertTrue("QR transfer deve inviare What.KEYS", tablet.notifications.any { AccountProtocol.What.KEYS in it })

        // Rotazione sul primo dispositivo -> What.KEYS.
        old.notifications.clear()
        old.host.controller.rotateLost(creds)
        assertEquals(2, old.host.keyring.loadCustody()?.current)
        assertTrue("rotateLost deve inviare What.KEYS", old.notifications.any { AccountProtocol.What.KEYS in it })

        // catchUp silenzioso sul secondo dispositivo -> epoca 2 + What.KEYS.
        tablet.notifications.clear()
        tablet.host.controller.refreshNow()
        assertEquals(2, tablet.host.keyring.loadCustody()?.current)
        assertTrue("catchUp su nuova epoca deve inviare What.KEYS", tablet.notifications.any { AccountProtocol.What.KEYS in it })

        // Reset -> epoca 3 + What.KEYS.
        old.notifications.clear()
        old.host.controller.reset(creds)
        assertEquals(3, old.host.keyring.loadCustody()?.current)
        assertTrue("reset deve inviare What.KEYS", old.notifications.any { AccountProtocol.What.KEYS in it })
    }

    // ── End-to-end Store ↔ PampaAppSync / AccountProtocolHandler (Q-36 + R-08 + E-148) ──────────────────────────────

    @Test
    fun endToEndStoreWithPampaAppSyncReceivesKeysTokenRejectedTokenAndSyncDataBell() = runBlocking {
        val storeSig = Signature("cafe")
        installReceiverPackage(app.packageName, storeSig)

        val hubServer = HubTestServer()
        val notifications = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        val policy = AppPolicy(devBuild = true)
        val custodyVault = dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault()
        val host = StoreAccountHost.forTesting(
            context = app,
            http = hubServer,
            custodyVault = custodyVault,
            placesVault = dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault(),
            deviceKey = dev.antigravity.fluidengine.account.host.testing.SoftwareDeviceKey(),
            root = folder.newFolder(),
            policy = policy,
            notify = { notifications += it },
            scope = this,
            chatGrantsVault = dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault(),
            installed = { StoreAccountHost.installedPolicyPackages(app, policy) },
        )
        app.testHost = host
        val ctrl = StoreAccountController(host, "test-client")

        // Login via Google PRIMA che Pampa Archive sia installato: la cifratura E2E parte subito senza consenso.
        ctrl.googleLogin(TestCredentials(prf = false))
        assertTrue(host.keyring.hasCustody)
        assertNotNull(host.custody.pendingRecoveryCode())
        ctrl.recoveryCodeSeen()

        // Client vero di Pampa Archive collegato al vero StoreAccountHostProvider (AccountProtocolHandler).
        val provider = Robolectric.buildContentProvider(ArchiveBinderProvider::class.java)
            .create("${app.packageName}.account")
            .get()
        val archiveClient = PampaAccountClient(
            { StoreHost(app.packageName, "${app.packageName}.account", "test") },
            { _, method, request ->
                ShadowBinder.setCallingUid(ARCHIVE_UID)
                val raw = provider.call(method, null, Bundle().apply { putString(AccountProtocol.KEY_JSON, request.toString()) })
                    .getString(AccountProtocol.KEY_JSON)
                val parsed = AccountProtocol.parse(raw)
                if (parsed == null) CallResult.Failed("risposta vuota") else CallResult.Ok(parsed)
            },
        )

        // Prima dell'installazione di Archive le sue chiavi di lavoro non esistono ancora -> Locked (R-07), mai NoE2e.
        assertEquals(AppKeyResult.Locked, archiveClient.appKey(KeyPurpose.APP))

        // Installazione di Archive + PACKAGE_ADDED -> refreshWorkKeys() + What.KEYS -> subito AppKeyResult.Ok!
        notifications.clear()
        installReceiverPackage(AppPolicy.ARCHIVE, storeSig)
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:${AppPolicy.ARCHIVE}")))
        assertTrue(awaitUntil { notifications.any { AccountProtocol.What.KEYS in it } })

        // Archive legge stato, chiavi e token senza NoE2e né Locked.
        val accountState = archiveClient.refresh() as AccountState.SignedIn
        assertEquals(TestAccount, accountState.profile.id)
        val appKey = archiveClient.appKey(KeyPurpose.APP) as AppKeyResult.Ok
        assertEquals(TestAccount, appKey.accountId)
        val firstToken = archiveClient.token("sync", setOf("sync.data")) as TokenResult.Ok
        assertEquals(TestAccount, firstToken.accountId)

        // Server di sync vero finto (`FakePampaServer`) validato sui token emessi dallo Store.
        val revokedTokens = HashSet<String>()
        val pampaServer = FakePampaServer(tokens = { bearer ->
            if (bearer in revokedTokens) return@FakePampaServer null
            val (pkg, scopes) = hubServer.issuedAppTokens[bearer] ?: return@FakePampaServer null
            FakeServerToken(TestAccount, pkg, scopes, FirstDevice)
        })
        val appSync = PampaAppSync(archiveClient, AppPolicy.ARCHIVE, pampaServer)
        val fluidSync = FluidSync(
            InMemorySyncStore(),
            appSync.syncRelay(),
            appSync.syncSealer(),
            node = FirstDevice,
            dispatcher = Dispatchers.IO,
            config = SyncConfig(pushBatchSize = 40),
        )
        appSync.bind(fluidSync)
        val favorites = fluidSync.space(SyncSpaceId("preferiti"))

        assertEquals(SyncAlignment.Attached(TestAccount, merged = true), PampaSyncAccount.align(fluidSync, accountState) { error("nessuna domanda") })
        favorites.create { text("nome", "Archivio foto") }
        assertNull(fluidSync.syncAll().failure)

        val rowsAfterFirst = pampaServer.rows(TestAccount, AppPolicy.ARCHIVE, "preferiti")
        assertEquals(1, rowsAfterFirst.size)
        assertFalse(PampaBase64.decode(rowsAfterFirst.single().ciphertext!!).decodeToString().contains("Archivio foto"))

        // R-08 · Il server revoca il token in cache (401) -> PampaAppSync invia KEY_REJECTED_TOKEN allo Store,
        // lo Store dimentica il token rifiutato, ne chiede uno nuovo al server e la sync riparte subito!
        val cachedToken = checkNotNull(appSync.tokens.token())
        assertEquals(firstToken.token, cachedToken)
        revokedTokens += cachedToken
        val tokenRequestsBefore = hubServer.requests.count { it.path == "/v1/apps/${AppPolicy.ARCHIVE}/token" }

        favorites.create { text("nome", "Secondo preferito") }
        assertNull(fluidSync.syncAll().failure)
        val tokenRequestsAfter = hubServer.requests.count { it.path == "/v1/apps/${AppPolicy.ARCHIVE}/token" }
        assertEquals("Lo Store deve aver chiesto un nuovo token dopo KEY_REJECTED_TOKEN", tokenRequestsBefore + 1, tokenRequestsAfter)
        assertNotEquals(cachedToken, appSync.tokens.token())
        assertEquals(2, pampaServer.rows(TestAccount, AppPolicy.ARCHIVE, "preferiti").size)

        // E-148 · Campanello FCM sync.data sveglia solo Pampa Archive.
        shadowOf(app).clearBroadcastIntents()
        app.onBell(mapOf("k" to "sync.data", "package" to AppPolicy.ARCHIVE))
        val notice = sentChangedBroadcasts().single()
        assertEquals(AppPolicy.ARCHIVE, notice.`package`)
        assertEquals(arrayListOf(AccountProtocol.What.SYNC_DATA), notice.getStringArrayListExtra(AccountProtocol.EXTRA_WHAT))
    }

    // ── R38 · R-12 · Mapping StoreSyncResult per PlacesSync ─────────────────────────────────────────────────────────

    @Test
    fun placesSyncStatusMapsR38QuotaFullAndRetryLater() {
        assertEquals(R.string.hub_places_synced, placesSyncStatusMessage(StoreSyncResult.Ok(changed = true, pushed = 1, pulled = 0)))
        assertEquals(R.string.hub_places_local, placesSyncStatusMessage(StoreSyncResult.SignedOut))
        assertEquals(R.string.hub_backup_needs_keys, placesSyncStatusMessage(StoreSyncResult.NoE2e))
        assertEquals(R.string.hub_backup_needs_keys, placesSyncStatusMessage(StoreSyncResult.Locked))
        assertEquals(R.string.hub_offline, placesSyncStatusMessage(StoreSyncResult.Offline))
        assertEquals(
            R.string.hub_places_retry_later,
            placesSyncStatusMessage(StoreSyncResult.Failed(SyncFailure.RetryLater(900_000L))),
        )
        assertEquals(
            R.string.hub_places_quota_full,
            placesSyncStatusMessage(StoreSyncResult.Failed(SyncFailure.Rejected(SyncFailure.QuotaExceeded))),
        )
        assertEquals(
            R.string.hub_operation_failed,
            placesSyncStatusMessage(StoreSyncResult.Failed(SyncFailure.Rejected("unknown"))),
        )
    }

    // ── Revisione F10.9 · Difetto 1 (ALTO): isolamento errori avvio automatico E2E ──────────────────────────────────

    @Test
    fun autoStartE2eIoExceptionDoesNotFailSignInOrPromotionAndKeepsProfileAndPendingCode() = runBlocking {
        // 1) googleLogin con caduta rete su POST /v1/recovery: login riuscito, profile presente, pending preservato.
        run {
            val server = HubTestServer().apply { dropAfter = "POST /v1/recovery" }
            val phone = phone(server)
            val ctrl = StoreAccountController(phone.host, "test-client")
            val outcome = ctrl.perform { ctrl.googleLogin(TestCredentials(prf = false)) }
            assertNotNull("googleLogin non deve fallire in perform() se cade l'avvio automatico E2E", outcome)
            assertNotNull(phone.host.signedIn())
            assertNotNull("afterSignIn() deve popolare il profilo", ctrl.state.value.profile)
            assertNotNull("pendingRecoveryCode deve restare su disco", phone.host.custody.pendingRecoveryCode())
            assertTrue(ctrl.state.value.hasPendingCode)
            assertFalse(ctrl.state.value.needsDoor)
            assertTrue(ctrl.state.value.encryptionOffer)
            assertEquals(R.string.hub_offline, ctrl.state.value.notice)
        }

        // 2) login passkey senza PRF con caduta rete su POST /v1/recovery.
        run {
            val server = HubTestServer().apply { dropAfter = "POST /v1/recovery" }
            val phone = phone(server)
            val outcome = phone.host.controller.perform { phone.host.controller.login(TestCredentials(prf = false)) }
            assertNotNull("login non deve fallire in perform() se cade l'avvio automatico E2E", outcome)
            assertNotNull(phone.host.signedIn())
            assertNotNull(phone.host.controller.state.value.profile)
            assertNotNull(phone.host.custody.pendingRecoveryCode())
            assertTrue(phone.host.controller.state.value.hasPendingCode)
            assertFalse(phone.host.controller.state.value.needsDoor)
            assertEquals(R.string.hub_offline, phone.host.controller.state.value.notice)
        }

        // 3) register senza PRF con caduta rete su POST /v1/recovery: adopt + afterSignIn completano.
        run {
            val server = HubTestServer().apply { dropAfter = "POST /v1/recovery" }
            val phone = phone(server)
            val outcome = phone.host.controller.perform {
                phone.host.controller.register("Alice", 2000, TestCredentials(prf = false))
            }
            assertNotNull("register non deve fallire in perform() se cade l'avvio automatico E2E", outcome)
            assertNotNull(phone.host.signedIn())
            assertNotNull("register deve eseguire afterSignIn() anche se auto-E2E fallisce", phone.host.controller.state.value.profile)
            assertNotNull(phone.host.custody.pendingRecoveryCode())
            assertTrue(phone.host.controller.state.value.hasPendingCode)
            assertFalse(phone.host.controller.state.value.needsDoor)
            assertEquals(R.string.hub_offline, phone.host.controller.state.value.notice)
        }

        // 4) addPasskey da sessione RECOVERY con caduta rete su POST /v1/recovery: promote + refreshProfile completano.
        run {
            val server = HubTestServer()
            val phone = phone(server)
            phone.host.session.adopt(loginPayload(kind = SessionKind.RECOVERY.wire), "Test Person", app.packageName)
            server.dropAfter = "POST /v1/recovery"
            val outcome = phone.host.controller.perform {
                phone.host.controller.addPasskey("Nuova", TestCredentials(prf = false))
            }
            assertNotNull("addPasskey non deve fallire dopo promote() se cade auto-E2E", outcome)
            assertEquals(SessionKind.FULL, phone.host.signedIn()?.kind)
            assertNotNull("refreshProfile() deve essere eseguito", phone.host.controller.state.value.profile)
            assertNotNull(phone.host.custody.pendingRecoveryCode())
            assertTrue(phone.host.controller.state.value.hasPendingCode)
            assertFalse(phone.host.controller.state.value.needsDoor)
            assertEquals(R.string.hub_offline, phone.host.controller.state.value.notice)
        }

        // 5) linkGoogle da sessione RECOVERY con caduta rete su POST /v1/recovery: promote + refreshProfile completano.
        run {
            val server = HubTestServer()
            val phone = phone(server)
            val ctrl = StoreAccountController(phone.host, "test-client")
            phone.host.session.adopt(loginPayload(kind = SessionKind.RECOVERY.wire), "Test Person", app.packageName)
            server.dropAfter = "POST /v1/recovery"
            val outcome = ctrl.perform { ctrl.linkGoogle(TestCredentials(prf = false)) }
            assertNotNull("linkGoogle non deve fallire dopo promote() se cade auto-E2E", outcome)
            assertEquals(SessionKind.FULL, phone.host.signedIn()?.kind)
            assertNotNull("refreshProfile() deve essere eseguito", ctrl.state.value.profile)
            assertNotNull(phone.host.custody.pendingRecoveryCode())
            assertTrue(ctrl.state.value.hasPendingCode)
            assertFalse(ctrl.state.value.needsDoor)
            assertEquals(R.string.hub_offline, ctrl.state.value.notice)
        }
    }

    @Test
    fun custodyKeyLostWithResidualPendingFileAndE2eDisabledNeverSetsNeedsDoorAndAllowsEncryptionStart() = runBlocking {
        // Caso A: in-sospeso.bin residuo + MOTHER invalidata + server con e2e.enabled = false -> pulisce e riparte pulito.
        run {
            val server = HubTestServer()
            val phone = phone(server)
            phone.signIn()
            server.dropAfter = "POST /v1/recovery"
            assertNull(phone.host.controller.perform { phone.host.controller.startEncryption(TestCredentials(prf = false)) })
            assertNotNull(phone.host.custody.pendingRecoveryCode())
            assertFalse(phone.host.keyring.hasCustody)

            // Simula invalidazione della chiave MOTHER del Keystore lasciando in-sospeso.bin su disco.
            phone.custody.invalidate(KeyClass.MOTHER)
            val ctrl = StoreAccountController(phone.host, "test-client")
            val outcome = ctrl.perform { ctrl.googleLogin(TestCredentials(prf = false)) }
            assertNotNull("googleLogin deve riuscire anche con in-sospeso.bin illeggibile e e2e.enabled=false", outcome)
            assertFalse("needsDoor non deve MAI essere true quando e2e.enabled=false", ctrl.state.value.needsDoor)
            assertTrue("Con chiave rigenerabile la cifratura deve poter partire pulitamente", phone.host.keyring.hasCustody)
            assertNotNull(phone.host.custody.pendingRecoveryCode())
            assertFalse(ctrl.state.value.encryptionOffer)
        }

        // Caso B: chiave MOTHER permanentemente persa anche su seal() con e2e.enabled = false -> needsDoor resta false e
        // encryptionOffer resta true così il pulsante «Avvia cifratura» in SecurityPage/RecoveryCodePage resta attivo!
        run {
            val server = HubTestServer()
            val delegate = MemoryCustodyVault()
            var motherPermanentlyLost = false
            val brokenMotherVault = object : CustodyVault {
                override fun seal(keyClass: KeyClass, plaintext: ByteArray, aad: ByteArray): ByteArray {
                    if (motherPermanentlyLost && keyClass == KeyClass.MOTHER) throw CustodyKeyLostException(keyClass)
                    return delegate.seal(keyClass, plaintext, aad)
                }

                override fun open(keyClass: KeyClass, sealed: ByteArray, aad: ByteArray): ByteArray {
                    if (motherPermanentlyLost && keyClass == KeyClass.MOTHER) throw CustodyKeyLostException(keyClass)
                    return delegate.open(keyClass, sealed, aad)
                }

                override fun destroy() = delegate.destroy()
            }
            val host = StoreAccountHost.forTesting(
                context = app,
                http = server,
                custodyVault = brokenMotherVault,
                placesVault = MemoryCustodyVault(),
                deviceKey = dev.antigravity.fluidengine.account.host.testing.SoftwareDeviceKey(),
                root = folder.newFolder(),
                policy = AppPolicy(devBuild = true),
                scope = this,
                chatGrantsVault = MemoryCustodyVault(),
            )
            host.session.adopt(loginPayload(), "Test Person", app.packageName)
            server.dropAfter = "POST /v1/recovery"
            assertNull(host.controller.perform { host.controller.startEncryption(TestCredentials(prf = false)) })
            assertNotNull(host.custody.pendingRecoveryCode())

            motherPermanentlyLost = true
            val ctrl = StoreAccountController(host, "test-client")
            val loginOutcome = ctrl.perform { ctrl.googleLogin(TestCredentials(prf = false)) }
            assertNotNull("googleLogin deve completare anche se MOTHER è persa con e2e.enabled=false", loginOutcome)
            assertNotNull(host.signedIn())
            assertNotNull(ctrl.state.value.profile)
            assertFalse("needsDoor deve restare false con e2e.enabled=false", ctrl.state.value.needsDoor)
            assertTrue("encryptionOffer deve restare true (pulsante avvio cifratura attivo)", ctrl.state.value.encryptionOffer)

            // Anche un tentativo manuale da RecoveryCodePage non deve mai mettere needsDoor=true con e2e.enabled=false.
            assertNull(ctrl.perform { ctrl.startEncryption(TestCredentials(prf = false)) })
            assertFalse(ctrl.state.value.needsDoor)
            assertTrue(ctrl.state.value.encryptionOffer)
        }
    }

    @Test
    fun custodyLockedDuringRegisterWithoutPrfCompletesAdoptAndAfterSignInCleanly() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        // Madre bloccata mentre DELIVERY è aperta: adopt() riesce, auto-E2E prende CustodyLockedException.
        phone.custody.locked = true
        val outcome = phone.host.controller.perform {
            phone.host.controller.register("Alice", 2000, TestCredentials(prf = false))
        }
        assertNotNull("register senza PRF con MOTHER bloccata non deve fallire in perform()", outcome)
        assertNotNull(phone.host.signedIn())
        assertNotNull("afterSignIn() deve completare e popolare profile", phone.host.controller.state.value.profile)
        assertFalse(phone.host.keyring.hasCustody)
        assertFalse(phone.host.controller.state.value.needsDoor)
        assertTrue(phone.host.controller.state.value.encryptionOffer)
        assertEquals(R.string.hub_backup_needs_keys, phone.host.controller.state.value.notice)
    }

    // ── Revisione F10.9 · Difetto 2 (MEDIO-ALTO): goAsync() nel fallback cold-start di PackageInstallResultReceiver ──

    @Test
    fun packageInstallResultReceiverColdStartFallbackUsesGoAsyncAndFinishesPendingResult() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        app.testHost = phone.host
        phone.signIn()
        phone.host.controller.startEncryption(TestCredentials(prf = false))
        phone.notifications.clear()
        val sealsBefore = phone.custody.sealedCount[KeyClass.DELIVERY] ?: 0

        val receiver = PackageInstallResultReceiver()
        val resultType = BroadcastReceiver.PendingResult::class.java
        val pendingResult = resultType.getDeclaredConstructor().newInstance()
        BroadcastReceiver::class.java.getMethod("setPendingResult", resultType).invoke(receiver, pendingResult)

        // Sessione non registrata -> PackageInstallSessionRegistry.emit ritorna false (fallback cold-start).
        val intent = Intent(PackageInstallResultReceiver.ACTION_INSTALL_STATUS).apply {
            putExtra(PackageInstallResultReceiver.EXTRA_SESSION_ID, 987_654)
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)
            putExtra(PackageInstallResultReceiver.EXTRA_PACKAGE_NAME, AppPolicy.ARCHIVE)
        }
        receiver.onReceive(app, intent)

        assertTrue("Il fallback cold-start deve acquisire goAsync()", shadowOf(receiver).wentAsync())
        val completion = Shadow.extract<ShadowBroadcastPendingResult>(pendingResult).future
        completion.get(5, TimeUnit.SECONDS)
        assertTrue("PendingResult.finish() deve essere stato invocato nel finally", completion.isDone)
        assertTrue(
            "Il fallback cold-start deve completare refreshWorkKeys() e mandare What.KEYS",
            awaitUntil { phone.notifications.any { AccountProtocol.What.KEYS in it } },
        )
        assertTrue((phone.custody.sealedCount[KeyClass.DELIVERY] ?: 0) > sealsBefore)
    }

    // ── Revisione F10.9 · Note minori N1, N2, N3, N4 ────────────────────────────────────────────────────────────────

    @Test
    fun minorNotesN1N2N3N4AreClosedCleanly() = runBlocking {
        val storeSig = Signature("cafe")
        installReceiverPackage(app.packageName, storeSig)
        installReceiverPackage("${AppPolicy.STORE}.dev", storeSig)
        installReceiverPackage(AppPolicy.ARCHIVE, storeSig)
        installReceiverPackage("${AppPolicy.ARCHIVE}.debug", storeSig)

        // N1: `${AppPolicy.STORE}.dev` deve essere ignorato da onSyncDataBell anche con devBuild = true.
        val server = HubTestServer()
        val phone = phone(server)
        app.testHost = phone.host
        phone.signIn()
        shadowOf(app).clearBroadcastIntents()
        app.onBell(mapOf("k" to "sync.data", "package" to "${AppPolicy.STORE}.dev"))
        assertTrue("N1: ${AppPolicy.STORE}.dev non deve mai ricevere notifySyncData", sentChangedBroadcasts().isEmpty())

        // N2: con devBuild = true e sia canonico sia `.debug` installati, entrambi ricevono sync.data.
        shadowOf(app).clearBroadcastIntents()
        app.onBell(mapOf("k" to "sync.data", "package" to AppPolicy.ARCHIVE))
        assertEquals(
            setOf(AppPolicy.ARCHIVE, "${AppPolicy.ARCHIVE}.debug"),
            sentChangedBroadcasts().mapNotNull { it.`package` }.toSet(),
        )

        // N3: addPasskey da sessione RECOVERY con PRF sincronizzata ma pendingRecoveryCode già presente su disco
        // deve riprendere il codice pendente invece di sovrascriverlo con un ramo PRF-only.
        run {
            val n3Server = HubTestServer()
            val n3Phone = phone(n3Server)
            n3Phone.host.session.adopt(loginPayload(kind = SessionKind.RECOVERY.wire), "Test Person", app.packageName)
            n3Server.dropAfter = "POST /v1/recovery"
            assertNull(n3Phone.host.controller.perform { n3Phone.host.controller.startEncryption(TestCredentials(prf = false)) })
            val pending = checkNotNull(n3Phone.host.custody.pendingRecoveryCode())
            assertFalse(n3Phone.host.keyring.hasCustody)

            n3Phone.host.controller.addPasskey("Passkey PRF", TestCredentials(prf = true))
            assertTrue(n3Phone.host.keyring.hasCustody)
            assertEquals("N3: addPasskey deve riprendere il codice pendente", pending, n3Phone.host.custody.pendingRecoveryCode())
            assertEquals(pending, n3Phone.host.controller.state.value.activeRecoveryCode)
        }

        // N4: refreshWorkKeysAndNotify(force = false) su custodia già aggiornata deve restituire UpToDate.
        phone.host.controller.startEncryption(TestCredentials(prf = false))
        val repeatedOutcome = phone.host.refreshWorkKeysAndNotify(force = false)
        assertEquals("N4: una custodia già aggiornata deve restituire UpToDate", WorkKeysRefreshOutcome.UpToDate, repeatedOutcome)
    }

    internal companion object {
        const val ARCHIVE_UID = 29_101
        const val KEYBOARD_UID = 29_102
    }
}
