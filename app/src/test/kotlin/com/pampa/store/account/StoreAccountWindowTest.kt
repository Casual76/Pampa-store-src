package com.pampa.store.account

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.ComposeHostRule
import com.pampa.store.StoreOpenActivity
import com.pampa.store.data.StorePreferences
import com.pampa.store.ui.HubPage
import com.pampa.store.ui.PampaStoreApp
import com.pampa.store.ui.PampaTheme
import com.pampa.store.ui.RecoveryCodePage
import com.pampa.store.ui.TransferPage
import com.pampa.store.viewmodel.StoreViewModel
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountSections
import dev.antigravity.fluidengine.account.host.PlaceAccess
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.security.FluidAppLockTags
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.vault.FluidVault
import dev.antigravity.fluidengine.vault.MemoryVaultKeystore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "it-w400dp-h900dp-mdpi", application = AccountTestApplication::class)
class StoreAccountWindowTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule(order = 0) val composeHost = ComposeHostRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var scope: CoroutineScope
    private lateinit var phone: TestPhone
    private val app get() = ApplicationProvider.getApplicationContext<AccountTestApplication>()

    @Before
    fun setup() {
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

    @Test
    fun realRecoveryAndQrPagesHoldTheSecureWindowAndReleaseItOnExit() {
        phone.signIn()
        var page by mutableStateOf(1)
        compose.setContent {
            PampaTheme(StorePreferences()) {
                val host = phone.host
                val session by host.session.state.collectAsState()
                val state by host.controller.state.collectAsState()
                val hub = HubPage(host, session, state, compose.activity, null, rememberCoroutineScope(), {}, {})
                when (page) {
                    1 -> RecoveryCodePage(hub)
                    2 -> TransferPage(hub)
                }
            }
        }
        fun secure(): Boolean = compose.runOnIdle {
            compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        }

        assertTrue(secure())
        compose.runOnIdle { page = 2 }
        assertTrue(secure())
        compose.runOnIdle { page = 0 }
        assertFalse(secure())
    }

    @Test
    fun pampaStoreAppUsesTheRealAppLock() {
        val vault = FluidVault.create(folder.newFolder(), MemoryVaultKeystore())
        val lock = compose.runOnIdle { FluidAppLock(app, vault) }
        val model = StoreViewModel(app)
        compose.setContent { PampaStoreApp(viewModel = model, appLock = lock, accountHost = phone.host) }
        val configure = CoroutineScope(Dispatchers.Main.immediate).launch {
            lock.setPin(charArrayOf('1','2','3','4','5','6'))
            lock.setEnabled(true)
            lock.lock()
        }
        awaitMain { configure.isCompleted && lock.lockCount > 0 }
        try {
            compose.onNodeWithTag(FluidAppLockTags.Screen).assertExists()
            compose.runOnIdle { lock.unlock() }
            compose.waitForIdle()
            compose.onNodeWithTag(FluidAppLockTags.Unlock).assertDoesNotExist()
        } finally {
            compose.runOnIdle { lock.close() }
        }
    }

    @Test
    fun placesRequestWithoutCallerOrWithWrongSignatureIsCancelled() {
        installCallers()
        for (caller in listOf(null, "dev.pampa.fluidweather")) {
            val activity = consentRequest(caller, write = true)
            try {
                assertTrue(activity.get().isFinishing)
                assertEquals(Activity.RESULT_CANCELED, shadowOf(activity.get()).resultCode)
            } finally {
                activity.pause().stop().destroy()
            }
        }
    }

    @Test
    fun placesRequestUsesCallingPackageAndPersistsAllowAndDeny() {
        installCallers(trusted = true)
        val caller = "dev.pampa.fluidweather"
        val allow = consentRequest(caller, write = true)
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Consenti").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Consenti").performClick()
            awaitMain { allow.get().isFinishing }
            assertEquals(Activity.RESULT_OK, shadowOf(allow.get()).resultCode)
            assertEquals(PlaceAccess.READ_WRITE, phone.host.placesStore.decision(caller))
        } finally {
            allow.pause().stop().destroy()
        }
        phone.host.placesStore.forget(caller)
        val deny = consentRequest(caller, write = false)
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Non consentire").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Non consentire").performClick()
            awaitMain { deny.get().isFinishing }
            assertEquals(Activity.RESULT_OK, shadowOf(deny.get()).resultCode)
            assertEquals(PlaceAccess.NONE, phone.host.placesStore.decision(caller))
        } finally {
            deny.pause().stop().destroy()
        }
    }

    @Test
    fun placesRequestSurvivesRotationAndCancelsOnBackDismiss() {
        installCallers(trusted = true)
        val caller = "dev.pampa.fluidweather"
        val intent = Intent(AccountProtocol.ACTION_OPEN)
            .putExtra(AccountProtocol.EXTRA_SECTION, AccountSections.PLACES_REQUEST)
            .putExtra(AccountProtocol.EXTRA_PLACES_WRITE, false)
        val first = consentRequest(caller, write = false)
        val saved = android.os.Bundle()
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Consenti").fetchSemanticsNodes().isNotEmpty() }
            first.saveInstanceState(saved).pause().stop().destroy()
        } catch (t: Throwable) {
            first.pause().stop().destroy()
            throw t
        }
        val recreated = Robolectric.buildActivity(StoreOpenActivity::class.java, intent).apply {
            shadowOf(get()).setCallingPackage(caller)
            create(saved).start().resume().visible()
        }
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Consenti").fetchSemanticsNodes().isNotEmpty() }
            recreated.get().onBackPressedDispatcher.onBackPressed()
            awaitMain { recreated.get().isFinishing }
            assertEquals(Activity.RESULT_CANCELED, shadowOf(recreated.get()).resultCode)
            assertNull(phone.host.placesStore.decision(caller))
        } finally {
            recreated.pause().stop().destroy()
        }
    }

    private fun awaitMain(condition: () -> Boolean) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    private fun consentRequest(caller: String?, write: Boolean): org.robolectric.android.controller.ActivityController<StoreOpenActivity> {
        val intent = Intent(AccountProtocol.ACTION_OPEN)
            .putExtra(AccountProtocol.EXTRA_SECTION, AccountSections.PLACES_REQUEST)
            .putExtra(AccountProtocol.EXTRA_PLACES_WRITE, write)
        return Robolectric.buildActivity(StoreOpenActivity::class.java, intent).apply {
            shadowOf(get()).setCallingPackage(caller)
            create().start().resume().visible()
        }
    }

    @Suppress("DEPRECATION")
    private fun installCallers(trusted: Boolean = false) {
        val pm = shadowOf(app.packageManager)
        val appSignature = Signature(byteArrayOf(1))
        pm.installPackage(app.packageManager.getPackageInfo(app.packageName, 0).apply {
            signatures = arrayOf(appSignature)
        })
        pm.installPackage(PackageInfo().apply {
            packageName = "dev.pampa.fluidweather"
            signatures = arrayOf(if (trusted) appSignature else Signature(byteArrayOf(2)))
        })
    }
}
