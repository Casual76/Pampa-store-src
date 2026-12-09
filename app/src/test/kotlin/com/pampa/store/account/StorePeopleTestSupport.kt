package com.pampa.store.account

import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountStreams
import dev.antigravity.fluidengine.account.AccountTransport
import dev.antigravity.fluidengine.account.CallResult
import dev.antigravity.fluidengine.account.PampaAccountClient
import dev.antigravity.fluidengine.account.StoreHost
import dev.antigravity.fluidengine.account.chat.ChatOptions
import dev.antigravity.fluidengine.account.chat.PampaChats
import dev.antigravity.fluidengine.account.testing.none
import dev.antigravity.fluidengine.account.crypto.PampaSeals.SealKdf
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.testing.MemoryCustodyVault
import dev.antigravity.fluidengine.account.host.testing.SoftwareDeviceKey
import dev.antigravity.fluidengine.people.OutboxScheduler
import dev.antigravity.fluidengine.people.PeopleClient
import dev.antigravity.fluidengine.people.PeopleConfig
import dev.antigravity.fluidengine.people.PeopleStateStore
import dev.antigravity.fluidengine.people.PersonaStore
import dev.antigravity.fluidengine.people.chat.PeopleChatOptions
import dev.antigravity.fluidengine.people.client.PeopleApi
import dev.antigravity.fluidengine.people.store.AppNotifier
import dev.antigravity.fluidengine.people.store.StoreNotice
import dev.antigravity.fluidengine.people.testing.FakePeopleServer
import dev.antigravity.fluidengine.people.testing.MemoryPersonVault
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowBinder

internal const val MailPackage = "dev.pampa.mail"
internal const val NotesPackage = "dev.pampa.pampanotes"
internal const val PampaiPackage = "dev.pampa.pampai"
internal const val MailUid = 20_101
internal const val NotesUid = 20_102
internal const val PampaiUid = 20_103

/** Il provider vero dello Store, con le firme e i pacchetti dei chiamanti decisi dalla prova. */
class PeopleChatProvider : StoreAccountHostProvider() {
    override fun compareSignatures(callingUid: Int, ownUid: Int): Int = PackageManager.SIGNATURE_MATCH

    override fun packagesForUid(uid: Int): Array<String>? = when (uid) {
        MailUid -> arrayOf(MailPackage)
        NotesUid -> arrayOf(NotesPackage)
        PampaiUid -> arrayOf(PampaiPackage)
        else -> null
    }
}

internal fun peopleProvider(context: Context): PeopleChatProvider =
    Robolectric.buildContentProvider(PeopleChatProvider::class.java).create("${context.packageName}.account").get()

/** Una chiamata grezza al provider, come la farebbe l'app con l'UID [uid]. */
internal fun PeopleChatProvider.raw(uid: Int, method: String, request: JsonObject = JsonObject(emptyMap())): JsonObject {
    ShadowBinder.setCallingUid(uid)
    val reply = call(method, null, Bundle().apply { putString(AccountProtocol.KEY_JSON, request.toString()) })
    return checkNotNull(AccountProtocol.parse(reply.getString(AccountProtocol.KEY_JSON)))
}

/** Pampa Mail di prova: la facciata vera della Chat (`PampaChats`) sopra il provider vero dello Store. */
internal fun mailChats(context: Context, provider: PeopleChatProvider, uid: Int = MailUid): PampaChats {
    val authority = "${context.packageName}.account"
    val client = PampaAccountClient(
        { StoreHost(context.packageName, authority, "test") },
        AccountTransport { _, method, request ->
            ShadowBinder.setCallingUid(uid)
            val reply = provider.call(method, null, Bundle().apply { putString(AccountProtocol.KEY_JSON, request.toString()) })
            AccountProtocol.parse(reply.getString(AccountProtocol.KEY_JSON))?.let { CallResult.Ok(it) } ?: CallResult.Failed("risposta vuota")
        },
    )
    return PampaChats(client, AccountStreams.none(), ChatOptions(sleep = {}))
}

