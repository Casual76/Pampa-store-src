package com.pampa.store

import android.app.Application
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.account.BlockedRow
import com.pampa.store.account.ChatSignInStore
import com.pampa.store.account.FirebasePushBackend
import com.pampa.store.account.FirstDevice
import com.pampa.store.account.MailPackage
import com.pampa.store.account.PeopleView
import com.pampa.store.account.RecordingPoll
import com.pampa.store.account.RequestRow
import com.pampa.store.account.StoreAccountHost
import com.pampa.store.account.StoreAccountState
import com.pampa.store.account.StoreFcmConfig
import com.pampa.store.account.firebaseApps
import com.pampa.store.account.StorePushManager
import com.pampa.store.account.TestAccount
import com.pampa.store.ui.StoreThirdPartyLicenses
import dev.antigravity.fluidengine.account.AccountChatCapabilities
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.chat.ChatPushState
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import dev.antigravity.fluidengine.account.host.server.SessionKind
import dev.antigravity.fluidengine.qr.FluidQrLicenses
import dev.antigravity.fluidengine.ui.fluid.FluidEngineLicenses
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StoreSecurityHardeningTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun mergedManifestRequiresTlsAndPreservesOnlyTheIntendedIpcEntrypoints() {
        app.assets.openXmlResourceParser("AndroidManifest.xml").use { xml ->
            xml.advanceTo("application")
            assertFalse(xml.getAttributeBooleanValue(ANDROID_NS, "allowBackup", true))
            assertFalse(xml.getAttributeBooleanValue(ANDROID_NS, "usesCleartextTraffic", true))
            assertEquals(R.xml.backup_rules, xml.getAttributeResourceValue(ANDROID_NS, "fullBackupContent", 0))
            assertEquals(R.xml.data_extraction_rules, xml.getAttributeResourceValue(ANDROID_NS, "dataExtractionRules", 0))

            xml.advanceTo("provider", "com.pampa.store.pampai.StoreToolHostProvider")
            assertNull(xml.getAttributeValue(ANDROID_NS, "permission"))

            xml.advanceTo("provider", "com.pampa.store.account.StoreAccountHostProvider")
            assertNull(xml.getAttributeValue(ANDROID_NS, "permission"))
        }

        val pkg = app.packageManager.getPackageInfo(
            app.packageName,
            PackageManager.GET_PROVIDERS or PackageManager.GET_ACTIVITIES or
                PackageManager.GET_META_DATA or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS,
        )

        val exportedActivities = pkg.activities.orEmpty().filter { it.exported }.associate { it.name to it.permission }
        val expectedActivities = when (BuildConfig.BUILD_TYPE) {
            "debug" -> expectedDebugExportedActivities
            "release" -> expectedReleaseExportedActivities
            else -> error("Variante inattesa: ${BuildConfig.BUILD_TYPE}")
        }
        assertEquals(expectedActivities, exportedActivities)

        val exportedProviders = pkg.providers.orEmpty().filter { it.exported }
            .associate { it.name to Pair(it.readPermission, it.writePermission) }
        assertEquals(expectedExportedProviders, exportedProviders)

        val exportedServices = pkg.services.orEmpty().filter { it.exported }.associate { it.name to it.permission }
        assertEquals(expectedExportedServices, exportedServices)

        val exportedReceivers = pkg.receivers.orEmpty().filter { it.exported }.associate { it.name to it.permission }
        assertEquals(expectedExportedReceivers, exportedReceivers)

        val account = pkg.providers!!.single { it.name == "com.pampa.store.account.StoreAccountHostProvider" }
        assertEquals("${app.packageName}.account", account.authority)
        assertEquals(1, account.metaData.getInt("dev.pampa.account.HOST"))

        val tool = pkg.providers!!.single { it.name == "com.pampa.store.pampai.StoreToolHostProvider" }
        assertEquals("${app.packageName}.ai.tools", tool.authority)
        assertEquals(1, tool.metaData.getInt("dev.antigravity.fluidengine.ai.TOOL_HOST"))

        val open = pkg.activities!!.single { it.name == StoreOpenActivity::class.java.name }
        assertEquals(ActivityInfo.LAUNCH_MULTIPLE, open.launchMode)

        assertFalse(pkg.providers!!.any { it.name == "com.google.firebase.provider.FirebaseInitProvider" })
        if (!BuildConfig.GOOGLE_LIBRARIES) {
            val parts = pkg.activities.orEmpty().toList() + pkg.services.orEmpty() + pkg.receivers.orEmpty() + pkg.providers.orEmpty()
            assertEquals(emptyList<String>(), parts.map { it.name }.filter(::isGoogleLibrary))
            return
        }
        val meta = checkNotNull(pkg.applicationInfo?.metaData)
        assertFalse(meta.getBoolean("firebase_messaging_auto_init_enabled", true))
        assertFalse(meta.getBoolean("firebase_analytics_collection_enabled", true))
        assertFalse(meta.getBoolean("firebase_messaging_notification_delegation_enabled", true))

        val push = pkg.services!!.single { it.name == "dev.antigravity.fluidengine.push.PampaFcmService" }
        assertFalse(push.exported)
        assertFalse(push.directBootAware)
    }

    @Test
    fun releaseMergedManifestMatchesStrictExportAllowlist() {
        val manifest = File("build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml")
        assumeTrue("Eseguire :app:processReleaseManifest / :app:assembleRelease per verificare il manifest release", manifest.isFile)

        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(manifest)
        val application = doc.getElementsByTagName("application").item(0) as Element
        assertEquals("false", application.androidAttr("allowBackup"))
        assertEquals("false", application.androidAttr("usesCleartextTraffic"))
        assertEquals("@xml/backup_rules", application.androidAttr("fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", application.androidAttr("dataExtractionRules"))
        assertNotEquals("true", application.androidAttr("debuggable"))

        fun exportedMap(tag: String): Map<String, String?> =
            application.directChildren(tag)
                .filter { it.androidAttr("exported") == "true" }
                .associate { checkNotNull(it.androidAttr("name")) to it.androidAttr("permission") }

        assertEquals(expectedReleaseExportedActivities, exportedMap("activity"))
        assertEquals(expectedExportedServices, exportedMap("service"))
        assertEquals(expectedExportedReceivers, exportedMap("receiver"))

        val exportedProviders = application.directChildren("provider")
            .filter { it.androidAttr("exported") == "true" }
        assertEquals(
            expectedExportedProviders.keys,
            exportedProviders.map { checkNotNull(it.androidAttr("name")) }.toSet(),
        )
        exportedProviders.forEach { provider ->
            val name = provider.androidAttr("name")
            assertNull("$name non deve dichiarare android:permission", provider.androidAttr("permission"))
            assertNull("$name non deve dichiarare readPermission", provider.androidAttr("readPermission"))
            assertNull("$name non deve dichiarare writePermission", provider.androidAttr("writePermission"))
        }

        val allProviders = application.directChildren("provider").mapNotNull { it.androidAttr("name") }
        assertFalse("FirebaseInitProvider presente nel manifest release", "com.google.firebase.provider.FirebaseInitProvider" in allProviders)

        val open = application.directChildren("activity")
            .single { it.androidAttr("name") == StoreOpenActivity::class.java.name }
        assertEquals("standard", open.androidAttr("launchMode"))

        if (!BuildConfig.GOOGLE_LIBRARIES) {
            val text = manifest.readText()
            assertEquals(emptyList<String>(), GoogleLibraries.filter { it in text })
            return
        }
        val appMeta = application.directChildren("meta-data")
            .associate { checkNotNull(it.androidAttr("name")) to it.androidAttr("value") }
        assertEquals("false", appMeta["firebase_messaging_auto_init_enabled"])
        assertEquals("false", appMeta["firebase_analytics_collection_enabled"])
        assertEquals("false", appMeta["firebase_messaging_notification_delegation_enabled"])

        val fcm = application.directChildren("service")
            .single { it.androidAttr("name") == "dev.antigravity.fluidengine.push.PampaFcmService" }
        assertEquals("false", fcm.androidAttr("exported"))
        assertEquals("false", fcm.androidAttr("directBootAware"))
    }

    /** Finché l'engine porta codice GPL di altri, la build che si pubblica non può unirlo a librerie non libere: nemmeno spente. */
    @Test
    fun theStoreCarriesNoNonFreeGoogleLibrary() {
        assumeFalse(BuildConfig.GOOGLE_LIBRARIES)
        val found = listOf(
            "com.google.android.gms.common.GoogleApiAvailability", "com.google.android.gms.wearable.Wearable",
            "com.google.android.gms.tasks.Task", "com.google.firebase.FirebaseApp", "com.google.firebase.messaging.FirebaseMessagingService",
            "com.google.android.libraries.identity.googleid.GoogleIdTokenCredential",
            "androidx.credentials.playservices.CredentialProviderPlayServicesImpl",
        ).filter { runCatching { Class.forName(it, false, javaClass.classLoader) }.isSuccess }
        assertEquals(emptyList<String>(), found)
        assertEquals("", BuildConfig.GOOGLE_WEB_CLIENT_ID)
        assertEquals(StoreFcmConfig("", "", "", ""), StoreFcmConfig.fromBuildConfig())
        assertEquals(emptyList<String>(), StoreThirdPartyLicenses.filter { "Google LLC" in it.author || "section 7" in it.licence || "§ 7" in it.name }.map { it.name })
    }

    private fun isGoogleLibrary(name: String) = GoogleLibraries.any(name::startsWith)

    @Test
    fun packagedBackupRulesExcludeAllStorageFromCloudDeviceAndCrossPlatformTransfer() {
        val legacy = parseExcludes(R.xml.backup_rules, "full-backup-content")
        assertEquals(mapOf("full-backup-content" to allStorageDomains), legacy)
        val modern = parseExcludes(R.xml.data_extraction_rules, "data-extraction-rules")
        assertEquals(
            mapOf(
                "cloud-backup" to allStorageDomains,
                "device-transfer" to allStorageDomains,
                "cross-platform-transfer:ios" to allStorageDomains,
            ),
            modern,
        )
    }

    @Test
    fun licensesCoverRequiredThirdPartyNoticesAndSection7() {
        val combined = FluidEngineLicenses + FluidQrLicenses + StoreThirdPartyLicenses
        val names = combined.map { it.name }
        assertTrue(names.any { it.contains("LibrePods") })
        assertTrue(names.any { it.contains("ZXing") })
        assertTrue(names.any { it.contains("CameraX") })
        assertTrue(names.any { it.contains("Bouncy Castle") })
        assertTrue(names.any { it.contains("OkHttp") })
        assertTrue(names.any { it.contains("SLF4J") })
        if (!BuildConfig.GOOGLE_LIBRARIES) return
        assertTrue(names.any { it.contains("Google Play services") })
        val section7 = combined.single { it.name.contains("GPL-3.0 § 7") }
        assertTrue(section7.url.endsWith("LICENSES/Permesso-librerie-Google.md"))
        assertTrue(section7.role.contains("Pampa Store"))
        assertTrue(section7.role.contains("LibrePods"))
    }

    @Test
    fun productionNegotiationAdvertisesChatAndSealsWithoutGroups() = runBlocking {
        val host = StoreAccountHost.create(app)
        try {
            val reply = host.protocol.handle(MailPackage, AccountProtocol.METHOD_NEGOTIATE, null)
            val capabilities = reply.getValue("capabilities").jsonArray.map { it.jsonPrimitive.content }
            assertTrue(AccountChatCapabilities.CHAT in capabilities)
            assertTrue(AccountChatCapabilities.SEAL in capabilities)
            assertFalse(AccountChatCapabilities.GROUPS in capabilities)
            assertFalse(host.people.chat.value.groups)
        } finally {
            host.scope.cancel()
        }
    }

    @Test
    fun accountEndpointFallsBackToProductionForCleartextAndInvalidAuthorities() {
        listOf(
            null, " ", "http://account.example", "http://127.0.0.1:8080", "//account.example",
            "https:///account.example", "https://bad_host.example", "https://-bad.example",
            "https://account..example", "https://account.example:", "https://account.example:65536",
            "https://user@account.example", "https://account.example?query", "https://account.example#fragment",
        ).forEach { input ->
            assertEquals(input, StoreBuildConfig.DEFAULT_ACCOUNT_BASE_URL, StoreBuildConfig.resolveAccountBaseUrl(input))
        }
        assertEquals(
            "https://staging.example:8443/account",
            StoreBuildConfig.resolveAccountBaseUrl("  HTTPS://staging.example:8443/account/ "),
        )
    }

    @Test
    fun emptyFcmConfigUsesPollingEvenWhenSignedInAndNeverInitializesFirebase() = runBlocking {
        val config = StoreFcmConfig("", "", "", "")
        val poll = RecordingPoll()
        val push = StorePushManager(
            config, FirebasePushBackend(app), poll,
            signedIn = { HostSession.SignedIn(TestAccount, FirstDevice, "Test Person", SessionKind.FULL) },
            register = { _, _ -> error("An unconfigured backend must not register tokens") },
        )
        push.sync()
        push.onNewToken("test-unconfigured-token")
        assertFalse(config.complete)
        assertFalse(push.enabled)
        assertEquals(0, firebaseApps(app))
        assertEquals(ChatPushState.POLLING, push.state.value.state)
        assertTrue(poll.scheduled)
    }

    @Test
    fun diagnosticStringsRedactCredentialsAndIdentifiers() {
        val fcm = StoreFcmConfig("test-fcm-app", "test-fcm-api", "test-fcm-project", "test-fcm-sender")
        assertRedacted(fcm, fcm.appId, fcm.apiKey, fcm.projectId, fcm.senderId)

        val code = RecoveryCode.fromBytes(ByteArray(16) { (it + 1).toByte() })
        val account = StoreAccountState(
            activeRecoveryCode = code,
            profile = buildJsonObject { put("accessToken", "test-access-token"); put("key", "test-private-key") },
            credentialNotice = "test-credential-detail",
        )
        assertRedacted(account, code.display, code.display.replace("-", ""), code.auth,
            "test-access-token", "test-private-key", "test-credential-detail")

        val people = PeopleView(
            name = "test-person-name", code = "test-person-code", mineral = "test-person-mineral",
            requests = listOf(RequestRow(1, "test-request-name", "test-request-code", "test-greeting", 0, "test-mineral")),
            blocked = listOf(BlockedRow("test-blocked-mailbox")),
        )
        assertRedacted(people, "test-person-name", "test-person-code", "test-person-mineral", "test-request-name",
            "test-request-code", "test-greeting", "test-mineral", "test-blocked-mailbox")

        val signIn = ChatSignInStore.Entry(TestAccount, FirstDevice, "test-chat-sign-in-tag")
        assertRedacted(signIn, signIn.accountId, signIn.deviceId, signIn.tag)
    }

    private fun assertRedacted(value: Any, vararg sensitiveValues: String) {
        val diagnostic = value.toString()
        assertFalse("${value.javaClass.simpleName} exposes sensitive data", sensitiveValues.any {
            diagnostic.contains(it, ignoreCase = true)
        })
    }

    private fun parseExcludes(resource: Int, expectedRoot: String): Map<String, Set<String>> =
        app.resources.getXml(resource).use { xml ->
            xml.advanceTo(expectedRoot)
            val sections = mutableMapOf<String, MutableSet<String>>()
            var section = expectedRoot
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != XmlPullParser.START_TAG) continue
                when (xml.name) {
                    "cloud-backup", "device-transfer" -> {
                        assertEquals(2, xml.depth)
                        section = xml.name
                        assertNull(sections.put(section, mutableSetOf()))
                    }
                    "cross-platform-transfer" -> {
                        assertEquals(2, xml.depth)
                        val platform = checkNotNull(xml.getAttributeValue(null, "platform"))
                        section = "cross-platform-transfer:$platform"
                        assertNull(sections.put(section, mutableSetOf()))
                    }
                    "exclude" -> {
                        assertEquals(if (section == expectedRoot) 2 else 3, xml.depth)
                        assertEquals(".", xml.getAttributeValue(null, "path"))
                        val domain = checkNotNull(xml.getAttributeValue(null, "domain"))
                        assertTrue(sections.getOrPut(section) { mutableSetOf() }.add(domain))
                    }
                    else -> fail("Unexpected backup rule: ${xml.name}")
                }
            }
            sections
        }

    private fun XmlResourceParser.advanceTo(tag: String, androidName: String? = null) {
        while (next() != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG && name == tag &&
                (androidName == null || getAttributeValue(ANDROID_NS, "name") == androidName)
            ) return
        }
        fail("Missing $tag ${androidName.orEmpty()}")
    }

    private fun Element.androidAttr(localName: String): String? =
        getAttributeNS(ANDROID_NS, localName).takeIf { it.isNotEmpty() }

    private fun Element.directChildren(tag: String): List<Element> =
        (0 until childNodes.length)
            .map { childNodes.item(it) }
            .filterIsInstance<Element>()
            .filter { it.tagName == tag }

    private companion object {
        val GoogleLibraries = listOf("com.google.android.", "com.google.firebase", "com.google.mlkit", "com.google.ar.", "dev.antigravity.fluidengine.push")
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        val allStorageDomains = setOf(
            "root", "file", "database", "sharedpref", "external",
            "device_root", "device_file", "device_database", "device_sharedpref",
        )
        val expectedReleaseExportedActivities: Map<String, String?> = mapOf(
            "com.pampa.store.MainActivity" to null,
            "com.pampa.store.StoreOpenActivity" to null,
        )
        val expectedDebugExportedActivities: Map<String, String?> = expectedReleaseExportedActivities + mapOf(
            "androidx.activity.ComponentActivity" to null,
            "androidx.compose.ui.tooling.PreviewActivity" to null,
        )
        val expectedExportedProviders: Map<String, Pair<String?, String?>> = mapOf(
            "com.pampa.store.account.StoreAccountHostProvider" to (null to null),
            "com.pampa.store.pampai.StoreToolHostProvider" to (null to null),
        )
        val expectedExportedServices: Map<String, String?> = mapOf(
            "androidx.work.impl.background.systemjob.SystemJobService" to
                "android.permission.BIND_JOB_SERVICE",
        ) + if (BuildConfig.GOOGLE_LIBRARIES) mapOf(
            "com.pampa.store.watch.PhoneWatchListener" to null,
            "com.google.android.gms.auth.api.signin.RevocationBoundService" to
                "com.google.android.gms.auth.api.signin.permission.REVOCATION_NOTIFICATION",
        ) else emptyMap()
        val expectedExportedReceivers: Map<String, String?> = mapOf(
            "dev.antigravity.fluidengine.account.PampaAccountChangedReceiver" to null,
            "androidx.work.impl.diagnostics.DiagnosticsReceiver" to "android.permission.DUMP",
            "androidx.profileinstaller.ProfileInstallReceiver" to "android.permission.DUMP",
        ) + if (BuildConfig.GOOGLE_LIBRARIES) {
            mapOf("com.google.firebase.iid.FirebaseInstanceIdReceiver" to "com.google.android.c2dm.permission.SEND")
        } else emptyMap()
    }
}
