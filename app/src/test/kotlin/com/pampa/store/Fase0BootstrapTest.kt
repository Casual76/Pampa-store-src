package com.pampa.store

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.foundation.EngineBuild
import dev.antigravity.fluidengine.people.chat.PeopleChatOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Fase0BootstrapTest {

    @Test
    fun mergedManifestInstantiatesStoreApplicationDisablesBackupAndInitializesWorkManager() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        assertTrue(
            "Il manifest fuso deve dichiarare PampaStoreApplication, trovato ${app.javaClass.name}",
            app is PampaStoreApplication,
        )
        assertTrue(app is Configuration.Provider)
        val flags = app.applicationInfo.flags
        assertEquals(
            "android:allowBackup deve essere false nel manifest fuso",
            0,
            flags and ApplicationInfo.FLAG_ALLOW_BACKUP,
        )
        val pkgInfo = app.packageManager.getPackageInfo(
            app.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS,
        )
        val permissions = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertFalse("RECORD_AUDIO non deve entrare nell'APK", android.Manifest.permission.RECORD_AUDIO in permissions)
        val providers = pkgInfo.providers?.map { it.name }.orEmpty()
        assertFalse("FirebaseInitProvider deve essere rimosso", providers.any { it.contains("FirebaseInitProvider") })

        // WorkManager si inizializza on-demand tramite PampaStoreApplication.workManagerConfiguration.
        assertNotNull(WorkManager.getInstance(app))
    }

    @Test
    fun accountBaseUrlSupportsProductionDefaultAndCustomOverride() {
        assertEquals(
            "https://account.pampa-apps.com",
            StoreBuildConfig.resolveAccountBaseUrl(null),
        )
        assertEquals(
            "https://account.pampa-apps.com",
            StoreBuildConfig.resolveAccountBaseUrl("   "),
        )
        assertEquals(
            "https://staging.pampa-apps.com",
            StoreBuildConfig.resolveAccountBaseUrl("  https://staging.pampa-apps.com/  "),
        )
        val configured = BuildConfig.ACCOUNT_BASE_URL.trim().trimEnd('/')
        assertTrue(
            "ACCOUNT_BASE_URL deve essere configurato con schema HTTPS",
            configured.startsWith("https://", ignoreCase = true),
        )
        val expectedNormalized = "https://" + configured.substringAfter("://")
        val effective = StoreBuildConfig.resolveAccountBaseUrl(BuildConfig.ACCOUNT_BASE_URL)
        assertEquals(
            "ACCOUNT_BASE_URL configurato deve essere accettato senza ripiegare su un altro endpoint",
            expectedNormalized,
            effective,
        )
    }

    @Test
    fun engine40R35AndAccountContractsAreWiredWithSafeDefaults() {
        assertTrue(
            "Attesa versione Engine 4.x, trovata ${EngineBuild.VERSION}",
            EngineBuild.VERSION.startsWith("4."),
        )
        assertFalse("I gruppi Chat devono restare spenti di serie", PeopleChatOptions().groups)
        assertTrue(AppPolicy.DEFAULT.containsKey(AppPolicy.STORE))
    }
}