internal class RecordingNotifier : AppNotifier {
    val notified = CopyOnWriteArrayList<Pair<String, String>>()
    val shown = CopyOnWriteArrayList<StoreNotice>()
    override fun notifyApp(packageName: String, what: String): Boolean {
        notified += packageName to what
        return true
    }

    override fun show(notice: StoreNotice) {
        shown += notice
    }
}

internal class RecordingPush(var token: String? = "fcm-token-di-prova", var fail: Boolean = false) : StorePushBackend {
    val enabled = CopyOnWriteArrayList<StoreFcmConfig>()
    var disabled = 0
    override fun enable(config: StoreFcmConfig) {
        enabled += config
    }

    override suspend fun token(): String? {
        if (fail) throw IllegalStateException("SERVICE_NOT_AVAILABLE")
        return token
    }

    override suspend fun disable() {
        disabled++
    }
}

internal class RecordingPoll : StorePollScheduler {
    @Volatile var scheduled = false
    val calls = CopyOnWriteArrayList<String>()
    override fun schedule() {
        scheduled = true
        calls += "schedule"
    }

    override fun cancel() {
        scheduled = false
        calls += "cancel"
    }
}

/**
 * Uno Store con persone vere sul server finto delle persone (`FakePeopleServer`), la sessione dell'account sul server
 * finto dell'account ([HubTestServer]) e un campanello finto. Ogni [open] è uno Store che riparte sugli stessi file.
 */
internal class PeoplePhone(
    private val context: Context,
    val root: File,
    val people: FakePeopleServer,
    private val scope: CoroutineScope,
    val chatOptions: PeopleChatOptions = PeopleChatOptions(groups = false, seals = true),
    var fcm: StoreFcmConfig = StoreFcmConfig("", "", "", ""),
    val account: HubTestServer = HubTestServer(),
) {
    val peopleAccount = people.newAccount()
    val notifier = RecordingNotifier()
    val push = RecordingPush()
    val poll = RecordingPoll()
    val installs = ConcurrentHashMap(mapOf(MailPackage to 1_000L))
    val custody = MemoryCustodyVault()
    val places = MemoryCustodyVault()
    val chatGrants = MemoryCustodyVault()
    val key = SoftwareDeviceKey()
    var profile: SealKdf = SealKdf.STRONG
    var host: StoreAccountHost = open()
        private set

    fun restart(): StoreAccountHost = open().also { host = it }

    private fun open() = StoreAccountHost.forTesting(
        context, account, custody, places, key, root, AppPolicy(devBuild = false),
        scope = scope,
        chatGrantsVault = chatGrants,
        peopleDeps = StorePeopleDeps(
            http = people.http,
            auth = peopleAccount.devices[0].auth,
            chatOptions = chatOptions,
            installedAt = { installs[it] },
            locked = { false },
            notifier = notifier,
            outbox = OutboxScheduler.None,
            sealProfile = { profile },
            clock = { people.now },
        ),
        fcm = fcm,
        pushBackend = push,
        pollScheduler = poll,
    ).also { (context.applicationContext as? AccountTestApplication)?.testHost = it }

    fun signIn(device: String = FirstDevice) =
        host.session.adopt(loginPayload(device), "Ada", context.packageName)

    val personaFiles get() = listOf(File(root, "people/persona-radice.bin"), File(root, "people/persona-lavoro.bin"))
}

/** Un'altra persona, su un altro telefono, con le persone vere e lo stesso server finto. */
internal class Friend(
    server: FakePeopleServer,
    dir: File,
    name: String,
    chatSeals: Boolean = false,
) {
    val vault = MemoryPersonVault()
    private val persona = PersonaStore(dir, vault) { server.now }
    val client = PeopleClient(
        persona,
        PeopleStateStore(File(dir, "persone.bin"), vault),
        PeopleApi(server.http, server.newAccount().devices[0].auth),
        config = PeopleConfig(chatSeals = chatSeals),
        clock = { server.now },
    )

    init {
        persona.create(name)
    }

    val code: String get() = client.identity().code
    val root: ByteArray get() = client.identity().card.root
}
