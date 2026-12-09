package com.pampa.store.account

import android.content.pm.PackageManager
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.CallResult
import dev.antigravity.fluidengine.account.KeyPurpose
import dev.antigravity.fluidengine.account.PampaAccountClient
import dev.antigravity.fluidengine.account.Place
import dev.antigravity.fluidengine.account.PlacesAccess
import dev.antigravity.fluidengine.account.PlacesResult
import dev.antigravity.fluidengine.account.StoreHost
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.account.host.PlaceAccess
import dev.antigravity.fluidengine.account.host.custody.AppKeyPurpose
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AccountTestApplication::class)
class StoreAccountHostProviderTest {
    @get:Rule val folder = TemporaryFolder()

    private val app get() = ApplicationProvider.getApplicationContext<AccountTestApplication>()
    private val authority get() = "${app.packageName}.account"

    class BinderProvider : StoreAccountHostProvider() {
        override fun compareSignatures(callingUid: Int, ownUid: Int): Int =
            if (callingUid == Stranger) PackageManager.SIGNATURE_NO_MATCH else PackageManager.SIGNATURE_MATCH

        override fun packagesForUid(uid: Int): Array<String>? = when (uid) {
            Stranger -> arrayOf("example.stranger")
            Shared -> arrayOf(WeatherPackage, AiPackage)
            Weather -> arrayOf(WeatherPackage)
            Ai -> arrayOf(AiPackage)
            Gallery -> arrayOf("dev.pampa.mycloudgallery")
            else -> null
        }
    }

    private fun provider() = Robolectric.buildContentProvider(BinderProvider::class.java).create(authority).get()

    private fun client(provider: BinderProvider, uid: Int) = PampaAccountClient(
        { StoreHost(app.packageName, authority, "test") },
        { _, method, request ->
            val response = try {
                ShadowBinder.setCallingUid(uid)
                AccountProtocol.parse(
                    provider.call(method, null, Bundle().apply { putString(AccountProtocol.KEY_JSON, request.toString()) })
                        .getString(AccountProtocol.KEY_JSON),
                )
            } catch (_: SecurityException) {
                null
            }
            if (response == null) CallResult.Denied else CallResult.Ok(response)
        },
    )

    @Test
    fun mergedProviderExportsTheAccountAuthorityWithNoManifestPermission() {
        val info = app.packageManager.resolveContentProvider(authority, PackageManager.GET_META_DATA)!!
        assertEquals(StoreAccountHostProvider::class.java.name, info.name)
        assertTrue(info.exported)
        assertNull(info.readPermission)
        assertNull(info.writePermission)
        assertEquals(1, info.metaData.getInt("dev.pampa.account.HOST"))
    }

    @Test
    fun signatureAndUniqueUidAreRequiredForEveryMethod() = runBlocking {
        app.testHost = TestPhone(app, folder.newFolder(), HubTestServer(), this).host
        val provider = provider()
        val methods = AccountProtocol::class.java.fields.filter { it.name.startsWith("METHOD_") }.map { it.get(null) as String }
        assertTrue(methods.contains(AccountProtocol.METHOD_STATE))
        for (uid in listOf(Stranger, Shared)) {
            ShadowBinder.setCallingUid(uid)
            for (method in methods) assertThrows(SecurityException::class.java) { provider.call(method, null, Bundle()) }
            assertEquals(AccountState.NoStore, client(provider, uid).refresh())
        }
    }

    @Test
    fun offlineNegotiationAndPlacesConsentWorkWithoutAnAccount() = runBlocking {
        val server = HubTestServer()
        val host = TestPhone(app, folder.newFolder(), server, this).host
        app.testHost = host
        host.appearanceStore.setGlobal(mapOf("appearance.mode" to "dark"))
        val provider = provider()
        val weather = client(provider, Weather)
        assertEquals(AccountState.SignedOut, weather.refresh())
        assertEquals("dark", weather.appearance.value.global["appearance.mode"])
        assertEquals(TokenResult.SignedOut, weather.token("sync", setOf("sync.backup")))
        assertTrue(server.requests.isEmpty())
        assertEquals(PlacesAccess.NOT_ASKED, weather.placesAccess())
        val place = Place("home", "Home", Place.HOME, 43.0, 11.0)
        host.placesStore.put(null, place)
        host.placesStore.setAccess(WeatherPackage, PlaceAccess.READ)
        assertEquals(listOf(place), (weather.places() as PlacesResult.Ok).places)
        assertFalse((weather.places() as PlacesResult.Ok).canWrite)
        host.placesStore.setAccess(WeatherPackage, PlaceAccess.READ_WRITE)
        assertTrue((weather.places() as PlacesResult.Ok).canWrite)
        assertEquals(PlacesAccess.NEVER, client(provider, Gallery).also { it.refresh() }.placesAccess())
    }

