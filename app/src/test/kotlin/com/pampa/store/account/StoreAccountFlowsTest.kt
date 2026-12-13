package com.pampa.store.account

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.R
import com.pampa.store.StoreDeepLinks
import com.pampa.store.StoreDestination
import com.pampa.store.StoreEngineFixture
import com.pampa.store.fixtureApp
import com.pampa.store.data.AccentPresetId
import com.pampa.store.data.AppThemeMode
import com.pampa.store.data.StorePersistence
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.custody.AppKeyPurpose
import dev.antigravity.fluidengine.account.host.custody.DoorSecret
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import dev.antigravity.fluidengine.account.host.custody.StorePrf
import dev.antigravity.fluidengine.account.host.TransferEndedException
import dev.antigravity.fluidengine.account.host.server.AccountHeaders
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.account.host.sync.StoreSyncResult
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AccountTestApplication::class)
class StoreAccountFlowsTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private fun CoroutineScope.phone(server: HubTestServer) = TestPhone(app, folder.newFolder(), server, this)

    @Test
    fun passkeysRegisterAndLogInWithPrfButNeverSendTheOutput() = runBlocking {
        val server = HubTestServer()
        val old = phone(server)
        val credentials = TestCredentials(true)
        old.host.controller.register("Test Person", true, credentials)
        assertTrue(old.host.keyring.hasCustody)
        assertTrue(old.schedule.last())
        val request = server.requests.first { it.path.endsWith("register/options") }
        val fields = AccountProtocol.parse(request.body!!.decodeToString())!!
        assertTrue(fields.flag("ageConfirmed"))
        assertEquals("Test Person", fields.text("displayName"))

        val new = phone(server)
        server.nextDevice = SecondDevice
        new.host.controller.login(credentials)
        assertEquals("Test Person", new.host.signedIn()?.displayName)
        assertTrue(new.host.keyring.hasCustody)
        assertEquals(DoorSecret.deviceDoorId(SecondDevice), new.host.keyring.loadCustody()?.deviceDoorId)
        assertArrayEquals(
            old.host.keyring.workKeys(AppPolicy.STORE, AppKeyPurpose.BACKUP)!!.keys.getValue(1),
            new.host.keyring.workKeys(AppPolicy.STORE, AppKeyPurpose.BACKUP)!!.keys.getValue(1),
        )
        assertEquals(1, credentials.creations)
        assertEquals(1, credentials.assertions)
        assertTrue(server.requests.all { request ->
            request.body?.decodeToString()?.let { credentials.first !in it && !StorePrf.leaksPrfOutput(it) } != false
        })
        assertTrue(server.requests.all { it.headers.containsKey(AccountHeaders.STORE_VERSION) })
    }

    @Test
    fun googleDisabledTouchesNeitherNetworkNorCredentialsAndEnabledSupportsSignInAndLink() = runBlocking {
        val server = HubTestServer()
        val store = phone(server)
        val credentials = TestCredentials(false)
        val disabled = StoreAccountController(store.host, "")
        assertFalse(disabled.googleEnabled)
        assertNull(disabled.perform { disabled.googleLogin(credentials) })
        assertEquals(R.string.hub_google_disabled, disabled.state.value.notice)
        assertEquals(0, credentials.googleCalls)
        assertTrue(server.requests.isEmpty())

        val enabled = StoreAccountController(store.host, "test-client")
        assertTrue(enabled.googleEnabled)
        enabled.googleLogin(credentials)
        enabled.linkGoogle(credentials)
        assertEquals(2, credentials.googleCalls)
        assertEquals(2, server.requests.count { it.path == "/v1/google/nonce" })
        assertTrue(server.requests.single { it.path == "/v1/google/link" }.headers.containsKey(AccountHeaders.IDEMPOTENCY_KEY))
    }

    @Test
    fun recoveryRedeemSendsOnlyDerivedAuthAndAddingAPasskeyPromotesTheDevice() = runBlocking {
        val server = HubTestServer()
        val old = phone(server)
        old.signIn()
        val code = RecoveryCode.generate()
        old.host.custody.startEncryption(code)
        val new = phone(server)
        server.nextDevice = SecondDevice
        new.host.controller.recoveryLogin(code.display)
        val redeemed = server.requests.single { it.path == "/v1/recovery/redeem" }.body!!.decodeToString()
        assertFalse(redeemed.contains(code.display))
        assertEquals(code.auth, AccountProtocol.parse(redeemed)?.text("auth"))
        assertEquals(SessionKind.RECOVERY, new.host.signedIn()?.kind)
        assertNull(new.host.keyring.loadCustody()?.deviceDoorId)
        new.host.controller.addPasskey("Test passkey", TestCredentials())
        assertEquals(SessionKind.FULL, new.host.signedIn()?.kind)
        assertEquals(DoorSecret.deviceDoorId(SecondDevice), new.host.keyring.loadCustody()?.deviceDoorId)
        assertTrue(server.requests.any { it.path == "/v1/keys/doors/device:$SecondDevice" })
    }

    @Test
    fun firstEncryptionResumesSameCodeAndIdempotencyAfterNetworkLossAndRestart() = runBlocking {
        val server = HubTestServer()
        val store = phone(server)
        store.signIn()
        val credentials = TestCredentials(false)
        server.dropAfter = "POST /v1/recovery"
        val firstHost = store.host
        assertNull(firstHost.controller.perform { firstHost.controller.startEncryption(credentials) })
        val pending = checkNotNull(firstHost.custody.pendingRecoveryCode())
        assertFalse(firstHost.keyring.hasCustody)
        store.restart()
        val resumed = store.host.controller.startEncryption(credentials)
        assertEquals(pending, resumed)
        val registrations = server.requests.filter { it.method == "POST" && it.path == "/v1/recovery" }
        assertEquals(2, registrations.size)
        assertArrayEquals(registrations.first().body, registrations.last().body)
        assertEquals(registrations.first().headers[AccountHeaders.IDEMPOTENCY_KEY], registrations.last().headers[AccountHeaders.IDEMPOTENCY_KEY])
        assertTrue(store.host.keyring.hasCustody)
        assertEquals(pending, store.host.custody.pendingRecoveryCode())
        store.host.controller.recoveryCodeSeen()
        assertNull(store.host.custody.pendingRecoveryCode())
    }

    @Test
    fun interruptedPrfEnrollmentKeepsTheEpochWhenRecoveryCodeIsAddedAfterRestart() = runBlocking {
        val server = HubTestServer()
        val store = phone(server)
        val credentials = TestCredentials()
        server.dropAfter = "POST /v1/keys/epochs"
        val firstHost = store.host
        assertNotNull(firstHost.controller.perform { firstHost.controller.register("Test Person", true, credentials) })
        assertNotNull(firstHost.signedIn())
        assertNotNull(firstHost.controller.state.value.profile)
        assertEquals(R.string.hub_offline, firstHost.controller.state.value.notice)
        assertFalse(firstHost.keyring.hasCustody)
        assertNull(firstHost.custody.pendingRecoveryCode())

        store.restart()
        val code = store.host.controller.startEncryption(credentials)
        assertTrue(store.host.keyring.hasCustody)
        assertEquals(code, store.host.custody.pendingRecoveryCode())
        assertEquals(1, server.requests.count { it.method == "POST" && it.path == "/v1/keys/epochs" })
    }

    @Test
    fun strongActionRetriesOnceWithSameIdempotencyAndWaitingCanBeCancelled() = runBlocking {
        val server = HubTestServer()
        val store = phone(server)
        store.signIn()
        val controller = store.host.controller
        val credentials = TestCredentials()
        server.strongRoute = "DELETE /v1/account"
        controller.change("DELETE", "/v1/account", credentials, strong = true)
        val relevant = server.requests.filter { it.path == "/v1/account" || it.path.startsWith("/v1/reauth/") }
        assertEquals(listOf("/v1/account", "/v1/reauth/options", "/v1/reauth/verify", "/v1/account"), relevant.map { it.path })
        assertEquals(relevant.first().headers[AccountHeaders.IDEMPOTENCY_KEY], relevant.last().headers[AccountHeaders.IDEMPOTENCY_KEY])
        assertEquals(1, credentials.assertions)

        server.waitRoute = "DELETE /v1/account"
        assertNull(controller.perform { controller.change("DELETE", "/v1/account", credentials, strong = true) })
        val waiting = checkNotNull(controller.state.value.wait)
        assertEquals(86_400_000L, waiting.executeAt)
        controller.cancelPending(waiting, credentials)
        assertNull(controller.state.value.wait)
        assertTrue(server.requests.any { it.method == "DELETE" && it.path == "/v1/pending/pnd_test" })
    }

    @Test
    fun qrTransferOpensNewDeviceAndRefusalReturnsTheSuspiciousDevice() = runBlocking {
        val server = HubTestServer()
        val old = phone(server)
        val new = phone(server)
        old.signIn()
        new.signIn(SecondDevice)
        old.host.custody.startEncryption(RecoveryCode.generate())

        val offer = new.host.controller.beginTransfer()
        val confirmation = old.host.controller.inspectTransfer(offer.qr)
        assertEquals("New phone", confirmation.deviceName)
        old.host.controller.confirmTransfer(confirmation, TestCredentials())
        confirmation.forget()
        new.host.controller.awaitTransfer(offer)
        assertTrue(new.host.keyring.hasCustody)
        assertEquals(DoorSecret.deviceDoorId(SecondDevice), new.host.keyring.loadCustody()?.deviceDoorId)
        assertTrue(server.requests.any { it.path.endsWith("/received") })
        assertFalse(server.requests.any { request ->
            val body = AccountProtocol.parse(request.body?.decodeToString())
            request.path.startsWith("/v1/keys/transfers") && (body?.containsKey("N") == true || body?.containsKey("s") == true)
        })

        val refused = new.host.controller.beginTransfer()
        val unexpected = old.host.controller.inspectTransfer(refused.qr)
        assertEquals(SecondDevice, old.host.controller.refuseTransfer(unexpected))
        unexpected.forget()
        val failure = runCatching { new.host.controller.awaitTransfer(refused) }.exceptionOrNull()
        assertTrue(failure is TransferEndedException)
        assertTrue(runCatching { refused.qr }.isFailure)
    }

    @Test
    fun appearanceRoundTripsInItalianWithoutRestampingRemoteChanges() = runBlocking {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ITALY)
            val server = HubTestServer()
            val store = phone(server)
            store.signIn()
            val bridge = store.host.appearance
            assertTrue(bridge.update {
                it.copy(themeMode = AppThemeMode.DARK.name, accentPreset = AccentPresetId.ION_BLUE.storageName, glassPreference = 0.365f)
            })
            assertEquals("0.73", StorePersistence(app).preferences.first().sharedAppearance()["appearance.glass"])
            assertEquals("#0a6bff", store.host.appearanceStore.snapshot().global["appearance.accent"])
            bridge.synchronize()
            val nextHlc = "${System.currentTimeMillis() + 5000}-00000-testremote"
            server.remotePrefs = Json.parseToJsonElement("""[
                {"scope":"global","key":"appearance.mode","value":"light","hlc":"$nextHlc"},
                {"scope":"global","key":"appearance.accent","value":"#123456","hlc":"$nextHlc"},
                {"scope":"global","key":"appearance.glass","value":0.42,"hlc":"$nextHlc"}
            ]""") as JsonArray
            val result = bridge.synchronize() as StoreSyncResult.Ok
            assertTrue(result.changed)
            val prefs = StorePersistence(app).preferences.first()
            assertEquals("LIGHT", prefs.themeMode)
            assertEquals("#123456", prefs.accentPreset)
            assertEquals(0.21f, prefs.glassPreference!!, 0.0001f)
            assertTrue(store.host.appearanceStore.pending().isEmpty())
            assertEquals(1, server.requests.count { it.method == "POST" && it.path == "/v1/prefs" })
            assertTrue(store.notifications.any { "appearance" in it })
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun backupUsesCanonicalStoreIdentityEvenInDebugAndReadsAppsFromLatestVolume() = runBlocking {
        val server = HubTestServer()
        val store = phone(server)
        val selected = "dev.pampa.fluidweather"
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = selected
            applicationInfo = ApplicationInfo().also { it.packageName = selected }
        })
        store.signIn()
        store.host.custody.startEncryption(RecoveryCode.generate())
        assertTrue(store.host.runBackup() is dev.antigravity.fluidengine.account.host.backup.StoreBackupJob.Outcome.Uploaded)
        assertEquals(setOf(selected), store.host.controller.restorePackages())
        assertTrue(server.requests.any { it.method == "POST" && it.path == "/v1/apps/com.pampa.store/token" })
        assertTrue(server.requests.any { it.method == "GET" && it.path == "/v1/backups/1" })
        assertFalse(server.requests.any { "com.pampa.store.debug/token" in it.path })
    }

    @Test
    fun restoreQueuesOnlySelectedPackagesStillAvailableAndNotInstalled() = runBlocking {
        val missing = fixtureApp("fluidweather")
        val installed = fixtureApp("pampai")
        val notSelected = fixtureApp("mail")
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = installed.packageName
            versionName = "1.0"
            applicationInfo = ApplicationInfo().also { it.packageName = installed.packageName }
        })
        StoreEngineFixture(app, listOf(missing, installed, notSelected)).use { fixture ->
            fixture.catalogReady()
            val packages = setOf(missing.packageName, installed.packageName, "dev.pampa.outsidecatalog")
            val candidates = fixture.engine.uiState.value.apps.restoreCandidates(packages)
            assertEquals(listOf(missing.packageName), candidates.map { it.entry.packageName })
            fixture.engine.enqueueRestoredApps(packages)
            assertEquals(listOf(missing.id), fixture.engine.uiState.value.updateQueue.map { it.appId })
        }
    }

    @Test
    fun everyAccountDeepLinkEncodesTheRequestedHubPage() {
        for (page in StoreDestination.AccountSection.entries) {
            val intent = Intent(AccountProtocol.ACTION_OPEN).putExtra(AccountProtocol.EXTRA_SECTION, page.section)
            assertEquals(page, StoreDeepLinks.openDestination(intent))
            assertEquals(page, StoreDeepLinks.destination(Intent(Intent.ACTION_VIEW, StoreDeepLinks.uri(page))))
        }
    }

    @Test
    fun resetFromNeedsDoorWorksWithoutPriorCustodyOrPrfAndIssuesNewRecoveryCode() = runBlocking {
        val server = HubTestServer()
        val old = phone(server)
        old.signIn()
        val oldCode = RecoveryCode.generate()
        old.host.custody.startEncryption(oldCode)

        // Telefono nuovo entrato solo con Google (nessuna passkey PRF, nessuna custodia locale).
        val fresh = phone(server)
        server.nextDevice = SecondDevice
        val googleOnly = StoreAccountController(fresh.host, "test-client")
        val noPrfCreds = TestCredentials(prf = false)
        googleOnly.googleLogin(noPrfCreds)
        assertEquals("Test Person", fresh.host.signedIn()?.displayName)
        assertTrue(googleOnly.state.value.needsDoor)
        assertFalse(fresh.host.keyring.hasCustody)

        val newCode = checkNotNull(googleOnly.reset(noPrfCreds))
        assertNotEquals(oldCode, newCode)
        assertEquals(newCode, googleOnly.state.value.activeRecoveryCode)
        assertEquals(newCode.auth, server.lastRecoveryAuth)
        assertTrue(fresh.host.keyring.hasCustody)
        assertFalse(googleOnly.state.value.needsDoor)
        assertEquals(2, fresh.host.keyring.loadCustody()?.rootOfChain())
        assertTrue(server.requests.any { it.method == "POST" && it.path == "/v1/keys/reset" })
        // Il nuovo codice apre davvero la nuova catena sul server; il vecchio no.
        val view = fresh.host.custody.keysView()
        assertEquals(2, view.epoch)
        assertNotNull(dev.antigravity.fluidengine.account.host.custody.KeyCustody.openWithDoor(TestAccount, view, DoorSecret.recovery(newCode)))
        assertTrue(runCatching {
            dev.antigravity.fluidengine.account.host.custody.KeyCustody.openWithDoor(TestAccount, view, DoorSecret.recovery(oldCode))
        }.isFailure)
        googleOnly.recoveryCodeSeen()
        assertNull(googleOnly.state.value.activeRecoveryCode)

        // Percorso 2: account con passkey PRF sincronizzata ma SENZA recovery_codes -> reset usa porta prf: e torna null.
        val prfServer = HubTestServer()
        val prfPhone = phone(prfServer)
        val prfCreds = TestCredentials(prf = true)
        prfPhone.signIn()
        val pk = prfCreds.passkey("""{"challenge":"dGVzdA"}""", create = true)
        prfPhone.host.custody.startEncryption(null, listOf(StorePrf.door(pk)))
        assertFalse(prfServer.recoveryAuthorized)
        val prfFresh = phone(prfServer)
        prfServer.nextDevice = SecondDevice
        val prfCtrl = StoreAccountController(prfFresh.host, "test-client")
        prfCtrl.googleLogin(prfCreds)
        assertTrue(prfCtrl.state.value.needsDoor)
        assertNull(prfCtrl.reset(prfCreds))
        assertTrue(prfFresh.host.keyring.hasCustody)
        assertFalse(prfCtrl.state.value.needsDoor)
        assertEquals(2, prfFresh.host.custody.keysView().epoch)
    }

    @Test
    fun removeDoorHandles202WaitingCancelAndReconciliationBeforeCatchUp() = runBlocking {
        val server = HubTestServer()
        val store = phone(server)
        store.signIn()
        val code = RecoveryCode.generate()
        val creds = TestCredentials(prf = true)
        val passkey = creds.passkey("""{"challenge":"dGVzdA"}""", create = true)
        store.host.custody.startEncryption(code, listOf(StorePrf.door(passkey)))

        // Caso 1: 202 waiting poi annullato -> la porta resta conosciuta.
        server.waitRoute = "DELETE /v1/recovery"
        assertNull(store.host.controller.perform {
            store.host.controller.removeDoor("/v1/recovery", DoorSecret.RECOVERY_DOOR, creds)
        })
        val wait = checkNotNull(store.host.controller.state.value.wait)
        assertTrue(store.host.pendingDoorRemovals(TestAccount).containsValue(DoorSecret.RECOVERY_DOOR))
        store.host.controller.cancelPending(wait, creds)
        assertTrue(store.host.pendingDoorRemovals(TestAccount).isEmpty())

        // Caso 2: 202 waiting eseguito dopo 24h sul server -> riconcilia prima di catchUp, niente CustodyTamperedException.
        assertNull(store.host.controller.perform {
            store.host.controller.removeDoor("/v1/recovery", DoorSecret.RECOVERY_DOOR, creds)
        })
        server.waitRoute = null
        server.doors.remove(DoorSecret.RECOVERY_DOOR)
        server.recoveryAuthorized = false
        store.host.controller.resume()
        // Attendiamo il completamento del resume lanciato su host.scope
        var waited = 0
        while (store.host.pendingDoorRemovals(TestAccount).isNotEmpty() && waited < 50) {
            kotlinx.coroutines.delay(20)
            waited++
        }
        assertTrue(store.host.pendingDoorRemovals(TestAccount).isEmpty())
        assertFalse(store.host.controller.state.value.tampered)
        assertFalse(DoorSecret.RECOVERY_DOOR in store.host.keyring.loadCustody()!!.knownDoors)

        // Caso 3: DELETE /v1/passkeys/{id} rimuove prf:<credId> lato server atomicamente; lo Store NON chiama DELETE /v1/keys/doors/prf:...
        val prfDoorId = "prf:${passkey.credentialId}"
        assertTrue(server.doors.containsKey(prfDoorId))
        store.host.controller.removeDoor("/v1/passkeys/pk_1", prfDoorId, creds)
        assertFalse(server.requests.any { it.method == "DELETE" && it.path.startsWith("/v1/keys/doors/prf") })
        assertFalse(server.doors.containsKey(prfDoorId))
        assertFalse(prfDoorId in store.host.keyring.loadCustody()!!.knownDoors)
    }

    @Test
    fun revokingCurrentDeviceSignsOutVoluntarilyWhileRevokedLogoutWipesPlaces() = runBlocking {
        val server = HubTestServer()
        val store = phone(server)
        store.signIn(FirstDevice)
        store.host.preparePlaces()
        store.host.placesStore.put(null, dev.antigravity.fluidengine.account.Place("home", "Casa", dev.antigravity.fluidengine.account.Place.HOME, 43.7, 11.2))
        store.notifications.clear()

        // Revocare il dispositivo corrente = uscita volontaria: i luoghi restano, nessun wiped.
        store.host.controller.revokeDevice(FirstDevice, TestCredentials())
        assertNull(store.host.signedIn())
        assertEquals(0L, store.host.session.lastRemoteExit)
        assertFalse(store.notifications.any { "wiped" in it })
        assertEquals(1, store.host.placesStore.all().size)

        // Se invece /v1/session/logout risponde 401 session_revoked con motivo lost -> uscita REMOTE e luoghi cancellati.
        store.signIn(FirstDevice)
        store.notifications.clear()
        server.logoutRevokedReason = "lost"
        store.host.controller.signOut()
        assertNull(store.host.signedIn())
        assertTrue(store.host.session.lastRemoteExit > 0L)
        assertTrue(store.notifications.any { "wiped" in it })
        assertTrue(store.host.placesStore.all().isEmpty())
    }

    @Test
    fun recoveryFlagPersistsAcrossColdStartAndTamperedShowsDedicatedSecurityNotice() = runBlocking {
        val server = HubTestServer()
        val store = phone(server)
        store.signIn()
        store.host.controller.startEncryption(TestCredentials(prf = false))
        assertTrue(store.host.protocol.handle("dev.pampa.pampai", AccountProtocol.METHOD_STATE, null).flag("recovery"))

        // Cold start (restart senza chiamare refreshProfile): il provider sa già recovery=true.
        store.restart()
        assertTrue(store.host.protocol.handle("dev.pampa.pampai", AccountProtocol.METHOD_STATE, null).flag("recovery"))

        // Manomissione del server su GET /v1/keys -> avviso dedicato hub_custody_tampered.
        server.tamperKeys = true
        assertNull(store.host.controller.perform { store.host.custody.catchUp() })
        assertTrue(store.host.controller.state.value.tampered)
        assertEquals(R.string.hub_custody_tampered, store.host.controller.state.value.notice)
    }

    @Test
    fun confirmTransferUsesSnapshotAndPollSessionDoesNotHoldGlobalBusyFlag() = runBlocking {
        val server = HubTestServer()
        val old = phone(server)
        val new = phone(server)
        old.signIn()
        new.signIn(SecondDevice)
        old.host.custody.startEncryption(RecoveryCode.generate())

        val offer = new.host.controller.beginTransfer()
        val confirmation = old.host.controller.inspectTransfer(offer.qr)
        // Anche confermando e poi dimenticando subito il QR, il passaggio riesce.
        old.host.controller.confirmTransfer(confirmation, TestCredentials())
        confirmation.forget()
        assertTrue(new.host.controller.pollTransferSession(offer))
        assertFalse(new.host.controller.state.value.busy)
        assertFalse(new.host.controller.state.value.transferPolling)
        assertTrue(new.host.keyring.hasCustody)
    }

    @Test
    fun resetResumesWithSameIdempotencyKeyAfterDroppedResponse() = runBlocking {
        // ST-03 (R36): `CustodyService.reset` salva `CustodyPending` + `Idempotency-Key` prima dell'invio.
        val server = HubTestServer()
        val store = phone(server)
        val creds = TestCredentials(prf = true)
        store.signIn()
        val pk = creds.passkey("""{"challenge":"dGVzdA"}""", create = true)
        store.host.custody.startEncryption(null, listOf(StorePrf.door(pk)))
        val expectedPrfDoorId = StorePrf.door(pk).doorId

        server.dropAfter = "POST /v1/keys/reset"
        assertNull(store.host.controller.perform { store.host.controller.reset(creds) })
        // Il primo tentativo deve essere davvero fallito localmente: epoca locale ancora 1.
        assertEquals(1, store.host.keyring.loadCustody()?.rootOfChain())

        store.restart()
        assertNull(store.host.controller.reset(creds))
        val resets = server.requests.filter { it.method == "POST" && it.path == "/v1/keys/reset" }
        assertEquals(2, resets.size)
        assertArrayEquals(resets.first().body, resets.last().body)
        assertEquals(
            resets.first().headers[AccountHeaders.IDEMPOTENCY_KEY],
            resets.last().headers[AccountHeaders.IDEMPOTENCY_KEY],
        )
        assertEquals(2, store.host.custody.keysView().epoch)
        assertEquals(2, store.host.keyring.loadCustody()?.rootOfChain())
        assertNotNull(store.host.custody.keysView().door(expectedPrfDoorId))
    }

    @Test
    fun resetWithoutRecoveryCodeFailsCleanlyAndDoesNotBlockCreateRecoveryCode() = runBlocking {
        // Review ST-03 BLOCCANTE: account con sola passkey PRF (methods.recovery = false) che conferma senza PRF
        // viene fermato prima di CustodyService.reset, così non resta nessun 409 nel CustodyPending.
        val server = HubTestServer()
        val store = phone(server)
        val prfCreds = TestCredentials(prf = true)
        val noPrfCreds = TestCredentials(prf = false)
        store.signIn()
        val pk = prfCreds.passkey("""{"challenge":"dGVzdA"}""", create = true)
        store.host.custody.startEncryption(null, listOf(StorePrf.door(pk)))
        assertFalse(server.recoveryAuthorized)

        assertNull(store.host.controller.perform { store.host.controller.reset(noPrfCreds) })
        assertEquals(R.string.hub_reset_needs_door_or_recovery, store.host.controller.state.value.notice)
        assertTrue(server.requests.none { it.method == "POST" && it.path == "/v1/keys/reset" })
        // `createRecoveryCode` deve funzionare subito senza restare bloccato da un pending di reset.
        val created = store.host.controller.createRecoveryCode(noPrfCreds)
        assertEquals(created.auth, server.lastRecoveryAuth)
        assertTrue(server.recoveryAuthorized)
    }

    @Test
    fun resetResumeFromRecoveryBranchToPrfAddsPrfDoorOnServer() = runBlocking {
        // Review ST-03 ALTO: primo tentativo nel ramo codice interrotto dopo /v1/keys/reset, secondo tentativo con
        // passkey PRF -> il reset ripreso aveva solo la porta codice, quindi `addPrfDoor` aggiunge subito `prf:`.
        val server = HubTestServer()
        val store = phone(server)
        val noPrfCreds = TestCredentials(prf = false)
        val prfCreds = TestCredentials(prf = true)
        store.signIn()
        store.host.custody.startEncryption(RecoveryCode.generate())
        val pk = prfCreds.passkey("""{"challenge":"dGVzdA"}""", create = true)
        val expectedPrfDoor = StorePrf.door(pk)

        server.dropAfter = "POST /v1/keys/reset"
        assertNull(store.host.controller.perform { store.host.controller.reset(noPrfCreds) })
        assertEquals(1, store.host.keyring.loadCustody()?.rootOfChain())

        store.restart()
        assertNull(store.host.controller.reset(prfCreds))
        val view = store.host.custody.keysView()
        assertEquals(2, view.epoch)
        assertNotNull("La porta PRF deve essere aggiunta sul server alla ripresa", view.door(expectedPrfDoor.doorId))
        // N5 · Verifica crittografica reale: la porta PRF sul server si apre davvero con il vero output PRF.
        val reopened = dev.antigravity.fluidengine.account.host.custody.KeyCustody.openWithDoor(TestAccount, view, expectedPrfDoor)
        assertEquals(2, reopened.rootOfChain())
    }

    @Test
    fun resetRecoveryWith202WaitingPreservesPendingCodeAndSecurityWait() = runBlocking {
        // Review ST-03 ALTO/MEDIO: `createRecoveryCode` dopo reset gestisce 202 waiting conservando `pendingRecoveryCode`.
        val server = HubTestServer()
        val old = phone(server)
        old.signIn()
        old.host.custody.startEncryption(RecoveryCode.generate())

        val fresh = phone(server)
        server.nextDevice = SecondDevice
        val ctrl = StoreAccountController(fresh.host, "test-client")
        val noPrfCreds = TestCredentials(prf = false)
        ctrl.googleLogin(noPrfCreds)
        server.waitRoute = "POST /v1/recovery"

        val waitingCode = checkNotNull(ctrl.reset(noPrfCreds))
        assertEquals(waitingCode, fresh.host.custody.pendingRecoveryCode())
        assertEquals(waitingCode, ctrl.state.value.activeRecoveryCode)
        assertNotNull(ctrl.state.value.wait)
        assertEquals(2, fresh.host.keyring.loadCustody()?.rootOfChain())

        ctrl.recoveryCodeSeen()
        assertNull(fresh.host.custody.pendingRecoveryCode())
        assertNull(ctrl.state.value.activeRecoveryCode)
    }

    @Test
    fun updateDisplayNamePersistsSessionAndBroadcastsState() = runBlocking {
        // ST-04 (R36): `AccountSession.updateDisplayName` aggiorna sessione su disco e notifica `"state"` alle app.
        val server = HubTestServer()
        val store = phone(server)
        store.signIn()
        store.notifications.clear()

        assertNull(store.host.controller.perform { store.host.controller.updateDisplayName("a".repeat(81), TestCredentials()) })
        assertEquals(R.string.hub_display_name_invalid, store.host.controller.state.value.notice)

        store.host.controller.updateDisplayName("  Nuovo Nome  ", TestCredentials())
        assertEquals("Nuovo Nome", store.host.signedIn()?.displayName)
        assertTrue(store.notifications.any { "state" in it })
        assertEquals("Nuovo Nome", server.displayName)

        store.restart()
        assertEquals("Nuovo Nome", store.host.signedIn()?.displayName)
    }
}
