package com.pampa.store.account

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.account.host.UnreadableWhy
import dev.antigravity.fluidengine.people.testing.FakePeopleServer
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Engine R39.5 · `HostSession.Unreadable`: l'accesso c'è ma adesso non si legge. Non è un'uscita, e niente la deve trattare così. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AccountTestApplication::class)
class UnreadableSessionTest {
    @get:Rule val folder = TemporaryFolder()

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun close() = scope.cancel()

    @Test
    fun nothingIsClearedWhileTheSignInCannotBeRead() = runBlocking {
        val phone = TestPhone(app, folder.newFolder(), HubTestServer(), scope)
        phone.signIn()
        phone.host.updateHasRecovery(true)
        phone.host.recordPendingDoorRemoval(TestAccount, "pnd_1", "door_1")
        phone.host.leaveMark.keep("123|pnd_2")
        val kept = listOf("recovery-flag", "forgotten-doors.json", "devices-leaving").map { File(phone.root, it) }
        assertTrue(kept.all(File::exists))

        File(phone.root, "session").whileUnreadable {
            phone.schedule.clear()
            phone.restart()
            assertTrue(phone.host.session.state.value is HostSession.Unreadable)
            assertFalse(phone.host.rereadSession())
            phone.host.updateHasRecovery(false)
            phone.host.leaveMark.keep("456|pnd_3")
            phone.host.controller.refreshNow()
            assertTrue(kept.all(File::exists))
            assertFalse("Il backup automatico non si toglie dal calendario", false in phone.schedule)
        }

        assertTrue(phone.host.rereadSession())
        assertEquals(TestAccount, phone.host.signedIn()?.accountId)
        assertEquals(mapOf("pnd_1" to "door_1"), phone.host.pendingDoorRemovals(TestAccount))
        assertEquals("123|pnd_2", phone.host.leaveMark.read())
        assertTrue("Le app rileggono", listOf("state") in phone.notifications)
    }

    @Test
    fun theBellIsNotSwitchedOffAndRingsAgainByItself() = runBlocking {
        val phone = activePhone()
        val session = File(phone.root, "session")
        session.whileUnreadable {
            phone.poll.calls.clear()
            phone.restart()
            phone.host.push.sync()
            assertFalse("cancel" in phone.poll.calls)
            assertEquals(0, phone.push.disabled)
        }
        // Basta tornare nello Store: nessuno deve toccare «Riprova».
        phone.host.controller.refreshNow()
        assertNotNull(phone.host.signedIn())
        assertNotNull(phone.host.people.peopleClient())
    }

    /** Tornare a leggere non è un ingresso nuovo: Mail non deve ripresentarsi. */
    @Test
    fun readingAgainKeepsTheSameSignIn() = runBlocking {
        val phone = activePhone()
        val tag = File(phone.root, "chat-signin").readText()
        File(phone.root, "session").whileUnreadable { phone.restart() }
        assertTrue(phone.host.rereadSession())
        assertEquals(tag, File(phone.root, "chat-signin").readText())
    }

    @Test
    fun theRecoveryCodeIsNotSpentOverASignInThatCannotBeRead() = runBlocking {
        val phone = TestPhone(app, folder.newFolder(), HubTestServer(), scope)
        phone.signIn()
        File(phone.root, "session").whileUnreadable {
            phone.restart()
            phone.server.requests.clear()
            assertNull(phone.host.controller.perform { phone.host.controller.recoveryLogin(AnyRecoveryCode) })
            assertEquals(com.pampa.store.R.string.acct_unreadable_title, phone.host.controller.state.value.notice)
            assertTrue("Il codice vale una volta: non deve nemmeno partire", phone.server.requests.none { "recovery" in it.path })
        }
        assertTrue(phone.host.rereadSession())
        assertEquals(TestAccount, phone.host.signedIn()?.accountId)
    }

    /** Rispondere «non è entrato nessuno» farebbe buttare a Mail il suo permesso. */
    @Test
    fun theChatHearsNotNowInsteadOfSignedOut() = runBlocking {
        val phone = activePhone()
        File(phone.root, "session").whileUnreadable {
            phone.restart()
            assertThrows(IOException::class.java) { phone.host.people.chatHost.session() }
        }
        assertTrue(phone.host.rereadSession())
        assertNotNull(phone.host.people.chatHost.session())
        phone.host.session.signOut()
        assertNull(phone.host.people.chatHost.session())
    }

    @Test
    fun withTheKeyLostTheSameAccountSignsBackInAndNothingIsDeleted() = runBlocking {
        val phone = lostKeyPhone()
        phone.account.nextDevice = SecondDevice
        assertNotNull(phone.host.controller.perform { phone.host.controller.login(TestCredentials()) })
        assertEquals(TestAccount to SecondDevice, phone.host.signedIn()?.let { it.accountId to it.deviceId })
        assertTrue(phone.personaFiles.all { it.exists() })
    }

