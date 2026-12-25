package com.pampa.store.account

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.pm.Signature
import android.os.Bundle
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.BuildConfig
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.StorePersistence
import com.pampa.store.data.storeDataStore
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.CallResult
import dev.antigravity.fluidengine.account.PampaAccountClient
import dev.antigravity.fluidengine.account.StoreHost
import dev.antigravity.fluidengine.account.host.AppPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder

/** L'interruttore dell'account visto dalle altre app: il cliente vero dell'engine chiede al provider vero dello Store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = AccountTestApplication::class)
class AccountOpenSignalTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<AccountTestApplication>()
    private val store by lazy { StorePersistence(app) }
    private lateinit var scope: CoroutineScope
    private lateinit var phone: TestPhone
    private lateinit var archive: PampaAccountClient
    private var reply = JsonObject(emptyMap())

    @Before
    fun setup() {
        // Il DataStore vive quanto il processo: ogni prova parte da un telefono che non ha mai letto un catalogo.
        runBlocking { app.storeDataStore.edit { it.clear() } }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        phone = TestPhone(app, folder.newFolder(), HubTestServer(), scope)
        app.testHost = phone.host
        listOf(app.packageName, AppPolicy.ARCHIVE).forEach(::install)
        shadowOf(app).clearBroadcastIntents()
        val provider = Robolectric.buildContentProvider(StoreF109SyncAndKeysTest.ArchiveBinderProvider::class.java)
            .create("${app.packageName}.account").get()
        archive = PampaAccountClient(
            { StoreHost(app.packageName, "${app.packageName}.account", "test") },
            { _, method, request ->
                ShadowBinder.setCallingUid(StoreF109SyncAndKeysTest.ARCHIVE_UID)
                val raw = provider.call(method, null, Bundle().apply { putString(AccountProtocol.KEY_JSON, request.toString()) })
                reply = AccountProtocol.parse(raw.getString(AccountProtocol.KEY_JSON))!!
                CallResult.Ok(reply)
            },
        )
    }

    @After
    fun cleanup() {
        archive.close()
        scope.cancel()
    }

    @Suppress("DEPRECATION")
    private fun install(pkg: String) = shadowOf(app.packageManager).run {
        installPackage(PackageInfo().apply {
            packageName = pkg
            signatures = arrayOf(Signature("cafe"))
            applicationInfo = ApplicationInfo().apply { packageName = pkg }
        })
        addResolveInfoForIntent(Intent(AccountProtocol.ACTION_CHANGED), ResolveInfo().apply {
            activityInfo = ActivityInfo().apply { packageName = pkg; name = "$pkg.Receiver" }
        })
    }

    private suspend fun catalogue(open: Boolean) = store.writeCachedCatalog(CachedCatalog(), accountOpen = open)

    /** Gli avvisi partiti da qui in poi, consegnati all'altra app come fa il suo ricevitore. */
    private suspend fun delivered(): List<Pair<String?, List<String>>> = shadowOf(app).broadcastIntents
        .filter { it.action == AccountProtocol.ACTION_CHANGED }
        .map { it.`package` to it.getStringArrayListExtra(AccountProtocol.EXTRA_WHAT).orEmpty() }
        .also { shadowOf(app).clearBroadcastIntents() }
        .onEach { (_, what) -> archive.onChanged(what) }

    private val state = listOf(AppPolicy.ARCHIVE to listOf(AccountProtocol.What.STATE))

    @Test
    fun whoHasNeverReadTheCatalogueSaysClosed() = runBlocking {
        archive.refresh()
        // La build di prova offre sempre l'account, e lo dice.
        assertEquals(JsonPrimitive(BuildConfig.DEBUG), reply[AccountProtocol.KEY_ACCOUNT_OPEN])
        assertEquals(BuildConfig.DEBUG, archive.accountVisible.value)
    }

    @Test
    fun theSavedCatalogueOpensTheAccountForAStoreThatHasJustStarted() = runBlocking {
        catalogue(open = true)
        phone.restart()
        app.testHost = phone.host
        archive.refresh()
        assertEquals(JsonPrimitive(true), reply[AccountProtocol.KEY_ACCOUNT_OPEN])
        assertTrue(archive.accountVisible.value)
    }

    @Test
    fun anAppAlreadyOpenFollowsTheCatalogueBothWays() = runBlocking {
        assumeFalse(BuildConfig.DEBUG)
        archive.refresh()
        assertFalse(archive.accountVisible.value)

        catalogue(open = true)
        assertEquals(state, delivered())
        assertTrue(archive.accountVisible.value)

        catalogue(open = true)
        assertEquals("Lo stesso valore non è una notizia", emptyList<Any>(), delivered())

        catalogue(open = false)
        assertEquals(state, delivered())
        assertFalse(archive.accountVisible.value)
    }

    /** Sette tocchi sulla versione: lo Store offre l'account su questo telefono, e le altre app con lui. */
    @Test
    fun whoUnlocksTheAccountHereSeesItInTheOtherAppsToo() = runBlocking {
        assumeFalse(BuildConfig.DEBUG)
        archive.refresh()
        store.updatePreferences { it.copy(pureBlack = true) }
        assertEquals(emptyList<Any>(), delivered())

        store.updatePreferences { it.copy(accountUnlocked = true) }
        assertEquals(state, delivered())
        assertTrue(archive.accountVisible.value)

        catalogue(open = true)
        assertEquals("Era già offerto", emptyList<Any>(), delivered())
    }

    @Test
    fun whoIsInGetsTheReplyOfAlways() = runBlocking {
        phone.signIn()
        assertTrue(archive.refresh() is AccountState.SignedIn)
        assertFalse(AccountProtocol.KEY_ACCOUNT_OPEN in reply)
        assertTrue(archive.accountVisible.value)
    }
}
