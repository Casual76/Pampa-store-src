package com.pampa.store.account

import android.app.Application
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.R
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.host.custody.DoorSecret
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import dev.antigravity.fluidengine.account.host.server.AccountHeaders
import dev.antigravity.fluidengine.account.host.server.DeviceProof
import dev.antigravity.fluidengine.account.host.server.ServerRequest
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.account.host.testing.SoftwareDeviceKey
import dev.antigravity.fluidengine.auth.AuthResult
import dev.antigravity.fluidengine.auth.FluidAuthLabels
import dev.antigravity.fluidengine.auth.FluidPasskeyResult
import dev.antigravity.fluidengine.foundation.FluidLanguage
import java.io.File
import java.io.IOException
import java.net.UnknownHostException
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** I tocchi che non devono cadere nel vuoto, e gli stati in cui il server apre solo una parte dell'account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = AccountTestApplication::class)
class StoreAccountLimitsTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private fun CoroutineScope.phone(server: HubTestServer) = TestPhone(app, folder.newFolder(), server, this)

    @Test fun aTapDuringABellCheckWaitsInsteadOfBeingLost() = aTapDuring { checkRevocationOrRefresh() }

    @Test fun aTapWhileComingBackToTheStoreWaitsInsteadOfBeingLost() = aTapDuring { refreshNow() }

    private fun aTapDuring(background: suspend StoreAccountController.() -> Unit) = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        phone.signIn()
        val controller = phone.host.controller
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        server.before = { if (it == "GET /v1/account" && reached.complete(Unit)) release.await() }
        val check = async(Dispatchers.IO) { controller.background() }
        reached.await()
        assertFalse("Un controllo non occupa i comandi", controller.state.value.busy)
        val tap = async(Dispatchers.IO) { controller.perform { "fatto" } }
        withTimeout(10_000) { controller.state.first { it.busy } }
        assertNull("Un secondo tocco sulla stessa cosa invece si ignora", controller.perform { "doppio" })
        assertFalse(tap.isCompleted)
        release.complete(Unit)
        assertEquals("fatto", tap.await())
        check.await()
        assertFalse(controller.state.value.busy)
        assertEquals("ancora", controller.perform { "ancora" })
    }

    @Test
    fun hoursAfterTheRecoveryCodeAPasskeyStillFinishesIt() = runBlocking {
        val server = HubTestServer()
        val new = recovered(server)
        val controller = new.host.controller
        ShadowSystemClock.advanceBy(Duration.ofHours(3))
        assertNotNull(controller.perform { controller.addPasskey("Telefono", TestCredentials()) })
        assertEquals(SessionKind.FULL, new.host.signedIn()?.kind)
        assertTrue("A questa sessione la conferma è chiusa, e non le serve", server.requests.none { it.path.startsWith("/v1/reauth") })
        assertTrue("Il codice usato non c'è più", controller.state.value.codeSpent && !controller.state.value.hasRecovery)

        assertNotNull(controller.perform { controller.createRecoveryCode(TestCredentials()) })
        controller.perform { controller.refreshProfile() }
        assertTrue(controller.state.value.hasRecovery)
        assertFalse(controller.state.value.codeSpent)
    }

    @Test
    fun anAccountBeingDeletedIsSavedWithTheCodeAlone() = runBlocking {
        val server = HubTestServer()
        val old = phone(server)
        old.signIn()
        val code = RecoveryCode.generate()
        old.host.custody.startEncryption(code)
        val until = System.currentTimeMillis() + 7 * 86_400_000L
        server.deletingUntil = until
        val new = phone(server)
        val entering = new.host.controller
        server.nextDevice = SecondDevice
        assertNotNull(entering.perform { entering.recoveryLogin(code.display) })
        assertTrue(entering.state.value.deleting)
        assertEquals(until, entering.state.value.deleteAfter)
        assertFalse(new.host.keyring.hasCustody)

        // Ci si pensa, e si annulla il giorno dopo a Store riaperto.
        new.restart()
        val controller = new.host.controller
        controller.refreshNow()
        assertNotNull(controller.perform { controller.cancelDeletion(TestCredentials()) })
        assertFalse(controller.state.value.deleting)
        assertEquals("Resta di recupero finché non c'è la passkey", SessionKind.RECOVERY, new.host.signedIn()?.kind)
        assertTrue("Il codice è già speso: i dati si aprono adesso o mai più", new.host.keyring.hasCustody)
        assertNotNull(controller.perform { controller.addPasskey("Telefono", TestCredentials()) })
        assertEquals(SessionKind.FULL, new.host.signedIn()?.kind)
        assertNotNull(controller.perform { controller.createRecoveryCode(TestCredentials()) })
        assertEquals(
            listOf("/v1/recovery/redeem", "/v1/account/restore", "/v1/passkeys/add/options", "/v1/passkeys/add/verify", "/v1/recovery"),
            server.requests.filter { it.method == "POST" }.map { it.path }.filter { p -> listOf("recovery", "restore", "passkeys/add").any(p::contains) }.takeLast(5),
        )
    }

    @Test
    fun aConfirmationThatHasExpiredIsAskedBeforeTheWorkAndNotAfterARefusal() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        val controller = phone.host.controller
        val seen = mutableListOf<WorkStep>()
        server.before = { controller.state.value.work?.now?.let { if (it != seen.lastOrNull()) seen += it } }
        assertNotNull(controller.perform { controller.register("Ada", 1990, TestCredentials()) })
        server.before = {}
        assertEquals("I passi reggono la sessione che nasce a metà", listOf(WorkStep.Prepare, WorkStep.CreateAccount, WorkStep.Encrypt), seen)
        controller.perform { controller.recoveryCodeSeen() }
        val passkey = TestCredentials()
        suspend fun code(credentials: AccountCredentials): List<String> {
            server.requests.clear()
            controller.perform { controller.createRecoveryCode(credentials) }
            return server.requests.map { "${it.method} ${it.path}" }
        }
        code(passkey)
        assertEquals("Appena entrati la conferma vale ancora", 0, passkey.assertions)

        ShadowSystemClock.advanceBy(Duration.ofMinutes(6))
        val steps = mutableListOf<WorkStep?>()
        val asked = object : AccountCredentials by passkey {
            override suspend fun passkey(options: String, create: Boolean) = passkey.passkey(options, create).also { steps += controller.state.value.work?.now }
        }
        controller.perform { controller.recoveryCodeSeen() }
        val calls = code(asked)
        assertEquals(listOf(WorkStep.Confirm), steps.toList())
        assertEquals(1, passkey.assertions)
        assertEquals("Il codice parte una volta sola, dopo la conferma", 1, calls.count { it == "POST /v1/recovery" })
        assertEquals(
            "Quattro richieste, e nessuna rifiutata",
            listOf("POST /v1/reauth/options", "POST /v1/reauth/verify", "GET /v1/keys", "POST /v1/recovery"),
            calls.filterNot { "session" in it },
        )
        assertNull("Finito il lavoro non restano passi", controller.state.value.work)

        controller.perform { controller.recoveryCodeSeen() }
        ShadowSystemClock.advanceBy(Duration.ofMinutes(6))
        code(object : AccountCredentials by passkey {
            override suspend fun passkey(options: String, create: Boolean): FluidPasskeyResult = throw CredentialStopped("Annullato")
        })
        assertFalse("Chi annulla non lascia un codice a metà", controller.state.value.hasPendingCode)
        assertNull(controller.state.value.work)
        // Dopo un furto la passkey può non esserci più, e a Store riaperto non si sa quando si è confermato: allora decide il server.
        phone.host.proofMark.keep(null)
        val gone = object : AccountCredentials by passkey {
            override suspend fun passkey(options: String, create: Boolean): FluidPasskeyResult = throw CredentialStopped("Nessuna passkey")
        }
        assertEquals(false, controller.perform { controller.rotateLost(gone) })
        assertEquals("La chiave è cambiata lo stesso", 2, phone.host.keyring.loadCustody()?.current)
        // Vale anche se la conferma è arrivata al server e la risposta no: il momento di prima non conta più.
        phone.host.proofMark.keep("$FirstDevice|${SystemClock.elapsedRealtime()}")
        ShadowSystemClock.advanceBy(Duration.ofMinutes(6))
        server.dropAfter = "POST /v1/reauth/verify"
        controller.perform { controller.rotateLost(passkey) }
        assertEquals(R.string.hub_offline, controller.state.value.notice)
        assertEquals(2, phone.host.keyring.loadCustody()?.current)
        assertEquals(false, controller.perform { controller.rotateLost(gone) })
        assertEquals(3, phone.host.keyring.loadCustody()?.current)
        // E lo Store riaperto dopo cinque minuti lo sa ancora: la chiede subito.
        code(passkey)
        controller.perform { controller.recoveryCodeSeen() }
        phone.host.proofMark.keep("$FirstDevice|${SystemClock.elapsedRealtime()}")
        ShadowSystemClock.advanceBy(Duration.ofMinutes(6))
        assertEquals("POST /v1/reauth/options", code(passkey).first { it.startsWith("POST") && "session" !in it })
        controller.perform { controller.recoveryCodeSeen() }
        // Il server resta l'ultimo a decidere: se la vuole lo stesso, la si dà.
        server.strongRoute = "POST /v1/recovery"
        code(passkey)
        server.strongRoute = "POST /v1/recovery"
        controller.perform { controller.recoveryCodeSeen() }
        val before = passkey.assertions
        assertEquals(2, code(passkey).count { it == "POST /v1/recovery" })
        assertEquals(before + 1, passkey.assertions)
    }

    /** Un altro dispositivo ha ricominciato da zero: la porta della seconda passkey non c'è più, e qui la si ricordava ancora. */
    @Test
    fun aDoorTheServerDroppedComesBackAtTheNextConfirmation() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        val controller = phone.host.controller
        assertNotNull(controller.perform { controller.register("Ada", 1990, TestCredentials()) })
        val code = checkNotNull(controller.perform { controller.createRecoveryCode(TestCredentials()) })
        controller.perform { controller.recoveryCodeSeen() }
        val second = TestCredentials(id = "c2Vjb25k")
        assertNotNull(controller.perform { controller.addPasskey(null, second) })
        assertTrue("prf:c2Vjb25k" in server.doors)
        server.doors.remove("prf:c2Vjb25k")
        assertNotNull(controller.perform { controller.openWithRecovery(code.display, TestCredentials()) })
        assertFalse("prf:c2Vjb25k" in checkNotNull(phone.host.keyring.loadCustody()).knownDoors)

        ShadowSystemClock.advanceBy(Duration.ofMinutes(6))
        assertNotNull(controller.perform { controller.createRecoveryCode(second) })
        assertEquals(1, second.assertions)
        assertTrue("La conferma la rimette", "prf:c2Vjb25k" in server.doors)
    }

    @Test
    fun aRecoveryCodeUsedTwiceSaysWhy() = runBlocking {
        val server = HubTestServer()
        val old = phone(server)
        old.signIn()
        val code = RecoveryCode.generate()
        old.host.custody.startEncryption(code)
        val first = phone(server)
        server.nextDevice = SecondDevice
        first.host.controller.recoveryLogin(code.display)
        val second = phone(server)
        assertNull(second.host.controller.perform { second.host.controller.recoveryLogin(code.display) })
        assertEquals(R.string.acct_code_refused, second.host.controller.state.value.notice)
        assertNull(second.host.signedIn())
    }

    @Test
    fun aLostAnswerToTheCodeIsAskedAgainByTheSameDevice() = runBlocking {
        // L'orologio del telefono giusto, indietro di tre ore, avanti di un giorno: conta solo l'ora del server.
        for (ahead in listOf(0L, 3 * 3_600_000L, -86_400_000L)) {
            val server = HubTestServer()
            val code = started(server)
            val new = phone(server)
            server.clockAheadMillis = ahead
            server.nextDevice = SecondDevice
            server.dropAfter = REDEEM
            assertNotNull("$ahead", new.host.controller.perform { new.host.controller.recoveryLogin(code.display) })
            assertEquals(SecondDevice, new.host.signedIn()?.deviceId)
            val sent = server.requests.filter { it.path == "/v1/recovery/redeem" }
            assertEquals("Due volte lo stesso corpo, con la stessa chiave del dispositivo", 2, sent.size)
            assertEquals(sent[0].body!!.decodeToString(), sent[1].body!!.decodeToString())
            assertEquals("La prova c'è dalla prima volta, e ogni volta è nuova", 2, sent.mapNotNull { it.headers[AccountHeaders.DEVICE_PROOF] }.toSet().size)
            assertTrue(new.host.keyring.hasCustody)
        }
    }

    @Test
    fun aLostAnswerIsStillAskedAgainAfterTheStoreWasClosed() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        val new = phone(server)
        server.clockAheadMillis = 3 * 3_600_000L
        server.nextDevice = SecondDevice
        server.before = { if (it == REDEEM) server.dropAfter = REDEEM }
        assertNull(new.host.controller.perform { new.host.controller.recoveryLogin(code.display) })
        assertEquals(R.string.acct_code_maybe_used, new.host.controller.state.value.notice)

        server.before = {}
        server.dropAfter = null
        new.restart()
        val controller = new.host.controller
        assertNotNull("Per lo Store è la prima volta, per il server no", controller.perform { controller.recoveryLogin(code.display) })
        assertEquals(SecondDevice, new.host.signedIn()?.deviceId)
    }

    /** Un account con la cifratura accesa, e un telefono nuovo entrato con una passkey che non apre niente. */
    private suspend fun CoroutineScope.locked(server: HubTestServer): Pair<RecoveryCode, TestPhone> {
        val code = started(server)
        val new = phone(server)
        new.signIn(SecondDevice)
        new.host.controller.run { perform { refreshProfile() } }
        assertTrue(new.host.controller.state.value.needsDoor)
        return code to new
    }

    @Test
    fun aMistypedCodeWhileReopeningIsNotTampering() = runBlocking {
        val server = HubTestServer()
        val (code, new) = locked(server)
        val controller = new.host.controller
        for (wrong in listOf(RecoveryCode.generate().display, code.display.let { (if (it[0] == 'A') "B" else "A") + it.drop(1) })) {
            assertNull(controller.perform { controller.openWithRecovery(wrong, TestCredentials()) })
            assertEquals(R.string.acct_open_code_wrong, controller.state.value.notice)
            assertFalse(controller.state.value.tampered)
            assertEquals(AccountStanding.Locked, controller.state.value.standing(SessionKind.FULL))
        }
        assertNotNull(controller.perform { controller.openWithRecovery(code.display, TestCredentials()) })
        assertTrue(new.host.keyring.hasCustody)
    }

    @Test
    fun aPasskeyThatNeverHadADoorIsNotTampering() = runBlocking {
        val server = HubTestServer()
        val (_, new) = locked(server)
        val controller = new.host.controller
        assertNull(controller.perform { controller.openWithPasskey(TestCredentials()) })
        assertEquals(R.string.hub_passkey_no_door, controller.state.value.notice)
        assertFalse(controller.state.value.tampered)
    }

    @Test
    fun aRealTamperingIsStillSaid() = runBlocking {
        // Anche con un codice sbagliato: a non tornare è la catena, non quello che si è scritto.
        for (right in listOf(true, false)) {
            val server = HubTestServer()
            val (code, new) = locked(server)
            server.tamperKeys = true
            val controller = new.host.controller
            assertFalse(controller.state.value.tampered)
            assertNull(controller.perform { controller.openWithRecovery(if (right) code.display else RecoveryCode.generate().display, TestCredentials()) })
            assertTrue("codice giusto: $right", controller.state.value.tampered)
        }
    }

    @Test
    fun aManagerThatGivesTheValueOnlyOnAccessStillOpensTheData() = runBlocking {
        val server = HubTestServer()
        val old = phone(server)
        val slow = TestCredentials(prfAtCreation = false)
        assertEquals(true, old.host.controller.perform { old.host.controller.register("Ada", 1990, slow, { "Samsung Pass" }) })
        assertEquals("Un accesso subito dopo la creazione", 1, slow.assertions)
        assertTrue("prf:dGVzdA" in server.doors)
        assertEquals("Il nome è di chi la conserva, non del telefono", listOf("Samsung Pass"), server.passkeys.map { it.text("nickname") })

        val new = phone(server)
        server.nextDevice = SecondDevice
        assertNotNull(new.host.controller.perform { new.host.controller.login(TestCredentials()) })
        assertTrue("Sul telefono nuovo entra e legge", new.host.keyring.hasCustody)

        val second = TestCredentials(prfAtCreation = false, id = "c2Vjb25k")
        assertNotNull(old.host.controller.perform { old.host.controller.addPasskey(null, second) { "Bitwarden" } })
        assertTrue("prf:c2Vjb25k" in server.doors)
        assertEquals("Bitwarden", server.passkeys.last().text("nickname"))

        val never = TestCredentials(prf = false, id = "bmV2ZXI")
        assertNotNull(old.host.controller.perform { old.host.controller.addPasskey(null, never) })
        assertEquals("Chi dice «no» non viene disturbato due volte", 0, never.assertions)
        assertFalse("prf:bmV2ZXI" in server.doors)
    }

    @Test
    fun aConfirmationGivesTheMissingDoor() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        phone.signIn()
        phone.host.custody.startEncryption(RecoveryCode.generate())
        val controller = phone.host.controller
        assertFalse("prf:dGVzdA" in server.doors)
        server.strongRoute = "POST /v1/devices/sign-out-others"
        server.failOnce = "PUT /v1/keys/doors/prf:dGVzdA" to 503
        assertNotNull("La porta non riesce, ma quello che si confermava sì", controller.perform { controller.signOutOthers(TestCredentials()) })
        assertFalse("prf:dGVzdA" in server.doors)
        server.strongRoute = "POST /v1/devices/sign-out-others"
        assertNotNull(controller.perform { controller.signOutOthers(TestCredentials()) })
        assertTrue("prf:dGVzdA" in server.doors)

        assertNull(controller.perform { controller.letPasskeyOpenData("altra", TestCredentials()) })
        assertEquals(R.string.acct_passkey_other, controller.state.value.notice)
        assertNull(controller.perform { controller.letPasskeyOpenData("bmV2ZXI", TestCredentials(prf = false, id = "bmV2ZXI")) })
        assertEquals(R.string.acct_passkey_cannot_open, controller.state.value.notice)
        assertNotNull(controller.perform { controller.letPasskeyOpenData("c2Vjb25k", TestCredentials(id = "c2Vjb25k")) })
        assertTrue("prf:c2Vjb25k" in server.doors)
    }

    @Test
    fun aLostAnswerAtTheStartDoesNotMakeTwoAccounts() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        val controller = phone.host.controller
        server.dropAfter = "POST /v1/passkeys/register/verify"
        assertNull(controller.perform { controller.register("Ada", 1990, TestCredentials()) })
        assertEquals(R.string.acct_register_unsure, controller.state.value.notice)
        assertNull(phone.host.signedIn())
        assertNotNull("La passkey appena creata è quella giusta", controller.perform { controller.login(TestCredentials()) })
        assertNotNull(phone.host.signedIn())

        val other = phone(HubTestServer().also { it.failOnce = "POST /v1/passkeys/register/verify" to 503 }).host.controller
        assertNull(other.perform { other.register("Ada", 1990, TestCredentials()) })
        assertEquals("Un guasto non dice se era già nato", R.string.acct_register_unsure, other.state.value.notice)
    }

    @Test
    fun aDeviceTheServerForgotSignsInAgainAndKeepsItsKeys() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        val controller = phone.host.controller
        assertNotNull(controller.perform { controller.register("Ada", 1990, TestCredentials()) })
        val account = phone.host.signedIn()?.accountId
        server.nextDevice = SecondDevice
        server.forgotten = true
        assertNotNull(server.doors.remove(DoorSecret.deviceDoorId(FirstDevice)))

        controller.refreshNow()
        assertTrue(controller.state.value.sessionEnded)
        assertEquals(AccountStanding.SignInAgain, controller.state.value.standing(SessionKind.FULL))
        assertTrue("Una riga che manca non è una revoca: le chiavi restano", phone.host.keyring.hasCustody)
        assertNull(controller.perform { controller.renameDevice(FirstDevice, "Altro nome", current = true, TestCredentials()) })
        assertEquals(R.string.acct_again_title, controller.state.value.notice)

        server.nextAccount = "acc_other"
        assertNull(controller.perform { controller.login(TestCredentials()) })
        assertEquals(R.string.acct_again_other, controller.state.value.notice)
        val closed = server.requests.single { it.path == "/v1/session/logout" }
        assertTrue("Si chiude quella dell'altro, non la propria", closed.headers["authorization"].orEmpty().endsWith("test-access-$SecondDevice"))
        assertEquals(account, phone.host.signedIn()?.accountId)
        assertTrue(phone.host.keyring.hasCustody && controller.state.value.sessionEnded)

        server.nextAccount = TestAccount
        assertNotNull(controller.perform { controller.login(TestCredentials()) })
        assertEquals(SecondDevice, phone.host.signedIn()?.deviceId)
        assertTrue(DoorSecret.deviceDoorId(SecondDevice) in server.doors)
        controller.refreshNow()
        assertFalse(controller.state.value.sessionEnded || controller.state.value.tampered || controller.state.value.needsDoor)
    }

    @Test
    fun signingInAgainAfterTheKeyChangedOpensTheNewOne() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        val controller = phone.host.controller
        assertNotNull(controller.perform { controller.register("Ada", 1990, TestCredentials()) })
        val other = phone(server)
        server.nextDevice = SecondDevice
        assertNotNull(other.host.controller.perform { other.host.controller.login(TestCredentials()) })
        server.doors.remove(DoorSecret.deviceDoorId(FirstDevice))
        val mine = checkNotNull(other.host.keyring.loadCustody())
        mine.forgetDoor(DoorSecret.deviceDoorId(FirstDevice))
        other.host.keyring.saveCustody(mine, other.host.workKeyGrants())
        other.host.custody.rotate()

        server.nextDevice = "dev_third"
        server.forgotten = true
        controller.refreshNow()
        assertNotNull(controller.perform { controller.login(TestCredentials()) })
        assertFalse(controller.state.value.tampered || controller.state.value.needsDoor)
        assertEquals(2, phone.host.keyring.loadCustody()?.current)
        assertTrue(DoorSecret.deviceDoorId("dev_third") in server.doors)
    }

    /** La porta si scrive solo con una prova di meno di cinque minuti: se al rientro non è arrivata, dopo serve una conferma. */
    @Test
    fun aDoorLostWhileSigningInAgainIsAskedForNotCalledTampering() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        var controller = phone.host.controller
        assertNotNull(controller.perform { controller.register("Ada", 1990, TestCredentials()) })
        server.doors.remove(DoorSecret.deviceDoorId(FirstDevice))
        server.nextDevice = SecondDevice
        server.forgotten = true
        controller.refreshNow()
        val door = "PUT /v1/keys/doors/${DoorSecret.deviceDoorId(SecondDevice)}"
        server.failOnce = door to 503
        // Una passkey che non apre i dati: al rientro non c'è un'altra strada che rifaccia la porta.
        assertNotNull(controller.perform { controller.login(TestCredentials(prf = false)) })
        assertTrue(phone.host.keyring.hasCustody && controller.state.value.needsDoor)
        server.forgotten = false

        // A Store riaperto quello che si sapeva è perso: lo riscopre il controllo, con la rete che cade e poi con la conferma scaduta.
        phone.restart()
        controller = phone.host.controller
        assertFalse(controller.state.value.needsDoor)
        server.failOnce = door to 503
        controller.refreshNow()
        assertTrue(controller.state.value.needsDoor)
        phone.restart()
        controller = phone.host.controller
        server.strongRoute = door
        controller.refreshNow()
        assertEquals("I dati qui si leggono: manca solo la conferma", AccountStanding.Confirm, controller.state.value.standing(SessionKind.FULL))
        assertFalse(controller.state.value.tampered)

        server.before = { if (it == door) throw IOException("Synthetic offline") }
        assertNull(controller.perform { controller.openWithPasskey(TestCredentials(prf = false)) })
        assertEquals("È la rete, non la passkey", R.string.hub_offline, controller.state.value.notice)
        server.before = {}
        assertNotNull(controller.perform { controller.openWithPasskey(TestCredentials(prf = false)) })
        assertTrue(DoorSecret.deviceDoorId(SecondDevice) in server.doors)
        controller.refreshNow()
        assertFalse(controller.state.value.needsDoor || controller.state.value.tampered)
        assertNotNull(controller.perform { controller.createRecoveryCode(TestCredentials()) })
        assertFalse(controller.state.value.tampered)
    }

    @Test
    fun aDeletedAccountIsNotOneToSignBackInTo() = runBlocking {
        for (over in listOf(true, false)) {
            val server = HubTestServer()
            val phone = phone(server)
            phone.signIn()
            phone.host.deletionMark.keep((System.currentTimeMillis() + if (over) -60_000 else 86_400_000).toString())
            server.nextDevice = SecondDevice
            server.forgotten = true
            phone.host.controller.refreshNow()
            assertEquals(if (over) AccountStanding.Deleted else AccountStanding.SignInAgain, phone.host.controller.state.value.standing(SessionKind.FULL))
        }
        // La data da sola non basta: la cancellazione vera può slittare, e un altro dispositivo può averla annullata.
        val late = phone(HubTestServer().also { it.deletingUntil = System.currentTimeMillis() - 60_000 })
        late.signIn()
        late.host.controller.refreshNow()
        assertEquals(AccountStanding.Deleting, late.host.controller.state.value.standing(SessionKind.FULL))
        val phone = phone(HubTestServer())
        phone.signIn()
        phone.host.deletionMark.keep((System.currentTimeMillis() - 60_000).toString())
        phone.host.controller.refreshNow()
        assertFalse(phone.host.controller.state.value.sessionEnded)
        assertNull(phone.host.deletionMark.read())
    }

    /** Dopo un furto la chiave si può cambiare subito. Il codice che aspettava è preparato con quella di prima: si annulla e si dice. */
    @Test
    fun changingTheKeyDropsTheCodeThatWasWaiting() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        val controller = phone.host.controller
        assertNotNull(controller.perform { controller.register("Ada", 1990, TestCredentials()) })
        assertEquals(false, controller.perform { controller.rotateLost(TestCredentials()) })
        server.waitRoute = "POST /v1/recovery"
        server.waitUntil = System.currentTimeMillis() + 86_400_000L
        controller.perform { controller.createRecoveryCode(TestCredentials()) }
        assertEquals(server.waitUntil, controller.state.value.keyBetterFrom)
        assertTrue(controller.state.value.hasPendingCode || controller.state.value.activeRecoveryCode != null)

        assertEquals(true, controller.perform { controller.rotateLost(TestCredentials()) })
        assertEquals(3, phone.host.keyring.loadCustody()?.current)
        assertEquals(1, server.requests.count { it.method == "DELETE" && it.path == "/v1/pending/pnd_test" })
        assertNull(controller.state.value.keyBetterFrom)
        assertFalse("Su carta non serve più", controller.state.value.hasPendingCode || controller.state.value.activeRecoveryCode != null)
    }

    @Test
    fun aWrongClockIsNotTheEndOfTheSession() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        phone.signIn()
        val controller = phone.host.controller
        server.refreshKey = phone.key.publicJwk
        server.clockAheadMillis = 3_600_000
        ShadowSystemClock.advanceBy(Duration.ofHours(1))
        assertNotNull("La prova va rifatta con l'ora del server", controller.perform { controller.refreshProfile() })
        assertEquals(2, server.requests.count { it.path == "/v1/session/refresh" })
        assertFalse(controller.state.value.sessionEnded)
    }

    @Test
    fun aTokenTheServerDropsEarlyIsJustRenewed() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        phone.signIn()
        server.staleToken = "test-access-$FirstDevice"
        val controller = phone.host.controller
        assertNotNull(controller.perform { controller.refreshProfile() })
        assertFalse(controller.state.value.sessionEnded)
    }

    /**
     * Il server esclude i doppioni: col codice, su un dispositivo che ha già una passkey, aggiungerne una è impossibile per sempre. Le
     * due sessioni hanno la stessa chiave del dispositivo, e la vecchia può essere già stata chiusa da un altro telefono.
     */
    @Test
    fun whoRecoversWhereAPasskeyAlreadyIsCanUseThatOne() = runBlocking {
        for (newer in listOf(false, true)) for (closed in listOf(null, "recovery", "lost")) {
            val case = "server nuovo: $newer, vecchia sessione: $closed"
            val server = HubTestServer().also { it.codeOutlivesSignIn = newer }
            val phone = recovered(server)
            server.recoveryAuthorized = newer
            val controller = phone.host.controller
            val before = phone.host.signedIn()?.deviceId
            val key = phone.key.publicJwk
            val here = TestCredentials(prf = false, exists = true)
            assertNull(controller.perform { controller.addPasskey(null, here) })
            assertTrue(controller.state.value.passkeyHere)

            server.nextDevice = "dev_third"
            server.logoutRevokedReason = closed
            assertNotNull(case, controller.perform { controller.login(here) })
            assertEquals(case, "dev_third", phone.host.signedIn()?.deviceId)
            assertEquals(SessionKind.FULL, phone.host.signedIn()?.kind)
            assertEquals("$case: la chiave serve al prossimo rinnovo", key, phone.key.publicJwk)
            assertFalse(controller.state.value.passkeyHere || controller.state.value.hasRemoteExit)
            assertTrue("$case: i dati aperti restano aperti", phone.host.keyring.hasCustody && !controller.state.value.needsDoor)
            assertTrue(DoorSecret.deviceDoorId("dev_third") in server.doors)
            assertTrue("Si chiude la sessione del codice", server.requests.single { it.path == "/v1/session/logout" }.headers["authorization"].orEmpty().endsWith("$before"))
            controller.refreshNow()
            assertFalse(case, controller.state.value.tampered || controller.state.value.needsDoor || controller.state.value.sessionEnded)
            assertEquals("$case: il codice si rifà solo se non vale più", newer, controller.state.value.hasRecovery)
            assertEquals(case, !newer, controller.state.value.codeSpent)
        }
    }

    /** Il token del codice è scaduto e la sua sessione non c'è più: si scopre prima di registrare la chiave, non dopo. */
    @Test
    fun aRecoverySessionClosedMeanwhileBecomesANormalSignIn() = runBlocking {
        val server = HubTestServer()
        val phone = recovered(server)
        val controller = phone.host.controller
        ShadowSystemClock.advanceBy(Duration.ofHours(1))
        server.revoked = true
        server.before = { if (it == "POST /v1/passkeys/login/options") server.revoked = false }
        server.nextDevice = "dev_third"
        assertNotNull(controller.perform { controller.login(TestCredentials()) })
        assertEquals("dev_third", phone.host.signedIn()?.deviceId)
        val sent = AccountProtocol.parse(server.requests.single { it.path == "/v1/passkeys/login/verify" }.body!!.decodeToString())
        assertEquals("La chiave registrata è quella che c'è", phone.key.publicJwk, sent?.obj("device")?.obj("deviceKey"))
        assertTrue(server.requests.none { it.path == "/v1/session/logout" })
    }

    /** I dati non si sono ancora aperti quando si entra con la passkey: il codice già scritto non si deve ridigitare. */
    @Test
    fun theCodeStillOpensTheDataAfterSigningInWithAPasskey() = runBlocking {
        val server = HubTestServer()
        server.before = { if (it == "GET /v1/keys" && server.nextDevice == SecondDevice) throw IOException("Synthetic offline") }
        val phone = recovered(server)
        assertTrue(phone.host.controller.state.value.dataWaiting)
        assertFalse(phone.host.keyring.hasCustody)
        // Lo Store si chiude a metà dell'ingresso, col codice già spostato: riaperto, la sessione è ancora quella di prima.
        phone.host.usedCode.keepFor(TestAccount, null, checkNotNull(phone.host.usedCode.read()))
        phone.restart()
        assertNotNull(phone.host.usedCode.read())

        val controller = phone.host.controller
        server.nextDevice = "dev_third"
        assertNotNull(controller.perform { controller.login(TestCredentials(prf = false)) })
        assertTrue("Lo apre il codice, che ha seguito il dispositivo", phone.host.keyring.hasCustody)
        assertFalse(phone.host.usedCode.waiting || controller.state.value.dataWaiting || controller.state.value.needsDoor)
        assertTrue(DoorSecret.deviceDoorId("dev_third") in server.doors)
    }

    @Test
    fun onlyTheRightRefusalMeansAPasskeyIsAlreadyHere() {
        for (labels in listOf(FluidAuthLabels.of(FluidLanguage.Italian), FluidAuthLabels.of(FluidLanguage.English))) {
            assertTrue(AuthResult.Failed(labels.alreadyExists, null).isAlreadyThere(labels))
            assertFalse(AuthResult.Failed(labels.interrupted, null, retry = true).isAlreadyThere(labels))
            assertFalse(AuthResult.Cancelled.isAlreadyThere(labels))
        }
    }

    @Test
    fun aLostDeviceIsDeclaredLostAndTheKeyIsNotOptional() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        val controller = phone.host.controller
        assertNotNull(controller.perform { controller.register("Ada", 1990, TestCredentials()) })
        fun reasons() = server.requests.filter { it.method == "DELETE" && it.path.startsWith("/v1/devices/") }.map { it.body?.decodeToString().orEmpty() }
        assertNotNull(controller.perform { controller.revokeDevice("dev_old", TestCredentials()) })
        assertFalse(controller.state.value.keyChangeLost)
        assertNotNull(controller.perform { controller.revokeDevice("dev_stolen", TestCredentials(), lost = true) })
        assertEquals(listOf("", """{"reason":"lost"}"""), reasons())
        assertTrue(controller.state.value.keyChangeDue && controller.state.value.keyChangeLost)
        assertNotNull(controller.perform { controller.revokeDevice("dev_other", TestCredentials()) })
        phone.restart()
        val again = phone.host.controller
        again.perform { again.refreshProfile() }
        assertTrue("Toglierne un altro, o riaprire lo Store, non lo fa dimenticare", again.state.value.keyChangeLost)
        assertEquals(false, again.perform { again.rotateLost(TestCredentials()) })
        assertFalse(again.state.value.keyChangeDue || again.state.value.keyChangeLost)
    }

    @Test
    fun namesFitWhatTheServerTakes() = runBlocking {
        assertEquals("Casa di Ada", DeviceName.clean("  Casa\n di  Ada "))
        assertEquals("Un'emoji a metà non si spedisce", "a".repeat(39), DeviceName.clean("a".repeat(39) + "\uD83D\uDE00"))
        val server = HubTestServer()
        val phone = phone(server)
        val controller = phone.host.controller
        val long = "Passkey di una persona con un nome davvero lungo"
        assertNotNull(controller.perform { controller.register("Ada", 1990, TestCredentials(), { long }) })
        assertEquals(long.take(40).trim(), server.passkeys.single().text("nickname"))
        assertNotNull(controller.perform { controller.renamePasskey("dGVzdA", long + long) })
        assertNotNull(controller.perform { controller.renameDevice(FirstDevice, long, current = true, TestCredentials()) })
    }

    @Test
    fun aPasskeyIsNamedAfterWhoKeepsIt() {
        assertEquals("Samsung Pass", (PasskeyManager.of("53414D53-554E-4700-0000-000000000000") as PasskeyManager.Named).name)
        assertEquals(R.string.acct_manager_google, (PasskeyManager.of("ea9b8d66-4d01-1d21-3ce4-b6b48cb575d4") as PasskeyManager.Worded).name)
        assertNull(PasskeyManager.of("00000000-0000-0000-0000-000000000000"))
        assertNull(PasskeyManager.of(null))
    }

    @Test
    fun aRefusalCausedByTheClockIsTriedOnceMore() = runBlocking {
        for (ahead in listOf(600_000L, -600_000L)) {
            val server = HubTestServer()
            val code = started(server)
            val new = phone(server)
            server.clockAheadMillis = ahead
            server.hidesTheTime = true
            server.nextDevice = SecondDevice
            server.dropAfter = REDEEM
            val answers = redeemAnswers(server)
            assertNotNull("$ahead", new.host.controller.perform { new.host.controller.recoveryLogin(code.display) })
            assertEquals(SecondDevice, new.host.signedIn()?.deviceId)
            assertEquals("Entra e la risposta si perde, rifiuto per l'ora, entra", 3, answers())

            // A Store riaperto è un altro primo tentativo: lo rivela l'ora, che si sposta col rifiuto.
            val closed = HubTestServer()
            val other = started(closed)
            val phone = phone(closed)
            closed.clockAheadMillis = ahead
            closed.hidesTheTime = true
            closed.nextDevice = SecondDevice
            closed.before = { if (it == REDEEM) closed.dropAfter = REDEEM }
            phone.host.controller.perform { phone.host.controller.recoveryLogin(other.display) }
            closed.before = {}
            closed.dropAfter = null
            phone.restart()
            assertNotNull("$ahead", phone.host.controller.perform { phone.host.controller.recoveryLogin(other.display) })
        }
    }

    @Test
    fun aWrongCodeWithAWrongClockIsStillAWrongCode() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        phone(server).also { server.nextDevice = SecondDevice }.host.controller.recoveryLogin(code.display)
        server.clockAheadMillis = 600_000
        server.hidesTheTime = true
        val late = phone(server)
        val answers = redeemAnswers(server)
        assertNull(late.host.controller.perform { late.host.controller.recoveryLogin(code.display) })
        assertEquals(R.string.acct_code_refused, late.host.controller.state.value.notice)
        assertEquals("Una volta in più, non all'infinito", 2, answers())
    }

    @Test
    fun tooManyTriesSayNothingAboutTheCode() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        val new = phone(server)
        val controller = new.host.controller
        server.failOnce = REDEEM to 429
        assertNull(controller.perform { controller.recoveryLogin(code.display) })
        assertNotEquals(R.string.acct_code_refused, controller.state.value.notice)
        assertNotEquals(R.string.acct_code_maybe_used, controller.state.value.notice)
        // Dopo una risposta persa, invece, conta sapere che c'è un giorno.
        server.before = { if (it == REDEEM && server.requests.count { sent -> sent.path == "/v1/recovery/redeem" } == 1) server.dropAfter = REDEEM else if (it == REDEEM) server.failOnce = REDEEM to 429 }
        assertNull(controller.perform { controller.recoveryLogin(code.display) })
        assertEquals(R.string.acct_code_maybe_used, controller.state.value.notice)
    }

    private fun redeemAnswers(server: HubTestServer): () -> Int {
        val before = server.requests.count { it.path == "/v1/recovery/redeem" }
        return { server.requests.count { it.path == "/v1/recovery/redeem" } - before }
    }

    @Test
    fun withoutNetworkTheCodeIsNotEvenSent() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        val new = phone(server)
        server.before = { if (it == "GET /v1/account") throw IOException("Synthetic interruption") }
        assertNull(new.host.controller.perform { new.host.controller.recoveryLogin(code.display) })
        assertEquals("Il codice è intatto: non si allarma nessuno", R.string.hub_offline, new.host.controller.state.value.notice)
        assertTrue(server.requests.none { it.path == "/v1/recovery/redeem" })
    }

    @Test
    fun aRepeatWithoutTheRightProofIsRefused() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        val new = phone(server)
        server.nextDevice = SecondDevice
        new.host.controller.recoveryLogin(code.display)
        val first = server.requests.single { it.path == "/v1/recovery/redeem" }
        val url = first.headers.getValue(AccountHeaders.DEVICE_PROOF).split('.')[1]
            .let { AccountProtocol.parse(PampaBase64.decode(it).decodeToString())?.text("htu").orEmpty() }
        assertTrue(url, url.endsWith("/v1/recovery/redeem"))
        val base = url.removeSuffix("/v1/recovery/redeem")
        suspend fun repeat(proof: String?) =
            server.execute(base, ServerRequest("POST", "/v1/recovery/redeem", listOfNotNull(proof?.let { AccountHeaders.DEVICE_PROOF to it }).toMap(), first.body)).status
        val now = System.currentTimeMillis()
        assertEquals("senza prova", 401, repeat(null))
        assertEquals("altro indirizzo", 401, repeat(DeviceProof.create(new.key, "POST", "$base/v1/session/refresh", code.auth, now)))
        assertEquals("altro codice", 401, repeat(DeviceProof.create(new.key, "POST", url, "altro", now)))
        assertEquals("altra chiave", 401, repeat(DeviceProof.create(SoftwareDeviceKey(), "POST", url, code.auth, now)))
        assertEquals("vecchia", 401, repeat(DeviceProof.create(new.key, "POST", url, code.auth, now - 600_000)))
        assertEquals(200, repeat(DeviceProof.create(new.key, "POST", url, code.auth, now)))
    }

    @Test
    fun onceTheDeletionHasStartedThereIsNothingToCancel() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        phone.signIn()
        val controller = phone.host.controller
        server.deletingUntil = System.currentTimeMillis() + 60_000
        controller.refreshNow()
        assertTrue(controller.state.value.deleting)
        assertFalse(controller.state.value.deletionStarted)
        // La pagina è rimasta aperta, e intanto il momento è passato.
        server.deletingUntil = System.currentTimeMillis() - 1
        assertNull(controller.perform { controller.cancelDeletion(TestCredentials()) })
        assertEquals(R.string.acct_delete_started, controller.state.value.notice)
        assertTrue(controller.state.value.deletionStarted)

        val later = phone(server)
        later.signIn()
        later.host.controller.refreshNow()
        assertTrue("Chi apre dopo lo sa già", later.host.controller.state.value.deletionStarted)
    }

    @Test
    fun whenNoAnswerComesThePersonKnowsThereIsADay() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        val new = phone(server)
        val controller = new.host.controller
        server.before = { if (it == "POST /v1/recovery/redeem") throw IOException("Synthetic interruption") }
        assertNull(controller.perform { controller.recoveryLogin(code.display) })
        assertEquals(R.string.acct_code_maybe_used, controller.state.value.notice)
        server.before = { if (it == "POST /v1/recovery/redeem") throw UnknownHostException("Synthetic") }
        assertNull(controller.perform { controller.recoveryLogin(code.display) })
        assertEquals("Mai partita: manca solo la rete", R.string.hub_offline, controller.state.value.notice)
    }

    @Test
    fun aNewerCodeMadeElsewhereIsClosedDataNotTampering() = runBlocking {
        val server = HubTestServer()
        val old = phone(server)
        old.signIn()
        val code = RecoveryCode.generate()
        old.host.custody.startEncryption(code)
        val new = phone(server)
        val controller = new.host.controller
        server.nextDevice = SecondDevice
        server.failOnce = "GET /v1/keys" to 503
        controller.perform { controller.recoveryLogin(code.display) }
        assertTrue(new.host.usedCode.waiting)
        old.host.custody.createRecoveryCode()
        controller.refreshNow()
        assertFalse(controller.state.value.tampered)
        assertTrue(controller.state.value.needsDoor)
        assertFalse(new.host.usedCode.waiting)
    }

    @Test
    fun aRequestCancelledElsewhereDoesNotLingerHere() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        phone.signIn()
        val controller = phone.host.controller
        server.waitRoute = "POST /v1/devices/sign-out-others"
        server.waitUntil = System.currentTimeMillis() + 86_400_000
        controller.perform { controller.signOutOthers(TestCredentials()) }
        assertNotNull(controller.state.value.leavingAt)
        server.extraRoutes = mapOf("GET /v1/account" to json("""{"displayName":"Ada","status":"active","methods":{"passkeys":1},"e2e":{"enabled":false},"pending":[]}"""))
        controller.refreshNow()
        assertNull(controller.state.value.leavingAt)
    }

    @Test
    fun startingOverLeavesNoKeyToChange() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        phone.signIn()
        phone.host.custody.startEncryption(RecoveryCode.generate())
        val controller = phone.host.controller
        phone.host.keyMark.keep("?")
        phone.host.leaveMark.keep("${System.currentTimeMillis() + 86_400_000}|pnd_test")
        controller.perform { controller.reset(TestCredentials()) }
        controller.perform { controller.refreshProfile() }
        assertFalse(controller.state.value.keyChangeDue)
        assertNull(phone.host.keyMark.read())
        assertNull(phone.host.leaveMark.read())
    }

    @Test
    fun aCodeThatCannotBeRepeatedIsRefusedOnceAndSaysWhy() = runBlocking {
        // Un'altra chiave; passate le 24 ore, o con quel dispositivo uscito; a sessione già normale.
        for (reason in listOf("altra chiave", "tempo o uscita", "già normale")) {
            val server = HubTestServer()
            val code = started(server)
            val new = phone(server)
            server.nextDevice = SecondDevice
            new.host.controller.recoveryLogin(code.display)
            if (reason == "tempo o uscita") server.repeatOpen = false
            if (reason == "già normale") new.host.controller.addPasskey(null, TestCredentials())
            val key = if (reason == "altra chiave") SoftwareDeviceKey() else new.key
            val again = TestPhone(app, folder.newFolder(), server, this, key = key)
            server.requests.clear()
            assertNull(reason, again.host.controller.perform { again.host.controller.recoveryLogin(code.display) })
            assertEquals(reason, R.string.acct_code_refused, again.host.controller.state.value.notice)
            assertEquals("Su un rifiuto ci si ferma", 1, server.requests.count { it.path == "/v1/recovery/redeem" })
        }
    }

    @Test
    fun aPassingFailureOfTheServerDoesNotThrowTheCodeAway() = runBlocking {
        for (status in listOf(429, 500, 503)) {
            val server = HubTestServer()
            val code = started(server)
            val new = phone(server)
            server.nextDevice = SecondDevice
            server.failOnce = "GET /v1/keys" to status
            assertNotNull(new.host.controller.perform { new.host.controller.recoveryLogin(code.display) })
            assertTrue("$status", new.host.usedCode.waiting)
            new.host.controller.refreshNow()
            assertTrue("$status", new.host.keyring.hasCustody)
        }
    }

    @Test
    fun aPhoneThatLocksWhileTheCodeIsOnItsWayLosesNothing() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        val new = phone(server)
        server.nextDevice = SecondDevice
        new.custody.locked = true
        assertNotNull(new.host.controller.perform { new.host.controller.recoveryLogin(code.display) })
        assertNotNull(new.host.signedIn())
        assertFalse(new.host.keyring.hasCustody)
        new.restart()
        new.custody.locked = false
        new.host.controller.refreshNow()
        assertTrue(new.host.keyring.hasCustody)
    }

    @Test
    fun leavingForgetsTheCodeToo() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        val new = phone(server)
        server.nextDevice = SecondDevice
        server.failOnce = "GET /v1/keys" to 503
        new.host.controller.perform { new.host.controller.recoveryLogin(code.display) }
        assertTrue(new.host.usedCode.waiting)
        new.host.controller.signOut()
        assertFalse(new.host.usedCode.waiting)
        assertFalse(File(new.root, "recovery-used").exists())
    }

    @Test
    fun aMissingDoorIsClosedDataNotTampering() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        server.doors.remove(DoorSecret.RECOVERY_DOOR)
        val new = phone(server)
        server.nextDevice = SecondDevice
        assertNotNull(new.host.controller.perform { new.host.controller.recoveryLogin(code.display) })
        assertFalse(new.host.controller.state.value.tampered)
        assertTrue(new.host.controller.state.value.needsDoor)
        assertFalse("Con quel codice non si apriranno più: non si promette il contrario", new.host.controller.state.value.dataWaiting)
    }

    @Test
    fun whoGetsInWithTheCodeIsInEvenIfTheNetworkFalls() = runBlocking {
        val server = HubTestServer()
        val old = phone(server)
        old.signIn()
        val code = RecoveryCode.generate()
        old.host.custody.startEncryption(code)
        val new = phone(server)
        val controller = new.host.controller
        server.nextDevice = SecondDevice
        server.before = {
            if (it.startsWith("GET /v1/") && server.requests.any { sent -> sent.path == "/v1/recovery/redeem" }) {
                assertNotNull("La sessione si salva prima di chiedere altro: il codice non c'è già più", new.host.signedIn())
                throw IOException("Synthetic offline")
            }
        }
        assertNotNull("È entrato: la pagina dopo si apre", controller.perform { controller.recoveryLogin(code.display) })
        assertTrue(controller.state.value.dataWaiting)
        assertFalse(new.host.keyring.hasCustody)
        assertTrue("Sul telefono c'è solo cifrato", new.root.walk().filter(File::isFile).none { code.display in it.readText(Charsets.ISO_8859_1) })

        new.restart()
        server.before = {}
        new.host.controller.refreshNow()
        assertTrue("A Store riaperto i dati si aprono da soli", new.host.keyring.hasCustody)
        assertFalse(new.host.usedCode.waiting)
        assertFalse(new.host.controller.state.value.dataWaiting)
        assertEquals("Test Person", new.host.signedIn()?.displayName)
    }

    @Test
    fun aPasskeyWhoseAnswerWasLostStillEndsTheRecovery() = runBlocking {
        val server = HubTestServer()
        val new = recovered(server)
        val controller = new.host.controller
        server.extraRoutes = mapOf("GET /v1/account" to json("""{"displayName":"Ada","status":"active","methods":{"passkeys":1},"e2e":{"enabled":true},"session":{"kind":"recovery"}}"""))
        controller.refreshNow()
        assertEquals(SessionKind.RECOVERY, new.host.signedIn()?.kind)
        server.extraRoutes = mapOf("GET /v1/account" to json("""{"displayName":"Ada","status":"active","methods":{"passkeys":1},"e2e":{"enabled":true},"session":{"kind":"full"}}"""))
        controller.refreshNow()
        assertEquals(SessionKind.FULL, new.host.signedIn()?.kind)
        assertTrue(controller.state.value.codeSpent)
    }

    @Test
    fun checksDoNotQueueUpInFrontOfATap() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        phone.signIn()
        val controller = phone.host.controller
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        server.before = { if (it == "GET /v1/account" && reached.complete(Unit)) release.await() }
        val first = async(Dispatchers.IO) { controller.checkRevocationOrRefresh() }
        reached.await()
        val others = List(4) { async(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { controller.checkRevocationOrRefresh() } }
        controller.backgroundWaitMillis = 100
        assertNull("Rete ferma: si dice, invece di aspettare senza fine", controller.perform { "mai" })
        assertEquals(R.string.hub_offline, controller.state.value.notice)
        controller.backgroundWaitMillis = 10_000
        release.complete(Unit)
        assertEquals("fatto", controller.perform { "fatto" })
        first.await()
        others.awaitAll()
        assertEquals("Quello in corso e uno solo dopo", 2, server.requests.count { it.method == "GET" && it.path == "/v1/account" })
    }

    @Test
    fun theKeyIsOfferedOnlyOnceTheDevicesAreOut() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        phone.signIn()
        phone.host.custody.startEncryption(RecoveryCode.generate())
        val controller = phone.host.controller
        fun profile(pending: String) {
            server.extraRoutes = mapOf("GET /v1/account" to json("""{"displayName":"Ada","status":"active","methods":{"passkeys":1,"recovery":true},"e2e":{"enabled":true},"pending":[$pending]}"""))
        }
        val waiting = """{"id":"pnd_test","action":"devices.sign_out_others","executeAt":${System.currentTimeMillis() + 60_000}}"""
        server.waitRoute = "POST /v1/devices/sign-out-others"
        server.waitUntil = System.currentTimeMillis() - 1
        profile(waiting)
        assertNull(controller.perform { controller.signOutOthers(TestCredentials()) })
        controller.perform { controller.refreshProfile() }
        assertFalse("Cambiarla adesso la darebbe anche a chi deve uscire", controller.state.value.keyChangeDue)

        profile("")
        phone.restart()
        val reopened = phone.host.controller
        reopened.perform { reopened.refreshProfile() }
        assertTrue("Usciti: il promemoria ha aspettato anche a Store chiuso", reopened.state.value.keyChangeDue)
        reopened.perform { reopened.rotateLost(TestCredentials()) }
        reopened.perform { reopened.refreshProfile() }
        assertFalse(reopened.state.value.keyChangeDue)

        // Una richiesta che aspetta non copre quello che è già uscito, nemmeno se poi la si annulla.
        server.waitRoute = null
        reopened.perform { reopened.revokeDevice("dev_lost", TestCredentials()) }
        server.waitRoute = "POST /v1/devices/sign-out-others"
        server.waitUntil = System.currentTimeMillis() + 86_400_000
        reopened.perform { reopened.signOutOthers(TestCredentials()) }
        profile(waiting)
        reopened.perform { reopened.refreshProfile() }
        assertTrue(reopened.state.value.keyChangeDue)
        profile("")
        reopened.perform { reopened.refreshProfile() }
        assertTrue(reopened.state.value.keyChangeDue)
        phone.host.keyMark.keep("1")
        reopened.perform { reopened.refreshProfile() }
        assertFalse("Cambiata da un altro dispositivo: non c'è più niente da proporre", reopened.state.value.keyChangeDue)

        reopened.perform { reopened.signOutOthers(TestCredentials()) }
        profile("")
        reopened.perform { reopened.refreshProfile() }
        assertFalse("Sparita prima del suo momento: annullata", reopened.state.value.keyChangeDue)
        assertNull(phone.host.keyMark.read())
        assertNull(phone.host.leaveMark.read())

        server.waitRoute = null
        reopened.perform { reopened.signOutOthers(TestCredentials()) }
        assertTrue("Da un dispositivo di casa escono subito", reopened.state.value.keyChangeDue)
        reopened.keyChangeSettled()
        reopened.perform { reopened.refreshProfile() }
        assertFalse(reopened.state.value.keyChangeDue)
    }

    @Test
    fun whatTheServerKeepsClosedIsNotEvenAsked() = runBlocking {
        val server = HubTestServer()
        val recovering = recovered(server)
        server.requests.clear()
        recovering.host.controller.refreshOverview(force = true)
        val asked = server.requests.map { it.path.substringBefore('?') }
        assertTrue(asked.toString(), "/v1/devices" in asked)
        assertTrue(asked.toString(), asked.none { it == "/v1/apps" || it == "/v1/backups" || it == "/v1/sync/usage" })

        val leaving = HubTestServer()
        val old = phone(leaving)
        old.signIn()
        old.host.custody.startEncryption(RecoveryCode.generate())
        leaving.extraRoutes = mapOf("GET /v1/account" to json("""{"displayName":"Ada","status":"deleting","methods":{"passkeys":1},"e2e":{"enabled":true},"deleteAfter":9}"""))
        leaving.requests.clear()
        old.host.controller.refreshNow()
        old.host.controller.refreshOverview(force = true)
        assertTrue(old.host.controller.state.value.deleting)
        assertEquals(9L, old.host.controller.state.value.deleteAfter)
        assertTrue(leaving.requests.map { it.path }.toString(), leaving.requests.none { it.path.startsWith("/v1/keys") || it.path.startsWith("/v1/apps") || it.path == "/v1/devices" })
    }

    @Test
    fun theDeviceIsCalledWhatThePersonReads() = runBlocking {
        val file = File(folder.root, "name")
        val name = DeviceName(file, "Galaxy S25")
        assertEquals("Galaxy S25", name.current.value)
        name.choose("  Telefono \n di  casa  ")
        assertEquals("Telefono di casa", name.current.value)
        assertEquals("Resta anche riaprendo lo Store", "Telefono di casa", DeviceName(file, "Galaxy S25").current.value)
        name.choose("x".repeat(60))
        assertEquals(40, name.current.value.length)
        name.choose("   ")
        assertEquals("Galaxy S25", name.current.value)
        assertFalse(file.exists())
        assertEquals("Android", DeviceName(File(folder.root, "other"), " ").current.value)
        assertEquals(Build.MODEL, proposedDeviceName(app))
        Settings.Global.putString(app.contentResolver, Settings.Global.DEVICE_NAME, "Galaxy S25")
        assertEquals("Galaxy S25", proposedDeviceName(app))

        val server = HubTestServer()
        val phone = phone(server)
        phone.host.deviceName.choose("Telefono di casa")
        phone.host.controller.login(TestCredentials())
        val sent = AccountProtocol.parse(server.requests.single { it.path == "/v1/passkeys/login/verify" }.body!!.decodeToString())
        assertEquals("Telefono di casa", sent?.obj("device")?.text("name"))

        // Rinominato altrove: qui si chiama allo stesso modo.
        server.extraRoutes = mapOf("GET /v1/devices" to json("""{"devices":[{"id":"d1","name":"Ufficio","current":true,"lastSeenDay":1}]}"""))
        phone.host.controller.refreshOverview(force = true)
        assertEquals("Ufficio", phone.host.deviceName.current.value)
        phone.host.controller.renameDevice("d1", "Cucina", true, TestCredentials())
        assertEquals("Cucina", phone.host.deviceName.current.value)
        assertEquals("/v1/devices/d1", server.requests.last { it.method == "PATCH" }.path)
    }

    @Test
    fun tamperedOrTruncatedKeysDuringRecoveryKeepsCodeAndFlagsTampering() = runBlocking {
        // Caso 1: risposta /v1/keys manomessa (catena corrotta con la stessa porta del codice).
        val server = HubTestServer()
        val code = started(server)
        val new = phone(server)
        val controller = new.host.controller
        server.nextDevice = SecondDevice
        server.tamperKeys = true
        assertNotNull(controller.perform { controller.recoveryLogin(code.display) })
        assertTrue("Una risposta manomessa va segnalata subito", controller.state.value.tampered)
        assertEquals(R.string.hub_custody_tampered, controller.state.value.notice)
        assertTrue("Il codice già speso NON va buttato su manomissione", new.host.usedCode.waiting)
        assertTrue(controller.state.value.dataWaiting)
        assertFalse(new.host.keyring.hasCustody)

        server.tamperKeys = false
        controller.refreshNow()
        assertTrue("Appena la risposta torna integra, il codice conservato apre i dati", new.host.keyring.hasCustody)
        assertFalse(controller.state.value.tampered)
        assertFalse(new.host.usedCode.waiting)
        assertFalse(controller.state.value.dataWaiting)

        // Caso 2: risposta /v1/keys troncata / illeggibile (KeysView.parse fallisce con CustodyTamperedException).
        val truncatedServer = HubTestServer()
        val code2 = started(truncatedServer)
        val new2 = phone(truncatedServer)
        val controller2 = new2.host.controller
        truncatedServer.nextDevice = SecondDevice
        truncatedServer.extraRoutes = mapOf("GET /v1/keys" to json("""{"epoch":1}"""))
        assertNotNull(controller2.perform { controller2.recoveryLogin(code2.display) })
        assertTrue(controller2.state.value.tampered)
        assertEquals(R.string.hub_custody_tampered, controller2.state.value.notice)
        assertTrue("Il codice già speso NON va buttato su JSON troncato", new2.host.usedCode.waiting)
        assertFalse(new2.host.keyring.hasCustody)

        truncatedServer.extraRoutes = emptyMap()
        controller2.refreshNow()
        assertTrue(new2.host.keyring.hasCustody)
        assertFalse(controller2.state.value.tampered)
        assertFalse(new2.host.usedCode.waiting)

        // Caso 3: /v1/keys risponde epoch=0 incoerente con profilo E2E attivo -> manomissione, codice conservato.
        val downgradeServer = HubTestServer()
        val code3 = started(downgradeServer)
        val new3 = phone(downgradeServer)
        val controller3 = new3.host.controller
        downgradeServer.nextDevice = SecondDevice
        downgradeServer.extraRoutes = mapOf("GET /v1/keys" to json("""{"epoch":0,"root":0,"reference":0,"epochs":[],"doors":[]}"""))
        assertNotNull(controller3.perform { controller3.recoveryLogin(code3.display) })
        assertTrue("epoch=0 con E2E attivo nel profilo va segnalato come manomissione", controller3.state.value.tampered)
        assertEquals(R.string.hub_custody_tampered, controller3.state.value.notice)
        assertTrue(new3.host.usedCode.waiting)
        downgradeServer.extraRoutes = emptyMap()
        controller3.refreshNow()
        assertTrue(new3.host.keyring.hasCustody)
        assertFalse(controller3.state.value.tampered)

        // Caso 4: porta recovery con pubblica matching ma tag K8 corrotto -> manomissione, codice conservato.
        val badTagServer = HubTestServer()
        val code4 = started(badTagServer)
        val origDoor = checkNotNull(badTagServer.doors[DoorSecret.RECOVERY_DOOR])
        badTagServer.doors[DoorSecret.RECOVERY_DOOR] = JsonObject(origDoor + ("tag" to kotlinx.serialization.json.JsonPrimitive(PampaBase64.encode(ByteArray(32) { 0x55 }))))
        val new4 = phone(badTagServer)
        val controller4 = new4.host.controller
        badTagServer.nextDevice = SecondDevice
        assertNotNull(controller4.perform { controller4.recoveryLogin(code4.display) })
        assertTrue("Tag K8 corrotto deve marcare tampered", controller4.state.value.tampered)
        assertTrue("Codice conservato su tag K8 corrotto", new4.host.usedCode.waiting)
        badTagServer.doors[DoorSecret.RECOVERY_DOOR] = origDoor
        controller4.refreshNow()
        assertTrue(new4.host.keyring.hasCustody)
        assertFalse(controller4.state.value.tampered)

        // Caso 5: presunta porta sostitutiva (pub diversa 32B) ma sigilli mancanti -> manomissione, codice conservato.
        val badReplaceServer = HubTestServer()
        val code5 = started(badReplaceServer)
        val origDoor5 = checkNotNull(badReplaceServer.doors[DoorSecret.RECOVERY_DOOR])
        val otherPub = PampaBase64.encode(ByteArray(32) { 0x22 })
        badReplaceServer.doors[DoorSecret.RECOVERY_DOOR] = JsonObject(
            origDoor5 + mapOf(
                "pub" to kotlinx.serialization.json.JsonPrimitive(otherPub),
                "seals" to kotlinx.serialization.json.JsonArray(emptyList()),
            ),
        )
        val new5 = phone(badReplaceServer)
        val controller5 = new5.host.controller
        badReplaceServer.nextDevice = SecondDevice
        assertNotNull(controller5.perform { controller5.recoveryLogin(code5.display) })
        assertTrue("Porta sostitutiva senza sigilli non va accettata come legittima", controller5.state.value.tampered)
        assertTrue("Codice conservato se la presunta sostituzione è corrotta", new5.host.usedCode.waiting)

        // Caso 6: profilo indisponibile (profile == null) + /v1/keys risponde epoch=0 -> stato sconosciuto, codice NON dimenticato.
        val unknownProfileServer = HubTestServer()
        val code6 = started(unknownProfileServer)
        val new6 = phone(unknownProfileServer)
        val controller6 = new6.host.controller
        unknownProfileServer.nextDevice = SecondDevice
        unknownProfileServer.failOnce = "GET /v1/account" to 503
        unknownProfileServer.extraRoutes = mapOf("GET /v1/keys" to json("""{"epoch":0,"root":0,"reference":0,"epochs":[],"doors":[]}"""))
        assertNotNull(controller6.perform { controller6.recoveryLogin(code6.display) })
        assertNull("Il profilo non era arrivato", controller6.state.value.profile)
        assertTrue("Con profilo sconosciuto e epoch=0 il codice NON va dimenticato", new6.host.usedCode.waiting)
        assertTrue(controller6.state.value.dataWaiting)
        assertFalse(controller6.state.value.tampered)
        // Appena il profilo arriva con e2e.enabled=true e /v1/keys resta epoch=0, diventa tampered conservando ancora il codice.
        controller6.refreshNow()
        assertTrue(controller6.state.value.tampered)
        assertTrue(new6.host.usedCode.waiting)
        // Appena /v1/keys torna coerente, il codice conservato apre i dati.
        unknownProfileServer.extraRoutes = emptyMap()
        controller6.refreshNow()
        assertTrue(new6.host.keyring.hasCustody)
        assertFalse(controller6.state.value.tampered)
        assertFalse(new6.host.usedCode.waiting)
    }

    @Test
    fun usedRecoveryCodeIsPersistedBeforeSessionAdoptionAndBoundToDevice() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        val root = folder.newFolder()
        val custodyVault = dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault()
        var fileExistedAtAdoptNotification = false
        var dataWaitingAtAdoptNotification = false
        lateinit var host: StoreAccountHost
        host = StoreAccountHost.forTesting(
            app, server, custodyVault, dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault(),
            SoftwareDeviceKey(), root, dev.antigravity.fluidengine.account.host.AppPolicy(devBuild = true),
            notify = { what ->
                if ("state" in what && host.signedIn() != null) {
                    fileExistedAtAdoptNotification = File(root, "recovery-used").exists()
                    dataWaitingAtAdoptNotification = host.controller.state.value.dataWaiting
                }
            },
            scheduleBackup = {}, scope = this,
            chatGrantsVault = dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault(),
        )
        server.nextDevice = SecondDevice
        server.before = { op ->
            if (op.startsWith("GET /v1/") && server.requests.any { it.path == "/v1/recovery/redeem" }) {
                throw IOException("Synthetic offline")
            }
        }
        assertNotNull(host.controller.perform { host.controller.recoveryLogin(code.display) })
        assertTrue("Il file recovery-used deve esistere GIA durante session.adopt()", fileExistedAtAdoptNotification)
        assertTrue("dataWaiting deve essere subito true GIA alla notifica di session.adopt()", dataWaitingAtAdoptNotification)
        assertTrue("Il file recovery-used non deve essere cancellato da adopt()", File(root, "recovery-used").exists())
        assertTrue(host.usedCode.waiting)

        // Flush differito dopo errore transitorio su seal() di SESSION: rimane in memoria e scrive su disco al ripristino.
        val deferredFile = File(folder.root, "deferred-recovery-code")
        var failSeal = true
        val flakyVault = object : dev.antigravity.fluidengine.account.host.custody.CustodyVault {
            override fun seal(
                keyClass: dev.antigravity.fluidengine.account.host.custody.KeyClass,
                plaintext: ByteArray,
                aad: ByteArray,
            ): ByteArray {
                if (failSeal) throw IOException("Synthetic Keystore transient error")
                return custodyVault.seal(keyClass, plaintext, aad)
            }

            override fun open(
                keyClass: dev.antigravity.fluidengine.account.host.custody.KeyClass,
                sealed: ByteArray,
                aad: ByteArray,
            ): ByteArray = custodyVault.open(keyClass, sealed, aad)

            override fun destroy() = custodyVault.destroy()
        }
        val deferred = UsedRecoveryCode(deferredFile, flakyVault, { TestAccount }, { SecondDevice })
        assertFalse(deferred.keepFor(TestAccount, SecondDevice, code))
        assertFalse(deferredFile.exists())
        assertTrue(deferred.waiting)
        failSeal = false
        assertTrue(deferred.flushIfPending())
        assertTrue(deferredFile.exists())
        assertEquals(code, UsedRecoveryCode(deferredFile, custodyVault, { TestAccount }, { SecondDevice }).read())

        // Binding sul deviceId: un altro dispositivo sullo stesso account non legge il codice di un altro device.
        val codeFile = File(folder.root, "bound-recovery-code")
        val writer = UsedRecoveryCode(codeFile, custodyVault, { TestAccount }, { SecondDevice })
        assertTrue(writer.keepFor(TestAccount, SecondDevice, code))
        val sameDevice = UsedRecoveryCode(codeFile, custodyVault, { TestAccount }, { SecondDevice })
        assertEquals(code, sameDevice.read())
        val otherDevice = UsedRecoveryCode(codeFile, custodyVault, { TestAccount }, { FirstDevice })
        assertNull("Un deviceId diverso non deve aprire il codice cifrato", otherDevice.read())
    }

    @Test
    fun wrongCodeWithTenMinuteSkewAlreadyFixedByServerTimeRefusesInOnePost() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        phone(server).also { server.nextDevice = SecondDevice }.host.controller.recoveryLogin(code.display)
        server.clockAheadMillis = 600_000L
        server.hidesTheTime = false
        val late = phone(server)
        val answers = redeemAnswers(server)
        assertNull(late.host.controller.perform { late.host.controller.recoveryLogin(code.display) })
        assertEquals(R.string.acct_code_refused, late.host.controller.state.value.notice)
        assertEquals("L'ora era già nota prima del POST: un codice sbagliato si rifiuta in un solo tentativo", 1, answers())
    }

    @Test
    fun uncertainRedeemRetryAfterRestartStillGetsOneClockRetry() = runBlocking {
        val server = HubTestServer()
        val code = started(server)
        val new = phone(server)
        server.nextDevice = SecondDevice
        server.before = { if (it == REDEEM) server.dropAfter = REDEEM }
        assertNull(new.host.controller.perform { new.host.controller.recoveryLogin(code.display) })
        assertEquals(R.string.acct_code_maybe_used, new.host.controller.state.value.notice)
        val markFile = File(new.root, "redeem-attempt")
        assertTrue("Il segno del tentativo incerto deve essere persistito su disco", markFile.exists())
        val raw = markFile.readText(Charsets.ISO_8859_1)
        assertFalse("Nessun segreto in chiaro nel file redeem-attempt", code.display in raw || code.auth in raw)

        server.before = {}
        server.dropAfter = null
        // Un 401 su un codice DIVERSO (es. errore di battitura) non deve cancellare il segno del codice incerto precedente.
        val wrongCode = RecoveryCode.generate()
        server.failOnce = REDEEM to 401
        assertNull(new.host.controller.perform { new.host.controller.recoveryLogin(wrongCode.display) })
        assertEquals(R.string.acct_code_refused, new.host.controller.state.value.notice)
        assertTrue("Il segno del codice incerto precedente deve restare intatto", markFile.exists())

        new.restart()
        // Primo tentativo dopo riavvio risponde 401 senza cambio di offset: grazie al segno persistito ritenta una volta e riesce.
        server.failOnce = REDEEM to 401
        val answers = redeemAnswers(server)
        assertNotNull(new.host.controller.perform { new.host.controller.recoveryLogin(code.display) })
        assertEquals(SecondDevice, new.host.signedIn()?.deviceId)
        assertEquals(2, answers())
        assertFalse("A ingresso riuscito il segno viene pulito", markFile.exists())

        // Scadenza 24h del marcatore: oltre la finestra il file viene invalidato e rimosso.
        val expiryFile = File(folder.root, "redeem-expiry")
        val mark = RedeemAttemptMark(expiryFile, new.custody)
        val t0 = 1_700_000_000_000L
        mark.markUncertain(code.auth, "key-1", t0)
        assertTrue(mark.isUncertain(code.auth, "key-1", t0 + 86_400_000L))
        assertFalse(mark.isUncertain(code.auth, "key-1", t0 + 86_400_001L))
        assertFalse(expiryFile.exists())
    }

    @Test
    fun rotateLostEnsuresDeviceDoorFirstAndNeverWaitsForWhoIsLeaving() = runBlocking {
        val server = HubTestServer()
        val phone = phone(server)
        phone.signIn()
        phone.host.custody.startEncryption(RecoveryCode.generate())
        val controller = phone.host.controller

        // 1. La disconnessione degli altri che aspetta non ferma la chiave: dopo un furto basterebbe lei per tenerla ferma un giorno.
        val waitingUntil = System.currentTimeMillis() + 86_400_000L
        val waiting = """{"id":"pnd_leave","action":"devices.sign_out_others","executeAt":$waitingUntil}"""
        server.waitRoute = "POST /v1/devices/sign-out-others"
        server.waitUntil = waitingUntil
        assertNull(controller.perform { controller.signOutOthers(TestCredentials()) })
        server.waitRoute = null
        server.extraRoutes = mapOf(
            "GET /v1/account" to json("""{"displayName":"Ada","status":"active","methods":{"passkeys":1,"recovery":true},"e2e":{"enabled":true},"pending":[$waiting]}"""),
        )
        // 1a. Il promemoria regge un riavvio: quando escono si propone di cambiarla ancora, perché l'hanno ricevuta anche loro.
        phone.restart()
        val restarted = phone.host.controller
        assertNotNull("Subito dopo il riavvio leavingAt deve risultare valorizzato da leaveMark", restarted.state.value.leavingAt)
        server.requests.clear()
        assertEquals(false, restarted.perform { restarted.rotateLost(TestCredentials()) })
        assertEquals(1, server.requests.count { it.method == "POST" && it.path == "/v1/keys/epochs" })
        assertNotNull("Chi doveva uscire deve ancora uscire", restarted.state.value.leavingAt)

        // 2. Quando gli altri sono usciti ma manca la porta `device:<id>` sul server, rotateLost la crea PRIMA di ruotare.
        server.extraRoutes = emptyMap()
        restarted.perform { restarted.refreshProfile() }
        assertNull(restarted.state.value.leavingAt)
        val deviceDoorId = DoorSecret.deviceDoorId(FirstDevice)
        server.doors.remove(deviceDoorId)
        val beforeCustody = checkNotNull(phone.host.keyring.loadCustody())
        beforeCustody.forgetDoor(deviceDoorId)
        phone.host.keyring.saveCustody(beforeCustody, phone.host.workKeyGrants())
        server.requests.clear()
        assertNotNull(restarted.perform { restarted.rotateLost(TestCredentials()) })
        val putIdx = server.requests.indexOfFirst { it.method == "PUT" && it.path == "/v1/keys/doors/$deviceDoorId" }
        val rotateIdx = server.requests.indexOfFirst { it.method == "POST" && it.path == "/v1/keys/epochs" }
        assertTrue("Deve assicurare la porta del dispositivo prima di ruotare", putIdx >= 0)
        assertTrue("Deve ruotare dopo aver creato la porta del dispositivo", rotateIdx > putIdx)
        assertNotNull(server.doors[deviceDoorId])
    }

    @Test
    fun offlineRestartInitializesDataWaitingAndDeletionDeadlineFlipsWithoutNetwork() = runBlocking {
        // 1. Offline dopo recoveryLogin -> riavvio senza chiamare refreshNow -> dataWaiting deve essere subito true.
        val server = HubTestServer()
        val code = started(server)
        val new = phone(server)
        server.nextDevice = SecondDevice
        server.before = { op ->
            if (op.startsWith("GET /v1/") && server.requests.any { it.path == "/v1/recovery/redeem" }) {
                throw IOException("Synthetic offline")
            }
        }
        assertNotNull(new.host.controller.perform { new.host.controller.recoveryLogin(code.display) })
        new.restart()
        assertTrue("Dopo riavvio offline dataWaiting deve partire subito a true", new.host.controller.state.value.dataWaiting)

        // 2. Scadenza deleteAfter a pagina aperta: refreshDeletionDeadline commuta deletionStarted senza rete.
        val delServer = HubTestServer()
        val phone = phone(delServer)
        phone.signIn()
        val controller = phone.host.controller
        delServer.deletingUntil = System.currentTimeMillis() + 600L
        controller.refreshNow()
        assertTrue(controller.state.value.deleting)
        assertFalse(controller.state.value.deletionStarted)
        assertFalse(controller.refreshDeletionDeadline())
        kotlinx.coroutines.delay(750L)
        delServer.offline = true
        assertTrue("Allo scadere di deleteAfter deletionStarted commuta senza rete", controller.refreshDeletionDeadline())
        assertTrue(controller.state.value.deletionStarted)
    }

    /** Un account con la cifratura accesa, e il suo codice. */
    private suspend fun CoroutineScope.started(server: HubTestServer): RecoveryCode {
        val old = phone(server)
        old.signIn()
        return RecoveryCode.generate().also { old.host.custody.startEncryption(it) }
    }

    private suspend fun CoroutineScope.recovered(server: HubTestServer): TestPhone {
        val old = phone(server)
        old.signIn()
        val code = RecoveryCode.generate()
        old.host.custody.startEncryption(code)
        val new = phone(server)
        server.nextDevice = SecondDevice
        new.host.controller.recoveryLogin(code.display)
        assertEquals(SessionKind.RECOVERY, new.host.signedIn()?.kind)
        return new
    }

    private companion object { const val REDEEM = "POST /v1/recovery/redeem" }

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

}