    /** Con la chiave dell'accesso si perde anche quella dei dati: li riapre la stessa passkey, senza chiedere altro. */
    @Test
    fun withTheKeyLostTheSamePasskeyOpensTheDataToo() = runBlocking {
        val phone = TestPhone(app, folder.newFolder(), HubTestServer(), scope)
        assertNotNull(phone.host.controller.perform { phone.host.controller.register("Ada", 1990, TestCredentials()) })
        assertTrue(phone.host.keyring.hasCustody)
        phone.custody.invalidate()
        phone.restart()
        phone.server.nextDevice = SecondDevice
        assertNotNull(phone.host.controller.perform { phone.host.controller.login(TestCredentials()) })
        assertEquals(SecondDevice, phone.host.signedIn()?.deviceId)
        assertNotNull(phone.host.keyring.loadCustody())
        assertFalse(phone.host.controller.state.value.needsDoor)
    }

    @Test
    fun anotherAccountDoesNotGetInOverTheFirstOne() = runBlocking {
        val phone = lostKeyPhone()
        phone.account.nextAccount = OtherAccount
        assertNull(phone.host.controller.perform { phone.host.controller.login(TestCredentials()) })
        assertEquals(com.pampa.store.R.string.acct_again_other, phone.host.controller.state.value.notice)
        assertTrue("La sessione appena nata si chiude", phone.account.requests.any { it.path == "/v1/session/logout" })
        assertTrue(phone.host.sessionUnreadable)
        assertTrue(phone.personaFiles.all { it.exists() })
    }

    /** Nel dubbio non passa nessuno, nemmeno chi ha ragione: i dati di qui potrebbero essere di un altro. */
    @Test
    fun withoutKnowingWhoseItIsNobodyGetsIn() = runBlocking {
        val phone = lostKeyPhone()
        assertTrue(File(phone.root, "recovery-flag").delete())
        assertNull(phone.host.controller.perform { phone.host.controller.login(TestCredentials()) })
        assertEquals(com.pampa.store.R.string.acct_unreadable_unknown, phone.host.controller.state.value.notice)
        assertTrue(phone.host.sessionUnreadable)
    }

    /** Il disco che non scrive non è la rete che manca: chi legge «controlla la connessione» cerca il guasto dove non c'è. */
    @Test
    fun aSignInThatCannotBeSavedCanBeTriedAgain() = runBlocking {
        val phone = activePhone()
        File(phone.root, "session").whileUnreadable {
            phone.restart()
            assertEquals(UnreadableWhy.RETRY, (phone.host.session.state.value as HostSession.Unreadable).why)
            assertNull(phone.host.controller.perform { phone.host.controller.login(TestCredentials()) })
            assertEquals(com.pampa.store.R.string.hub_operation_failed, phone.host.controller.state.value.notice)
        }
        assertTrue(phone.host.rereadSession())
        assertEquals(TestAccount to FirstDevice, phone.host.signedIn()?.let { it.accountId to it.deviceId })
        assertTrue(phone.personaFiles.all { it.exists() })
    }

    @Test
    fun signingOutIsStillPossibleWithTheKeyLost() = runBlocking {
        val phone = lostKeyPhone()
        assertNotNull(phone.host.controller.perform { phone.host.controller.signOut() })
        assertEquals(HostSession.SignedOut, phone.host.session.state.value)
        assertTrue(phone.personaFiles.none { it.exists() })
        assertNull(phone.host.accountHere())
    }

    /** L'altro lato: quando di sicuro non c'è nessuno, si pulisce come prima. */
    @Test
    fun signingOutStillClears() = runBlocking {
        val phone = activePhone()
        phone.host.session.signOut()
        delay(200)
        assertEquals(HostSession.SignedOut, phone.host.session.state.value)
        assertTrue(phone.personaFiles.none { it.exists() })
        assertTrue("cancel" in phone.poll.calls)
    }

    private suspend fun lostKeyPhone(): PeoplePhone = activePhone().also {
        it.custody.invalidate()
        it.restart()
        assertEquals(UnreadableWhy.LOST, (it.host.session.state.value as HostSession.Unreadable).why)
    }

    private suspend fun activePhone(): PeoplePhone {
        val phone = PeoplePhone(app, folder.newFolder(), FakePeopleServer(), scope)
        phone.signIn()
        assertTrue(phone.host.people.activate("Ada"))
        return phone
    }

    private companion object {
        const val OtherAccount = "acc_other"
        val AnyRecoveryCode: String = dev.antigravity.fluidengine.account.host.custody.RecoveryCode.generate().display
    }
}
