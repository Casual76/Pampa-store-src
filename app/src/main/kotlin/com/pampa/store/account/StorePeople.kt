package com.pampa.store.account

import android.content.Context
import android.os.Build
import android.os.UserManager
import androidx.annotation.StringRes
import androidx.core.app.NotificationManagerCompat
import com.pampa.store.R
import dev.antigravity.fluidengine.account.AccountChatCapabilities
import dev.antigravity.fluidengine.account.AccountChatMethods
import dev.antigravity.fluidengine.account.AccountPeopleMethods
import dev.antigravity.fluidengine.account.chat.ChatWire
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.crypto.PampaSeals.SealKdf
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.foundation.readOrAbsent
import dev.antigravity.fluidengine.people.ContactNotice
import dev.antigravity.fluidengine.people.ContactVia
import dev.antigravity.fluidengine.people.OutboxScheduler
import dev.antigravity.fluidengine.people.PeopleClient
import dev.antigravity.fluidengine.people.PeopleConfig
import dev.antigravity.fluidengine.people.PeopleStateStore
import dev.antigravity.fluidengine.people.PeopleWork
import dev.antigravity.fluidengine.people.PersonLockedException
import dev.antigravity.fluidengine.people.PersonVault
import dev.antigravity.fluidengine.people.PersonaStore
import dev.antigravity.fluidengine.people.WordsView
import dev.antigravity.fluidengine.people.chat.ChatGrantWire
import dev.antigravity.fluidengine.people.chat.ChatPrefs
import dev.antigravity.fluidengine.people.chat.ChatPush
import dev.antigravity.fluidengine.people.chat.ChatSession
import dev.antigravity.fluidengine.people.chat.ChatSignIn
import dev.antigravity.fluidengine.people.chat.PeopleChatArchive
import dev.antigravity.fluidengine.people.chat.PeopleChatGrants
import dev.antigravity.fluidengine.people.chat.PeopleChatHost
import dev.antigravity.fluidengine.people.chat.PeopleChatMethods
import dev.antigravity.fluidengine.people.chat.PeopleChatOptions
import dev.antigravity.fluidengine.people.client.PeopleApi
import dev.antigravity.fluidengine.people.client.PeopleAuth
import dev.antigravity.fluidengine.people.client.PeopleHttp
import dev.antigravity.fluidengine.people.client.PeopleServerException
import dev.antigravity.fluidengine.people.client.PeopleSocket
import dev.antigravity.fluidengine.people.crypto.PeopleDetected
import dev.antigravity.fluidengine.people.crypto.PersonCard
import dev.antigravity.fluidengine.people.crypto.PersonCode
import dev.antigravity.fluidengine.people.crypto.PersonQr
import dev.antigravity.fluidengine.people.groups.GroupArchive
import dev.antigravity.fluidengine.people.groups.PeopleGroups
import dev.antigravity.fluidengine.people.nearby.NearbyLink
import dev.antigravity.fluidengine.people.nearby.NearbyPairing
import dev.antigravity.fluidengine.people.nearby.NearbyRefused
import dev.antigravity.fluidengine.people.nearby.NearbySession
import dev.antigravity.fluidengine.people.store.AppNotifier
import dev.antigravity.fluidengine.people.store.PeopleBell
import dev.antigravity.fluidengine.people.store.PeopleChatIds
import dev.antigravity.fluidengine.people.store.PeopleChatSeals
import dev.antigravity.fluidengine.people.store.PeopleDispatcher
import dev.antigravity.fluidengine.people.store.PeopleProviderMethods
import dev.antigravity.fluidengine.people.store.StoreNotice
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.Socket
import kotlin.concurrent.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Le dipendenze delle persone che le prove sostituiscono. Di serie quelle vere di Android; nello Store di produzione
 * si passano solo il trasporto e l'indirizzo del canale aperto.
 */
internal class StorePeopleDeps(
    val http: PeopleHttp,
    /** Il token delle rotte delle persone. Di serie la sessione dello Store (`AccountSession.storeToken`). */
    val auth: PeopleAuth? = null,
    /** `wss://…/v1/casella/ws`; `null`: niente canale aperto (solo campanello e controllo di ripiego). */
    val socketUrl: String? = null,
    /** Connettore TCP/TLS per `PeopleSocket`; di serie [verifiedTlsSocket] (verifica hostname TLS prima del bearer). */
    val socketConnect: ((host: String, port: Int, tls: Boolean) -> Socket)? = null,
    /**
     * M-26 / M-41 · **I gruppi restano spenti in produzione** (`groups = false`, nessun flag remoto, nessun interruttore;
     * solo le fabbriche di prova possono accenderli). Con R36 (`ST-01`) **i sigilli Chat sono accesi** (`seals = true`)
     * insieme al collegamento vero [PeopleChatMethods.attachSeals] e a `PeopleConfig(chatSeals = true)`.
     */
    val chatOptions: PeopleChatOptions = PeopleChatOptions(groups = false, seals = true),
    val installedAt: ((String) -> Long?)? = null,
    val locked: (() -> Boolean)? = null,
    val notifier: AppNotifier? = null,
    val outbox: OutboxScheduler? = null,
    val sealProfile: (() -> SealKdf)? = null,
    /** Il trasporto locale per «Vicino» (Nearby Connections). Nello Store di oggi non c'è: la pagina lo dice. */
    val nearby: (suspend () -> NearbyLink)? = null,
    val clock: () -> Long = System::currentTimeMillis,
)

/** Una persona della rubrica come la mostra lo Store: niente chiavi, niente caselle. */
internal data class PersonRow(
    val code: String,
    val name: String,
    val accepted: Boolean,
    val verified: Boolean,
    val via: ContactVia,
    val notice: ContactNotice?,
    /** Il seme del colore dell'avatar: il minerale della scheda. */
    val mineral: String,
)

/** Quattro parole vincolate alle epoche e allo scambio mostrati a schermo (M4). */
internal data class BoundWords(
    val view: WordsView,
    val myEpoch: Int,
    val theirEpoch: Int,
    val myNonce: String,
    val theirNonce: String,
)

internal data class RequestRow(val n: Long, val name: String, val code: String, val greeting: String, val at: Long, val mineral: String)

/** Un bloccato: solo un'impronta corta della casella (il nome non resta in rubrica dopo il blocco). */
internal data class BlockedRow(val mailbox: String) {
    val label: String get() = mailbox.take(6).uppercase()
}

/** Quello che vedono le pagine «Persone e rubrica» e «Chat e permessi». */
internal data class PeopleView(
    val signedIn: Boolean = false,
    val active: Boolean = false,
    val locked: Boolean = false,
    val busy: Boolean = false,
    val name: String? = null,
    val code: String? = null,
    val mineral: String? = null,
    val findable: Boolean? = null,
    val published: Boolean = false,
    val contacts: List<PersonRow> = emptyList(),
    val requests: List<RequestRow> = emptyList(),
    val blocked: List<BlockedRow> = emptyList(),
    @param:StringRes val notice: Int? = null,
) {
    val accepted: Int get() = contacts.count { it.accepted }

    override fun toString(): String =
        "PeopleView(signedIn=$signedIn, active=$active, locked=$locked, busy=$busy, contacts=${contacts.size}, requests=${requests.size})"
}

/** Lo stato del sì di un'app alla Chat, per la pagina dello Store. */
internal data class ChatAppGrant(val packageName: String, val name: String, val installed: Boolean, val state: ChatGrantWire?)

/** Lo stato della Chat per la pagina «Chat e permessi». */
internal data class ChatView(
    val apps: List<ChatAppGrant> = emptyList(),
    val prefs: ChatPrefs = ChatPrefs(),
    val queued: Int = 0,
    val groups: Boolean = false,
)

