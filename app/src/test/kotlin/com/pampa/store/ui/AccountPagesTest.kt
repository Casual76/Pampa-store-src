package com.pampa.store.ui

import android.app.KeyguardManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pampa.store.ComposeHostRule
import com.pampa.store.R
import com.pampa.store.account.AccountCredentials
import com.pampa.store.account.AccountTestApplication
import com.pampa.store.account.PeoplePhone
import com.pampa.store.account.SecondDevice
import com.pampa.store.account.TestCredentials
import com.pampa.store.account.WorkStep
import com.pampa.store.account.methods
import com.pampa.store.account.whileUnreadable
import com.pampa.store.data.StoreUiState
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.people.testing.FakePeopleServer
import dev.antigravity.fluidengine.qr.ProvideFluidQr
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidNotificationHostState
import dev.antigravity.fluidengine.ui.theme.FluidScreenSurface
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Le pagine dell'account dicono una cosa una volta sola, e senza rete dicono che manca la rete. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = AccountTestApplication::class, qualifiers = "it-rIT-w412dp-h1600dp-mdpi")
class AccountPagesTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule(order = 0) val host = ComposeHostRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun cleanup() = scope.cancel()

    @Test
    fun theDeletionIsSaidOnceAndCanBeUndone() {
        val phone = phone(
            """{"displayName":"Ada","status":"deleting","methods":{"passkeys":1,"google":false,"recovery":true},"e2e":{"enabled":true,"keyVersion":1},
            "pending":[{"id":"pnd_1","action":"account.delete","executeAt":${System.currentTimeMillis() + 72_000_000L}}]}""",
        )
        show(phone, Routes.AccountProfile)
        assertEquals(1, count(hasText(text(R.string.hub_restore_account)) and hasClickAction()))
        assertEquals(0, count(hasText(text(R.string.hub_cancel_pending))))
    }

    @Test
    fun anActionWaitingHasOneCardWithItsWayOut() {
        val phone = phone(
            """{"displayName":"Ada","status":"active","methods":{"passkeys":1,"google":false,"recovery":true},"e2e":{"enabled":true,"keyVersion":1},
            "pending":[{"id":"pnd_2","action":"recovery.replace","executeAt":${System.currentTimeMillis() + 72_000_000L}}]}""",
        )
        show(phone, Routes.AccountSecurity)
        assertEquals(0, count(hasTestTag("security-standing")))
        assertEquals(1, count(hasText(text(R.string.hub_cancel_pending)) and hasClickAction()))
    }

    @Test
    fun googleIsNotThereUntilThisVersionCanUseIt() {
        val phone = phone(Active)
        assertFalse(phone.host.controller.googleEnabled)
        show(phone, Routes.AccountMethods)
        assertEquals(0, count(hasText(text(R.string.hub_google))))
        assertEquals(1, count(hasText(text(R.string.hub_add_passkey)) and hasClickAction()))
    }

    @Test
    fun leavingWithoutACodeOffersTheCodeFirst() {
        val phone = phone(Active.replace("\"recovery\":true", "\"recovery\":false"))
        show(phone, Routes.AccountProfile)
        tap(R.string.hub_signout)
        assertEquals(1, count(hasText(text(R.string.acct_signout_no_code))))
        assertEquals(1, count(hasText(text(R.string.acct_signout_create_code)) and hasClickAction()))
        assertEquals(1, count(hasText(text(R.string.acct_signout_anyway)) and hasClickAction()))
        assertNotNull("Finché non si conferma, non è uscito nessuno", phone.host.signedIn())
    }

    @Test
    fun theRecoveryCodeIsNotHiddenByASingleTap() {
        val phone = PeoplePhone(compose.activity.applicationContext, folder.newFolder(), FakePeopleServer(), scope)
        phone.signIn()
        val controller = phone.host.controller
        runBlocking { controller.perform { controller.startEncryption(TestCredentials()) } }
        show(phone, Routes.AccountRecoveryCode)
        tap(R.string.hub_code_seen)
        assertNotNull(controller.state.value.activeRecoveryCode)
        tap(R.string.acct_code_saved_yes)
        compose.waitUntil(10_000) { controller.state.value.activeRecoveryCode == null }
    }

    @Test
    fun whileTheCodeIsBeingMadeItsButtonSaysWhatIsHappening() {
        val phone = phone(Active.replace("\"recovery\":true", "\"recovery\":false"))
        val controller = phone.host.controller
        runBlocking { controller.perform { controller.openWithPasskey(TestCredentials()) } }
        val reached = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        phone.account.before = { if (it == "POST /v1/recovery") { reached.complete(Unit); answer.await() } }
        show(phone, Routes.AccountRecoveryCode)
        assertEquals(0, count(hasTestTag("account-work")))

        compose.onNode(hasText(text(R.string.hub_create_recovery)) and hasClickAction()).performClick()
        compose.waitUntil(10_000) { reached.isCompleted && controller.state.value.work?.now == WorkStep.NewCode }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        val step = hasTestTag("account-work") and hasContentDescription(text(R.string.acct_step_new_code))
        assertEquals("Il passo, con le sue parole", 1, count(step))
        assertEquals("Il tasto lavora, non è spento", 1, count(hasText(text(R.string.hub_create_recovery)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)))
        assertEquals("Una frase sola, non anche in basso", 0, count(hasText(text(R.string.acct_step_new_code)) and !step))

        answer.complete(Unit)
        compose.waitUntil(10_000) { count(hasTestTag("hub-recovery-secret")) == 1 && !controller.state.value.busy }
        compose.mainClock.advanceTimeBy(1_500)
        assertNull(controller.state.value.work)
        assertEquals(0, count(hasTestTag("account-work")))
    }

    @Test
    fun whileSigningInThePageStaysUntilTheDataAreOpen() {
        shadowOf(compose.activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        val old = PeoplePhone(compose.activity.applicationContext, folder.newFolder(), FakePeopleServer(), scope).apply { signIn() }
        val code = checkNotNull(runBlocking { old.host.controller.run { perform { startEncryption(TestCredentials()) }.also { perform { recoveryCodeSeen() } } } })
        val phone = PeoplePhone(compose.activity.applicationContext, folder.newFolder(), FakePeopleServer(), scope, account = old.account)
        old.account.nextDevice = SecondDevice
        val answer = CompletableDeferred<Unit>()
        old.account.before = { if (it == "GET /v1/keys") answer.await() }
        val opened = mutableListOf<String>()
        show(phone, Routes.AccountSignIn) { opened += it }
        tap(R.string.hub_signin_recovery)
        write(0, code.display)
        compose.onAllNodes(hasText(text(R.string.hub_signin)) and hasClickAction()).onLast().performClick()
        compose.waitUntil(10_000) { phone.host.controller.state.value.work?.now == WorkStep.OpenData }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        assertNotNull("La sessione è già nata", phone.host.signedIn())
        assertEquals("Il tasto e i suoi passi sono ancora lì", 1, count(hasTestTag("account-work") and hasContentDescription(text(R.string.acct_step_open_data))))
        assertTrue("E col codice ancora scritto lo schermo resta protetto", compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        assertTrue(opened.isEmpty())
        answer.complete(Unit)
        compose.waitUntil(10_000) {
            compose.waitForIdle()
            opened == listOf(Routes.AccountMethods)
        }
        assertTrue(phone.host.keyring.hasCustody)
    }

    @Test
    fun signingInWithThePasskeyAlreadyHereKeepsTheSameButtonWorking() = existingPasskeyWorks(manager = true)

    /** Il gestore risponde «annullato» invece di dire che c'è già: lo si sa solo dall'elenco del server, e il tasto è il secondo. */
    @Test
    fun signingInWithAPasskeyOnlyTheServerKnowsKeepsTheSameButtonWorking() = existingPasskeyWorks(manager = false)

    private fun existingPasskeyWorks(manager: Boolean) {
        val phone = TwoDevices(compose.activity.applicationContext, { folder.newFolder() }, scope, withRecoveryCode = true).second
        val controller = phone.host.controller
        if (manager) runBlocking { controller.perform { controller.addPasskey(null, TestCredentials(exists = true)) } }
        else phone.account.passkeys += Json.parseToJsonElement("""{"id":"dGVzdA","nickname":"Passkey di prima","synced":true,"prfDoor":true,"createdAt":1}""") as JsonObject
        assertEquals(manager, controller.state.value.passkeyHere)
        val answer = CompletableDeferred<Unit>()
        val opened = mutableListOf<String>()
        show(phone, Routes.AccountMethods, TestCredentials()) { opened += it }
        val existing = hasText(text(R.string.acct_existing_use)) and hasClickAction()
        compose.waitUntil(10_000) { count(existing) == 1 }
        // L'elenco del dispositivo nuovo deve ancora arrivare: è lì che il tasto spariva.
        phone.account.before = { if (controller.state.value.work?.now == WorkStep.OpenData) answer.await() }
        compose.onNode(existing).performClick()
        compose.waitUntil(10_000) { controller.state.value.work?.now == WorkStep.OpenData && !controller.state.value.passkeyHere }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        val working = SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)
        assertEquals("Gira il tasto toccato", 1, count(hasText(text(R.string.acct_existing_use)) and working))
        assertEquals(0, count(hasText(text(R.string.hub_add_passkey)) and working))
        assertEquals(1, count(hasText(text(if (manager) R.string.acct_existing_title else R.string.acct_recovering_title))))
        assertEquals(1, count(hasTestTag("account-work")))
        answer.complete(Unit)
        compose.waitUntil(10_000) {
            compose.waitForIdle()
            opened.isNotEmpty()
        }
        assertEquals(SessionKind.FULL, phone.host.signedIn()?.kind)
    }

    @Test
    fun aButtonWithoutStepsStillSaysThatItIsWorking() {
        val phone = phone(Active)
        val answer = CompletableDeferred<Unit>()
        val credentials = object : AccountCredentials by TestCredentials() {
            override suspend fun saveRecovery(code: RecoveryCode) = answer.await()
        }
        runBlocking { phone.host.controller.perform { phone.host.controller.createRecoveryCode(TestCredentials()) } }
        show(phone, Routes.AccountRecoveryCode, credentials)
        compose.onNode(hasText(text(R.string.hub_save_password)) and hasClickAction()).performClick()
        compose.waitUntil(10_000) { phone.host.controller.state.value.busy }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        assertEquals(0, count(hasTestTag("account-work")))
        assertEquals(1, count(hasText(text(R.string.hub_working))))
        answer.complete(Unit)
        compose.waitUntil(10_000) { !phone.host.controller.state.value.busy }
    }

    @Test
    fun theWaitIsOnTheRowThatStartedIt() {
        val phone = phone(Active)
        val controller = phone.host.controller
        runBlocking { controller.perform { controller.openWithPasskey(TestCredentials()) } }
        val answer = CompletableDeferred<Unit>()
        phone.account.before = { if (it == "DELETE /v1/recovery") answer.await() }
        show(phone, Routes.AccountRecoveryCode)
        // Un tasto toccato prima e lasciato lì non deve girare per il lavoro di un altro.
        tap(R.string.hub_remove_recovery)
        tap(R.string.acct_remove_recovery_confirm)
        compose.waitUntil(10_000) { controller.state.value.work?.now == WorkStep.Save }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        assertEquals(1, count(hasTestTag("account-work") and hasContentDescription(text(R.string.acct_step_save))))
        assertEquals("Una frase sola, non anche in basso", 0, count(hasText(text(R.string.acct_step_save))))
        answer.complete(Unit)
        compose.waitUntil(10_000) { !controller.state.value.busy }
    }

    @Test
    fun howItWentStaysInSightAndIsSpoken() {
        val phone = phone(Active)
        show(phone, Routes.AccountSecurity)
        compose.runOnIdle { phone.host.controller.done(R.string.hub_event_keys_rotate) }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        val spoken = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        assertEquals(1, count(spoken and (hasText(text(R.string.hub_event_keys_rotate)) or hasAnyDescendant(hasText(text(R.string.hub_event_keys_rotate))))))
        compose.mainClock.advanceTimeBy(30_000)
        compose.waitForIdle()
        assertNull("Letto l'avviso, la frase è detta", phone.host.controller.state.value.notice)
    }

    @Test
    fun peopleWaitForTheDataInsteadOfStartingOver() {
        val phone = PeoplePhone(compose.activity.applicationContext, folder.newFolder(), FakePeopleServer(), scope)
        phone.signIn()
        phone.account.extraRoutes = mapOf("GET /v1/account" to Json.parseToJsonElement(Active) as JsonObject)
        val controller = phone.host.controller
        runBlocking { controller.perform { controller.refreshProfile() } }
        assertTrue(controller.state.value.needsDoor)
        show(phone, Routes.AccountPeople)
        assertEquals(1, count(hasTestTag("people-locked")))
        assertEquals(0, count(hasText(text(R.string.people_activate)) and hasClickAction()))
    }

    @Test
    fun withoutNetworkTheAccountSaysSoAndTriesAgain() {
        val phone = phone(Active)
        val controller = phone.host.controller
        assertFalse(controller.state.value.unreachable)
        phone.account.offline = true
        runBlocking { controller.perform { controller.refreshProfile() } }
        assertTrue(controller.state.value.unreachable)
        assertNotNull("Il profilo di prima resta", controller.state.value.profile)

        show(phone, Routes.Account)
        assertEquals(1, count(hasTestTag("account-offline")))
        phone.account.offline = false
        compose.onNode(hasText(text(R.string.status_retry)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000) { !controller.state.value.unreachable }
        compose.waitForIdle()
        assertEquals(0, count(hasTestTag("account-offline")))
    }

    @Test
    fun aListThatDidNotArriveIsNotAnEmptyList() {
        val phone = phone(Active)
        phone.account.offline = true
        show(phone, Routes.AccountApps)
        compose.waitUntil(10_000) { count(hasTestTag("account-offline")) == 1 }
        assertEquals(0, count(hasText(text(R.string.acct_apps_empty))))
    }

    @Test
    fun whoReceivesTheDataIsToldSoAndIsNotAskedToScan() {
        val devices = TwoDevices(compose.activity.applicationContext, { folder.newFolder() }, scope)
        val controller = devices.second.host.controller
        assertTrue(controller.state.value.needsDoor)
        show(devices.second, Routes.AccountQrTransfer)
        tap(R.string.hub_show_qr)
        compose.waitUntil(10_000) { count(hasTestTag("hub-transfer-qr")) == 1 }
        devices.firstScans(photograph(compose.activity.window), compose.onNodeWithTag("hub-transfer-qr").fetchSemanticsNode().boundsInWindow)
        compose.waitUntil(15_000) { count(hasTestTag("transfer-outcome")) == 1 }
        assertFalse(controller.state.value.needsDoor)
        assertEquals(1, count(hasText(text(R.string.acct_transfer_received))))
        assertEquals("Il titolo resta quello di chi riceve", 0, count(hasText(text(R.string.acct_transfer_title))))
        assertEquals(0, count(hasText(text(R.string.hub_scan_qr))))
        assertEquals(0, count(hasText(text(R.string.hub_transfer_done))))
    }

    @Test
    fun whoSignedInWithTheRecoveryCodeCanStillCloseTheLostDevice() {
        val phone = TwoDevices(compose.activity.applicationContext, { folder.newFolder() }, scope, withRecoveryCode = true).second
        phone.account.extraRoutes = mapOf("GET /v1/devices" to Json.parseToJsonElement(Devices) as JsonObject)
        show(phone, Routes.Account)
        assertEquals("Resta quello che si può usare", 0, count(hasTestTag("account-data")) + count(hasTestTag("account-people")))
        assertEquals(1, count(hasTestTag("account-local")))
        assertEquals("Il passo che manca lo dice la scheda, una volta", 0, count(hasText(text(R.string.acct_passkey_first))))
        assertEquals(0, count(hasText(text(R.string.account_people_inactive))))
        assertEquals("Google non c'è in questa versione", 0, count(hasText("Google", substring = true)))
        go(Routes.AccountSecurity)
        assertEquals("Il codice spento dice perché", 1, count(hasText(text(R.string.acct_passkey_first))))
        go(Routes.AccountLost)
        assertEquals(1, count(hasText(text(R.string.acct_lost_recovery))))
        assertEquals("La chiave aspetta una passkey", 0, count(hasTestTag("lost-steps")))
        assertEquals(1, count(hasText(text(R.string.hub_add_passkey)) and hasClickAction()))
        // Quello che il server non aprirebbe non dice che manca la rete.
        for (closed in listOf(Routes.AccountApps, Routes.AccountBackup, Routes.AccountActivity, Routes.AccountPeople, Routes.AccountQrTransfer)) {
            go(closed)
            assertEquals(closed, 1, count(hasTestTag("recovery-first")))
        }
        go(Routes.AccountDevices)
        compose.waitUntil(10_000) { count(hasText("Telefono perso")) == 1 }
        assertEquals("Il server non lascia toglierne uno solo", 0, count(hasText("Telefono perso") and hasClickAction()))
        assertEquals(1, count(hasText(text(R.string.acct_devices_recovery_hint))))
        tap(R.string.hub_signout_others)
        assertEquals("Non è subito, e si dice prima", 1, count(hasText(text(R.string.acct_signout_others_later))))
        tap(R.string.acct_signout_others_confirm)
        compose.waitUntil(10_000) { phone.host.controller.state.value.notice == R.string.acct_done_waiting }
    }

    @Test
    fun aRequestWaitingIsSeenEvenWhenTheDataIsLocked() {
        val phone = PeoplePhone(compose.activity.applicationContext, folder.newFolder(), FakePeopleServer(), scope)
        phone.signIn()
        val pending = """"pending":[{"id":"pnd_2","action":"recovery.replace","executeAt":${System.currentTimeMillis() + 72_000_000L}}]"""
        phone.account.extraRoutes = mapOf("GET /v1/account" to Json.parseToJsonElement(Active.replace(""""pending":[]""", pending)) as JsonObject)
        val controller = phone.host.controller
        runBlocking { controller.perform { controller.refreshProfile() } }
        assertTrue(controller.state.value.needsDoor)
        show(phone, Routes.Account)
        assertEquals(1, count(hasTestTag("account-notice")))
        assertEquals(1, count(hasTestTag("account-wait")))
        assertEquals(1, count(hasText(text(R.string.acct_wait_new_code))))
    }

    @Test
    fun howItWentDoesNotFollowYouToAnotherPage() {
        val phone = phone(Active)
        show(phone, Routes.AccountSecurity)
        compose.runOnIdle { phone.host.controller.done(R.string.hub_event_keys_rotate) }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        assertEquals(1, count(hasText(text(R.string.hub_event_keys_rotate))))
        go(Routes.AccountProfile)
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        assertEquals(0, count(hasText(text(R.string.hub_event_keys_rotate))))
    }

    @Test
    fun aRequestThatWaitsSaysSoToWhoAskedForIt() {
        val phone = phone(Active)
        val controller = phone.host.controller
        phone.account.waitRoute = "DELETE /v1/recovery"
        runBlocking { controller.perform { controller.removeDoor("/v1/recovery", "recovery", TestCredentials()) } }
        assertNotNull(controller.state.value.wait)
        assertEquals(R.string.acct_done_waiting, controller.state.value.notice)
    }

    @Test
    fun anAccountBeingDeletedClosesWhatTheServerCloses() {
        val phone = phone(Active.replace("\"status\":\"active\"", "\"status\":\"deleting\",\"deleteAfter\":${System.currentTimeMillis() + 7 * 86_400_000L}"))
        show(phone, Routes.Account)
        assertEquals(0, count(hasTestTag("account-data")) + count(hasTestTag("account-security")) + count(hasTestTag("account-people")))
        assertEquals(1, count(hasTestTag("account-local")))
        for (closed in listOf(Routes.AccountApps, Routes.AccountBackup, Routes.AccountDevices, Routes.AccountMethods, Routes.AccountActivity, Routes.AccountRecoveryCode, Routes.AccountPeople, Routes.AccountChat)) {
            go(closed)
            assertEquals(closed, 1, count(hasTestTag("deleting-first")))
            assertEquals(closed, 1, count(hasText(text(R.string.hub_restore_account)) and hasClickAction()))
        }
        go(Routes.AccountSecurity)
        assertEquals(1, count(hasTestTag("security-standing")))
        assertEquals(1, count(hasText(text(R.string.hub_restore_account)) and hasClickAction()))
        assertEquals(0, count(hasText(text(R.string.hub_rotate_lost))))
        go(Routes.AccountProfile)
        assertEquals(0, count(hasText(text(R.string.hub_delete_account))))
    }

    @Test
    fun leavingAfterTheRecoveryCodeWarnsThatTheAccountCanBeLost() {
        val phone = TwoDevices(compose.activity.applicationContext, { folder.newFolder() }, scope, withRecoveryCode = true).second
        show(phone, Routes.AccountProfile)
        tap(R.string.hub_signout)
        assertEquals(1, count(hasText(text(R.string.acct_signout_recovering))))
        assertEquals("Il codice nuovo qui non si può fare", 0, count(hasText(text(R.string.acct_signout_create_code))))
        assertEquals(1, count(hasText(text(R.string.hub_add_passkey)) and hasClickAction()))
        assertEquals(1, count(hasText(text(R.string.acct_signout_anyway)) and hasClickAction()))
        assertNotNull(phone.host.signedIn())
    }

    @Test
    fun afterTheRecoveryTheNewCodeIsOffered() {
        val phone = TwoDevices(compose.activity.applicationContext, { folder.newFolder() }, scope, withRecoveryCode = true).second
        val controller = phone.host.controller
        runBlocking { controller.perform { controller.addPasskey("Telefono", TestCredentials()) } }
        show(phone, Routes.AccountRecoveryCode)
        assertEquals(1, count(hasText(text(R.string.acct_code_spent_title))))
        assertEquals(1, count(hasText(text(R.string.hub_create_recovery)) and hasClickAction()))
    }

    @Test
    fun onceTheDeletionHasStartedNoPageOffersToCancelIt() {
        val phone = phone(Active.replace("\"status\":\"active\"", "\"status\":\"deleting\",\"deleteAfter\":${System.currentTimeMillis() - 1_000}").replace("\"recovery\":true", "\"recovery\":false"))
        for (place in listOf(Routes.Account, Routes.AccountApps, Routes.AccountSecurity, Routes.AccountProfile)) {
            if (place == Routes.Account) show(phone, place) else go(place)
            assertEquals(place, 1, count(hasText(text(R.string.acct_delete_started))))
            assertEquals(place, 0, count(hasText(text(R.string.hub_restore_account))) + count(hasText(text(R.string.acct_wait_see))))
        }
        tap(R.string.hub_signout)
        assertEquals(1, count(hasText(text(R.string.acct_signout_delete_started))))
        assertEquals("La pagina del codice adesso è chiusa", 0, count(hasText(text(R.string.acct_signout_create_code))))
    }

    @Test
    fun withTheRecoveryCodeTheDeletionIsCancelledBeforeThePasskey() {
        val phone = TwoDevices(compose.activity.applicationContext, { folder.newFolder() }, scope, withRecoveryCode = true).second
        phone.account.deletingUntil = System.currentTimeMillis() + 7 * 86_400_000L
        runBlocking { phone.host.controller.run { perform { refreshProfile() } } }
        show(phone, Routes.AccountMethods)
        assertEquals(0, count(hasText(text(R.string.hub_add_passkey))))
        tap(R.string.hub_restore_account)
        compose.waitUntil(10_000) { count(hasText(text(R.string.hub_add_passkey)) and hasClickAction()) == 1 }
        assertNull(phone.account.deletingUntil)
    }

    @Test
    fun theKeyReminderStaysUntilItIsDoneOrRefused() {
        val phone = phone(Active)
        val controller = phone.host.controller
        runBlocking { controller.perform { controller.signOutOthers(TestCredentials()) } }
        for (place in listOf(Routes.Account, Routes.AccountSecurity, Routes.AccountDevices)) {
            if (place == Routes.Account) show(phone, place) else go(place)
            assertEquals(place, 1, count(hasText(text(R.string.acct_key_next_title))))
            assertEquals(place, 1, count(hasText(text(R.string.acct_key_next_first)) and hasClickAction()))
        }
        go(Routes.AccountSecurity)
        assertEquals("«Protetto» accanto la smentirebbe", 0, count(hasText(text(R.string.acct_protected_title))))
        tap(R.string.acct_key_next_no)
        compose.waitForIdle()
        assertEquals(0, count(hasTestTag("key-change")))
        assertEquals(1, count(hasText(text(R.string.acct_protected_title))))
    }

    @Test
    fun theDataThatWaitsOpensWhileThePageIsOpen() {
        val phone = TwoDevices(compose.activity.applicationContext, { folder.newFolder() }, scope, withRecoveryCode = true) {
            it.before = { request -> if (request == "GET /v1/keys") throw java.io.IOException("Synthetic offline") }
        }.second
        show(phone, Routes.AccountMethods)
        assertEquals(1, count(hasText(text(R.string.acct_recovery_data_waiting))))
        phone.account.before = {}
        compose.mainClock.advanceTimeBy(9_000)
        compose.waitUntil(10_000) { phone.host.keyring.hasCustody }
        compose.waitUntil(10_000) { count(hasText(text(R.string.hub_recovery_session))) == 1 }
    }

    @Test
    fun anAlarmNeverTakesAwayTheWaysToOpenTheData() {
        val phone = PeoplePhone(compose.activity.applicationContext, folder.newFolder(), FakePeopleServer(), scope)
        phone.signIn()
        phone.account.extraRoutes = mapOf("GET /v1/account" to Json.parseToJsonElement(Active) as JsonObject)
        val controller = phone.host.controller
        runBlocking {
            controller.perform { controller.refreshProfile() }
            // Il server dice che la cifratura c'è, ma le chiavi non arrivano: questa è un'anomalia vera.
            controller.perform { controller.openWithRecovery(RecoveryCode.generate().display, TestCredentials()) }
        }
        assertTrue(controller.state.value.tampered)
        show(phone, Routes.AccountSecurity)
        for (way in listOf(R.string.hub_reopen_passkey, R.string.hub_reopen_recovery, R.string.acct_locked_qr)) {
            assertEquals(1, count(hasText(text(way)) and hasClickAction()))
        }
    }

    @Test
    fun aLostDeviceLeadsToTheOtherSteps() {
        val phone = phone(Active)
        val opened = mutableListOf<String>()
        phone.account.extraRoutes += mapOf(
            "GET /v1/devices" to Json.parseToJsonElement("""{"devices":[{"id":"d1","name":"Questo","current":true},{"id":"d2","name":"Tablet perso","lastSeenDay":20808}]}""") as JsonObject,
        )
        show(phone, Routes.AccountDevices) { opened += it }
        compose.waitUntil(10_000) { count(hasText("Tablet perso") and hasClickAction()) == 1 }
        compose.onNode(hasText("Tablet perso") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        tap(R.string.hub_revoke_device)
        assertEquals("Si sceglie fra due cose diverse", 1, count(hasText(text(R.string.hub_revoke_device)) and hasClickAction()))
        tap(R.string.acct_revoke_lost)
        compose.waitUntil(10_000) { Routes.AccountLost in opened }
        assertTrue(phone.host.controller.state.value.keyChangeLost)
        go(Routes.AccountSecurity)
        assertEquals(1, count(hasText(text(R.string.acct_key_lost_text))))
        assertEquals("Dopo un furto «non serve» non è una risposta", 0, count(hasText(text(R.string.acct_key_next_no))))
        assertEquals(1, count(hasText(text(R.string.acct_key_next_first)) and hasClickAction()))
    }

    @Test
    fun theKeyChangeAfterADeviceIsOutIsNotShownUnderAnotherDevice() {
        val phone = phone(Active)
        runBlocking { phone.host.controller.perform { phone.host.controller.openWithPasskey(TestCredentials()) } }
        fun devices(vararg ids: String) = mapOf("GET /v1/devices" to Json.parseToJsonElement("""{"devices":[${ids.joinToString { """{"id":"$it","name":"Tablet $it","current":${it == "d1"},"lastSeenDay":20808}""" }}]}""") as JsonObject)
        phone.account.extraRoutes += devices("d1", "d2", "d3")
        val answer = CompletableDeferred<Unit>()
        phone.account.before = {
            if (it == "DELETE /v1/devices/d2") phone.account.extraRoutes += devices("d1", "d3")
            if (it == "POST /v1/keys/epochs") answer.await()
        }
        show(phone, Routes.AccountDevices, TestCredentials())
        compose.waitUntil(10_000) { count(hasText("Tablet d2") and hasClickAction()) == 1 }
        compose.onNode(hasText("Tablet d2") and hasClickAction()).performClick()
        compose.waitForIdle()
        tap(R.string.hub_revoke_device)
        compose.onNode(hasText(text(R.string.hub_revoke_device)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000) { count(hasText("Tablet d2")) == 0 && count(hasText(text(R.string.acct_key_next_yes)) and hasClickAction()) == 1 }
        tap(R.string.acct_key_next_yes)
        compose.waitUntil(10_000) { phone.host.controller.state.value.work?.now == WorkStep.NewKey }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        assertEquals("Tablet d3 non c'entra", 0, count(hasTestTag("account-work")))
        assertEquals(1, count(hasText(text(R.string.acct_step_new_key))))
        answer.complete(Unit)
        compose.waitUntil(10_000) { !phone.host.controller.state.value.busy }
    }

    /** I nomi veri del server, uno per uno: con quelli supposti la pagina diceva «Evento di sicurezza» a tutto. */
    @Test
    fun everyEventOfTheServerHasItsWords() {
        val kinds = listOf(
            "account_created", "sign_in", "recovery_used", "passkey_added", "passkey_removed", "google_linked", "google_unlinked", "recovery_set",
            "recovery_removed", "device_removed", "signed_out_all", "app_connected", "app_disconnected", "export_requested", "delete_requested",
            "delete_cancelled", "action_waiting", "action_executed", "action_cancelled", "e2e_started", "keys_rotated", "keys_reset",
            "transfer_sealed", "transfer_refused", "transfer_received",
        )
        fun event(kind: String, detail: String = "null") = Json.parseToJsonElement("""{"id":"$kind","at":1,"kind":"$kind","deviceId":"d1","detail":$detail}""") as JsonObject
        val titles = kinds.map { checkNotNull(securityEventWords(event(it))).title }
        assertFalse(R.string.hub_security_event in titles)
        assertEquals("Due cose diverse non si chiamano uguale", kinds.size, titles.toSet().size)
        assertNull("La porta del dispositivo è automatica", securityEventWords(event("door_added", """{"kind":"device"}""")))
        assertNull(securityEventWords(event("door_removed")))
        assertEquals(R.string.hub_security_event, securityEventWords(event("un_nome_nuovo"))?.title)
        for (reason in listOf("seals_mismatch", "epoch_changed", "key_changed")) {
            assertEquals(R.string.acct_event_code_dead, securityEventWords(event("action_cancelled", """{"action":"recovery.replace","reason":"$reason"}"""))?.title)
        }
        assertEquals(R.string.acct_event_cancelled, securityEventWords(event("action_cancelled", """{"by":"user"}"""))?.title)
        assertEquals(R.string.acct_wait_devices_out, securityEventWords(event("action_waiting", """{"action":"devices.signOutOthers"}"""))?.about)

        val phone = phone(Active)
        phone.account.extraRoutes += mapOf(
            "GET /v1/devices" to Json.parseToJsonElement("""{"devices":[{"id":"d1","name":"Tablet di prova","current":true}]}""") as JsonObject,
            "GET /v1/security-events" to Json.parseToJsonElement("""{"events":[${event("passkey_added")},${event("door_added", """{"kind":"device"}""")}],"next":null}""") as JsonObject,
        )
        show(phone, Routes.AccountActivity)
        compose.waitUntil(10_000) { count(hasText("Tablet di prova", substring = true)) == 1 }
        assertEquals(1, count(hasText(text(R.string.hub_event_passkey_add))))
    }

    @Test
    fun theWayBackInIsOneTap() {
        val phone = phone(Active)
        phone.account.nextDevice = SecondDevice
        phone.account.forgotten = true
        // Lo scopre anche un elenco, senza aspettare il controllo del profilo.
        show(phone, Routes.AccountDevices)
        compose.waitUntil(10_000) { count(hasText(text(R.string.acct_again_action)) and hasClickAction()) == 1 }
        assertEquals("Non è colpa della rete", 0, count(hasText(text(R.string.acct_offline_list))) + count(hasText(text(R.string.acct_needs_network))))
        go(Routes.AccountSignIn)
        assertEquals(1, count(hasText(text(R.string.hub_signin_passkey)) and hasClickAction()))
        assertEquals("Il codice si spenderebbe per niente", 0, count(hasText(text(R.string.hub_signin_recovery))))
        assertEquals(1, count(hasText(text(R.string.acct_again_no_passkey))))
        go(Routes.AccountSecurity)
        assertEquals(1, count(hasText(text(R.string.acct_again_action)) and hasClickAction()))
    }

    @Test
    fun aRefusedCodeStaysWrittenAndReadable() {
        val phone = TwoDevices(compose.activity.applicationContext, { folder.newFolder() }, scope).second
        show(phone, Routes.AccountSecurity)
        tap(R.string.hub_reopen_recovery)
        val wrong = RecoveryCode.generate().display
        write(0, wrong)
        assertEquals("Si vede quello che si copia", 1, count(hasText(wrong)))
        tap(R.string.hub_open_encryption)
        compose.waitUntil(10_000) { phone.host.controller.state.value.notice == R.string.acct_open_code_wrong }
        assertEquals(1, count(hasText(wrong)))
        assertFalse(phone.host.controller.state.value.tampered)
    }

    @Test
    fun theListSaysWhichPasskeysOpenTheData() {
        val phone = phone(Active)
        val controller = phone.host.controller
        fun passkey(id: String, name: String) = Json.parseToJsonElement("""{"id":"$id","nickname":null,"provider":${if (name == "Samsung Pass") "\"samsung\"" else "null"},"synced":true,"lastUsedDay":null,"createdAt":1}""") as JsonObject
        phone.account.passkeys += JsonObject(passkey("dGVzdA", "Bitwarden") + ("nickname" to JsonPrimitive("Bitwarden")))
        phone.account.passkeys += passkey("c2Vjb25k", "Samsung Pass")
        runBlocking { controller.perform { controller.letPasskeyOpenData("dGVzdA", TestCredentials()) } }
        show(phone, Routes.AccountMethods)
        compose.waitUntil(10_000) { count(hasText(text(R.string.acct_passkey_opens))) == 1 }
        assertEquals(1, count(hasText("Bitwarden") and hasText(text(R.string.acct_passkey_opens))))
        assertEquals(1, count(hasText("Samsung Pass") and hasText(text(R.string.acct_passkey_enters))))
        compose.onNode(hasText("Samsung Pass") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(1, count(hasText(text(R.string.acct_passkey_let_open)) and hasClickAction()))
        tap(R.string.hub_remove_passkey)
        assertEquals("La conferma dice quale", 1, count(hasText(compose.activity.getString(R.string.acct_remove_passkey_named, "Samsung Pass"))))
    }

    @Test
    fun withoutNetworkTheKeyToChangeDoesNotHideIt() {
        val phone = phone(Active)
        val controller = phone.host.controller
        runBlocking { controller.perform { controller.signOutOthers(TestCredentials()) } }
        phone.account.offline = true
        runBlocking { controller.perform { controller.refreshProfile() } }
        show(phone, Routes.AccountSecurity)
        assertEquals(1, count(hasTestTag("account-offline")))
    }

    @Test
    fun theKeyCanChangeWhileOthersAreStillLeaving() {
        val pending = """"pending":[{"id":"pnd_3","action":"devices.sign_out_others","executeAt":${System.currentTimeMillis() + 72_000_000L}}]"""
        val phone = phone(Active.replace(""""pending":[]""", pending))
        show(phone, Routes.AccountLost)
        fun step(number: Int, title: Int) = hasText(compose.activity.getString(R.string.acct_step, number, text(title)))
        assertEquals(1, count(step(4, R.string.acct_lost_key)))
        assertEquals("Si consiglia di aspettare, non si blocca", 1, count(step(4, R.string.acct_lost_key) and hasClickAction()))
        assertEquals(1, count(step(1, R.string.acct_lost_out) and hasClickAction()))
        assertEquals("Annullare qui fermerebbe la protezione", 0, count(hasTestTag("account-wait")))
    }

    @Test
    fun aNewCodeWaitsForTheDataAndSaysHowToOpenIt() {
        val phone = PeoplePhone(compose.activity.applicationContext, folder.newFolder(), FakePeopleServer(), scope)
        phone.signIn()
        phone.account.extraRoutes = mapOf("GET /v1/account" to Json.parseToJsonElement(Active.replace("\"recovery\":true", "\"recovery\":false")) as JsonObject)
        runBlocking { phone.host.controller.run { perform { refreshProfile() } } }
        show(phone, Routes.AccountRecoveryCode)
        assertEquals(1, count(hasTestTag("code-locked")))
        assertEquals(1, count(hasText(text(R.string.hub_open_encryption)) and hasClickAction()))
    }

    @Test
    fun aWrongDigitCanBeFixedBeforeItCounts() {
        val phone = PeoplePhone(compose.activity.applicationContext, folder.newFolder(), FakePeopleServer(), scope)
        show(phone, Routes.AccountRegister)
        write(0, "Ada")
        write(1, "2016")
        tap(R.string.hub_create_passkey)
        assertEquals(1, count(hasText(compose.activity.getString(R.string.acct_birth_check, "2016"))))
        tap(R.string.acct_birth_fix)
        assertFalse(phone.host.ageGate.closed)
        tap(R.string.hub_create_passkey)
        tap(R.string.acct_birth_right)
        compose.waitUntil(10_000) { count(hasTestTag("age-no")) == 1 }
        assertTrue(phone.host.ageGate.closed)
        assertTrue(phone.account.requests.isEmpty())
    }

    @Test
    fun theNameOfTheDeviceIsReadBeforeItLeaves() {
        val phone = PeoplePhone(compose.activity.applicationContext, folder.newFolder(), FakePeopleServer(), scope)
        phone.host.deviceName.choose("Galaxy S25")
        show(phone, Routes.AccountSignIn)
        assertEquals(1, count(hasTestTag("device-name") and hasText("Galaxy S25") and hasClickAction()))
        tap(R.string.acct_device_will_be)
        write(0, "Telefono di casa")
        tap(R.string.hub_save)
        assertEquals("Telefono di casa", phone.host.deviceName.current.value)
        assertEquals(1, count(hasTestTag("device-name") and hasText("Telefono di casa")))
    }

    @Test
    fun deletingAndRecoveringSignOutOffersCancelDeletionNotClosedMethods() {
        val phone = TwoDevices(compose.activity.applicationContext, { folder.newFolder() }, scope, withRecoveryCode = true).second
        phone.account.deletingUntil = System.currentTimeMillis() + 7 * 86_400_000L
        runBlocking { phone.host.controller.run { perform { refreshProfile() } } }
        show(phone, Routes.AccountProfile)
        tap(R.string.hub_signout)
        assertEquals(1, count(hasText(text(R.string.acct_signout_deleting_recovering))))
        assertEquals("La pagina passkey è chiusa in eliminazione: non va offerta", 0, count(hasText(text(R.string.hub_add_passkey))))
        assertEquals(1, count(hasText(text(R.string.acct_signout_anyway)) and hasClickAction()))
        compose.onNode(
            hasText(text(R.string.hub_restore_account)) and hasClickAction() and hasAnyAncestor(hasTestTag("signout-alert")),
        ).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000) { phone.account.deletingUntil == null }
        assertNotNull("Annullando l'eliminazione dal dialogo si resta connessi", phone.host.signedIn())
    }

    @Test
    fun signOutRecoveryDoesNotClaimGoogleWhenGoogleDisabled() {
        val phone = TwoDevices(compose.activity.applicationContext, { folder.newFolder() }, scope, withRecoveryCode = true).second
        assertFalse(phone.host.controller.googleEnabled)
        phone.account.extraRoutes = mapOf(
            "GET /v1/account" to Json.parseToJsonElement(Active.replace("\"google\":false", "\"google\":true")) as JsonObject,
        )
        runBlocking { phone.host.controller.run { perform { refreshProfile() } } }
        assertTrue(phone.host.controller.state.value.methods.google)
        show(phone, Routes.AccountProfile)
        tap(R.string.hub_signout)
        assertEquals(1, count(hasText(text(R.string.acct_signout_recovering))))
        assertEquals("Senza Google abilitato in questa build non va promesso l'accesso con Google", 0, count(hasText(text(R.string.acct_signout_recovering_google))))
    }

    @Test
    fun deletionDeadlineFlipsInComposeWithoutNetwork() {
        val phone = phone(Active)
        val deadline = System.currentTimeMillis() + 800L
        phone.account.extraRoutes = mapOf(
            "GET /v1/account" to Json.parseToJsonElement(
                Active.replace("\"status\":\"active\"", "\"status\":\"deleting\",\"deleteAfter\":$deadline"),
            ) as JsonObject,
        )
        runBlocking { phone.host.controller.run { perform { refreshProfile() } } }
        phone.account.offline = true
        show(phone, Routes.AccountProfile)
        assertEquals(1, count(hasText(text(R.string.hub_restore_account)) and hasClickAction()))
        assertEquals(0, count(hasText(text(R.string.acct_delete_started))))
        Thread.sleep(950L)
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitUntil(10_000) { phone.host.controller.state.value.deletionStarted }
        compose.waitForIdle()
        assertEquals(1, count(hasText(text(R.string.acct_delete_started))))
        assertEquals(0, count(hasText(text(R.string.hub_restore_account))))
    }

    private fun write(field: Int, value: String) {
        compose.onAllNodes(hasSetTextAction())[field].performTextReplacement(value)
        compose.waitForIdle()
    }

    private fun phone(profile: String): PeoplePhone {
        val phone = PeoplePhone(compose.activity.applicationContext, folder.newFolder(), FakePeopleServer(), scope)
        phone.signIn()
        runBlocking {
            val controller = phone.host.controller
            controller.perform { controller.startEncryption(TestCredentials()) }
            controller.perform { controller.recoveryCodeSeen() }
            phone.account.extraRoutes = mapOf("GET /v1/account" to Json.parseToJsonElement(profile) as JsonObject)
            controller.perform { controller.refreshProfile() }
            controller.clearNotice()
        }
        return phone
    }

    /** Engine R39.5 · Chi è dentro ma non si legge non deve trovare un invito a entrare, in nessuna pagina. */
    @Test
    fun aSignInThatCannotBeReadIsNotAnInvitationToSignIn() {
        val phone = phone(Active)
        File(phone.root, "session").whileUnreadable {
            phone.restart()
            var opened: String? = null
            show(phone, Routes.Account) { opened = it }
            for (where in listOf(Routes.Account, Routes.AccountRegister, Routes.AccountProfile)) {
                go(where)
                assertEquals(where, 1, count(hasTestTag("account-unreadable")))
                assertEquals(where, 0, count(hasText(text(R.string.acct_entry_create))))
                assertEquals("Prima si riprova", 0, count(hasText(text(R.string.acct_again_action))))
            }
            tap(R.string.status_retry)
            compose.waitUntil(5_000) { count(hasText(text(R.string.acct_unreadable_again))) == 1 }
            tap(R.string.acct_again_action)
            assertEquals(Routes.AccountSignIn, opened)
            go(Routes.AccountSignIn)
            assertEquals(1, count(hasText(text(R.string.acct_unreadable_lost))))
            assertEquals("Un account nuovo finirebbe sopra quello di qui", 0, count(hasText(text(R.string.acct_no_account))))
            go(Routes.AccountProfile)
        }
        tap(R.string.status_retry)
        compose.waitUntil(5_000) { count(hasTestTag("account-unreadable")) == 0 }
    }

    /** Con la chiave persa riprovare non serve: resta solo rientrare, e in fondo l'uscita, che dice che cosa servirà dopo. */
    @Test
    fun withTheKeyLostThereIsOnlySigningInAgainOrOut() {
        val phone = phone(Active)
        phone.custody.invalidate()
        phone.restart()
        show(phone, Routes.AccountProfile)
        assertEquals(1, count(hasText(text(R.string.acct_again_action))))
        assertEquals(0, count(hasText(text(R.string.status_retry))))
        go(Routes.AccountSignIn)
        tap(R.string.hub_signout)
        compose.waitUntil(5_000) { count(hasText(text(R.string.acct_unreadable_signout))) == 1 }
        tap(R.string.acct_signout_anyway)
        compose.waitUntil(5_000) { phone.host.session.state.value is HostSession.SignedOut }
    }

    private var route by mutableStateOf("")

    private fun go(next: String) {
        compose.runOnIdle { route = next }
        compose.waitForIdle()
    }

    private fun show(phone: PeoplePhone, first: String, credentials: AccountCredentials? = null, open: (String) -> Unit = {}) {
        route = first
        val state = StoreUiState(isLoading = false)
        compose.setContent {
            val notices = rememberFluidNotificationHostState()
            CompositionLocalProvider(LocalStoreLayout provides StoreLayout(false), LocalFluidNotificationHostState provides notices) {
                PampaTheme(state.preferences) {
                    ProvideFluidQr { FluidScreenSurface(Modifier.fillMaxSize()) {
                        val session by phone.host.session.state.collectAsStateWithLifecycle()
                        val hub by phone.host.controller.state.collectAsStateWithLifecycle()
                        if (route == Routes.Account) {
                            AccountScreen(
                                state, { phone.host.controller.reload() }, {}, session.asAccountState(hub), hub,
                                rememberAccountOverview(phone.host, session is HostSession.SignedIn), null,
                            )
                        } else {
                            AccountHubPage(route, phone.host, state, null, open, {}, credentials = credentials)
                        }
                        Box(Modifier.fillMaxSize()) { FluidNotificationHost(notices, Modifier.align(Alignment.TopCenter)) }
                    } }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun tap(id: Int) {
        compose.onNode(hasText(text(id)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun text(id: Int) = compose.activity.getString(id)
    private fun count(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().size

    private companion object {
        const val Devices = """{"devices":[{"id":"d1","name":"Telefono nuovo","current":true,"lastSeenDay":20788},{"id":"d2","name":"Telefono perso","lastSeenDay":20780}]}"""
        const val Active = """{"displayName":"Ada","status":"active","methods":{"passkeys":1,"google":false,"recovery":true},"e2e":{"enabled":true,"keyVersion":1},"pending":[]}"""
    }
}
