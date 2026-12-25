package com.pampa.store.account

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.BuildConfig
import com.pampa.store.ComposeHostRule
import com.pampa.store.R
import com.pampa.store.StoreDestination
import com.pampa.store.StoreEngineFixture
import com.pampa.store.data.AppEntry
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.StoreManifest
import com.pampa.store.data.StorePersistence
import com.pampa.store.data.storeDataStore
import com.pampa.store.data.VersionInfo
import com.pampa.store.platform.StoreNotifications
import com.pampa.store.platform.StoreNotifyChannels
import com.pampa.store.ui.PampaStoreApp
import com.pampa.store.viewmodel.StoreViewModel
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** L'interruttore dell'account da un capo all'altro: dal catalogo allo schermo, dopo un riavvio, e chi arriva da un'altra app. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "it-w400dp-h900dp-mdpi", application = AccountTestApplication::class)
class AccountSwitchTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule(order = 0) val composeHost = ComposeHostRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var scope: CoroutineScope
    private lateinit var phone: TestPhone
    private val app get() = ApplicationProvider.getApplicationContext<AccountTestApplication>()
    private val apps = listOf(AppEntry(id = "meteo", name = "Meteo", packageName = "p.meteo", stable = VersionInfo("1.0", releaseTag = "v1", apkAsset = "a.apk")))

    @Before
    fun setup() {
        // Il DataStore vive quanto il processo: ogni prova parte da un telefono che non ha mai avuto l'account.
        runBlocking { app.storeDataStore.edit { it.clear() } }
        FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = false)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        phone = TestPhone(app, folder.newFolder(), HubTestServer(), scope)
        app.testHost = phone.host
    }

    @After
    fun cleanup() {
        scope.cancel()
        FluidGlassDiagnostics.resetForTesting()
    }

    private fun index(open: Boolean?) = Json.encodeToString(StoreManifest(apps)).dropLast(1) +
        (open?.let { ""","engine":{"flags":{"accountOpen":$it}}""" } ?: "") + "}"

    private fun <T> store(catalog: String, block: suspend (StoreEngineFixture) -> T): T = runBlocking {
        StoreEngineFixture(app, apps, catalogJson = catalog, accountHost = { phone.host }).use { fixture ->
            withTimeout(10_000) { fixture.engine.uiState.first { it.catalogChecked } }
            block(fixture)
        }
    }

    @Test
    fun theCatalogueOpensTheAccountAndTheAnswerSurvivesARestartOffline() {
        assertFalse(store(index(null)) { it.engine.uiState.value.accountOpen })
        assertTrue(store(index(true)) { it.engine.uiState.value.accountOpen })
        assertTrue("Senza rete vale l'ultima risposta", store("rete assente") { it.engine.uiState.value.accountOpen })
        assertFalse(store(index(false)) { it.engine.uiState.value.accountOpen })
        assertFalse(store("rete assente") { it.engine.uiState.value.accountOpen })
    }

    /** Lo Store può restare in memoria per ore: prima di dire di no si chiede di nuovo, e senza rete ci si ferma a quello che si sa. */
    @Test
    fun aStoreOpenSinceBeforeTheOpeningAsksAgain() = runBlocking {
        var now = index(false)
        StoreEngineFixture(app, apps, catalogNow = { now }).use { fixture ->
            withTimeout(10_000) { fixture.engine.uiState.first { it.catalogChecked } }
            assertFalse(fixture.engine.settled { it.accountOpen })
            now = "rete assente"
            assertFalse(fixture.engine.settled { it.accountOpen })
            now = index(true)
            assertTrue(fixture.engine.settled { it.accountOpen })
        }
    }

    /** Il controllo di fondo gira nello stesso processo: lo Store in memoria dice quello che dicono le altre app, anche senza rete. */
    @Test
    fun aStoreInMemoryFollowsTheBackgroundCheck() = runBlocking {
        var now = index(false)
        StoreEngineFixture(app, apps, catalogNow = { now }).use { fixture ->
            withTimeout(10_000) { fixture.engine.uiState.first { it.catalogChecked } }
            now = "rete assente"
            for (open in listOf(true, false)) {
                StorePersistence(app).writeCachedCatalog(CachedCatalog(apps), accountOpen = open)
                withTimeout(10_000) { fixture.engine.uiState.first { it.accountOpen == open } }
                assertEquals(open, fixture.engine.settled { it.accountOpen })
            }
        }
    }

    @Test
    fun whoIsInKeepsTheAccountAfterSigningOutAndARestart() {
        phone.signIn()
        store(index(null)) { fixture ->
            val model = StoreViewModel(app, fixture.engine)
            compose.setContent { PampaStoreApp(viewModel = model, accountHost = phone.host) }
            compose.waitUntil(10_000) { compose.waitForIdle(); model.uiState.value.preferences.accountUnlocked }
            phone.host.session.signOut()
            compose.waitForIdle()
        }
        assertNull(phone.host.signedIn())
        store("rete assente") { fixture ->
            withTimeout(10_000) { fixture.engine.uiState.first { it.preferences.accountUnlocked } }
            assertTrue(fixture.engine.uiState.value.accountOffered)
        }
    }

    @Test
    fun aLinkToTheAccountSaysItIsNotOpenYet() = link(index(null)) {
        assertEquals(listOf("account-closed"), said)
        assertTrue(there(hasTestTag("account-store")))
        assertFalse(there(hasTestTag("account-entry")))
    }

    /** Il giorno dell'apertura la copia salvata dice ancora di no: vale quello che risponde la rete. */
    @Test
    fun aLinkToTheAccountOnTheOpeningDayGoesThrough() = link(index(true)) {
        until { hasText(app.getString(R.string.hub_devices)) }
        assertEquals(emptyList<String>(), said)
    }

    private val said = mutableListOf<String>()

    private fun link(catalog: String, check: () -> Unit) {
        // La build di prova offre sempre l'account.
        assumeFalse(BuildConfig.DEBUG)
        store(index(false)) { }
        val network = CompletableDeferred<Unit>()
        StoreEngineFixture(app, apps, catalogJson = catalog, accountHost = { phone.host }, beforeCatalog = network::await).use { fixture ->
            val model = StoreViewModel(app, fixture.engine)
            scope.launch(Dispatchers.Unconfined) { model.events.collect { said += it.id } }
            var route by mutableStateOf<StoreDestination?>(StoreDestination.AccountSection.Devices)
            compose.setContent { PampaStoreApp(viewModel = model, accountHost = phone.host, pendingRoute = route, onRouteConsumed = { route = null }) }
            // La copia salvata si vede già, la rete non ha ancora risposto: nessun verdetto.
            compose.waitUntil(10_000) { compose.waitForIdle(); model.uiState.value.lastUpdatedAt != null }
            until { hasTestTag("account-store") }
            assertEquals(emptyList<String>(), said)
            assertNotNull(route)
            network.complete(Unit)
            compose.waitUntil(10_000) { compose.waitForIdle(); route == null }
            check()
        }
    }

    @Test
    fun aPageOpenBeforeTheAccountIsReadyIsStillThereAfterAndroidRestartsTheStore() {
        store(index(true)) { fixture ->
            val model = StoreViewModel(app, fixture.engine)
            var first: StoreAccountHost? = phone.host
            var late by mutableStateOf<StoreAccountHost?>(null)
            var route by mutableStateOf<StoreDestination?>(StoreDestination.AccountSection.Places)
            val restart = StateRestorationTester(compose)
            restart.setContent {
                PampaStoreApp(viewModel = model, accountHost = late ?: first, pendingRoute = route, onRouteConsumed = { route = null })
            }
            val add = hasText(app.getString(R.string.hub_place_add))
            until { add }
            first = null
            restart.emulateSavedInstanceStateRestore()
            until { hasTestTag("account-preparing") }
            compose.runOnIdle { late = phone.host }
            until { add }
        }
    }

    @Test
    fun whoIsOnAnotherTabStaysThereWhenTheAccountGetsReady() {
        store(index(null)) { fixture ->
            val model = StoreViewModel(app, fixture.engine)
            var host by mutableStateOf<StoreAccountHost?>(null)
            var route by mutableStateOf<StoreDestination?>(StoreDestination.Tab.Updates)
            compose.setContent { PampaStoreApp(viewModel = model, accountHost = host, pendingRoute = route, onRouteConsumed = { route = null }) }
            val updates = hasText(app.getString(R.string.updates_hero_eyebrow), ignoreCase = true)
            until { updates }
            compose.runOnIdle { host = phone.host }
            repeat(10) { compose.mainClock.advanceTimeBy(200); compose.waitForIdle() }
            assertTrue(there(updates))
        }
    }

    /** Nelle impostazioni degli avvisi, quelle dello Store e quelle di Android, solo le cose che ci sono. */
    @Test
    fun theChannelsOfTheAccountAppearOnlyWhenItDoes() {
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        fun mine() = StoreNotifyChannels.all(app).map { it.id }.toSet().let { all -> manager.notificationChannels.map { it.id }.filter(all::contains).toSet() }
        fun known() = FluidNotify.get(app).channels.map { it.id }.toSet()
        assertEquals(setOf(StoreNotifications.ChannelId), mine())
        assertFalse(StoreNotifyChannels.PEOPLE in known())
        StoreNotifyChannels.offer(app, account = true)
        assertEquals(StoreNotifyChannels.all(app).map { it.id }.toSet() - StoreNotifyChannels.WATCH, mine())
        StoreNotifyChannels.offer(app)
        assertTrue("Offrire niente non toglie niente", StoreNotifyChannels.PEOPLE in known())
        StoreNotifyChannels.offer(app, watch = true)
        assertTrue(StoreNotifyChannels.WATCH in known() && StoreNotifyChannels.PEOPLE in known())
        StoreNotifyChannels.install(app)
        assertTrue("Al riavvio se ne ricorda Android", StoreNotifyChannels.WATCH in known() && StoreNotifyChannels.PEOPLE in known())
    }

    private fun there(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun until(present: Boolean = true, matcher: () -> SemanticsMatcher) =
        compose.waitUntil(10_000) { compose.waitForIdle(); there(matcher()) == present }
}
