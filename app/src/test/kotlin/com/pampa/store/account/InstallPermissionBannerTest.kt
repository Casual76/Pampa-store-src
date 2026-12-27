package com.pampa.store.account

import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.ComposeHostRule
import com.pampa.store.R
import com.pampa.store.StoreEngineFixture
import com.pampa.store.data.storeDataStore
import com.pampa.store.fixtureApp
import com.pampa.store.ui.PampaStoreApp
import com.pampa.store.viewmodel.StoreViewModel
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** L'avviso del permesso nello Store vero, sulla pagina dov'è chi tocca: si legge, e il suo tasto porta alla pagina di Android. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "it-w400dp-h900dp-mdpi", application = AccountTestApplication::class)
class InstallPermissionBannerTest {
    @get:Rule(order = 0) val composeHost = ComposeHostRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<AccountTestApplication>()

    @Before
    fun setup() {
        runBlocking { app.storeDataStore.edit { it.clear() } }
        FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = false)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
    }

    @After
    fun cleanup() = FluidGlassDiagnostics.resetForTesting()

    @Test
    fun theNoticeHasTheButtonThatOpensTheRightPage() {
        val meteo = fixtureApp("meteo")
        StoreEngineFixture(app, listOf(meteo)).use { fixture ->
            runBlocking { withTimeout(10_000) { fixture.engine.uiState.first { it.catalogChecked } } }
            val model = StoreViewModel(app, fixture.engine)
            compose.setContent { PampaStoreApp(viewModel = model, accountHost = null) }
            compose.waitForIdle()
            compose.runOnIdle { model.installApp(meteo.id, null) }
            val button = hasText(app.getString(R.string.permission_open))
            compose.waitUntil(10_000) { compose.waitForIdle(); compose.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, compose.onAllNodes(hasText(app.getString(R.string.permission_needed_resume), substring = true)).fetchSemanticsNodes().size)
            compose.onNode(button).performClick()
            compose.waitForIdle()
            val page = shadowOf(app).nextStartedActivity
            assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, page.action)
            assertEquals("package:${app.packageName}", page.dataString)
        }
    }
}
