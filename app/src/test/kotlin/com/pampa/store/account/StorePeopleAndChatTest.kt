package com.pampa.store.account

import android.content.pm.PackageInfo
import android.content.pm.Signature
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.R
import dev.antigravity.fluidengine.account.AccountChatCapabilities
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountSections
import dev.antigravity.fluidengine.account.chat.ChatAlertOutcome
import dev.antigravity.fluidengine.account.chat.ChatAlertResult
import dev.antigravity.fluidengine.account.chat.ChatBody
import dev.antigravity.fluidengine.account.chat.ChatDeliveryState
import dev.antigravity.fluidengine.account.chat.ChatGrantState
import dev.antigravity.fluidengine.account.chat.ChatItem
import dev.antigravity.fluidengine.account.chat.ChatMessageBody
import dev.antigravity.fluidengine.account.chat.ChatResult
import dev.antigravity.fluidengine.account.chat.ChatSettingsChange
import dev.antigravity.fluidengine.account.chat.ChatWire
import dev.antigravity.fluidengine.account.chat.PampaChats
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.crypto.PampaSeals.SealKdf
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyKind
import dev.antigravity.fluidengine.account.host.custody.KeyClass
import dev.antigravity.fluidengine.account.host.custody.KeyClassPolicy
import dev.antigravity.fluidengine.account.host.custody.StorePrf
import dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault
import dev.antigravity.fluidengine.people.PeopleEvent
import dev.antigravity.fluidengine.people.PersonKeyRole
import dev.antigravity.fluidengine.people.PersonLockedException
import dev.antigravity.fluidengine.people.chat.ChatGrantWire
import dev.antigravity.fluidengine.people.chat.ChatPrefs
import dev.antigravity.fluidengine.people.chat.ChatSession
import dev.antigravity.fluidengine.people.chat.ChatSignIn
import dev.antigravity.fluidengine.people.chat.PeopleChatOptions
import dev.antigravity.fluidengine.people.client.PeopleHttp
import dev.antigravity.fluidengine.people.crypto.ChatTypes
import dev.antigravity.fluidengine.people.store.PeopleChatIds
import dev.antigravity.fluidengine.people.store.PeopleChatSeals
import dev.antigravity.fluidengine.people.testing.FakePeopleServer
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Fase 4 · Persone, rubrica e Chat dello Store sopra `engine-people` vero, il provider vero e la Mail di prova
 * (`PampaChats`): R3 (la persona pigra), le porte generiche del provider, il flusso intero della Chat (M-20), l'uscita
 * e «Ricomincia», i metodi delle persone per le altre app, i gruppi spenti (M-26) e i sigilli pronti (M-41).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AccountTestApplication::class)
class StorePeopleAndChatTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<AccountTestApplication>()
    private val server = FakePeopleServer()
    private lateinit var scope: CoroutineScope

    @Before
    fun setup() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun cleanup() {
        scope.cancel()
    }

    private fun phone(chatOptions: PeopleChatOptions = PeopleChatOptions(groups = false, seals = true)) =
        PeoplePhone(app, folder.newFolder(), server, scope, chatOptions)

    private fun friend(name: String, chatSeals: Boolean = false) =
        Friend(server, folder.newFolder(), name, chatSeals = chatSeals)

    /** La persona di [phone] e [friend] si aggiungono col codice; lo Store ritira e accetta. */
    private suspend fun befriend(phone: PeoplePhone, friend: Friend) {
        val people = phone.host.people
        val myCode = checkNotNull(people.view.value.code)
        friend.client.publish()
        friend.client.request(friend.client.lookup(myCode), "Ciao")
        people.ring()
        val n = people.view.value.requests.single().n
        assertNotNull(people.accept(n))
        friend.client.pickup()
        people.ring()
    }

    // ── 1 · R3: la persona nasce solo dal tocco ──────────────────────────────────────────────────────────────────────

    @Test
    fun personaIsNeverCreatedAtStartupOrSignInUntilExplicitActivation() = runBlocking {
        val phone = phone()
        assertTrue(phone.personaFiles.none(File::exists))
        phone.signIn()
        phone.restart()
        assertTrue("avvio e accesso non creano la persona", phone.personaFiles.none(File::exists))
        assertNull(phone.host.people.peopleClient())
        assertFalse(phone.host.people.exists)
        assertTrue("nessuna scheda pubblicata prima del tocco", server.cards.isEmpty())

        val provider = peopleProvider(app)
        val row = provider.raw(NotesUid, AccountProtocol.METHOD_PEOPLE_ROW)
        assertEquals(false, (row["ok"] as JsonPrimitive).content.toBoolean())
        assertEquals("no_people", (row["reason"] as JsonPrimitive).content)

        // Anche il campanello e lo smistamento non la fanno nascere.
        assertTrue(phone.host.people.ring().isEmpty())
        phone.host.people.dispatchPending()
        assertTrue(phone.personaFiles.none(File::exists))

        assertTrue(phone.host.people.activate("Ada"))
        assertTrue(phone.personaFiles.all(File::exists))
        assertNotNull(phone.host.people.peopleClient())
        assertEquals("Ada", phone.host.people.view.value.name)
        assertTrue(phone.host.people.view.value.code!!.startsWith("PMP-"))
        assertEquals(1, server.cards.size)
        val active = provider.raw(NotesUid, AccountProtocol.METHOD_PEOPLE_ROW)
        assertEquals("true", (active["ok"] as JsonPrimitive).content)
        assertEquals(0, (active["row"] as JsonArray).size)

        // Lo Store che riparte (anche a freddo, da WorkManager) ricollega la persona che c'è, senza crearne un'altra, e
        // il cliente che dà a `PeopleWorkHost` è già collegato al gestore della Chat (il guardiano della coda c'è).
        val code = phone.host.people.view.value.code
        phone.restart()
        assertNotNull(phone.host.people.peopleClient())
        assertSame(phone.host.people.peopleClient(), app.peopleClient())
        assertNotNull(app.peopleClient()!!.chatGuard)
        assertNotNull(app.peopleClient()!!.chatDeliveries)
        assertNull("gruppi spenti: nessun motore per la coda in sottofondo", app.peopleGroups())
        phone.host.people.refresh()
        assertEquals(code, phone.host.people.view.value.code)
    }

    @Test
    fun personVaultMapsRolesThroughKeyClassPolicyAndLockedClassesToPersonLocked() {
        assertEquals(KeyClassPolicy.classOf(CustodyKeyKind.PERSON_ROOT), StorePersonVault.classOf(PersonKeyRole.ROOT))
        assertEquals(KeyClassPolicy.classOf(CustodyKeyKind.WORK_KEYS), StorePersonVault.classOf(PersonKeyRole.WORK))
        val custody = MemoryCustodyVault()
        val vault = StorePersonVault(custody)
        val aad = "prova".toByteArray()
        val sealed = vault.seal(PersonKeyRole.WORK, byteArrayOf(1, 2, 3), aad)
        custody.locked = true
        // La madre è chiusa a telefono bloccato, il lavoro no (Q7 A).
        assertArrayEquals(byteArrayOf(1, 2, 3), vault.open(PersonKeyRole.WORK, sealed, aad))
        assertThrows(PersonLockedException::class.java) { vault.seal(PersonKeyRole.ROOT, byteArrayOf(1), aad) }
        custody.beforeFirstUnlock = true
        assertThrows(PersonLockedException::class.java) { vault.open(PersonKeyRole.WORK, sealed, aad) }
    }

    @Test
    fun chatGrantsSealUsesItsOwnVaultAndOnlyCryptoErrorsInvalidateTheFile() {
        val grantsVault = MemoryCustodyVault()
        val seal = StoreChatGrantsSeal(grantsVault)
        val sealed = seal.seal("{}".toByteArray())
        assertEquals("{}", seal.open(sealed).decodeToString())
        assertEquals(KeyClass.DELIVERY, StoreChatGrantsSeal.KEY_CLASS)
        assertNotEquals("dev.pampa.account.custody", StoreChatGrantsSeal.ALIAS_PREFIX)
        assertNotEquals("dev.pampa.account.places", StoreChatGrantsSeal.ALIAS_PREFIX)
        // Telefono mai sbloccato: un errore di adesso, non «dati persi».
        grantsVault.beforeFirstUnlock = true
        val locked = runCatching { seal.open(sealed) }.exceptionOrNull()
        assertNotNull(locked)
        assertFalse(locked is GeneralSecurityException)
        grantsVault.beforeFirstUnlock = false
        // Chiave persa: un errore di cifratura, che il file dei permessi legge come «nessun sì».
        grantsVault.invalidate()
        assertTrue(runCatching { seal.open(sealed) }.exceptionOrNull() is GeneralSecurityException)
    }

    // ── 2 · Le porte generiche del provider ─────────────────────────────────────────────────────────────────────────

    @Test
    fun onlyPampaMailSeesTheChatAndProductionAnnouncesSealsWithoutGroups() = runBlocking {
        val phone = phone()
        phone.signIn()
        phone.host.people.activate("Ada")
        val provider = peopleProvider(app)
        for (uid in listOf(NotesUid, PampaiUid)) {
            val caps = (provider.raw(uid, AccountProtocol.METHOD_NEGOTIATE)["capabilities"] as JsonArray).map { (it as JsonPrimitive).content }
            assertTrue(caps.none { it.startsWith("chat") })
            for (method in listOf(ChatWire.HELLO, ChatWire.SEND, ChatWire.CONTACTS, ChatWire.PULL, ChatWire.SEAL_BEGIN)) {
                val reply = provider.raw(uid, method, buildJsonObject { put("g", "inventato") })
                assertEquals(method, "not_allowed", (reply["reason"] as JsonPrimitive).content)
            }
        }
        val mailCaps = (provider.raw(MailUid, AccountProtocol.METHOD_NEGOTIATE)["capabilities"] as JsonArray).map { (it as JsonPrimitive).content }
        assertTrue(AccountChatCapabilities.CHAT in mailCaps)
        assertTrue(AccountChatCapabilities.SEAL in mailCaps)
        assertFalse(AccountChatCapabilities.GROUPS in mailCaps)
        assertFalse(PeopleChatOptions().groups)
        assertFalse(StorePeopleDeps(http = PeopleHttp { throw IOException() }).chatOptions.groups)
        assertTrue(StorePeopleDeps(http = PeopleHttp { throw IOException() }).chatOptions.seals)
        val group = provider.raw(MailUid, "chat.group.create", buildJsonObject { put("g", "x") })
        assertEquals("unknown_method", (group["reason"] as JsonPrimitive).content)
        // Con R36 (ST-01) `chat.seal.begin` entra nel gestore (rifiutato per permesso mancante, non `unknown_method`).
        val seal = provider.raw(MailUid, ChatWire.SEAL_BEGIN, buildJsonObject { put("g", "x") })
        assertEquals("not_granted", (seal["reason"] as JsonPrimitive).content)
        assertNull(phone.host.people.peopleGroups())
    }

    @Test
    fun testFactoryCanTurnGroupsOnToProveTheWiring() = runBlocking {
        val phone = phone(PeopleChatOptions(groups = true))
        phone.signIn()
        phone.host.people.activate("Ada")
        val caps = (peopleProvider(app).raw(MailUid, AccountProtocol.METHOD_NEGOTIATE)["capabilities"] as JsonArray).map { (it as JsonPrimitive).content }
        assertTrue(AccountChatCapabilities.GROUPS in caps)
        val groups = checkNotNull(phone.host.people.peopleGroups())
        assertTrue(groups.isFor(phone.host.people.peopleClient()!!))
        assertEquals(0, phone.host.people.leaveGroupsBeforeExit())
    }

    @Test
    fun grantRulesNotAskedGrantedStaleAndDeniedNeverLeakTheGrant() = runBlocking {
        val phone = phone()
        phone.signIn()
        phone.host.people.activate("Ada")
        val provider = peopleProvider(app)
        val hello = provider.raw(MailUid, ChatWire.HELLO)
        assertEquals("not_asked", ((hello["grant"] as JsonObject)["state"] as JsonPrimitive).content)
        assertNull((hello["grant"] as JsonObject)["g"])

        assertTrue(phone.host.people.grantChat(MailPackage))
        assertTrue(phone.notifier.notified.contains(MailPackage to ChatWire.What.CHAT))
        val granted = provider.raw(MailUid, ChatWire.HELLO)
        val grant = granted["grant"] as JsonObject
        assertEquals("granted", (grant["state"] as JsonPrimitive).content)
        val g = (grant["g"] as JsonPrimitive).content
        assertEquals(16, PampaBase64.decode(g).size)
        assertEquals(ChatGrantWire.GRANTED, phone.host.people.chatGrant(MailPackage))

        val stale = provider.raw(MailUid, ChatWire.CONTACTS, buildJsonObject { put("g", PampaBase64.encode(ByteArray(16))) })
        assertEquals("stale_grant", (stale["reason"] as JsonPrimitive).content)
        assertNull("un no con un g sbagliato non ripete quello vero", stale["g"])
        val ok = provider.raw(MailUid, ChatWire.CONTACTS, buildJsonObject { put("g", g) })
        assertEquals("true", (ok["ok"] as JsonPrimitive).content)
        assertEquals(g, (ok["g"] as JsonPrimitive).content)

        phone.host.people.revokeChat(MailPackage)
        val denied = provider.raw(MailUid, ChatWire.HELLO)
        assertEquals("denied", ((denied["grant"] as JsonObject)["state"] as JsonPrimitive).content)
        assertFalse(g in denied.toString())
        val after = provider.raw(MailUid, ChatWire.CONTACTS, buildJsonObject { put("g", g) })
        assertNotEquals("true", (after["ok"] as JsonPrimitive).content)
        assertFalse(g in after.toString())
        assertEquals(ChatGrantWire.DENIED, phone.host.people.chatGrant(MailPackage))

        // Nessuna risposta alle altre app porta g, codici PMP, caselle o la persona.
        val code = phone.host.people.view.value.code!!
        for (uid in listOf(NotesUid, PampaiUid)) for (method in listOf(AccountProtocol.METHOD_STATE, AccountProtocol.METHOD_PEOPLE_ROW, ChatWire.HELLO)) {
            val text = provider.raw(uid, method).toString()
            assertFalse(g in text)
            assertFalse(code in text)
        }
        // E nemmeno i registri.
        val who = ChatSignIn("acc", "segno-segreto")
        assertFalse("segno-segreto" in who.toString())
        assertFalse("segno-segreto" in ChatSession(who, null).toString())
        assertFalse(g in phone.host.people.chatGrants.current(who, MailPackage, 1_000, null).toString())
    }

    // ── 3 · Il flusso intero della Chat ─────────────────────────────────────────────────────────────────────────────

    @Test
    fun fullChatFlowFromHelloToWipeDoneThenSignOutKeepsTheGrantAndPrefsWithANewG() = runBlocking {
        val phone = phone()
        phone.signIn()
        val people = phone.host.people
        assertTrue(people.activate("Ada"))
        val bruno = friend("Bruno")
        befriend(phone, bruno)
        assertEquals(1, people.view.value.accepted)

        val mail = mailChats(app, peopleProvider(app))
        val first = (mail.hello() as ChatResult.Ok).value
        assertEquals(ChatGrantState.NOT_ASKED, first.grant.state)
        assertTrue(people.grantChat(MailPackage))
        val hello = (mail.hello() as ChatResult.Ok).value
        assertTrue(hello.granted)
        val g1 = hello.grant.g!!

        val contacts = (mail.contacts() as ChatResult.Ok).value
        val pid = contacts.people.single { it.name == "Bruno" }.pid
        val cid = PeopleChatIds(people.peopleClient()!!).directCid(bruno.root)
        assertEquals(pid, PeopleChatIds(people.peopleClient()!!).pid(bruno.root))

        // chat.send non aspetta la rete; la coda delle persone la manda.
        val mid = ChatTypes.newMid()
        val sent = (mail.send(cid, mid, ChatBody("Ciao Bruno")) as ChatResult.Ok).value
        assertEquals(ChatDeliveryState.QUEUED, sent.state)
        people.peopleClient()!!.flush()
        val got = bruno.client.pickup().filterIsInstance<PeopleEvent.Message>()
        assertEquals("Ciao Bruno", (got.single().payload["text"] as JsonPrimitive).content)

        // Il messaggio di Bruno: campanello → PeopleDispatcher → coda di Mail, con l'avviso `chat` solo a Mail.
        phone.notifier.notified.clear()
        val reply = ChatTypes.newMid()
        bruno.client.sendMessage(phone.host.people.view.value.code!!, ChatTypes.messaggio(reply, server.now, "Ciao Ada"))
        people.ring()
        assertTrue(phone.notifier.notified.contains(MailPackage to ChatWire.What.CHAT))
        assertTrue("con il sì nessuna notifica di riserva", phone.notifier.shown.none { it.app == MailPackage })

        val page = (mail.pull() as ChatResult.Ok).value
        val message = page.items.filterIsInstance<ChatItem.Message>().single()
        assertEquals(reply, message.mid)
        assertEquals(pid, message.from)
        assertEquals("Ciao Ada", (message.body as ChatMessageBody.Text).text)
        val ack = (mail.ack(page.queue, page.items.maxOf { it.seq }) as ChatResult.Ok).value
        assertEquals(0, ack.left)
        val ring = ack.alerts.firstOrNull { it.seq == message.seq }?.seq ?: message.seq
        assertTrue(mail.alert(page.queue, listOf(ChatAlertResult(ring, ChatAlertOutcome.SHOWN))) is ChatResult.Ok)
        // `chat.wipe.done` non chiede `g` (§ 4.4). In R35 la facciata `wipeDone` usa ancora `wipe.done`, che il provider
        // non instrada (gli ordini di cancellazione sono di M-48): Mail chiama il metodo col prefisso `chat.`.
        val wiped = mail.raw(ChatWire.CHAT_WIPE_DONE, buildJsonObject { put("id", "ordine-di-prova") })
        assertTrue(wiped is ChatResult.Ok)
        assertEquals(0, people.chatMethods.queued())

        // Le scelte dell'account e un messaggio ancora in coda prima dell'uscita.
        people.setChatPrefs(ChatPrefs(receipts = false, typing = true, presence = false))
        bruno.client.sendMessage(phone.host.people.view.value.code!!, ChatTypes.messaggio(ChatTypes.newMid(), server.now, "Resta?"))
        people.ring()
        assertEquals(1, people.chatMethods.queued())

        phone.host.session.signOut()
        assertNull(people.peopleClient())
        assertTrue(phone.personaFiles.none(File::exists))
        assertTrue("la coda di Mail se ne va", File(phone.root, "chat-archive").listFiles().orEmpty().none { it.length() > 0 })
        assertTrue("il file dei permessi resta", File(phone.root, "chat-grants/chat-permessi.json").exists())
        assertFalse(File(phone.root, "chat-signin").exists())
        val out = (mail.hello() as ChatResult.Ok).value
        assertFalse(out.signedIn)

        // Rientro con lo stesso account: il sì e le scelte restano, `g` è nuovo, la coda è vuota.
        phone.signIn(SecondDevice)
        assertTrue(people.activate("Ada"))
        val back = (mail.hello() as ChatResult.Ok).value
        assertEquals(ChatGrantState.GRANTED, back.grant.state)
        assertNotEquals(g1, back.grant.g)
        val settings = (mail.settings() as ChatResult.Ok).value
        assertFalse(settings.receipts)
        assertFalse(settings.presence)
        assertTrue((mail.pull() as ChatResult.Ok).value.items.none { it is ChatItem.Message })
    }

    @Test
    fun signInTagIsRandomPersistedAcrossRestartsAndRenewedOnEveryEntry() = runBlocking {
        val phone = phone()
        phone.signIn()
        val tagFile = File(phone.root, "chat-signin")
        val first = tagFile.readText().split('|')
        assertEquals(listOf(TestAccount, FirstDevice), first.take(2))
        assertEquals(ChatSignInStore.TAG_BYTES, PampaBase64.decode(first[2]).size)
        phone.restart()
        assertEquals(first, tagFile.readText().split('|'))
        assertEquals(first[2], phone.host.people.chatHost.signedIn()?.signIn)

        phone.host.session.signOut()
        assertFalse(tagFile.exists())
        assertNull(phone.host.people.chatHost.session())
        phone.signIn(FirstDevice)
        val again = tagFile.readText().split('|')
        assertEquals(first.take(2), again.take(2))
        assertNotEquals("rientrare con lo stesso account fa un segno nuovo", first[2], again[2])
        // La sessione del gestore è una lettura sola: account e cliente insieme, o niente.
        val session = checkNotNull(phone.host.people.chatHost.session())
        assertEquals(TestAccount, session.who.accountId)
        assertNull(session.people)
    }

    @Test
    fun ricominciaRecreatesTheActivePersonaAndChangesGButKeepsGrantAndPrefs() = runBlocking {
        val phone = phone()
        phone.signIn()
        val creds = TestCredentials(prf = true)
        val passkey = creds.passkey("""{"challenge":"dGVzdA"}""", create = true)
        phone.host.custody.startEncryption(null, listOf(StorePrf.door(passkey)))
        val people = phone.host.people
        people.activate("Ada")
        people.grantChat(MailPackage)
        people.setChatPrefs(ChatPrefs(receipts = false))
        val mail = mailChats(app, peopleProvider(app))
        val before = (mail.hello() as ChatResult.Ok).value
        val code = people.view.value.code
        phone.notifier.notified.clear()

        assertNull(phone.host.controller.reset(creds))

        assertTrue(people.exists)
        assertNotEquals("una persona nuova, con una casella nuova", code, people.view.value.code)
        assertTrue(phone.notifier.notified.contains(MailPackage to ChatWire.What.CHAT))
        val after = (mail.hello() as ChatResult.Ok).value
        assertEquals(ChatGrantState.GRANTED, after.grant.state)
        assertNotEquals(before.persona, after.persona)
        assertNotEquals(before.grant.g, after.grant.g)
        assertFalse((mail.settings() as ChatResult.Ok).value.receipts)
    }

    // ── 5 · I metodi delle persone per le altre app ─────────────────────────────────────────────────────────────────

    @Test
    fun peopleProviderMethodsGiveEachAppItsOwnIdsAndShareRoundTrips() = runBlocking {
        val phone = phone()
        phone.signIn()
        val people = phone.host.people
        people.activate("Ada")
        val bruno = friend("Bruno")
        befriend(phone, bruno)
        val provider = peopleProvider(app)

        val notesRow = (provider.raw(NotesUid, AccountProtocol.METHOD_PEOPLE_ROW)["row"] as JsonArray).map { it as JsonObject }
        val aiRow = (provider.raw(PampaiUid, AccountProtocol.METHOD_PEOPLE_ROW)["row"] as JsonArray).map { it as JsonObject }
        val notesId = (notesRow.single()["id"] as JsonPrimitive).content
        val aiId = (aiRow.single()["id"] as JsonPrimitive).content
        assertEquals("Bruno", (notesRow.single()["name"] as JsonPrimitive).content)
        assertNotEquals("l'id di Notes non vale in PampAI (HMAC per app)", notesId, aiId)
        assertFalse(bruno.code in notesRow.toString())

        // Con un id di un'altra app non parte niente.
        val wrong = provider.raw(NotesUid, AccountProtocol.METHOD_SHARE_SEND, buildJsonObject { put("to", aiId); put("title", "x") })
        assertEquals("unknown_person", (wrong["reason"] as JsonPrimitive).content)
        val shared = provider.raw(NotesUid, AccountProtocol.METHOD_SHARE_SEND, buildJsonObject {
            put("to", notesId)
            put("kind", "copy")
            put("title", "Lista della spesa")
            put("payload", "{}")
        })
        assertEquals("true", (shared["ok"] as JsonPrimitive).content)
        people.peopleClient()!!.flush()
        assertTrue(bruno.client.pickup().any { it is PeopleEvent.Message && (it.payload["t"] as JsonPrimitive).content == "condivisione" })

        // Bruno condivide con Ada in Notes: «Condivisi con te», «Rispondi», «Nascondi».
        val back = ChatTypes.condivisione(id = "share-1", app = NotesPackage, kind = "copy", title = "Appunti", payload = "{}")
        bruno.client.sendMessage(people.view.value.code!!, back)
        people.ring()
        assertTrue(phone.notifier.notified.contains(NotesPackage to AccountProtocol.What.SHARE))
        val received = (provider.raw(NotesUid, AccountProtocol.METHOD_SHARE_RECEIVED)["items"] as JsonArray).map { it as JsonObject }
        val item = received.single()
        assertEquals("Appunti", (item["title"] as JsonPrimitive).content)
        assertEquals(notesId, ((item["from"] as JsonObject)["id"] as JsonPrimitive).content)
        assertTrue((provider.raw(PampaiUid, AccountProtocol.METHOD_SHARE_RECEIVED)["items"] as JsonArray).isEmpty())
        val itemId = (item["id"] as JsonPrimitive).content
        val replied = provider.raw(NotesUid, AccountProtocol.METHOD_SHARE_REPLY, buildJsonObject { put("item", itemId); put("text", "Grazie") })
        assertEquals("true", (replied["ok"] as JsonPrimitive).content)
        val hidden = provider.raw(NotesUid, AccountProtocol.METHOD_SHARE_HIDE, buildJsonObject { put("item", itemId) })
        assertEquals("true", (hidden["ok"] as JsonPrimitive).content)
        assertTrue((provider.raw(NotesUid, AccountProtocol.METHOD_SHARE_RECEIVED)["items"] as JsonArray).isEmpty())

        // «I tuoi dispositivi» compare solo con altri dispositivi dell'account, e devices.send parte.
        people.updateDevices(buildJsonObject {
            put("devices", JsonArray(listOf(
                buildJsonObject { put("id", "a"); put("current", true) },
                buildJsonObject { put("id", "b"); put("current", false) },
            )))
        })
        val row = (provider.raw(NotesUid, AccountProtocol.METHOD_PEOPLE_ROW)["row"] as JsonArray).map { it as JsonObject }
        assertEquals("devices", (row.first()["kind"] as JsonPrimitive).content)
        val toDevices = provider.raw(NotesUid, AccountProtocol.METHOD_DEVICES_SEND, buildJsonObject { put("address", "https://example.org"); put("title", "Pagina") })
        assertEquals("true", (toDevices["ok"] as JsonPrimitive).content)
    }

    @Test
    fun genericReserveNoticeNeverCarriesSenderOrTextWhenMailHasNoGrant() = runBlocking {
        val phone = phone()
        phone.signIn()
        val people = phone.host.people
        people.activate("Ada")
        val bruno = friend("Bruno")
        befriend(phone, bruno)
        phone.notifier.shown.clear()
        bruno.client.sendMessage(people.view.value.code!!, ChatTypes.messaggio(ChatTypes.newMid(), server.now, "Segreto"))
        people.ring()
        val notice = phone.notifier.shown.single { it.app == MailPackage }
        assertEquals(app.getString(com.pampa.store.R.string.people_chat_generic_title), notice.title)
        assertEquals(app.getString(com.pampa.store.R.string.people_chat_generic_text), notice.text)
        assertFalse("Bruno" in notice.toString())
        assertFalse("Segreto" in notice.toString())
    }

    // ── 7 · I sigilli (M-41 / ST-01 R36): attivi tramite attachSeals ─────────────────────────────────────────────────

    @Test
    fun sealsChooseTheRamProfileAndAreWipedOnSignOutAndReset() = runBlocking {
        assertEquals(SealKdf.STRONG, StoreSealProfile.choose(lowRamDevice = false, totalMemoryBytes = 8L shl 30))
        assertEquals(SealKdf.LIGHT, StoreSealProfile.choose(lowRamDevice = true, totalMemoryBytes = 8L shl 30))
        assertEquals(SealKdf.LIGHT, StoreSealProfile.choose(lowRamDevice = false, totalMemoryBytes = 3L shl 30))
        assertEquals(SealKdf.STRONG, StoreSealProfile.choose(lowRamDevice = false, totalMemoryBytes = 4L shl 30))

        val phone = phone()
        phone.signIn()
        val people = phone.host.people
        people.activate("Ada")
        assertNotNull(people.seals())
        assertEquals(File(phone.root, "people-seals/persona-sigilli.bin"), people.sealsFile)
        people.sealsFile.parentFile!!.mkdirs()
        people.sealsFile.writeBytes(byteArrayOf(1, 2, 3))
        phone.host.session.signOut()
        assertFalse(people.sealsFile.exists())
        assertNull(people.seals())

        phone.signIn(SecondDevice)
        people.activate("Ada")
        people.sealsFile.writeBytes(byteArrayOf(4, 5, 6))
        people.personaAfterReset("Ada")
        assertFalse("«Ricomincia» toglie i sigilli della persona di prima", people.sealsFile.exists())
        val caps = (peopleProvider(app).raw(MailUid, AccountProtocol.METHOD_NEGOTIATE)["capabilities"] as JsonArray).map { (it as JsonPrimitive).content }
        assertTrue(AccountChatCapabilities.SEAL in caps)
    }

    @Test
    fun sealsEndToEndRiteAndSealedSendThroughProvider() = runBlocking {
        // ST-01 (R36): rito della parola e invio sigillato end-to-end attraverso il provider vero dello Store.
        val phone = phone()
        phone.profile = SealKdf.LIGHT
        phone.signIn()
        val people = phone.host.people
        people.activate("Ada")
        val bruno = friend("Bruno", chatSeals = true)
        befriend(phone, bruno)
        val brunoSeals = PeopleChatSeals(
            bruno.client,
            File(folder.newFolder(), PeopleChatSeals.FILE_NAME),
            bruno.vault,
            profile = { SealKdf.LIGHT },
            clock = { server.now },
        )
        assertTrue(people.grantChat(MailPackage))
        val mail = mailChats(app, peopleProvider(app))
        val hello = (mail.hello() as ChatResult.Ok).value
        assertEquals(ChatGrantState.GRANTED, hello.grant.state)
        val cid = PeopleChatIds(people.peopleClient()!!).directCid(bruno.root)
        val passphrase = "parola segreta per sigillo chat"

        // 1. Ada avvia il rito via PampaChats.sealBegin -> nessuna parola in chiaro nelle risposte.
        val begun = (mail.sealBegin(cid, passphrase) as ChatResult.Ok).value
        assertTrue(begun.s.isNotBlank())
        assertFalse(passphrase in begun.toString())
        people.peopleClient()!!.flush()

        // 2. Bruno riceve la proposta ed esegue chat.seal.enter con la stessa parola.
        for (e in bruno.client.pickup()) brunoSeals.receive(e)
        val brunoCid = PeopleChatIds(bruno.client).directCid(people.peopleClient()!!.identity().card.root)
        val enter = brunoSeals.handle(
            ChatWire.SEAL_ENTER,
            buildJsonObject {
                put("cid", brunoCid)
                put("s", begun.s)
                put("word", passphrase)
            },
        )
        assertEquals("true", (enter["ok"] as? JsonPrimitive)?.content)
        brunoSeals.flush()
        bruno.client.flush()

        // 3. Ada ritira la conferma via StorePeople.ring() (include pumpSeals) e verifica sigillo attivo.
        people.ring()
        val contacts = (mail.contacts() as ChatResult.Ok).value.people
        assertTrue("Il contatto deve risultare sigillato in chat.contacts", contacts.single().sealed)

        // 4. Invio messaggio sigillato: sulla rete non parte mai testo in chiaro.
        val secretText = "Messaggio cifrato con sigillo M-41"
        val sent = (mail.send(cid, ChatTypes.newMid(), ChatBody(secretText)) as ChatResult.Ok).value
        assertEquals(ChatDeliveryState.QUEUED, sent.state)
        people.peopleClient()!!.flush()

        val incoming = bruno.client.pickup().filterIsInstance<PeopleEvent.Message>()
        val sealedEnvelope = incoming.first { ChatTypes.typeOf(it.payload) == ChatTypes.SIGILLATO }
        assertFalse("Il testo in chiaro non deve mai viaggiare nella busta sigillata", secretText in sealedEnvelope.payload.toString())

        // 5. Rimozione sigillo via PampaChats.sealRemove.
        assertTrue(mail.sealRemove(cid) is ChatResult.Ok)
    }

    @Test
    fun chatWipeDoneRoutesThroughProviderAndSectionMatchesEngine() = runBlocking {
        // ST-07a/b (R36): `wipe.done` instradato a PeopleChatMethods (`ok = true`) + `AccountSections.CHAT_REQUEST`.
        assertEquals(AccountSections.CHAT_REQUEST, StoreChatConsent.SECTION)
        val phone = phone()
        phone.signIn()
        phone.host.people.activate("Ada")
        val provider = peopleProvider(app)
        val reply = provider.raw(MailUid, ChatWire.WIPE_DONE, buildJsonObject { put("id", "wipe-r36") })
        assertEquals("true", (reply["ok"] as? JsonPrimitive)?.content)
    }

    @Test
    fun pendingPersonaResetOnlyTriggersOnceCustodyRootEpochAdvances() = runBlocking {
        // Review ST-03 MEDIO: il segno scritto prima di `custody.reset` non azzera la persona finché `rootOfChain`
        // non supera l'epoca registrata, ma la rifà subito appena l'epoca avanza (anche dopo crash).
        val phone = phone()
        phone.signIn()
        val creds = TestCredentials(prf = true)
        val pk = creds.passkey("""{"challenge":"dGVzdA"}""", create = true)
        phone.host.custody.startEncryption(null, listOf(StorePrf.door(pk)))
        val people = phone.host.people
        people.activate("Ada")
        val originalCode = checkNotNull(people.view.value.code)

        people.markPendingPersonaReset(TestAccount, epochBeforeReset = 1, fallbackName = "Ada")
        people.completePendingPersonaResetIfNeeded()
        assertEquals("Con rootOfChain == 1 la persona non va azzerata", originalCode, people.view.value.code)

        // Simula completamento di `custody.reset` (epoca 2 salvata) seguito da crash prima di `personaAfterReset`.
        phone.host.custody.reset(listOf(StorePrf.door(pk)))
        assertEquals(2, phone.host.keyring.loadCustody()?.rootOfChain())
        people.completePendingPersonaResetIfNeeded()
        val rebuiltCode = checkNotNull(people.view.value.code)
        assertNotEquals("Con rootOfChain == 2 > 1 la persona deve essere rigenerata", originalCode, rebuiltCode)
    }

    @Test
    fun signOutAndResetDetachOldPeopleClient() = runBlocking {
        // ST-09 (R36): `PeopleChatMethods.detach` pulisce i callback sul client ritirato a uscita e «Ricomincia».
        val phone = phone()
        phone.signIn()
        val people = phone.host.people
        people.activate("Ada")
        val firstClient = checkNotNull(people.peopleClient())
        assertNotNull(firstClient.chatDeliveries)
        assertNotNull(firstClient.peopleChanged)
        assertNotNull(firstClient.chatGuard)

        people.personaAfterReset("Ada")
        assertNull(firstClient.chatDeliveries)
        assertNull(firstClient.peopleChanged)
        assertNull(firstClient.chatGuard)

        val secondClient = checkNotNull(people.peopleClient())
        assertNotNull(secondClient.chatDeliveries)
        phone.host.session.signOut()
        assertNull(secondClient.chatDeliveries)
        assertNull(secondClient.peopleChanged)
        assertNull(secondClient.chatGuard)
    }

    @Test
    fun personDetailFlowsAddByCodeVerifyBlockAndRemove() = runBlocking {
        val phone = phone()
        phone.signIn()
        val people = phone.host.people
        people.activate("Ada")
        val bruno = friend("Bruno")
        bruno.client.publish()
        assertNull(people.lookup("non è un codice"))
        assertEquals(com.pampa.store.R.string.people_invalid_code, people.view.value.notice)
        val card = checkNotNull(people.lookup(bruno.code.lowercase()))
        assertEquals("Bruno", card.name)
        assertNotNull(people.request(card, "Ciao Bruno"))
        assertFalse(people.view.value.contacts.single().accepted)
        for (e in bruno.client.pickup()) if (e is PeopleEvent.Request) bruno.client.accept(e.request)
        // Lo scambio delle parole con l'impegno: un paio di giri per parte.
        repeat(3) {
            people.ring()
            bruno.client.pickup()
        }
        val row = people.view.value.contacts.single()
        assertTrue(row.accepted)
        assertFalse(row.verified)
        val words = checkNotNull(people.words(row.code))
        assertEquals(4, words.words.size)
        assertNotNull(people.markVerified(row.code))
        assertTrue(people.view.value.contacts.single().verified)

        assertNotNull(people.blockContact(row.code))
        assertTrue(people.view.value.contacts.isEmpty())
        val blocked = people.view.value.blocked.single()
        assertNotNull(people.unblock(blocked.mailbox))
        assertTrue(people.view.value.blocked.isEmpty())

        befriend(phone, friend("Carla"))
        val carla = people.view.value.contacts.single { it.name == "Carla" }
        assertNotNull(people.remove(carla.code))
        assertTrue(people.view.value.contacts.none { it.name == "Carla" })

        val qr = checkNotNull(people.newQr())
        assertTrue(qr.startsWith("PMQ1:", ignoreCase = true))
        assertFalse(people.requestFromQr("PMQ1:storto"))
        assertEquals(com.pampa.store.R.string.people_qr_invalid, people.view.value.notice)
        assertFalse(people.nearbyAvailable)
        assertNull(people.nearbyStart())
        assertEquals(com.pampa.store.R.string.people_nearby_unavailable, people.view.value.notice)

        val before = people.peopleClient()!!.identity().card.work.epoch
        assertNotNull(people.rotateWork())
        assertEquals(before + 1, people.peopleClient()!!.identity().card.work.epoch)
    }

    @Test
    @Suppress("DEPRECATION")
    fun appNotifierSendsExplicitBroadcastsOnlyToAppsSignedLikeTheStore() {
        val pm = shadowOf(app.packageManager)
        val store = Signature(byteArrayOf(1))
        pm.installPackage(app.packageManager.getPackageInfo(app.packageName, 0).apply { signatures = arrayOf(store) })
        pm.installPackage(PackageInfo().apply { packageName = MailPackage; signatures = arrayOf(store) })
        pm.installPackage(PackageInfo().apply { packageName = "example.foreign"; signatures = arrayOf(Signature(byteArrayOf(7))) })
        val notifier = StoreAppNotifier(app)
        val broadcasts = shadowOf(app).broadcastIntents
        broadcasts.clear()

        assertTrue(notifier.notifyApp(MailPackage, ChatWire.What.CHAT))
        val sent = broadcasts.single()
        assertEquals(AccountProtocol.ACTION_CHANGED, sent.action)
        assertEquals(MailPackage, sent.`package`)
        assertEquals(listOf(ChatWire.What.CHAT), sent.getStringArrayListExtra(AccountProtocol.EXTRA_WHAT))
        assertEquals(1, sent.extras!!.keySet().size)

        assertFalse(notifier.notifyApp("example.foreign", AccountProtocol.What.SHARE))
        assertFalse(notifier.notifyApp("example.missing", AccountProtocol.What.SHARE))
        assertEquals(1, broadcasts.size)
    }

    @Test
    fun appsOtherThanMailGetNotAllowedOnEveryChatMethodEvenWithoutAccount() {
        phone()
        val provider = peopleProvider(app)
        for (method in listOf(ChatWire.HELLO, ChatWire.SETTINGS, ChatWire.CONTACTS, ChatWire.PULL, ChatWire.ACK, ChatWire.SEND, ChatWire.READ)) {
            assertEquals("not_allowed", (provider.raw(NotesUid, method)["reason"] as JsonPrimitive).content)
        }
        val mail = provider.raw(MailUid, ChatWire.HELLO)
        assertEquals("false", (mail["signedIn"] as JsonPrimitive).content)
        val contacts = provider.raw(MailUid, ChatWire.CONTACTS, buildJsonObject { put("g", "x") })
        assertEquals("signed_out", (contacts["reason"] as JsonPrimitive).content)
    }

    @Test
    fun settingsChangeFromMailIsAnAccountChoice() = runBlocking {
        val phone = phone()
        phone.signIn()
        phone.host.people.activate("Ada")
        phone.host.people.grantChat(MailPackage)
        val mail = mailChats(app, peopleProvider(app))
        mail.hello()
        val changed = (mail.settings(ChatSettingsChange(typing = false)) as ChatResult.Ok).value
        assertFalse(changed.typing)
        assertFalse(phone.host.people.chatGrants.prefs(TestAccount).typing)
        phone.host.people.refreshChat()
        assertFalse(phone.host.people.chat.value.prefs.typing)
        assertEquals(ChatGrantWire.GRANTED, phone.host.people.chat.value.apps.single { it.packageName == MailPackage }.state)
    }

    // ── 8 · Regressioni Fase 4 (B1, B2, B3, A1, A5, A7, M4) ─────────────────────────────────────────────────────────

    @Test
    fun signOutAndSignInRestoresSamePmpCodeAndRubricaFromEncryptedServerCopies() = runBlocking {
        val phone = phone()
        phone.signIn()
        val code = dev.antigravity.fluidengine.account.host.custody.RecoveryCode.generate()
        phone.host.custody.startEncryption(code)
        val people = phone.host.people
        assertTrue(people.activate("Ada"))
        val bruno = friend("Bruno")
        befriend(phone, bruno)
        val originalCode = checkNotNull(people.view.value.code)
        val originalPid = dev.antigravity.fluidengine.people.store.PeopleChatIds(people.peopleClient()!!).pid(bruno.root)
        people.syncCopies()

        // Uscita volontaria: i file locali spariscono.
        phone.host.controller.signOut()
        assertFalse(people.exists)

        // Rientro sullo stesso account e apertura custodia con il codice di recupero:
        // K_com(persona) e K_com(rubrica) ripristinano esattamente lo stesso PMP, rubrica e pid Chat.
        phone.signIn(SecondDevice)
        phone.host.custody.openWithDoor(dev.antigravity.fluidengine.account.host.custody.DoorSecret.recovery(code))
        assertTrue(people.restoreFromServerIfPresent())
        assertTrue(people.exists)
        assertEquals(originalCode, people.view.value.code)
        assertEquals(listOf("Bruno"), people.view.value.contacts.map { it.name })
        val restoredPid = dev.antigravity.fluidengine.people.store.PeopleChatIds(people.peopleClient()!!).pid(bruno.root)
        assertEquals(originalPid, restoredPid)
    }

    /** La copia c'è e qui non si legge, o la rete manca: creare una persona nuova taglierebbe fuori codice e contatti di prima. */
    @Test
    fun aCopyThatCannotBeReadNeverBecomesASecondPerson() = runBlocking {
        val phone = phone()
        phone.signIn()
        val code = dev.antigravity.fluidengine.account.host.custody.RecoveryCode.generate()
        phone.host.custody.startEncryption(code)
        val people = phone.host.people
        assertTrue(people.activate("Ada"))
        val originalCode = checkNotNull(people.view.value.code)
        people.syncCopies()
        phone.host.controller.signOut()
        phone.signIn(SecondDevice)

        assertFalse(people.activate("Ada"))
        assertFalse(people.exists)
        assertEquals(R.string.people_open_data_first, people.view.value.notice)

        phone.host.custody.openWithDoor(dev.antigravity.fluidengine.account.host.custody.DoorSecret.recovery(code))
        phone.account.offline = true
        assertFalse(people.activate("Ada"))
        assertFalse(people.exists)

        phone.account.offline = false
        assertTrue(people.activate("Ada"))
        assertEquals(originalCode, people.view.value.code)
    }

    @Test
    fun staleClientAfterSessionChangeCannotOverwriteFilesOrFetchNewToken() = runBlocking {
        val phone = phone()
        phone.signIn()
        val people = phone.host.people
        assertTrue(people.activate("Ada"))
        val oldClient = checkNotNull(people.peopleClient())
        val bruno = friend("Bruno")
        befriend(phone, bruno)

        // Cambio sessione (uscita + nuovo ingresso): la generazione avanza.
        phone.host.session.signOut()
        phone.signIn(SecondDevice)
        assertTrue(people.activate("Nuova Ada"))
        val newCode = checkNotNull(people.view.value.code)

        // Il vecchio client (come un worker NonCancellable o ritiro sospeso) NON può né scrivere né chiamare rete.
        val oldWrite = runCatching { oldClient.block(bruno.client.identity().mailbox) }
        assertTrue("Il vecchio client deve essere bloccato dalla generazione", oldWrite.isFailure)
        val oldPickup = runCatching { oldClient.pickup() }
        assertTrue("Il vecchio client non deve ottenere il token della nuova sessione", oldPickup.isFailure)
        assertEquals(newCode, people.view.value.code)
        assertTrue(people.view.value.blocked.isEmpty())
    }

    @Test
    fun verifiedTlsSocketRejectsWrongHostnameCertificateBeforeSendingBearer() {
        // Verifica reale di verifiedTlsSocket (B3/ST-08) su certificato TLS emesso per un altro host (zero rete esterna).
        val keystoreFile = File(folder.newFolder(), "wrong-host.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
        val proc = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048",
            "-dname", "CN=wrong-host.example", "-ext", "SAN=dns:wrong-host.example",
            "-storetype", "PKCS12", "-keystore", keystoreFile.absolutePath,
            "-storepass", "changeit", "-keypass", "changeit", "-validity", "2",
        ).redirectErrorStream(true).start()
        assertEquals(0, proc.waitFor())
        val pass = "changeit".toCharArray()
        val ks = java.security.KeyStore.getInstance("PKCS12").apply {
            keystoreFile.inputStream().use { load(it, pass) }
        }
        val kmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, pass)
        }
        val tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(ks)
        }
        val sslContext = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, tmf.trustManagers, null) }
        val serverSocket = sslContext.serverSocketFactory.createServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()) as javax.net.ssl.SSLServerSocket
        var receivedBytes = 0
        val serverThread = Thread {
            runCatching {
                serverSocket.accept().use { s ->
                    (s as javax.net.ssl.SSLSocket).startHandshake()
                    receivedBytes = s.getInputStream().read(ByteArray(256)).coerceAtLeast(0)
                }
            }
        }.apply { start() }
        try {
            val failed = runCatching {
                verifiedTlsSocket(
                    host = "account.pampa-apps.com",
                    port = serverSocket.localPort,
                    tls = true,
                    socketFactory = sslContext.socketFactory,
                    connectHost = "127.0.0.1",
                ).close()
            }
            assertTrue("Un certificato per un altro host deve essere rifiutato da verifiedTlsSocket", failed.isFailure)
            assertEquals("Nessun byte (nemmeno Authorization: Bearer) deve partire", 0, receivedBytes)
        } finally {
            runCatching { serverSocket.close() }
            serverThread.join(2_000)
        }
    }

    @Test
    fun transientStartupRestoreFailureDoesNotWipeLocalPeopleFiles() = runBlocking {
        val phone = phone()
        phone.signIn()
        assertTrue(phone.host.people.activate("Ada"))
        assertTrue(phone.personaFiles.all { it.exists() })

        // Simula errore transitorio all'avvio: i file di sessione esistono ancora, ma il restore torna SignedOut.
        val sessionDir = File(phone.root, "session")
        assertTrue(sessionDir.listFiles()?.isNotEmpty() == true)
        val failingVault = object : dev.antigravity.fluidengine.account.host.custody.CustodyVault {
            override fun seal(keyClass: dev.antigravity.fluidengine.account.host.custody.KeyClass, plaintext: ByteArray, aad: ByteArray): ByteArray =
                throw dev.antigravity.fluidengine.account.host.custody.CustodyLockedException(keyClass)
            override fun open(keyClass: dev.antigravity.fluidengine.account.host.custody.KeyClass, sealed: ByteArray, aad: ByteArray): ByteArray =
                throw dev.antigravity.fluidengine.account.host.custody.CustodyLockedException(keyClass)
            override fun destroy() = Unit
        }
        val restarted = StoreAccountHost.forTesting(
            app, phone.account, failingVault, phone.places, phone.key, phone.root,
            dev.antigravity.fluidengine.account.host.AppPolicy(devBuild = false),
            scope = scope,
            chatGrantsVault = phone.chatGrants,
        )
        assertNull(restarted.signedIn())
        assertTrue("Un errore temporaneo all'avvio non deve cancellare i file della persona", phone.personaFiles.all { it.exists() })
    }

    @Test
    fun readoptingSameAccountAndDeviceRotatesSignInTagAndChatGrantG() = runBlocking {
        val phone = phone()
        phone.signIn(FirstDevice)
        phone.host.people.activate("Ada")
        phone.host.people.grantChat(MailPackage)
        val provider = peopleProvider(app)
        val mail = mailChats(app, provider)
        val firstG = checkNotNull((mail.hello() as ChatResult.Ok).value.grant.g)

        // Nuovo ingresso diretto sulla STESSA coppia (accountId, deviceId) tramite onNewSignIn (chiamato da adopt()).
        phone.host.session.adopt(loginPayload(FirstDevice), "Ada", app.packageName)
        phone.host.people.onNewSignIn(TestAccount, FirstDevice)

        val secondG = checkNotNull((mail.hello() as ChatResult.Ok).value.grant.g)
        assertNotEquals("Un nuovo ingresso sulla stessa coppia account/dispositivo deve cambiare g", firstG, secondG)
    }

    @Test
    fun boundWordsRejectsConfirmationWhenExchangeChanged() = runBlocking {
        val phone = phone()
        phone.signIn()
        val people = phone.host.people
        people.activate("Ada")
        val bruno = friend("Bruno")
        befriend(phone, bruno)
        repeat(3) {
            people.ring()
            bruno.client.pickup()
        }
        val row = people.view.value.contacts.single()
        val shown = checkNotNull(people.boundWords(row.code))
        val stale = shown.copy(myEpoch = shown.myEpoch + 1)

        assertFalse(people.markVerified(row.code, expected = stale))
        assertEquals(com.pampa.store.R.string.people_words_changed_retry, people.view.value.notice)
        assertFalse(people.view.value.contacts.single().verified)

        assertTrue(people.markVerified(row.code, expected = shown))
        assertTrue(people.view.value.contacts.single().verified)
    }

    @Test
    fun f7DeepLinksResolvePidOnlyWithValidChatGrantAndSupportPeopleAdd() = runBlocking {
        val phone = phone()
        phone.signIn()
        val people = phone.host.people
        people.activate("Ada")
        val bruno = friend("Bruno")
        befriend(phone, bruno)
        val pid = dev.antigravity.fluidengine.people.store.PeopleChatIds(people.peopleClient()!!).pid(bruno.root)

        // Senza permesso Chat, pid non si risolve (fallback alla rubrica).
        assertNull(people.resolveContactCodeForPid(pid))

        // Con permesso Chat valido, pid si risolve al contatto accettato; un pid sconosciuto resta null.
        assertTrue(people.grantChat(MailPackage))
        assertEquals(bruno.code, people.resolveContactCodeForPid(pid))
        assertNull(people.resolveContactCodeForPid("pid-sconosciuto"))

        // Verifica parsing e round-trip URI dei 3 percorsi F7 (people, people + pid, people.add).
        val addIntent = android.content.Intent(AccountProtocol.ACTION_OPEN)
            .putExtra(AccountProtocol.EXTRA_SECTION, com.pampa.store.SECTION_PEOPLE_ADD)
        assertEquals(com.pampa.store.StoreDestination.AccountSection.PeopleAdd, com.pampa.store.StoreDeepLinks.openDestination(addIntent))
        val addUri = com.pampa.store.StoreDeepLinks.uri(com.pampa.store.StoreDestination.AccountSection.PeopleAdd)
        assertEquals(com.pampa.store.StoreDestination.AccountSection.PeopleAdd, com.pampa.store.StoreDeepLinks.destination(android.content.Intent(android.content.Intent.ACTION_VIEW, addUri)))

        val pidIntent = android.content.Intent(AccountProtocol.ACTION_OPEN)
            .putExtra(AccountProtocol.EXTRA_SECTION, com.pampa.store.SECTION_PEOPLE)
            .putExtra(com.pampa.store.EXTRA_PID, pid)
        assertEquals(com.pampa.store.StoreDestination.PeopleContact(pid), com.pampa.store.StoreDeepLinks.openDestination(pidIntent))
        val pidUri = com.pampa.store.StoreDeepLinks.uri(com.pampa.store.StoreDestination.PeopleContact(pid))
        assertEquals(com.pampa.store.StoreDestination.PeopleContact(pid), com.pampa.store.StoreDeepLinks.destination(android.content.Intent(android.content.Intent.ACTION_VIEW, pidUri)))
    }
}
