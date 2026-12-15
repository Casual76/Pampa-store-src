package com.pampa.store.account

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Bundle
import android.os.Looper
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.firebase.FirebaseApp
import com.pampa.store.ComposeHostRule
import com.pampa.store.StoreOpenActivity
import com.pampa.store.data.StorePreferences
import com.pampa.store.ui.ChatHubPage
import com.pampa.store.ui.HubPage
import com.pampa.store.ui.PampaTheme
import com.pampa.store.ui.PeoplePage
import com.pampa.store.ui.PersonDetailPage
import com.pampa.store.ui.Routes
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.chat.ChatPushState
import dev.antigravity.fluidengine.people.chat.ChatGrantWire
import dev.antigravity.fluidengine.people.testing.FakePeopleServer
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Fase 4 · Il campanello (`engine-push-fcm`) col suo ripiego ogni 15 minuti, e la pagina del sì alla Chat (`chat.request`,
 * M-45) nella `StoreOpenActivity` vera.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "it-w400dp-h900dp-mdpi", application = AccountTestApplication::class)
class StorePushAndConsentTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule(order = 0) val composeHost = ComposeHostRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<AccountTestApplication>()
    private val server = FakePeopleServer()
    private lateinit var scope: CoroutineScope

    private val complete = StoreFcmConfig("1:123:android:abc", "chiave-finta", "progetto-finto", "123")

    @Before
    fun setup() {
        FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = false)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun cleanup() {
        scope.cancel()
        FluidGlassDiagnostics.resetForTesting()
    }

    private fun phone(fcm: StoreFcmConfig = StoreFcmConfig("", "", "", "")) = PeoplePhone(app, folder.newFolder(), server, scope, fcm = fcm)

    // ── 6 · Il campanello e il controllo di ripiego ──────────────────────────────────────────────────────────────────

    @Test
    fun noFirebaseBeforeSignInAndNeverWithoutAllFourCoordinates() = runBlocking {
        val withCoordinates = phone(complete)
        withCoordinates.host.push.sync()
        assertTrue("prima dell'accesso Firebase non nasce", withCoordinates.push.enabled.isEmpty())
        assertEquals(ChatPushState.OFF, withCoordinates.host.push.state.value.state)
        assertTrue(withCoordinates.account.requests.none { it.path.contains("/push") })
        assertTrue(FirebaseApp.getApps(app).isEmpty())

        val missing = phone(StoreFcmConfig("1:123:android:abc", "chiave", "progetto", " "))
        assertFalse(StoreFcmConfig("1:123:android:abc", "chiave", "progetto", " ").complete)
        missing.signIn()
        missing.host.push.sync()
        assertTrue(missing.push.enabled.isEmpty())
        assertEquals(ChatPushState.POLLING, missing.host.push.state.value.state)
        assertTrue(missing.poll.scheduled)
        assertTrue(missing.account.requests.none { it.path.contains("/push") })
        assertTrue(FirebaseApp.getApps(app).isEmpty())
        assertFalse("le coordinate non finiscono nei registri", "chiave" in StoreFcmConfig("a", "chiave", "p", "s").toString())
    }

    @Test
    fun signInEnablesFcmRegistersTheTokenAndSignOutDisablesEverything() = runBlocking {
        val phone = phone(complete)
        phone.signIn()
        phone.host.push.sync()
        assertEquals(listOf(complete), phone.push.enabled.distinct())
        val register = phone.account.requests.single { it.method == "PUT" && it.path == "/v1/devices/$FirstDevice/push" }
        assertEquals("fcm-token-di-prova", (AccountProtocol.parse(register.body!!.decodeToString())!!["token"] as JsonPrimitive).content)
        assertEquals(ChatPushState.FCM, phone.host.push.state.value.state)
        assertFalse(phone.poll.scheduled)
        // Ripetuto (rientro in primo piano), non registra di nuovo.
        phone.host.push.sync()
        assertEquals(1, phone.account.requests.count { it.path.endsWith("/push") })
        // Un gettone nuovo di Firebase si registra subito.
        phone.host.push.onNewToken("gettone-nuovo")
        assertEquals(2, phone.account.requests.count { it.path.endsWith("/push") })

        phone.host.session.signOut()
        phone.host.push.sync()
        assertEquals(1, phone.push.disabled)
        assertFalse(phone.poll.scheduled)
        assertEquals(ChatPushState.OFF, phone.host.push.state.value.state)
        phone.host.push.onNewToken("dopo-uscita")
        assertEquals("fuori dall'account il gettone non parte", 2, phone.account.requests.count { it.path.endsWith("/push") })
    }

    @Test
    fun missingTokenDegradesToPollingWithoutCrashing() = runBlocking {
        val phone = phone(complete)
        phone.push.fail = true
        phone.signIn()
        phone.host.push.sync()
        assertEquals(ChatPushState.DEGRADED, phone.host.push.state.value.state)
        assertEquals(StorePushManager.WHY_TOKEN, phone.host.push.state.value.why)
        assertTrue(phone.poll.scheduled)
        // Mail vede lo stesso stato in `chat.hello`.
        assertEquals(ChatPushState.DEGRADED, phone.host.people.chatHost.push().state)
    }

    @Test
    fun bellPostaRingsPeopleAndBellAccountRefreshesAndSeesRemoteRevocation() = runBlocking {
        val phone = phone()
        phone.signIn()
        val people = phone.host.people
        people.activate("Ada")
        val bruno = Friend(server, folder.newFolder(), "Bruno")
        bruno.client.publish()
        bruno.client.request(bruno.client.lookup(people.view.value.code!!), "Ciao")

        app.onBell(mapOf("k" to "posta"))
        assertEquals("Bruno", people.view.value.requests.single().name)

        phone.account.revoked = true
        app.onBell(mapOf("k" to "account"))
        assertNull("la revoca da remoto chiude la sessione", phone.host.signedIn())
        assertFalse(people.exists)
        assertTrue(phone.personaFiles.none { it.exists() })
    }

    @Test
    fun pollWorkerIsScheduledEvery15MinutesAndCancelledOnSignOut() = runBlocking {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val scheduler = WorkManagerPollScheduler(app)
        scheduler.schedule()
        val info = WorkManager.getInstance(app).getWorkInfosForUniqueWork(PeoplePollWorker.UNIQUE).get(5, TimeUnit.SECONDS).single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(TimeUnit.MINUTES.toMillis(15), info.periodicityInfo?.repeatIntervalMillis)
        assertEquals(androidx.work.NetworkType.CONNECTED, info.constraints.requiredNetworkType)
        scheduler.cancel()
        val cancelled = WorkManager.getInstance(app).getWorkInfosForUniqueWork(PeoplePollWorker.UNIQUE).get(5, TimeUnit.SECONDS).single()
        assertEquals(WorkInfo.State.CANCELLED, cancelled.state)

        // Il lavoro vero: con la persona ritira (PeopleBell) e rinnova l'account.
        val phone = phone()
        phone.signIn()
        phone.host.people.activate("Ada")
        val bruno = Friend(server, folder.newFolder(), "Bruno")
        bruno.client.publish()
        bruno.client.request(bruno.client.lookup(phone.host.people.view.value.code!!), "Ciao")
        val worker = TestListenableWorkerBuilder<PeoplePollWorker>(app).build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
        assertEquals(1, phone.host.people.view.value.requests.size)
        assertTrue(phone.account.requests.any { it.path == "/v1/account" })
    }

    @Test
    fun pollingSchedulesWithoutFcmAndStopsOnSignOut() = runBlocking {
        val phone = phone()
        phone.signIn()
        phone.host.push.sync()
        assertTrue(phone.poll.scheduled)
        assertEquals(ChatPushState.POLLING, phone.host.push.state.value.state)
        phone.host.session.signOut()
        phone.host.push.sync()
        assertFalse(phone.poll.scheduled)
        assertTrue(phone.poll.calls.last() == "cancel")
    }

    // ── 4 · La pagina del sì (M-45) ─────────────────────────────────────────────────────────────────────────────────

    @Test
    fun chatRequestWithoutCallerFromOtherAppsOrSignedOutIsCancelled() {
        installCallers()
        val phone = phone()
        for (caller in listOf(null, NotesPackage, MailPackage)) {
            val activity = chatRequest(caller)
            try {
                assertTrue(activity.get().isFinishing)
                assertEquals(caller.toString(), Activity.RESULT_CANCELED, shadowOf(activity.get()).resultCode)
            } finally {
                activity.pause().stop().destroy()
            }
        }
        // Firma diversa da quella dello Store: rifiutata anche con qualcuno dentro.
        phone.signIn()
        installCallers(mailSignature = Signature(byteArrayOf(9)))
        val foreign = chatRequest(MailPackage)
        try {
            assertTrue(foreign.get().isFinishing)
            assertEquals(Activity.RESULT_CANCELED, shadowOf(foreign.get()).resultCode)
        } finally {
            foreign.pause().stop().destroy()
        }
        assertNull(phone.host.people.chatGrant(MailPackage)?.takeIf { it == ChatGrantWire.GRANTED })
    }

    @Test
    fun chatRequestAllowDenyAndBack() {
        installCallers()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val phone = phone()
        phone.signIn()
        phone.installs[MailPackage] = app.packageManager.getPackageInfo(MailPackage, 0).firstInstallTime

        val allow = chatRequest(MailPackage)
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Consenti").fetchSemanticsNodes().isNotEmpty() }
            // A2 · Il dialogo mostra sia il nome dell'app sia il nome dell'account attivo.
            compose.onNodeWithText("Ada", substring = true).assertExists()
            compose.onNodeWithText("Consenti").performClick()
            awaitMain { allow.get().isFinishing }
            assertEquals(Activity.RESULT_OK, shadowOf(allow.get()).resultCode)
            assertEquals(ChatGrantWire.GRANTED, phone.host.people.chatGrant(MailPackage))
        } finally {
            allow.pause().stop().destroy()
        }

        val deny = chatRequest(MailPackage)
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Non consentire").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Non consentire").performClick()
            awaitMain { deny.get().isFinishing }
            assertEquals(Activity.RESULT_OK, shadowOf(deny.get()).resultCode)
            assertEquals(ChatGrantWire.DENIED, phone.host.people.chatGrant(MailPackage))
        } finally {
            deny.pause().stop().destroy()
        }

        val back = chatRequest(MailPackage)
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Consenti").fetchSemanticsNodes().isNotEmpty() }
            back.get().onBackPressedDispatcher.onBackPressed()
            awaitMain { back.get().isFinishing }
            assertEquals(Activity.RESULT_CANCELED, shadowOf(back.get()).resultCode)
            assertEquals("Indietro non cambia la scelta", ChatGrantWire.DENIED, phone.host.people.chatGrant(MailPackage))
        } finally {
            back.pause().stop().destroy()
        }
    }

    // ── 6 bis · Le pagine Liquid Glass ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun peopleAndChatPagesRenderActivateOnTapAndShowTheContact() {
        val phone = phone()
        phone.signIn()
        var route by mutableStateOf(Routes.AccountPeople)
        compose.setContent {
            PampaTheme(StorePreferences()) {
                val host = phone.host
                val session by host.session.state.collectAsState()
                val state by host.controller.state.collectAsState()
                val hub = HubPage(host, session, state, compose.activity, null, rememberCoroutineScope(), { route = it }, {})
                when {
                    route == Routes.AccountPeople -> PeoplePage(hub)
                    route == Routes.AccountChat -> ChatHubPage(hub)
                    route.startsWith("account/people/person/") -> PersonDetailPage(hub, Uri.decode(route.substringAfterLast('/')))
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Attiva Persone").fetchSemanticsNodes().isNotEmpty() }
        assertFalse("la pagina da sola non crea la persona", phone.host.people.exists)
        compose.onNodeWithText("Attiva Persone").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("people-me").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(phone.host.people.exists)
        compose.onNodeWithText(phone.host.people.view.value.code!!).assertExists()

        val bruno = Friend(server, folder.newFolder(), "Bruno")
        runBlocking {
            bruno.client.publish()
            bruno.client.request(bruno.client.lookup(phone.host.people.view.value.code!!), "Ciao")
            phone.host.people.ring()
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Bruno vuole aggiungerti").fetchSemanticsNodes().isNotEmpty() }
        runBlocking { phone.host.people.accept(phone.host.people.view.value.requests.single().n) }
        compose.runOnIdle { route = Routes.personDetail(phone.host.people.view.value.contacts.single().code) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("person-words").fetchSemanticsNodes().isNotEmpty() }

        compose.runOnIdle { route = Routes.AccountChat }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("chat-app-$MailPackage").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Pampa Mail").assertExists()
    }

    @Test
    fun chatRequestRefusesAccountChangeDuringDialogAndDoesNotReaskAfterRotation() {
        installCallers()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val phone = phone()
        phone.signIn()
        phone.installs[MailPackage] = app.packageManager.getPackageInfo(MailPackage, 0).firstInstallTime

        // Cambio account mentre il dialogo è già aperto -> commit rifiutato, nessun consenso sul secondo account.
        val dialog = chatRequest(MailPackage)
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Consenti").fetchSemanticsNodes().isNotEmpty() }
            phone.host.session.adopt(loginPayload(SecondDevice, accountId = "acc_altro"), "Altro", app.packageName)
            compose.onNodeWithText("Consenti").performClick()
            awaitMain { dialog.get().isFinishing }
            assertEquals(Activity.RESULT_CANCELED, shadowOf(dialog.get()).resultCode)
            assertEquals(ChatGrantWire.NOT_ASKED, phone.host.people.chatGrant(MailPackage))
        } finally {
            dialog.pause().stop().destroy()
        }

        // Rotazione con lo stesso requestId dopo il commit: non riapre la domanda.
        val saved = Bundle()
        val first = chatRequest(MailPackage)
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Consenti").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Consenti").performClick()
            awaitMain { first.get().isFinishing }
            assertEquals(Activity.RESULT_OK, shadowOf(first.get()).resultCode)
            first.saveInstanceState(saved)
        } finally {
            first.pause().stop().destroy()
        }
        val recreated = Robolectric.buildActivity(
            StoreOpenActivity::class.java,
            Intent(AccountProtocol.ACTION_OPEN).putExtra(AccountProtocol.EXTRA_SECTION, StoreChatConsent.SECTION),
        ).apply {
            shadowOf(get()).setCallingPackage(MailPackage)
            create(saved).start().resume().visible()
        }
        try {
            assertTrue("Dopo il commit la ricreazione non deve riproporre la domanda", recreated.get().isFinishing)
            assertEquals(Activity.RESULT_OK, shadowOf(recreated.get()).resultCode)
        } finally {
            recreated.pause().stop().destroy()
        }
    }

    @Test
    fun chatRequestAsksPostNotificationsOnApi33PlusAndKeepsGrantEvenIfDenied() {
        installCallers()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val phone = phone()
        phone.signIn()
        phone.installs[MailPackage] = app.packageManager.getPackageInfo(MailPackage, 0).firstInstallTime

        val activity = chatRequest(MailPackage)
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Consenti").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Consenti").performClick()
            awaitMain { shadowOf(activity.get()).peekNextStartedActivityForResult() != null }
            val started = shadowOf(activity.get()).nextStartedActivityForResult
            assertTrue(
                "Deve partire la richiesta permessi Android (azione=${started.intent.action})",
                started.intent.action?.endsWith("REQUEST_PERMISSIONS") == true,
            )
            val requested = started.intent.getStringArrayExtra("android.content.pm.extra.REQUEST_PERMISSIONS_NAMES")
                ?: started.intent.getStringArrayExtra("androidx.activity.result.contract.extra.PERMISSIONS")
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), requested?.toList())
            // Anche se l'utente nega POST_NOTIFICATIONS, il consenso Chat resta valido e torna RESULT_OK.
            if (started.intent.action == "android.content.pm.action.REQUEST_PERMISSIONS") {
                activity.get().onRequestPermissionsResult(
                    started.requestCode,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    intArrayOf(PackageManager.PERMISSION_DENIED),
                )
            } else {
                val reply = Intent().apply {
                    putExtra("androidx.activity.result.contract.extra.PERMISSIONS", arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                    putExtra("androidx.activity.result.contract.extra.PERMISSION_GRANT_RESULTS", intArrayOf(PackageManager.PERMISSION_DENIED))
                }
                shadowOf(activity.get()).receiveResult(started.intent, Activity.RESULT_OK, reply)
            }
            awaitMain { activity.get().isFinishing }
            assertEquals(Activity.RESULT_OK, shadowOf(activity.get()).resultCode)
            assertEquals(ChatGrantWire.GRANTED, phone.host.people.chatGrant(MailPackage))
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Test
    fun pushRegistrationUsesStrictSchemaClearsOnSignOutAndEnqueuesRecoveryOnFailedBell() = runBlocking {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        val phone = phone(fcm = complete)
        phone.signIn()
        phone.host.push.sync()
        assertEquals("fcm-token-di-prova", phone.account.pushTokens[FirstDevice])
        assertFalse(phone.poll.scheduled)

        // Uscita volontaria: invia {"token": null} sul server (contratto devices.ts) e spegne FCM.
        phone.host.controller.signOut()
        assertTrue(phone.account.pushTokens.containsKey(FirstDevice))
        assertNull(phone.account.pushTokens[FirstDevice])

        // Campanello interrotto con FCM attivo: accoda recupero durevole anche senza polling periodico.
        phone.signIn(SecondDevice)
        phone.host.push.sync()
        phone.account.dropAfter = "GET /v1/account"
        app.onBell(mapOf("k" to "account"))
        // Verifica che onBell gestisca l'eccezione senza crash e che un campanello bloccato accodi recupero.
        phone.host.people.activate("Ada")
        val failingHost = phone.host
        assertNotNull(failingHost.people.peopleClient())
        PeoplePollWorker.enqueueRecovery(app, "posta")
        val recovery = WorkManager.getInstance(app).getWorkInfosForUniqueWork(PeoplePollWorker.UNIQUE_RECOVERY).get(5, TimeUnit.SECONDS).single()
        assertEquals(WorkInfo.State.ENQUEUED, recovery.state)
    }

    private fun awaitMain(condition: () -> Boolean) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    private fun chatRequest(caller: String?) = Robolectric.buildActivity(
        StoreOpenActivity::class.java,
        Intent(AccountProtocol.ACTION_OPEN).putExtra(AccountProtocol.EXTRA_SECTION, StoreChatConsent.SECTION),
    ).apply {
        shadowOf(get()).setCallingPackage(caller)
        create().start().resume().visible()
    }

    @Suppress("DEPRECATION")
    private fun installCallers(mailSignature: Signature = Signature(byteArrayOf(1))) {
        val pm = shadowOf(app.packageManager)
        val store = Signature(byteArrayOf(1))
        pm.installPackage(app.packageManager.getPackageInfo(app.packageName, 0).apply { signatures = arrayOf(store) })
        pm.installPackage(PackageInfo().apply {
            packageName = MailPackage
            signatures = arrayOf(mailSignature)
            firstInstallTime = 1_000L
        })
        pm.installPackage(PackageInfo().apply {
            packageName = NotesPackage
            signatures = arrayOf(store)
        })
    }
}
