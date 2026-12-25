package com.pampa.store.account

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.people.testing.FakePeopleServer
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
        assertNull(file.readOrAbsent())
        assertFalse(file.presentOrThrow())
        assertTrue(file.surelyEmpty())
        file.writeText("ciao")
        file.whileUnreadable {
            assertFalse("È proprio questa la risposta che inganna", file.exists())
            assertThrows(IOException::class.java) { file.readOrAbsent() }
            assertThrows(IOException::class.java) { file.presentOrThrow() }
            assertFalse(file.surelyEmpty())
        }
        assertEquals("ciao", file.readOrAbsent()?.decodeToString())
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
        val phone = activePhone()
        val code = phone.code()
        val before = phone.bytes()

        phone.owner.whileUnreadable {
            phone.restart()
            phone.assertKept(before)
            // Lo stesso ingresso di prima: si sa già di chi è, quindi resta anche collegata.
            assertNotNull(phone.host.people.peopleClient())
        }
        phone.restart()
        assertEquals(code, phone.code())
    }

    @Test
    fun anOwnerLeftEmptyKeepsThePersona() = runBlocking {
        val phone = activePhone()
        val before = phone.bytes()
        phone.owner.writeText("")
        phone.restart()
        phone.assertKept(before)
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

    @Test
    fun activatingWhileThePersonaCannotBeReadCreatesNothing() = runBlocking {
        val phone = activePhone()
        val code = phone.code()
        val root = phone.personaFiles.first()
        val before = root.readBytes()

        phone.personaFiles.last().whileUnreadable {
            phone.restart()
            assertFalse(phone.host.people.activate("Altra", mayHaveCopy = false))
            assertEquals(com.pampa.store.R.string.hub_operation_failed, phone.host.people.view.value.notice)
            assertArrayEquals("La radice di prima resta quella", before, root.readBytes())
        }
        phone.restart()
        assertEquals(code, phone.code())
    }

    /** «Ricomincia» con un disco che non risponde aspetta: il segno resta, e la persona si rifà una volta sola. */
    @Test
    fun aResetWaitsUntilThePersonaCanBeRead() = runBlocking {
        val phone = activePhone()
        val before = phone.bytes()
        val mark = File(phone.root, "people/pending-reset")
        phone.host.people.markPendingPersonaReset(TestAccount, 1, "Ada")
        assertTrue(mark.exists())

        phone.personaFiles.last().whileUnreadable { phone.host.people.personaAfterReset("Ada") }
        phone.assertKept(before)
        assertTrue("Il segno deve restare per il prossimo giro", mark.exists())

        phone.host.people.personaAfterReset("Ada")
        assertFalse(mark.exists())
        assertTrue(phone.host.people.exists)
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

    private suspend fun activePhone(): PeoplePhone {
        val phone = PeoplePhone(app, folder.newFolder(), FakePeopleServer(), scope)
        phone.signIn()
        assertTrue(phone.host.people.activate("Ada"))
        assertTrue(phone.personaFiles.all { it.exists() })
        return phone
    }

    private val PeoplePhone.owner get() = File(root, "people/owner")
    private fun PeoplePhone.code() = checkNotNull(host.people.peopleClient()).identity().code
    private fun PeoplePhone.bytes() = personaFiles.map { it.readBytes() }
    private fun PeoplePhone.assertKept(before: List<ByteArray>) = personaFiles.forEachIndexed { i, file ->
        assertTrue("${file.name} non si deve cancellare", file.exists())
        assertArrayEquals(file.name, before[i], file.readBytes())
    }

    /**
     * Il percorso c'è ma risponde con un errore che non è «non esiste», come un disco che per un attimo non legge: un collegamento
     * che punta a se stesso. Vale anche per chi prova da amministratore, a cui togliere i permessi non basta.
     */
    private inline fun File.whileUnreadable(block: () -> Unit) {
        val real = File(parentFile, "$name.vero")
        check(renameTo(real))
        Files.createSymbolicLink(toPath(), toPath())
        try {
            block()
        } finally {
            Files.deleteIfExists(toPath())
            check(real.renameTo(this))
        }
    }
}
