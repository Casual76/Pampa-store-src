package com.pampa.store.account

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.account.host.custody.DoorSecret
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import dev.antigravity.fluidengine.foundation.readOrAbsent
import dev.antigravity.fluidengine.people.testing.FakePeopleServer
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.After
import org.junit.Assert.assertArrayEquals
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

/** E-318 · Un file che per un momento non si legge non è un file che non c'è: la persona non si cancella e non si rifà. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AccountTestApplication::class)
class StoreUnreadableFilesTest {
    @get:Rule val folder = TemporaryFolder()

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun close() = scope.cancel()

    @Test
    fun onlyAMissingFileIsAbsent() {
        val file = File(folder.root, "file")
        assertNull(readOrAbsent(file))
        assertFalse(file.presentOrThrow())
        assertTrue(file.surelyEmpty())
        file.writeText("ciao")
        file.whileUnreadable {
            assertFalse("È proprio questa la risposta che inganna", file.exists())
            assertThrows(IOException::class.java) { readOrAbsent(file) }
            assertThrows(IOException::class.java) { file.presentOrThrow() }
            assertFalse(file.surelyEmpty())
        }
        assertEquals("ciao", readOrAbsent(file)?.decodeToString())
    }

    @Test
    fun aSessionFolderThatCannotBeListedKeepsThePersona() = runBlocking {
        val phone = activePhone()
        val code = phone.code()
        val before = phone.bytes()

        File(phone.root, "session").whileUnreadable {
            assertNull(phone.restart().signedIn())
            phone.assertKept(before)
        }

        // Il disco risponde di nuovo: basta sbloccare il telefono, e la persona torna senza riaprire lo Store.
        phone.host.onDeviceUnlocked()
        assertNotNull(phone.host.signedIn())
        assertNotNull(phone.host.people.peopleClient())
        assertEquals(code, phone.code())
    }

    @Test
    fun anOwnerThatCannotBeReadKeepsThePersona() = runBlocking {
        val phone = phoneWithBruno(RecoveryCode.generate())
        val code = phone.code()
        val before = phone.bytes()

        phone.owner.whileUnreadable {
            phone.restart()
            phone.assertKept(before)
            assertNull("Nel dubbio non si collega", phone.host.people.peopleClient())
        }
        // Si legge di nuovo: al primo controllo (quello di ogni ritorno nello Store) la persona torna, senza riaprirlo.
        phone.host.controller.refreshNow()
        assertNotNull(phone.host.people.peopleClient())
        assertEquals(code, phone.code())
    }

    @Test
    fun anOwnerLeftEmptyKeepsThePersona() = runBlocking {
        val phone = activePhone()
        val before = phone.bytes()
        phone.owner.writeText("")
        phone.restart()
        phone.assertKept(before)
        assertNull("Senza sapere di chi è, non si collega", phone.host.people.peopleClient())
    }

    /** Chi entra adesso potrebbe non essere quello di prima: niente si cancella, ma niente si collega finché non si sa. */
    @Test
    fun aNewSignInNeverBorrowsAPersonaOfUnknownOwner() = runBlocking {
        val phone = activePhone()
        val code = phone.code()
        val before = phone.bytes()
        File(phone.root, "chat-signin").delete()

        phone.owner.whileUnreadable {
            phone.restart()
            phone.assertKept(before)
            assertNull(phone.host.people.peopleClient())
            assertFalse(phone.host.people.activate("Altra", mayHaveCopy = false))
            phone.assertKept(before)
        }
        assertTrue("Quando si legge, «Attiva» ricollega quella che c'è", phone.host.people.activate("Altra", mayHaveCopy = false))
        assertEquals(code, phone.code())
        phone.assertKept(before)
    }

    /** L'ingresso vero passa due volte da qui, e poi si riapre lo Store: nessuna delle due cose prova di chi è la persona rimasta. */
    @Test
    fun aRealSignInOfSomeoneElseNeverLinksThePersonaLeftHere() = runBlocking {
        val phone = activePhone()
        val before = phone.bytes()
        phone.owner.writeText("")
        File(phone.root, "session").whileUnreadable { phone.restart() }
        phone.assertKept(before)

        phone.account.nextAccount = "acc_other"
        phone.account.nextDevice = SecondDevice
        assertNull("Sopra l'accesso di prima non entra nessun altro", phone.host.controller.perform { phone.host.controller.login(TestCredentials()) })
        assertEquals(TestAccount, phone.host.signedIn()?.accountId)
        assertNull(phone.host.people.peopleClient())
        phone.assertKept(before)

        phone.host.session.signOut()
        assertNotNull(phone.host.controller.perform { phone.host.controller.login(TestCredentials()) })
        assertEquals("acc_other", phone.host.signedIn()?.accountId)
        assertNull(phone.host.people.peopleClient())
        phone.restart()
        assertNull(phone.host.people.peopleClient())
        assertTrue("Uscendo se n'è andata", phone.personaFiles.none { it.exists() })
    }

    @Test
    fun activatingWhileThePersonaCannotBeReadCreatesNothing() = runBlocking {
        val phone = activePhone()
        val code = phone.code()
        val root = phone.personaFiles.first()
        val before = root.readBytes()

        phone.personaFiles.last().whileUnreadable {
            phone.restart()
            phone.host.people.refresh()
            assertFalse("Una pagina attiva e vuota sembrerebbe una perdita", phone.host.people.view.value.active)
            for (copy in listOf(false, true)) assertFalse(phone.host.people.activate("Altra", mayHaveCopy = copy))
            assertArrayEquals("La radice di prima resta quella", before, root.readBytes())
        }
        phone.host.people.refresh()
        assertEquals("Quando si rilegge torna da sola", code, phone.host.people.view.value.code)
        phone.restart()
        assertEquals(code, phone.code())
    }

    // ── La copia della rubrica sul server ──────────────────────────────────────────────────

    /**
     * Il difetto da cui è partito tutto: si arriva dalla 2.0.0 (il file delle versioni è il suo), l'elenco del telefono è a metà, sparito
     * o illeggibile, e la copia del server è piena. Quello che conta è la copia: la legge un dispositivo che riparte da zero.
     */
    private fun anEmptiedContactListNeverReplacesTheServerCopy(breakage: PeoplePhone.() -> Unit) = runBlocking {
        val code = RecoveryCode.generate()
        val phone = phoneWithBruno(code)
        phone.befriend("Carla")
        phone.host.people.syncCopies()
        val versions = Json.parseToJsonElement(File(phone.root, "people/sync-versions.json").readText()) as JsonObject
        assertEquals("Lo stesso formato della 2.0.0", setOf("persona", "rubrica"), versions.keys)

        phone.breakage()
        phone.host.people.syncCopies()

        assertEquals("Sul server ci sono ancora tutti", setOf("Bruno", "Carla"), phone.secondDevice(code).contacts().toSet())
        assertEquals("E tornano anche qui", setOf("Bruno", "Carla"), phone.contacts().toSet())
    }

    @Test
    fun aHalfWrittenListNeverReplacesTheServerCopy() = anEmptiedContactListNeverReplacesTheServerCopy { breakTheList() }

    @Test
    fun aMissingListNeverReplacesTheServerCopy() = anEmptiedContactListNeverReplacesTheServerCopy {
        assertTrue(list.delete())
        restart()
    }

    @Test
    fun anUnreadableListNeverReplacesTheServerCopy() = anEmptiedContactListNeverReplacesTheServerCopy {
        list.whileUnreadable {
            restart()
            runCatching { contacts() }
        }
    }

    /**
     * Engine R39.5 · Un elenco che per un attimo non si legge non resta vuoto in memoria: l'unione con la copia del server riscriverebbe
     * il file buono, e quello che non era ancora salito andrebbe perso. Con la R39.4 cade.
     */
    @Test
    fun aListUnreadableForAMomentKeepsWhatTheServerDoesNotHave() = runBlocking {
        val phone = phoneWithBruno(RecoveryCode.generate())
        phone.befriend("Carla")
        phone.list.whileUnreadable {
            phone.restart()
            runCatching { phone.contacts() }
        }
        phone.host.people.syncCopies()
        assertEquals(setOf("Bruno", "Carla"), phone.contacts().toSet())
    }

    /** Engine R39.5 · Un elenco rovinato riparte segnato, e l'engine non lo esporta: prima si riprende la copia, poi sale tutto. */
    @Test
    fun aRestartedListTakesTheServerCopyAndThenIsSent() = runBlocking {
        val code = RecoveryCode.generate()
        val phone = phoneWithBruno(code)
        phone.befriend("Dario")
        val dario = phone.client.snapshot().contacts.values.single { it.name == "Dario" }.card.mailbox
        phone.client.block(dario)
        phone.host.people.syncCopies()

        phone.breakTheList()
        phone.befriend("Carla")
        assertTrue(phone.client.rubricaRestarted)
        phone.host.people.syncCopies()

        assertFalse(phone.client.rubricaRestarted)
        for (device in listOf(phone, phone.secondDevice(code))) {
            assertEquals(setOf("Bruno", "Carla"), device.contacts().toSet())
            assertTrue("Chi era bloccato resta bloccato", dario in device.client.snapshot().blocked)
        }
    }

    /** Sul server non c'è ancora nessuna copia: dopo un errore non parte niente, dopo una risposta intera parte la prima. */
    @Test
    fun aRestartedListWithoutAServerCopyIsSentOnlyAfterAFullAnswer() = runBlocking {
        val code = RecoveryCode.generate()
        val phone = PeoplePhone(app, folder.newFolder(), FakePeopleServer(), scope)
        val read = "GET /v1/sync/rubrica"
        phone.signIn()
        phone.host.custody.startEncryption(code)
        phone.account.before = { if (it == read) throw IOException("rete caduta") }
        assertTrue(phone.host.people.activate("Ada"))
        phone.befriend("Bruno")
        phone.breakTheList()
        phone.host.people.syncCopies()
        phone.account.before = {}
        phone.account.extraRoutes = mapOf(read to buildJsonObject {})
        phone.host.people.syncCopies()
        assertEquals("Dopo un errore o una risposta a metà non si manda niente", 0, phone.account.sentLists())
        assertTrue(phone.client.rubricaRestarted)

        phone.account.extraRoutes = emptyMap()
        phone.befriend("Carla")
        phone.host.people.syncCopies()
        assertEquals(1, phone.account.sentLists())
        phone.host.people.syncCopies()
        assertFalse("Ha ripreso la sua stessa copia", phone.client.rubricaRestarted)
        assertTrue("Carla" in phone.secondDevice(code).contacts())
    }

    /** Anche se lo Store si chiude fra lo stato ripartito da vuoto e il caricamento dopo. */
    @Test
    fun anEmptiedContactListIsStillRememberedAfterARestart() = runBlocking {
        val phone = phoneWithBruno(RecoveryCode.generate())
        phone.breakTheList()
        phone.host.people.ring()
        phone.restart()
        phone.host.people.syncCopies()
        assertEquals(listOf("Bruno"), phone.contacts())
    }

    /** Il campanello che arriva prima riscrive il file sparito, vuoto: da lì in poi sembra tutto a posto. */
    @Test
    fun aListRewrittenEmptyByTheBellComesBack() = runBlocking {
        val phone = phoneWithBruno(RecoveryCode.generate())
        assertTrue(phone.list.delete())
        phone.restart()
        phone.host.people.ring()
        assertEquals(emptyList<String>(), phone.contacts())
        phone.host.people.syncCopies()
        assertEquals(listOf("Bruno"), phone.contacts())
    }

    /** Un dispositivo riparte da vuoto mentre l'altro ha un contatto nuovo ancora da caricare: alla fine ci sono tutti, su tutti e due. */
    @Test
    fun twoDevicesEndUpWithEveryone() = runBlocking {
        val code = RecoveryCode.generate()
        val phone = phoneWithBruno(code)
        val tablet = phone.secondDevice(code)

        phone.befriend("Carla")
        tablet.breakTheList()
        tablet.host.people.syncCopies()
        assertEquals(listOf("Bruno"), tablet.contacts())

        phone.host.people.syncCopies()
        tablet.host.people.syncCopies()
        assertEquals(setOf("Bruno", "Carla"), phone.contacts().toSet())
        assertEquals(setOf("Bruno", "Carla"), tablet.contacts().toSet())
    }

    /** Il server che risponde a metà non dice «non c'è niente»: finché non dice che cos'ha, non gli si manda nulla. */
    @Test
    fun aHalfAnswerStopsTheUpload() = runBlocking {
        val phone = phoneWithBruno(RecoveryCode.generate())
        phone.breakTheList()
        val read = "GET /v1/sync/rubrica"
        val half = listOf(
            buildJsonObject {},
            buildJsonObject { putJsonArray("records") { addJsonObject { put("recordId", "contatti"); put("version", 1); put("deleted", false) } } },
            buildJsonObject { putJsonArray("records") { addJsonObject { put("recordId", "contatti"); put("ciphertext", "abc") } } },
        )
        for (answer in half) {
            phone.account.requests.clear()
            phone.account.extraRoutes = mapOf(read to answer)
            phone.host.people.syncCopies()
            assertEquals("$answer", 0, phone.account.sentLists())
        }
        phone.account.extraRoutes = emptyMap()
        phone.host.people.syncCopies()
        assertEquals(listOf("Bruno"), phone.contacts())
    }

    /** Anche con l'orologio portato indietro: l'ora della rimozione viene prima di quella dell'aggiunta, ma la persona l'ha tolto lo stesso. */
    @Test
    fun aContactRemovedOnPurposeStaysRemoved() = runBlocking {
        val phone = phoneWithBruno(RecoveryCode.generate())
        phone.people.now -= 3_600_000
        phone.client.remove(phone.client.snapshot().contacts.keys.single())
        phone.host.people.syncCopies()
        phone.host.people.syncCopies()
        assertEquals(emptyList<String>(), phone.contacts())
        phone.breakTheList()
        phone.host.people.syncCopies()
        phone.host.people.syncCopies()
        assertEquals(emptyList<String>(), phone.contacts())
    }

    /** L'orologio torna indietro fra quando Bruno si toglie e quando si riaggiunge: l'altro dispositivo lo scarta, ma non per tutti. */
    @Test
    fun aContactAddedBackWithTheClockBehindStaysOnTheServer() = runBlocking {
        val code = RecoveryCode.generate()
        val phone = phoneWithBruno(code)
        val tablet = phone.secondDevice(code)
        val bruno = phone.client.snapshot().contacts.values.single()
        phone.people.now += 7_200_000
        phone.client.remove(bruno.code)
        phone.host.people.syncCopies()
        // Il tablet legge e basta: se caricasse anche lui, il telefono sarebbe indietro di una versione e unirebbe.
        assertTrue(tablet.host.people.restoreFromServerIfPresent())
        assertEquals(emptyList<String>(), tablet.contacts())
        phone.people.now -= 3_600_000
        phone.client.request(bruno.card, "Ciao")
        phone.host.people.syncCopies()

        phone.account.requests.clear()
        tablet.host.people.syncCopies()
        assertEquals(0, phone.account.sentLists())
        phone.host.people.syncCopies()
        assertEquals(listOf("Bruno"), phone.contacts())
    }

    /** Il primo invio dopo l'aggiornamento: quello che qui è più nuovo sale, e non viene sostituito dalla copia di prima. */
    @Test
    fun newerKeysOnThePhoneAreSentAndNotReplaced() = runBlocking {
        val code = RecoveryCode.generate()
        val phone = phoneWithBruno(code)
        phone.client.rotateWork()
        assertEquals(setOf(1, 2), phone.chatKeys())
        phone.restart()
        phone.host.people.syncCopies()
        assertEquals(setOf(1, 2), phone.chatKeys())
        assertEquals(setOf(1, 2), phone.secondDevice(code).chatKeys())
    }

    /**
     * Un caricamento rimasto in volo mentre si rientra: token e chiavi di dopo sono di un altro ingresso, e la copia finirebbe nel suo
     * posto. Qui i file restano (stesso account, stesso dispositivo): a fermarlo è solo il controllo della sessione prima di inviare.
     */
    @Test
    fun anUploadInFlightStopsWhenTheSessionChanges() = runBlocking {
        val phone = phoneWithBruno(RecoveryCode.generate())
        phone.befriend("Carla")
        phone.account.requests.clear()
        var once = true
        phone.account.before = { operation ->
            if (once && operation == "GET /v1/sync/rubrica") {
                once = false
                phone.host.people.onNewSignIn(TestAccount, FirstDevice)
            }
        }
        phone.host.people.syncCopies()
        assertFalse("La richiesta deve essere stata fermata a metà", once)
        assertEquals(0, phone.account.sentLists())
    }

    // ── Quello che si cancellava per un buon motivo si cancella ancora ──────────────────────────────────────────────

    @Test
    fun anotherAccountsPersonaIsStillWiped() = runBlocking {
        val phone = activePhone()
        phone.owner.writeText("acc_bbbbbbbbbbbbbbbbbbbbbbbbbb")
        phone.restart()
        assertTrue(phone.personaFiles.none { it.exists() })
        assertNull(phone.host.people.peopleClient())
    }

    @Test
    fun aPersonaWithoutASessionOrAnOwnerIsStillWiped() = runBlocking {
        val noOwner = activePhone()
        assertTrue(noOwner.owner.delete())
        noOwner.restart()
        assertTrue(noOwner.personaFiles.none { it.exists() })

        val noSession = activePhone()
        assertTrue(File(noSession.root, "session").deleteRecursively())
        noSession.restart()
        assertTrue(noSession.personaFiles.none { it.exists() })
    }

    /** Una persona con un contatto, la cifratura accesa e le due copie sul server. */
    private suspend fun phoneWithBruno(code: RecoveryCode): PeoplePhone {
        val phone = PeoplePhone(app, folder.newFolder(), FakePeopleServer(), scope)
        phone.signIn()
        phone.host.custody.startEncryption(code)
        assertTrue(phone.host.people.activate("Ada"))
        phone.befriend("Bruno")
        phone.host.people.syncCopies()
        assertEquals(listOf("Bruno"), phone.contacts())
        return phone
    }

    /** Un altro dispositivo dello stesso account, con la stessa persona ripresa dal server. */
    private suspend fun PeoplePhone.secondDevice(code: RecoveryCode): PeoplePhone {
        val other = PeoplePhone(app, folder.newFolder(), FakePeopleServer(), scope, account = account)
        other.signIn(SecondDevice)
        other.host.custody.openWithDoor(DoorSecret.recovery(code))
        assertTrue(other.host.people.restoreFromServerIfPresent())
        return other
    }

    private fun HubTestServer.sentLists() = requests.count { it.method == "POST" && it.path.startsWith("/v1/sync/rubrica") }

    private suspend fun PeoplePhone.befriend(name: String) {
        val friend = Friend(people, folder.newFolder(), name)
        friend.client.publish()
        friend.client.request(friend.client.lookup(code()), "Ciao")
        host.people.ring()
        // Dal cliente dell'engine: passando dallo Store partirebbe anche un caricamento in sottofondo, in un momento qualunque.
        client.accept(client.snapshot().requests.values.single())
        assertTrue(name in contacts())
        // Il contatto viaggia anche in una busta ai propri dispositivi: si ritira adesso, o dopo un guasto lo rimetterebbe lei.
        host.people.ring()
    }

    /** Lo stato delle persone rimasto a metà, trovato alla prossima apertura dello Store. */
    private fun PeoplePhone.breakTheList() {
        list.writeBytes(list.readBytes().copyOf(20))
        restart()
    }

    private suspend fun activePhone(): PeoplePhone {
        val phone = PeoplePhone(app, folder.newFolder(), FakePeopleServer(), scope)
        phone.signIn()
        assertTrue(phone.host.people.activate("Ada"))
        assertTrue(phone.personaFiles.all { it.exists() })
        return phone
    }

    private val PeoplePhone.owner get() = File(root, "people/owner")
    private fun PeoplePhone.code() = checkNotNull(host.people.peopleClient()).identity().code
    private val PeoplePhone.list get() = File(root, "people/persone.bin")
    private val PeoplePhone.client get() = checkNotNull(host.people.peopleClient())
    private fun PeoplePhone.chatKeys() = client.snapshot().contacts.values.single().chatKeys.keys
    private fun PeoplePhone.contacts() = client.snapshot().contacts.values.map { it.name }
    private fun PeoplePhone.bytes() = personaFiles.map { it.readBytes() }
    private fun PeoplePhone.assertKept(before: List<ByteArray>) = personaFiles.forEachIndexed { i, file ->
        assertTrue("${file.name} non si deve cancellare", file.exists())
        assertArrayEquals(file.name, before[i], file.readBytes())
    }
}