/**
 * **Le persone, la rubrica e la Chat dentro lo Store** (Fase 4: `engine-people`, F8.126 M-20, F8.132 M-26, F8.115 M-41).
 *
 * - **R3 · la persona è pigra**: l'avvio, l'accesso e il ritiro non la creano mai. Nasce solo su tocco esplicito
 *   ([activate]) oppure viene ripristinata automaticamente dalla copia cifrata sul server (`K_com(persona)` /
 *   `K_com(rubrica)`) appena la custodia è aperta.
 * - **Recinzione per generazione (B2)**: ogni cambio sessione, uscita, rientro o «Ricomincia» incrementa [generation].
 *   Cassaforte ([FencedPersonVault]), token ([authFor]), revoca HTTP e snapshot UI sono tutti vincolati alla generazione:
 *   un client precedente (anche in un worker `NonCancellable`) non può mai leggere il token o scrivere sui file della
 *   sessione successiva.
 * - **TLS verificato sul WebSocket (B3 / ST-08)**: [verifiedTlsSocket] verifica il nome host durante l'handshake TLS
 *   prima che `PeopleSocket` invii `Authorization: Bearer`.
 */
internal class StorePeople(
    private val context: Context,
    private val root: File,
    custodyVault: dev.antigravity.fluidengine.account.host.custody.CustodyVault,
    chatGrantsVault: dev.antigravity.fluidengine.account.host.custody.CustodyVault,
    private val policy: AppPolicy,
    private val deps: StorePeopleDeps,
    private val scope: CoroutineScope,
    private val storeVersion: String,
    /** La sessione di adesso (letta a ogni chiamata, mai tenuta). */
    private val sessionState: () -> HostSession,
    /** Il token dello Store per le rotte delle persone. */
    private val storeToken: suspend () -> String,
    /** Il campanello di adesso, per `chat.hello`. */
    private val push: () -> ChatPush,
    /** Sincronizzazione delle copie cifrate `K_com(persona)` e `K_com(rubrica)` (B1). */
    private val peopleSync: StorePeopleSync? = null,
    /** Epoca radice corrente della custodia salvata (`0` senza custodia locale), per verificare il reset persona (A4). */
    private val currentRootEpoch: () -> Int = { 0 },
    /** Notifica di revoca ricevuta su una rotta delle persone o sul WebSocket (`4003`). */
    private val onRevoked: suspend (String?) -> Unit = {},
    /** Verifica esplicita revoca account (es. su chiusura WebSocket `4003`). */
    private val verifySession: suspend () -> Unit = {},
    /** Il nome di questo dispositivo, per gli altri della persona: lo stesso che si vede nell'account. */
    private val deviceName: () -> String = { Build.MODEL.orEmpty().ifBlank { "Android" } },
) {
    val personVault: PersonVault = StorePersonVault(custodyVault)
    private val peopleDir = File(root, "people")
    private val persona = PersonaStore(peopleDir, personVault, deps.clock)
    private val stateFile = File(peopleDir, "persone.bin")
    /** Il file che dice se una persona c'è (`PersonaStore.exists` dell'engine). */
    private val personaFile = File(peopleDir, "persona-lavoro.bin")
    private val ownerFile = File(peopleDir, "owner")
    private val findableFile = File(peopleDir, "findable")
    private val publishedFile = File(peopleDir, "published")
    private val pendingResetFile = File(peopleDir, "pending-reset")
    private val groupsFile = File(File(root, "people-groups"), "gruppi.bin")
    val sealsFile = File(File(root, "people-seals"), "persona-sigilli.bin")

    val chatGrants = PeopleChatGrants(File(File(root, "chat-grants"), "chat-permessi.json"), seal = StoreChatGrantsSeal(chatGrantsVault))
    private val chatArchive = PeopleChatArchive(File(root, "chat-archive"), personVault)
    private val signIns = ChatSignInStore(File(root, "chat-signin"))
    private val notifier: AppNotifier = deps.notifier ?: StoreAppNotifier(context, ::chatReserveMode)
    private val outbox: OutboxScheduler = deps.outbox ?: PeopleWork.scheduler(context)
    private val sealProfile: () -> SealKdf = deps.sealProfile ?: { StoreSealProfile.of(context) }

    val chatHost = StoreChatHost()

    /** M-20 · Il gestore vero della Chat. */
    val chatMethods = PeopleChatMethods(chatHost, chatGrants, chatArchive, deps.chatOptions)

    /**
     * Wrapper sottile che osserva solo le lease `chat.attach` / `chat.detach` per tenere aperto il WebSocket mentre
     * Pampa Mail è a schermo (M2), senza mai alterare risposte, controlli o capacità di [chatMethods].
     */
    val protocolChatMethods: AccountChatMethods = object : AccountChatMethods {
        override val capabilities: Set<String> get() = chatMethods.capabilities

        override suspend fun handle(caller: String, method: String, request: JsonObject?): JsonObject {
            val reply = chatMethods.handle(caller, method, request)
            val ok = (reply["ok"] as? JsonPrimitive)?.booleanOrNull == true
            if (ok) {
                when (method) {
                    ChatWire.ATTACH -> {
                        val leaseSec = (reply["lease"] as? JsonPrimitive)?.longOrNull ?: 60L
                        extendChatLease(leaseSec * 1_000L)
                    }
                    ChatWire.DETACH -> clearChatLease()
                }
            }
            return reply
        }
    }

    /** F10.6 · I metodi delle persone del provider (`people.row`, `share.*`, `devices.send`), sopra il cliente di adesso. */
    val providerMethods = AccountPeopleMethods { caller, method, request ->
        val current = synchronized(lock) { slot }
        // Dentro c'è qualcuno ma la sua persona non è ancora collegata: è un «non adesso», non un «non ce l'ha».
        if (current == null && sessionState() !is HostSession.SignedOut) return@AccountPeopleMethods fail("unavailable")
        val engine = current?.engine?.takeIf { it.persona.exists && generation == current.gen }
            ?: return@AccountPeopleMethods fail("no_people")
        try {
            engine.provider.handle(caller, method, request)
        } catch (e: CancellationException) {
            throw e
        } catch (_: PersonLockedException) {
            fail("locked")
        } catch (_: IOException) {
            fail("offline")
        } catch (_: Exception) {
            fail("unavailable")
        }
    }

    /** Il motore delle persone di un account, vincolato a una sola generazione di sessione. */
    internal class Engine(
        val gen: Long,
        val accountId: String,
        val persona: PersonaStore,
        val client: PeopleClient,
        val state: PeopleStateStore,
        val api: PeopleApi,
        val groupArchive: GroupArchive,
        val groups: PeopleGroups,
        val seals: PeopleChatSeals,
        val dispatcher: PeopleDispatcher,
        val bell: PeopleBell,
        val provider: PeopleProviderMethods,
    )

    /** Chi è dentro adesso, in un pezzo solo (F8.126b + generazione B2). */
    private class Slot(val gen: Long, val accountId: String, val deviceId: String, val who: ChatSignIn, val engine: Engine?)

    private sealed interface OwnerRead {
        data class Present(val accountId: String) : OwnerRead
        data object Missing : OwnerRead
        data object Unreadable : OwnerRead
    }

    private val lock = Any()
    private val transition = Any()
    @Volatile private var generation: Long = 0L
    @Volatile private var slot: Slot? = null

    /** Quanti altri dispositivi ha l'account (`GET /v1/devices`), per `chat.hello` e «I tuoi dispositivi». */
    @Volatile var otherDevices: Int = 0
        private set

    private val _view = MutableStateFlow(PeopleView())
    val view: StateFlow<PeopleView> = _view.asStateFlow()

    private val _chat = MutableStateFlow(ChatView(groups = deps.chatOptions.groups))
    val chat: StateFlow<ChatView> = _chat.asStateFlow()

    private val operation = Mutex()

    /** ID della richiesta M-45 già decisa/in corso per evitare doppio commit dopo rotazione Activity (A2). */
    private val consentLock = Any()
    private val handledConsentIds = LinkedHashSet<String>()

    // ── La sessione ─────────────────────────────────────────────────────────────────────────────────────────────────

    /**
     * Un cambio della sessione dello Store.
     * - [restored]: sessione riletta dal disco all'avvio. Se `state` è `SignedOut` ma i file di sessione esistono ancora
     *   su disco ([sessionFilesPresent]), si tratta di un errore temporaneo di lettura/Keystore (A1): NON si cancella nulla.
     * - [forceNewSignIn]: ingresso esplicito (`adopt()`), rinnova sempre generazione e tag `signIn` anche per la stessa
     *   coppia `(accountId, deviceId)` (A5).
     */
    fun onSession(
        state: HostSession,
        restored: Boolean = false,
        sessionFilesPresent: Boolean = false,
        forceNewSignIn: Boolean = false,
    ) {
        // E-318 · C'è qualcuno, ma adesso non si legge chi: non è un'uscita, e quello che era collegato resta collegato.
        if (state is HostSession.Unreadable) return
        val entered = synchronized(transition) {
            val s = state as? HostSession.SignedIn
            val prev = slot
            if (!forceNewSignIn && s != null && prev != null && prev.accountId == s.accountId && prev.deviceId == s.deviceId) {
                return
            }
            if (prev != null) {
                // A5 · Se si ri-adotta lo STESSO account (`forceNewSignIn`), si ruotano generazione, `signIn` e `g`
                // chiudendo coda e socket, ma SENZA cancellare i file della persona dello stesso account sul disco.
                val sameAccountReSignIn = forceNewSignIn && s != null && prev.accountId == s.accountId
                leave(prev, wipeLocalFiles = !sameAccountReSignIn)
            } else if (s == null) {
                // A1 · Se i file di sessione sono ancora sul disco durante un restore, è un errore temporaneo: mai wipe.
                if (!restored || !sessionFilesPresent) cleanupOrphans()
            }
            if (s == null) {
                refresh()
                return
            }
            val nextGen = ++generation
            val stored = signIns.load()
            val entry = if (!forceNewSignIn && restored && stored != null && stored.accountId == s.accountId && stored.deviceId == s.deviceId) {
                stored
            } else {
                // A5 · Se la scrittura del tag fallisce, non si consegna un tag non persistito.
                signIns.renew(s.accountId, s.deviceId)
            }
            // Isolamento: cancella i file locali solo se il proprietario è di sicuro un altro account, o di sicuro non c'è (E-318).
            // Un proprietario che non si legge non cancella e non collega niente: si ricollega quando si legge ([reconnectLocked]).
            val mine = when (val owner = readOwner()) {
                is OwnerRead.Present -> (owner.accountId == s.accountId).also { if (!it) wipeLocal(null) }
                OwnerRead.Missing -> {
                    if (hasLocalData()) wipeLocal(null)
                    false
                }
                OwnerRead.Unreadable -> false
            }
            val engine = if (mine && persona.exists) runCatching { buildEngine(nextGen, s.accountId, s.deviceId) }.getOrNull() else null
            synchronized(lock) { slot = Slot(nextGen, s.accountId, s.deviceId, ChatSignIn(s.accountId, entry.tag), engine) }
            engine
        }
        refreshAsync()
        if (entered != null) scope.launch { dispatchPending() }
        updateSocketState()
    }

    /** Ingresso esplicito (`adopt()`): forza una nuova generazione e un nuovo tag `signIn` anche sullo stesso dispositivo. */
    fun onNewSignIn(accountId: String, deviceId: String) {
        val current = sessionState() as? HostSession.SignedIn ?: return
        if (current.accountId != accountId || current.deviceId != deviceId) return
        onSession(current, restored = false, sessionFilesPresent = true, forceNewSignIn = true)
    }

    /** Uscita, revoca da remoto o cambio di account: avanza generazione, invalida client vecchi e pulisce i file locali. */
    private fun leave(prev: Slot, wipeLocalFiles: Boolean = true) {
        synchronized(lock) {
            generation++
            if (slot === prev) slot = null
        }
        clearChatLease()
        closeSocket()
        // ST-09 · Stacca callback e motori dal client uscito prima di invalidare la sessione Chat.
        prev.engine?.client?.let { runCatching { chatMethods.detach(it) } }
        // M-20 · Dentro la serratura del permesso: via la coda di Mail e `g`; il sì e le scelte della Chat restano.
        runCatching { chatMethods.signedOut(prev.accountId) }
        signIns.clear()
        if (wipeLocalFiles) wipeLocal(prev.engine)
        otherDevices = 0
    }

    /** Lo Store riparte senza nessuno dentro (confermato: nessun file di sessione): chiude eventuali avanzi. */
    private fun cleanupOrphans() {
        synchronized(lock) { generation++ }
        signIns.load()?.let { stale -> runCatching { chatMethods.signedOut(stale.accountId) } }
        signIns.clear()
        if (hasLocalData()) wipeLocal(null)
    }

    private fun hasLocalData(): Boolean =
        persona.exists || stateFile.exists() || groupsFile.exists() || sealsFile.exists() || ownerFile.exists()

    /** Via la persona, lo stato, i gruppi e i sigilli locali (il server tiene le copie cifrate sotto `K_com`). */
    private fun wipeLocal(engine: Engine?) {
        runCatching { engine?.seals?.wipe() }
        runCatching { engine?.groupArchive?.wipe() ?: GroupArchive(groupsFile, personVault).wipe() }
        runCatching { engine?.state?.wipe() ?: PeopleStateStore(stateFile, personVault).wipe() }
        runCatching { persona.wipe() }
        wipeSeals()
        peopleSync?.clearVersions()
        for (f in listOf(ownerFile, findableFile, publishedFile, pendingResetFile)) runCatching { f.delete() }
    }

    /** Un disco che non risponde non è la rete che manca: chi tocca deve leggere «riprova», non «controlla la connessione». */
    private fun notReadable(e: Exception): Exception = if (e is IOException) StoreAccountInput(R.string.hub_operation_failed) else e

    private fun wipeSeals() {
        val dir = sealsFile.parentFile ?: return
        dir.listFiles { f -> f.name.startsWith(sealsFile.name) }.orEmpty().forEach { f ->
            runCatching { f.writeBytes(ByteArray(f.length().toInt())) }
            f.delete()
        }
    }

    /** Un file vuoto è una scrittura rimasta a metà, non un proprietario che manca. */
    private fun readOwner(): OwnerRead = try {
        when (val text = readOrAbsent(ownerFile)?.decodeToString()?.trim()) {
            null -> OwnerRead.Missing
            "" -> OwnerRead.Unreadable
            else -> OwnerRead.Present(text)
        }
    } catch (_: Exception) {
        OwnerRead.Unreadable
    }

    /**
     * Ricollega la persona già sul telefono, se all'avvio non si era potuto. `null` se di sicuro non ce n'è una da tenere; con un
     * dubbio è un'eccezione: «non lo so» non deve mai far nascere una persona nuova sopra quella di prima (E-318).
     */
    private fun reconnectLocked(s: Slot): Engine? {
        if (!personaFile.presentOrThrow()) return null
        when (val owner = readOwner()) {
            OwnerRead.Missing -> return null
            is OwnerRead.Present -> if (owner.accountId != s.accountId) throw StoreAccountInput(R.string.hub_operation_failed)
            OwnerRead.Unreadable -> throw StoreAccountInput(R.string.hub_operation_failed)
        }
        val built = buildEngine(s.gen, s.accountId, s.deviceId)
        synchronized(lock) {
            if (slot === s && generation == s.gen) slot = Slot(s.gen, s.accountId, s.deviceId, s.who, built)
        }
        return built
    }

    private fun writeOwner(accountId: String) {
        peopleDir.mkdirs()
        val tmp = File(peopleDir, "owner.tmp")
        // Prima sul disco, poi col suo nome: se il telefono si spegne qui in mezzo non resta un proprietario vuoto.
        FileOutputStream(tmp).use {
            it.write(accountId.encodeToByteArray())
            it.fd.sync()
        }
        if (!tmp.renameTo(ownerFile)) {
            ownerFile.writeText(accountId)
            tmp.delete()
        }
    }

    private fun buildEngine(gen: Long, accountId: String, deviceId: String): Engine {
        val fencedVault = FencedPersonVault(personVault, gen) { generation }
        val enginePersona = PersonaStore(peopleDir, fencedVault, deps.clock)
        val state = PeopleStateStore(stateFile, fencedVault)
        val fencedHttp = watchingPeopleRevocation(deps.http, gen, accountId, deviceId)
        val api = PeopleApi(fencedHttp, authFor(gen, accountId, deviceId))
        val client = PeopleClient(
            enginePersona,
            state,
            api,
            PeopleConfig(storeVersion = storeVersion, chatSeals = deps.chatOptions.seals),
            deps.clock,
            outbox,
        )
        // F8.126b · Il gestore si collega subito, prima di ogni svuotamento: anche nel processo di WorkManager.
        chatMethods.attach(client)
        val archive = GroupArchive(groupsFile, fencedVault)
        val groups = PeopleGroups(client, archive, deps.clock)
        // M3 / ST-09 · Collega `PeopleGroups` a `PeopleChatMethods` solo con i gruppi accesi.
        if (deps.chatOptions.groups) {
            chatMethods.attachGroups(client, groups)
        }
        // M-41 / ST-01 (R36) · Sigilli crittografici Chat: file cifrato, profilo RAM e collegamento diretto a PeopleChatMethods.
        val seals = PeopleChatSeals(client, sealsFile, fencedVault, profile = sealProfile, clock = deps.clock)
        if (deps.chatOptions.seals) {
            chatMethods.attachSeals(client, seals)
        }
        val dispatcher = PeopleDispatcher(client, notifier, deps.clock, chatMethods.sink(client), ::genericNotice)
        val provider = PeopleProviderMethods(
            client,
            hasOtherDevices = { otherDevices > 0 },
            deviceName = deviceName,
            groups = groups.takeIf { deps.chatOptions.groups },
        )
        return Engine(gen, accountId, enginePersona, client, state, api, archive, groups, seals, dispatcher, PeopleBell(client, dispatcher), provider)
    }

    private fun authFor(gen: Long, accountId: String, deviceId: String): PeopleAuth = PeopleAuth {
        checkSessionGeneration(gen, accountId, deviceId)
        val token = deps.auth?.token() ?: try {
            storeToken()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("accesso non disponibile", e)
        }
        checkSessionGeneration(gen, accountId, deviceId)
        token
    }

    private fun checkSessionGeneration(gen: Long, accountId: String, deviceId: String) {
        if (generation != gen) throw IOException("sessione cambiata")
        val live = sessionState() as? HostSession.SignedIn
        if (live != null && (live.accountId != accountId || live.deviceId != deviceId)) {
            throw IOException("sessione cambiata")
        }
    }

    private fun watchingPeopleRevocation(http: PeopleHttp, gen: Long, accountId: String, deviceId: String): PeopleHttp =
        PeopleHttp { request ->
            checkSessionGeneration(gen, accountId, deviceId)
            val response = http.execute(request)
            if (response.status == 401 && generation == gen) {
                val parsed = response.json
                if (parsed?.text("error") == "session_revoked") {
                    val live = sessionState() as? HostSession.SignedIn
                    if (live?.accountId == accountId && live.deviceId == deviceId) {
                        onRevoked(parsed.text("reason"))
                    }
                }
            }
            response
        }

    /** La notifica di riserva della Chat: generica, nella lingua del telefono, mai chi scrive né il testo. */
    private fun genericNotice(): StoreNotice = StoreNotice(
        context.getString(R.string.people_chat_generic_title),
        context.getString(R.string.people_chat_generic_text),
        app = StoreAppNotifier.MAIL,
    )

    private fun chatReserveMode(): ChatReserveMode {
        val who = synchronized(lock) { slot?.who } ?: return ChatReserveMode.NORMAL
        val prefs = runCatching { chatGrants.prefs(who.accountId) }.getOrNull()
        if (prefs?.mailAlerts == false) return ChatReserveMode.SUPPRESS
        val hasValidGrant = runCatching {
            chatGrants.granted(who.accountId).any { (pkg, install) -> chatHost.installedAt(pkg) == install }
        }.getOrDefault(false)
        return if (hasValidGrant) ChatReserveMode.SILENT else ChatReserveMode.NORMAL
    }

    // ── B1 · Copie cifrate sul server (`K_com(persona)` e `K_com(rubrica)`) ─────────────────────────────────────────

    /**
     * Ripristina la persona e la rubrica dalle copie cifrate sul server (`K_com(persona)` / `K_com(rubrica)`) appena la
     * custodia è aperta, PRIMA di offrire una nuova creazione (B1). Se sul server non esiste nessuna copia, non crea nulla
     * (R3 rispettato al 100%).
     */
    suspend fun restoreFromServerIfPresent(): Boolean = restoreFromServer(creating = false)

    /** [creating]: si sta per creare una persona, quindi un controllo non riuscito ferma tutto invece di passare per «non c'è». */
    private suspend fun restoreFromServer(creating: Boolean): Boolean {
        val sync = peopleSync ?: return false
        val current = synchronized(lock) { slot } ?: return false
        val here = try {
            withContext(Dispatchers.IO) {
                if (current.engine != null) current.engine.takeIf { personaFile.presentOrThrow() }
                else synchronized(transition) { slot?.takeIf { it === current }?.let(::reconnectLocked) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (creating) throw notReadable(e)
            return false
        }
        if (here != null) {
            runCatching { sync.pullRubrica(current.accountId, here.client) }
            withContext(Dispatchers.IO) { refresh() }
            updateSocketState()
            return true
        }
        val gen = current.gen
        val fencedVault = FencedPersonVault(personVault, gen) { generation }
        val restorePersona = PersonaStore(peopleDir, fencedVault, deps.clock)
        val restored = try {
            if (creating) when (sync.findPersona(current.accountId, restorePersona)) {
                StorePeopleSync.PersonaCopy.Restored -> true
                StorePeopleSync.PersonaCopy.None -> false
                StorePeopleSync.PersonaCopy.Locked -> throw StoreAccountInput(R.string.people_open_data_first)
            } else sync.pullPersona(current.accountId, restorePersona)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (creating) throw e
            return false
        }
        if (!restored) return false
        val engine = withContext(Dispatchers.IO) {
            synchronized(transition) {
                val live = slot
                if (live == null || live.gen != gen || generation != gen) return@synchronized null
                writeOwner(live.accountId)
                val built = buildEngine(live.gen, live.accountId, live.deviceId)
                synchronized(lock) {
                    if (slot === live && generation == gen) {
                        slot = Slot(live.gen, live.accountId, live.deviceId, live.who, built)
                    }
                }
                built
            }
        } ?: if (creating) throw StoreAccountInput(R.string.hub_operation_failed) else return false
        runCatching { sync.pullRubrica(current.accountId, engine.client) }
        runCatching { publishIfNeeded() }
        runCatching { dispatchPending() }
        withContext(Dispatchers.IO) { refresh() }
        updateSocketState()
        return true
    }

    /** Salva le copie cifrate della persona e della rubrica sul server (`K_com`). */
    suspend fun syncCopies() {
        val sync = peopleSync ?: return
        val current = synchronized(lock) { slot } ?: return
        val engine = current.engine ?: return
        if (!engine.persona.exists || generation != current.gen) return
        // Token e chiavi si leggono al momento: se intanto è entrato un altro, la copia finirebbe nel suo account.
        val live = { checkSessionGeneration(current.gen, current.accountId, current.deviceId) }
        runCatching { sync.pushPersona(current.accountId, engine.persona, live) }
        runCatching { sync.pushRubrica(current.accountId, engine.client, live) }
    }

    private fun syncCopiesLater() {
        scope.launch { runCatching { syncCopies() } }
    }

    // ── Per l'Application (PeopleWorkHost, PampaPushHost) e per lo Store ────────────────────────────────────────────

    /** Il cliente delle persone dell'account di adesso, già collegato al gestore della Chat; `null` senza persona. */
    fun peopleClient(): PeopleClient? = synchronized(lock) {
        val current = slot ?: return null
        current.engine?.takeIf { generation == current.gen }?.client
    }

    /** Il motore dei gruppi, solo se lo Store ha i gruppi accesi (mai in produzione, M-26). */
    fun peopleGroups(): PeopleGroups? = if (deps.chatOptions.groups) {
        synchronized(lock) {
            val current = slot ?: return null
            current.engine?.takeIf { generation == current.gen }?.groups
        }
    } else null

    /** I sigilli della persona di adesso (M-41, pronti per `attachSeals`). */
    fun seals(): PeopleChatSeals? = synchronized(lock) { slot?.engine?.seals }

    val exists: Boolean get() = persona.exists

    /** La persona c'è ed è collegata. Può esserci senza esserlo: all'avvio non si leggeva, o non si leggeva di chi fosse (E-318). */
    val connected: Boolean get() = persona.exists && peopleClient() != null

    /** Coppia `(generazione, accountId)` corrente per vincolare il consenso M-45 alla sessione esatta (A2). */
    fun currentConsentSession(): Pair<Long, String>? = synchronized(lock) {
        val s = slot ?: return null
        if (generation != s.gen) return null
        s.gen to s.accountId
    }

    /** Il campanello delle persone (`k = posta`, o il canale aperto, o il controllo di ripiego). */
    suspend fun ring(data: Map<String, String> = mapOf("k" to "posta")): Set<String> {
        val current = synchronized(lock) { slot } ?: return emptySet()
        val engine = current.engine ?: return emptySet()
        if (generation != current.gen) return emptySet()
        val before = runCatching { engine.client.snapshot() }.getOrNull()
        val apps = engine.bell.ring(data)
        if (generation != current.gen) return emptySet()
        if (deps.chatOptions.seals) pumpSeals(engine)
        if (deps.chatOptions.groups) syncGroups(engine)
        val after = runCatching { engine.client.snapshot() }.getOrNull()
        if (before != null && after != null && (before.contacts.keys != after.contacts.keys || before.blocked != after.blocked)) {
            syncCopiesLater()
        }
        refresh()
        return apps
    }

    /** F8.126b · Smista ciò che era rimasto (sblocco, avvio, accesso), anche col server vuoto. */
    suspend fun dispatchPending() {
        val current = synchronized(lock) { slot } ?: return
        val engine = current.engine ?: return
        if (generation != current.gen) return
        try {
            engine.dispatcher.dispatchPending()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Telefono bloccato o archivio che non si apre: il prossimo giro riprova.
        }
    }

    private suspend fun syncGroups(engine: Engine) {
        if (generation != engine.gen) return
        try {
            engine.groups.sync()
            if (generation == engine.gen) chatMethods.groupsChanged(engine.client)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun pumpSeals(engine: Engine) {
        if (!deps.chatOptions.seals || generation != engine.gen || !engine.persona.exists) return
        try {
            engine.seals.pump()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Lo Store torna in primo piano (o va in sottofondo): smistamento, ripristino copie, scheda, canale aperto. */
    fun foreground(on: Boolean) {
        synchronized(socketLock) { foregrounded = on }
        if (!on) {
            updateSocketState()
            return
        }
        scope.launch {
            completePendingPersonaResetIfNeeded()
            if (!connected) runCatching { restoreFromServerIfPresent() }
            dispatchPending()
            synchronized(lock) { slot?.engine }?.let { pumpSeals(it) }
            publishIfNeeded()
            refresh()
        }
        updateSocketState()
    }

    /** Il numero dei miei altri dispositivi, dalla risposta di `GET /v1/devices`. */
    fun updateDevices(devices: JsonObject) {
        otherDevices = devices.rows("devices").count { !it.flag("current") }
    }

    // ── Il canale aperto (in primo piano o durante la lease `chat.attach` di Mail) ──────────────────────────────────

    @Volatile private var foregrounded = false
    @Volatile private var chatLeaseUntil = 0L
    @Volatile private var socketLive = false
    private val socketLock = Any()
    private var socketGen: Long = 0L
    private var socket: PeopleSocket? = null
    private var socketJob: Job? = null
    private var leaseJob: Job? = null

    private fun socketWanted(): Boolean = foregrounded || deps.clock() < chatLeaseUntil

    private fun extendChatLease(durationMillis: Long) {
        val clamped = durationMillis.coerceIn(1_000L, 120_000L)
        synchronized(socketLock) {
            chatLeaseUntil = maxOf(chatLeaseUntil, deps.clock() + clamped)
            leaseJob?.cancel()
            leaseJob = scope.launch {
                val wait = (chatLeaseUntil - deps.clock()).coerceAtLeast(0L)
                delay(wait + 250L)
                updateSocketState()
            }
        }
        updateSocketState()
    }

    private fun clearChatLease() {
        synchronized(socketLock) {
            chatLeaseUntil = 0L
            leaseJob?.cancel()
            leaseJob = null
        }
        updateSocketState()
    }

    private fun updateSocketState() {
        if (socketWanted()) openSocket() else closeSocket()
    }

    private fun openSocket() {
        val url = deps.socketUrl ?: return
        val current = synchronized(lock) { slot } ?: return
        val engine = current.engine ?: return
        synchronized(socketLock) {
            if (!socketWanted()) return
            if (socketJob?.isActive == true && current.gen == generation) return
            socketJob?.cancel()
            socket?.close()
            val mySocketGen = ++socketGen
            val baseConnect: (String, Int, Boolean) -> Socket = deps.socketConnect ?: { host, port, tls -> verifiedTlsSocket(host, port, tls) }
            val observingConnect: (String, Int, Boolean) -> Socket = { host, port, tls ->
                val s = baseConnect(host, port, tls)
                synchronized(socketLock) {
                    if (socketGen == mySocketGen) socketLive = true
                }
                s
            }
            val channel = PeopleSocket(
                url = url,
                auth = authFor(current.gen, current.accountId, current.deviceId),
                storeVersion = storeVersion,
                connect = observingConnect,
            )
            socket = channel
            socketJob = scope.launch {
                var pause = SOCKET_RETRY_MS
                while (isActive && socketWanted() && generation == current.gen && slot?.engine === engine) {
                    var revoked = false
                    try {
                        val closed = channel.run { _ -> runCatching { ring() } }
                        if (closed.code == SOCKET_REVOKED_CODE) {
                            revoked = true
                            runCatching { verifySession() }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Senza rete, TLS non valido o token scaduto: si riprova con backoff esponenziale.
                    } finally {
                        synchronized(socketLock) {
                            if (socketGen == mySocketGen) socketLive = false
                        }
                    }
                    if (revoked || generation != current.gen) break
                    delay(pause)
                    pause = (pause * 2).coerceAtMost(SOCKET_RETRY_MAX_MS)
                }
            }
        }
    }

    private fun closeSocket() {
        synchronized(socketLock) {
            socketGen++
            socketJob?.cancel()
            socketJob = null
            socket?.close()
            socket = null
            socketLive = false
        }
    }

    // ── R3 · «Attiva Persone» e le azioni della pagina ──────────────────────────────────────────────────────────────

    /**
     * L'unico punto in cui nasce la persona (R3): il tocco su «Attiva Persone». Prima verifica se esiste già una copia
     * cifrata sul server (`K_com(persona)`) da ripristinare per non perdere codice PMP e rubrica (B1); solo se non esiste
     * crea una nuova radice, collega il gestore Chat, pubblica la scheda e carica la copia sul server.
     *
     * Se il controllo non riesce (rete, dati cifrati chiusi) non crea niente: una seconda persona taglierebbe fuori il codice
     * PMP e i contatti di prima. [mayHaveCopy] è falso solo quando il server ha detto che la cifratura non è mai partita:
     * senza, una copia non può esistere.
     */
    suspend fun activate(displayName: String, mayHaveCopy: Boolean = true): Boolean {
        if (!operation.tryLock()) return false
        busy(true)
        return try {
            if (!mayHaveCopy || !restoreFromServer(creating = true)) {
                activateLocked(displayName)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice(e)
            false
        } finally {
            operation.unlock()
            busy(false)
            withContext(Dispatchers.IO) { refresh() }
        }
    }

    /** Il lavoro di [activate]: fuori da [perform], perché la persona non c'è ancora. */
    private suspend fun activateLocked(displayName: String): Engine {
        val engine = withContext(Dispatchers.IO) {
            synchronized(transition) {
                val s = slot ?: throw StoreAccountInput(R.string.hub_signin_required)
                val here = try {
                    // Dalla 4.0.1 una persona che adesso non si legge resta collegata: non per questo è attiva.
                    s.engine?.also { personaFile.presentOrThrow() } ?: reconnectLocked(s)
                } catch (e: IOException) {
                    throw notReadable(e)
                }
                if (here != null) return@synchronized here
                // Nessun avanzo di una persona di prima: la nuova parte da zero.
                wipeLocal(null)
                val fencedVault = FencedPersonVault(personVault, s.gen) { generation }
                val freshPersona = PersonaStore(peopleDir, fencedVault, deps.clock)
                freshPersona.create(displayName.trim().ifBlank { "Pampa" }.take(NAME_MAX))
                writeOwner(s.accountId)
                val built = buildEngine(s.gen, s.accountId, s.deviceId)
                synchronized(lock) {
                    if (slot === s && generation == s.gen) {
                        slot = Slot(s.gen, s.accountId, s.deviceId, s.who, built)
                    }
                }
                built
            }
        }
        runCatching { publish(engine) }
        runCatching { syncCopies() }
        updateSocketState()
        return engine
    }

    private suspend fun publish(engine: Engine) {
        val reply = engine.client.publish()
        (reply["findable"] as? JsonPrimitive)?.booleanOrNull?.let(::writeFindable)
        runCatching { publishedFile.writeText("1") }
    }

    private suspend fun publishIfNeeded() {
        val current = synchronized(lock) { slot } ?: return
        val engine = current.engine ?: return
        if (publishedFile.exists() || generation != current.gen) return
        try {
            publish(engine)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun writeFindable(on: Boolean) = runCatching {
        peopleDir.mkdirs()
        findableFile.writeText(if (on) "1" else "0")
    }

    private fun readFindable(): Boolean? = runCatching { findableFile.takeIf(File::exists)?.readText()?.trim() }.getOrNull()?.let { it == "1" }

    suspend fun setFindable(on: Boolean) = perform { e ->
        e.api.setFindable(on)
        writeFindable(on)
    }

    /** Cerca un codice `PMP-…`: la scheda si controlla sul telefono (critica S5). */
    suspend fun lookup(input: String): PersonCard? {
        val code = PersonCode.normalize(input) ?: return null.also { setNotice(R.string.people_invalid_code) }
        return perform { e -> e.client.lookup(code) }
    }

    suspend fun request(card: PersonCard, greeting: String) = perform { e ->
        e.client.request(card, greeting.trim()).also { syncCopiesLater() }
    }

    /** Il QR di un'altra persona (o il testo incollato): verificato per tutti e due. */
    suspend fun requestFromQr(text: String): Boolean {
        val qr = PersonQr.decode(text) ?: return false.also { setNotice(R.string.people_qr_invalid) }
        return perform { e -> e.client.requestFromQr(qr).also { syncCopiesLater() } } != null
    }

    /** Il mio QR, da mostrare (24 ore, un uso). Il testo porta un segreto: la pagina lo tiene sotto `FLAG_SECURE`. */
    suspend fun newQr(): String? = perform { e -> e.client.newQr().encode() }

    suspend fun accept(n: Long) = perform { e ->
        e.client.snapshot().requests[n]?.let { e.client.accept(it).also { syncCopiesLater() } }
    }

    suspend fun ignore(n: Long) = perform { e -> e.client.snapshot().requests[n]?.let { e.client.ignore(it) } }

    suspend fun blockRequest(n: Long) = perform { e ->
        e.client.snapshot().requests[n]?.let { e.client.block(it.card.mailbox).also { syncCopiesLater() } }
    }

    suspend fun blockContact(code: String) = perform { e ->
        e.client.contact(code)?.let { e.client.block(it.card.mailbox).also { syncCopiesLater() } }
    }

    suspend fun unblock(mailbox: String) = perform { e ->
        e.client.unblock(mailbox).also { syncCopiesLater() }
    }

    suspend fun remove(code: String) = perform { e ->
        e.client.remove(code).also { syncCopiesLater() }
    }

    /**
     * Conferma le quattro parole vincolandole allo scambio esatto mostrato all'utente (M4): se le chiavi o i nonce
     * sono cambiati nel frattempo, rifiuta la conferma e aggiorna le parole.
     */
    suspend fun markVerified(code: String, expected: BoundWords? = null): Boolean = perform { e ->
        if (expected != null) {
            val current = e.client.snapshot().contacts[code]?.words?.takeIf { it.ready }
            val currentMy = current?.myNonce?.let(PampaBase64::encode)
            val currentTheir = current?.theirNonce?.let(PampaBase64::encode)
            if (current == null ||
                current.myEpoch != expected.myEpoch ||
                current.theirEpoch != expected.theirEpoch ||
                currentMy != expected.myNonce ||
                currentTheir != expected.theirNonce
            ) {
                throw StoreAccountInput(R.string.people_words_changed_retry)
            }
        }
        e.client.markWordsVerified(code)
        syncCopiesLater()
        true
    } == true

    suspend fun dismissNotice(code: String) = perform { e -> e.client.dismissNotice(code) }

    /** «Rinnova le chiavi di lavoro»: la radice resta, codice e casella pure; le quattro parole cambiano. */
    suspend fun rotateWork() = perform { e ->
        e.client.rotateWork()
        syncCopiesLater()
    }

    /** Le quattro parole con [code] vincolate a epoche e nonce mostrati (`null` se lo scambio non è finito). */
    suspend fun boundWords(code: String): BoundWords? = withContext(Dispatchers.IO) {
        val client = synchronized(lock) { slot?.engine?.client } ?: return@withContext null
        runCatching {
            val contact = client.snapshot().contacts[code] ?: return@runCatching null
            val exchange = contact.words?.takeIf { it.ready } ?: return@runCatching null
            val view = client.words(code) ?: return@runCatching null
            val theirNonce = exchange.theirNonce ?: return@runCatching null
            BoundWords(
                view = view,
                myEpoch = exchange.myEpoch,
                theirEpoch = exchange.theirEpoch,
                myNonce = PampaBase64.encode(exchange.myNonce),
                theirNonce = PampaBase64.encode(theirNonce),
            )
        }.getOrNull()
    }

    /** Le quattro parole con [code] (`null`: lo scambio con l'impegno non è finito). */
    suspend fun words(code: String): WordsView? = boundWords(code)?.view

    fun contact(code: String): PersonRow? = _view.value.contacts.firstOrNull { it.code == code }

    /**
     * F7 · Risolve un `pid` passato da Pampa Mail (`section = people` + extra `pid`) nel codice contatto locale.
     * Risponde solo se l'utente è dentro, la persona è attiva, esiste un permesso Chat valido su questo telefono
     * e `pid` corrisponde a un contatto accettato dell'account corrente; in ogni altro caso `null` (apre rubrica).
     */
    suspend fun resolveContactCodeForPid(pid: String): String? = withContext(Dispatchers.IO) {
        if (pid.isBlank()) return@withContext null
        val current = synchronized(lock) { slot } ?: return@withContext null
        val engine = current.engine ?: return@withContext null
        if (!engine.persona.exists || generation != current.gen) return@withContext null
        val hasGrant = runCatching {
            chatGrants.granted(current.accountId).any { (pkg, install) -> chatHost.installedAt(pkg) == install }
        }.getOrDefault(false)
        if (!hasGrant) return@withContext null
        runCatching {
            val ids = PeopleChatIds(engine.client)
            engine.client.snapshot().contacts.values
                .firstOrNull { it.accepted && ids.pid(it.card.root) == pid }
                ?.code
        }.getOrNull()
    }

    /** «Vicino»: c'è il trasporto locale? Nello Store di oggi no, e la pagina lo dice. */
    val nearbyAvailable: Boolean get() = deps.nearby != null

    suspend fun nearbyStart(): NearbySession? {
        val connect = deps.nearby ?: return null.also { setNotice(R.string.people_nearby_unavailable) }
        return perform { e -> NearbyPairing(e.client).handshake(connect()) }
    }

    suspend fun nearbyConfirm(session: NearbySession) = perform { _ ->
        session.confirm().also { syncCopiesLater() }
    }

    suspend fun nearbyCancel(session: NearbySession) {
        runCatching { session.cancel() }
    }

    private suspend fun <T> perform(block: suspend (Engine) -> T): T? {
        if (!operation.tryLock()) return null
        busy(true)
        return try {
            withContext(Dispatchers.IO) {
                val current = synchronized(lock) { slot }
                val engine = current?.engine?.takeIf { generation == current.gen }
                    ?: throw StoreAccountInput(R.string.people_not_active)
                block(engine)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice(e)
            null
        } finally {
            operation.unlock()
            busy(false)
            withContext(Dispatchers.IO) { refresh() }
        }
    }

    private fun busy(on: Boolean) = _view.update { it.copy(busy = on, notice = if (on) null else it.notice) }

    private fun setNotice(@StringRes res: Int?) = _view.update { it.copy(notice = res) }

    fun clearNotice() = setNotice(null)

    private fun notice(e: Exception) = setNotice(
        when (e) {
            is StoreAccountInput -> e.label
            is PersonLockedException -> R.string.people_locked
            is PeopleDetected -> R.string.people_detected
            is NearbyRefused -> R.string.people_nearby_refused
            is PeopleServerException -> when {
                e.code == "not_found" || e.status == 404 -> R.string.people_code_not_found
                e.code == "rate_limited" || e.status == 429 -> R.string.hub_try_later
                e.status >= 500 -> R.string.hub_offline
                else -> R.string.hub_operation_failed
            }
            is IOException -> R.string.hub_offline
            is IllegalArgumentException -> R.string.people_invalid_input
            else -> R.string.hub_operation_failed
        },
    )

    // ── «Ricomincia» e l'eliminazione dell'account ──────────────────────────────────────────────────────────────────

    /**
     * M-26 § 3.8 punto 10 · Prima di «Ricomincia» e di `DELETE /v1/account`: lo Store esce da ogni gruppo.
     * Restituisce quanti gruppi restano da chiudere (`0` se completato, `> 0` se restano uscite pendenti, `-1` su errore).
     */
    suspend fun leaveGroupsBeforeExit(): Int {
        val current = synchronized(lock) { slot } ?: return 0
        val engine = current.engine ?: return 0
        if (generation != current.gen) return 0
        return try {
            when {
                deps.chatOptions.groups -> chatMethods.leaveAllGroups(engine.client)
                engine.groups.groups().isEmpty() -> 0
                else -> engine.groups.leaveAll()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (deps.chatOptions.groups || engine.groups.groups().isNotEmpty()) -1 else 0
        }
    }

    /**
     * Segna su disco PRIMA di `CustodyService.reset` che un «Ricomincia» sta avanzando oltre [epochBeforeReset] (A4).
     * Il completamento scatta solo quando `currentRootEpoch()` supera [epochBeforeReset], eliminando sia la finestra
     * di crash dopo `keyring.saveCustody` sia il falso wipe se il reset non è mai andato a buon fine.
     */
    fun markPendingPersonaReset(accountId: String, epochBeforeReset: Int, fallbackName: String) {
        runCatching {
            peopleDir.mkdirs()
            // Se esiste già un segno per lo stesso account (es. ripresa dopo risposta persa quando il server è già
            // sull'epoca nuova), conserviamo l'epoca di partenza più bassa per non saltare il reset persona.
            val existing = readOrAbsent(pendingResetFile)?.decodeToString()?.split('|', limit = 3)
            val keptEpoch = if (existing != null && existing.size == 3 && existing[0] == accountId) {
                existing[1].toIntOrNull()?.let { minOf(it, epochBeforeReset) } ?: epochBeforeReset
            } else {
                epochBeforeReset
            }
            val safeName = fallbackName.replace('\n', ' ').take(NAME_MAX)
            pendingResetFile.writeText("$accountId|$keptEpoch|$safeName")
        }
    }

    /** Riprende un reset persona interrotto dopo che la custodia salvata ha superato l'epoca registrata (A4). */
    suspend fun completePendingPersonaResetIfNeeded() {
        val current = synchronized(lock) { slot } ?: return
        val raw = runCatching { readOrAbsent(pendingResetFile)?.decodeToString() }.getOrNull() ?: return
        val parts = raw.split('|', limit = 3)
        if (parts.isEmpty() || parts[0] != current.accountId) return
        val (epochBefore, name) = if (parts.size == 3 && parts[1].toIntOrNull() != null) {
            parts[1].toInt() to parts[2].ifBlank { "Pampa" }
        } else {
            // Compatibilità con il formato precedente `accountId|name`.
            0 to raw.substringAfter('|', "").ifBlank { "Pampa" }
        }
        if (currentRootEpoch() <= epochBefore) return
        personaAfterReset(name, expectedGen = current.gen)
    }

    /**
     * «Ricomincia» (§ 1.4): la chiave dei dati è nuova, la persona di prima non si riprende più dalla copia. Si toglie,
     * avanza generazione, e se era attiva se ne fa una nuova con lo stesso nome (una casella nuova); poi
     * `personaChanged()`, quando `PeopleChatHost.people` dà già il cliente nuovo.
     */
    suspend fun personaAfterReset(fallbackName: String, expectedGen: Long? = null) {
        val engine = withContext(Dispatchers.IO) {
            synchronized(transition) {
                val s = slot ?: return@synchronized null
                if (expectedGen != null && s.gen != expectedGen) return@synchronized null
                val wasActive = persona.exists
                val name = runCatching { (s.engine?.persona ?: persona).identity()?.card?.name }.getOrNull() ?: fallbackName
                closeSocket()
                val nextGen = ++generation
                s.engine?.client?.let { runCatching { chatMethods.detach(it) } }
                wipeLocal(s.engine)
                val fresh = if (wasActive) {
                    try {
                        val fencedVault = FencedPersonVault(personVault, nextGen) { generation }
                        val freshPersona = PersonaStore(peopleDir, fencedVault, deps.clock)
                        freshPersona.create(name.ifBlank { "Pampa" }.take(NAME_MAX))
                        writeOwner(s.accountId)
                        buildEngine(nextGen, s.accountId, s.deviceId)
                    } catch (_: Exception) {
                        wipeLocal(null)
                        null
                    }
                } else {
                    null
                }
                synchronized(lock) {
                    if (slot === s) {
                        slot = Slot(nextGen, s.accountId, s.deviceId, s.who, fresh)
                    }
                }
                fresh
            }
        }
        runCatching { pendingResetFile.delete() }
        runCatching { chatMethods.personaChanged() }
        if (engine != null) {
            runCatching { publish(engine) }
            runCatching { syncCopies() }
        }
        withContext(Dispatchers.IO) { refresh() }
        updateSocketState()
    }

    // ── La Chat per la pagina dello Store e consenso M-45 ───────────────────────────────────────────────────────────

    /** Le app che possono avere la Chat su questo telefono (Pampa Mail; nelle build di sviluppo anche le sue varianti). */
    fun chatApps(): List<String> {
        val base = policy.apps.values.filter { AccountChatCapabilities.CHAT in it.capabilities }.map { it.packageName }
        val variants = if (policy.devBuild) base.flatMap { b -> AppPolicy.DEV_SUFFIXES.map { b + it } } else emptyList()
        val all = base + variants
        val installed = all.filter { chatHost.installedAt(it) != null }
        return installed.ifEmpty { base }
    }

    /** Il sì di [packageName] per l'account di adesso, senza mai cambiare `g` (la pagina legge, non scrive). */
    fun chatGrant(packageName: String): ChatGrantWire? {
        val who = synchronized(lock) { slot?.who } ?: return null
        val install = chatHost.installedAt(packageName) ?: return null
        return try {
            if (chatGrants.granted(who.accountId)[packageName] == install) ChatGrantWire.GRANTED
            else chatGrants.current(who, packageName, install, null).state
        } catch (_: Exception) {
            null
        }
    }

    fun isConsentHandled(requestId: String): Boolean = synchronized(consentLock) { requestId in handledConsentIds }

    /**
     * Commit atomico della pagina consenso `chat.request` (M-45 / A2): sotto `chatGrants.lock` ricontrolla chiamante,
     * firma, capability `chat`, installazione, generazione e `accountId` esatti prima di scrivere il consenso.
     */
    fun commitChatConsent(
        requestId: String,
        caller: String,
        expectedInstall: Long,
        expectedAccountId: String,
        expectedGen: Long,
        allow: Boolean,
        recheckCaller: () -> Boolean,
    ): Boolean {
        val committed = chatGrants.lock.withLock {
            synchronized(consentLock) {
                if (requestId in handledConsentIds) return false
            }
            if (!recheckCaller()) return false
            if (!policy.allowsCapability(caller, AccountChatCapabilities.CHAT)) return false
            val install = chatHost.installedAt(caller) ?: return false
            if (install != expectedInstall) return false
            val current = synchronized(lock) { slot } ?: return false
            if (generation != expectedGen || current.gen != expectedGen || current.accountId != expectedAccountId) return false
            val live = sessionState() as? HostSession.SignedIn ?: return false
            if (live.accountId != expectedAccountId || live.deviceId != current.deviceId) return false
            val ok = runCatching { if (allow) chatMethods.grant(caller) else chatMethods.deny(caller) }.getOrDefault(false)
            if (ok) {
                synchronized(consentLock) {
                    if (handledConsentIds.size > 64) handledConsentIds.remove(handledConsentIds.first())
                    handledConsentIds += requestId
                }
            }
            ok
        }
        return committed
    }

    fun grantChat(packageName: String): Boolean = runCatching { chatMethods.grant(packageName) }.getOrDefault(false)

    fun denyChat(packageName: String): Boolean = runCatching { chatMethods.deny(packageName) }.getOrDefault(false)

    fun revokeChat(packageName: String) {
        runCatching { chatMethods.revoke(packageName) }
    }

    fun setChatPrefs(prefs: ChatPrefs) {
        val who = synchronized(lock) { slot?.who } ?: return
        runCatching { chatGrants.setPrefs(who.accountId, prefs) }
        // Mail rilegge `chat.settings`: l'avviso `chat` solo a chi ha il sì.
        for (pkg in runCatching { chatGrants.granted(who.accountId).keys }.getOrDefault(emptySet())) {
            notifier.notifyApp(pkg, ChatWire.What.CHAT)
        }
    }

    /** Rilegge la Chat per la pagina (fuori dal filo principale: apre l'archivio e il file dei permessi). */
    fun refreshChat() {
        val current = synchronized(lock) { slot }
        val gen = generation
        val who = current?.who
        val apps = chatApps().map { pkg ->
            ChatAppGrant(pkg, policy.entryFor(pkg)?.name ?: pkg, chatHost.installedAt(pkg) != null, chatGrant(pkg))
        }
        val prefs = who?.let { runCatching { chatGrants.prefs(it.accountId) }.getOrNull() } ?: ChatPrefs()
        val queued = runCatching { chatMethods.queued() }.getOrDefault(0)
        if (generation == gen) {
            _chat.value = ChatView(apps, prefs, queued, deps.chatOptions.groups)
        }
    }

    // ── Lo stato per le pagine ──────────────────────────────────────────────────────────────────────────────────────

    fun refreshAsync() {
        scope.launch { refresh() }
    }

    /** Rilegge la rubrica dalla fotografia (nessuna rete), vincolata alla generazione corrente (B2). */
    fun refresh() {
        val gen = generation
        val s = synchronized(lock) { slot }
        val engine = s?.engine?.takeIf { s.gen == gen }
        val base = _view.value.copy(
            signedIn = s != null && s.gen == gen,
            // `persona.exists` dice «sì» anche quando il disco non sa rispondere: una pagina attiva e vuota sembrerebbe una perdita.
            active = engine != null && runCatching { personaFile.presentOrThrow() }.getOrDefault(false),
            locked = false,
            name = null,
            code = null,
            mineral = null,
            findable = readFindable(),
            published = publishedFile.exists(),
            contacts = emptyList(),
            requests = emptyList(),
            blocked = emptyList(),
        )
        if (engine == null) {
            if (generation == gen) _view.value = base
            return
        }
        val next = try {
            val me = engine.persona.identity()
            val snap = engine.client.snapshot()
            base.copy(
                name = me?.card?.name,
                code = me?.code,
                mineral = me?.card?.mineral?.let(PampaBase64::encode),
                contacts = snap.contacts.values.sortedBy { it.name.lowercase() }.map { c ->
                    PersonRow(
                        code = c.code,
                        name = c.name,
                        accepted = c.accepted,
                        verified = runCatching { engine.client.isVerified(c.code) }.getOrDefault(false),
                        via = c.via,
                        notice = c.notice,
                        mineral = PampaBase64.encode(c.card.mineral),
                    )
                },
                requests = snap.requests.values.sortedBy { it.n }.map { r ->
                    RequestRow(r.n, r.card.name, r.card.code, r.greeting, r.at, PampaBase64.encode(r.card.mineral))
                },
                blocked = snap.blocked.sorted().map(::BlockedRow),
            )
        } catch (_: PersonLockedException) {
            base.copy(locked = true)
        } catch (_: Exception) {
            base
        }
        if (generation == gen) {
            _view.value = next
        }
    }

    // ── La porta del gestore della Chat (M-20) ──────────────────────────────────────────────────────────────────────

    /** Lo Store visto dal gestore della Chat: tutto si legge a ogni chiamata, niente si tiene. */
    inner class StoreChatHost : PeopleChatHost {
        override fun signedIn(): ChatSignIn? = session()?.who

        override fun people(): PeopleClient? = session()?.people

        /**
         * F8.126b · Account, segno dell'ingresso e persona **in una lettura sola** (sotto [lock], vincolata a
         * [generation]). `null` vuol dire «di sicuro non è entrato nessuno», e Mail butta il suo permesso. Tutto quello che
         * non è certo è un [IOException], cioè «non adesso»: l'accesso che non si legge, e la sessione appena cambiata a cui le
         * persone non sono ancora ricollegate. Mai una coppia mista.
         */
        override fun session(): ChatSession? {
            val current = synchronized(lock) { slot?.takeIf { it.gen == generation } }
            return when (val live = sessionState()) {
                HostSession.SignedOut -> null
                is HostSession.Unreadable -> throw IOException("l'accesso adesso non si legge")
                is HostSession.SignedIn -> {
                    if (current == null || live.accountId != current.accountId || live.deviceId != current.deviceId) {
                        throw IOException("le persone non sono ancora ricollegate")
                    }
                    ChatSession(current.who, current.engine?.client)
                }
            }
        }

        override fun installedAt(packageName: String): Long? = deps.installedAt?.invoke(packageName) ?: runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0).firstInstallTime
        }.getOrNull()

        override fun locked(): Boolean = deps.locked?.invoke()
            ?: (context.getSystemService(UserManager::class.java)?.isUserUnlocked == false)

        override fun push(): ChatPush = this@StorePeople.push()

        override fun storeAlerts(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

        override fun otherDevices(): Int = this@StorePeople.otherDevices

        override fun live(): Boolean = socketLive

        override fun appName(packageName: String): String? = policy.entryFor(packageName)?.name

        override fun notify(packageName: String, what: String) {
            notifier.notifyApp(packageName, what)
        }

        override fun now(): Long = deps.clock()

        override fun groupsDue() {
            val current = synchronized(lock) { slot } ?: return
            val engine = current.engine ?: return
            if (!deps.chatOptions.groups || generation != current.gen) return
            scope.launch { syncGroups(engine) }
        }
    }

    private fun fail(reason: String) = buildJsonObject {
        put("ok", false)
        put("reason", reason)
    }

    private companion object {
        const val NAME_MAX = 80
        const val SOCKET_RETRY_MS = 2_000L
        const val SOCKET_RETRY_MAX_MS = 60_000L
        const val SOCKET_REVOKED_CODE = 4003
    }
}