    @Test
    fun providerUsesBinderPackageForTokensAndKeys() = runBlocking {
        val server = HubTestServer()
        val phone = TestPhone(app, folder.newFolder(), server, this)
        app.testHost = phone.host
        phone.signIn()
        val provider = provider()
        val mine = client(provider, Ai).also { it.refresh() }
        val other = client(provider, Weather).also { it.refresh() }
        assertTrue(mine.token("sync", setOf("sync.data")) is TokenResult.Ok)
        assertEquals(TokenResult.NotAllowed, mine.token("notes", setOf("notes.sync")))
        assertEquals(AppKeyResult.NoE2e, mine.appKey(KeyPurpose.APP))
        val custody = phone.host.custody.startEncryption(RecoveryCode.generate())
        phone.custody.locked = true
        // R36 (FW-01): Fluid Weather ha `sync.data` oltre a `sync.backup`; MyCloud Gallery no.
        val gallery = client(provider, Gallery).also { it.refresh() }
        assertEquals(AppKeyResult.NotAllowed, gallery.appKey(KeyPurpose.APP))
        assertTrue(other.appKey(KeyPurpose.APP) is AppKeyResult.Ok)
        assertTrue(other.appKey(KeyPurpose.BACKUP) is AppKeyResult.Ok)
        val returned = (mine.appKey(KeyPurpose.APP) as AppKeyResult.Ok).currentKey
        assertArrayEquals(custody.appKeys(AiPackage, AppKeyPurpose.APP).keys.getValue(1), returned)
        assertFalse(returned.contentEquals((other.appKey(KeyPurpose.APP) as AppKeyResult.Ok).currentKey))
        assertFalse(returned.contentEquals(custody.appKeys(AppPolicy.STORE, AppKeyPurpose.APP).keys.getValue(1)))
        assertTrue(server.requests.any { it.path == "/v1/apps/$AiPackage/token" })
    }

    @Test
    fun voluntaryExitKeepsPlacesAndRemoteExitWipesPlacesAndCancelsBackup() = runBlocking {
        val server = HubTestServer()
        val phone = TestPhone(app, folder.newFolder(), server, this)
        val host = phone.host
        app.testHost = host
        phone.signIn()
        host.custody.startEncryption(RecoveryCode.generate())
        val place = Place("home", "Home", Place.HOME, 43.0, 11.0)
        host.placesStore.put(null, place)
        host.placesStore.setAccess(WeatherPackage, PlaceAccess.READ)
        host.controller.refreshProfile()
        host.session.signOut()
        assertEquals(listOf(place), host.placesStore.all())
        assertEquals(PlaceAccess.READ, host.placesStore.decision(WeatherPackage))
        assertFalse(phone.schedule.last())
        assertFalse(phone.notifications.flatten().contains("wiped"))
        assertNull(host.controller.state.value.profile)
        assertFalse(host.keyring.hasCustody)

        phone.signIn(SecondDevice, expiresIn = 0)
        server.revoked = true
        assertThrows(dev.antigravity.fluidengine.account.host.server.AccountServerException::class.java) {
            runBlocking { host.session.storeToken() }
        }
        assertEquals(HostSession.SignedOut, host.session.state.value)
        assertTrue(host.placesStore.all().isEmpty())
        assertNull(host.placesStore.decision(WeatherPackage))
        assertFalse(phone.schedule.last())
        assertTrue(phone.notifications.contains(listOf("state", "wiped")))
    }

    private companion object {
        const val Stranger = 19001
        const val Shared = 19002
        const val Weather = 19003
        const val Ai = 19004
        const val Gallery = 19005
        const val WeatherPackage = "dev.pampa.fluidweather"
        const val AiPackage = "dev.pampa.pampai"
    }
}
