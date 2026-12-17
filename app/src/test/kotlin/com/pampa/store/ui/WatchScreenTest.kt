package com.pampa.store.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pampa.store.ComposeHostRule
import com.pampa.store.R
import com.pampa.store.data.*
import com.pampa.store.watch.*
import com.pampa.store.wear.protocol.*
import dev.antigravity.fluidengine.ui.theme.FluidScreenSurface
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-mdpi", application = android.app.Application::class)
class WatchScreenTest {
    @get:Rule(order = 0) val host = ComposeHostRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun chiaroAlDuecento() = checkScreen(false)
    @Test @Config(qualifiers = "ar-ldrtl-w360dp-h800dp-mdpi")
    fun scuroAlDuecentoRTL() = checkScreen(true)

    private fun advance(seconds: Long) = org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(seconds))

    @Test fun tornareSullaPaginaRicontrollaMaNonInFilaNeDiContinuo() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        // A processo nuovo risulta occupato finché non ha letto il registro: entrando si cerca lo stesso.
        var checking = true
        var checks = 0
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { WatchRecheck({ checking }) { checks++ } }
        }
        fun back() = compose.runOnIdle {
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        assertEquals(0, checks)
        back()
        assertEquals("entrando", 1, checks)
        checking = false
        repeat(3) { back() }
        assertEquals("ritorni rapidi", 1, checks)
        advance(16)
        checking = true
        back()
        assertEquals("un controllo è già in corso", 1, checks)
        checking = false
        back()
        assertEquals("tornando", 2, checks)
    }

    /** Sul telefono vero il dito partiva quasi sempre da un pulsante e la pagina restava ferma. */
    @Test fun ilDitoCheParteDaUnPulsanteScorreLaPagina() {
        val app = watchFixture()
        val hello = Hello(WearIds.newOperationId(), "2", 2, 36, listOf("arm64-v8a"), true)
        val rows = WatchReleases(CachedCatalog(listOf(app)), WatchTrust.published).apps(hello, emptyList(), emptyMap())
        val devices = List(4) {
            val own = hello.copy(watchInstallId = WearIds.newOperationId())
            WatchDevice(WatchNode("nodo$it", "Orologio $it", true, true), Connection.READY, own, rows, emptyList())
        }
        var touched = 0
        compose.setContent {
            PampaTheme(StorePreferences()) {
                FluidScreenSurface {
                    WatchScreen(WatchState(devices, emptyList()), null, null, {}, { touched++ }, { touched++ },
                        { _, _ -> touched++ }, { _, _ -> touched++ }, { touched++ }, { _, _ -> touched++ },
                        { _, _, _ -> touched++ }, { _, _ -> touched++ })
                }
            }
        }
        val list = compose.onNode(hasScrollToIndexAction())
        fun position() = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val install = compose.activity.getString(R.string.wrist_action,
            compose.activity.getString(R.string.wrist_install), app.name, "Orologio 0")
        for (button in listOf(hasText(compose.activity.getString(R.string.wrist_refresh)), hasContentDescription(install))) {
            list.performScrollToIndex(0)
            val before = position()
            compose.onNode(button and hasClickAction()).assertIsDisplayed().performTouchInput { swipeUp(center.y, center.y - 300, 200) }
            compose.waitForIdle()
            assertTrue("$before -> ${position()}", position() > before)
        }
        assertEquals(0, touched)
    }

    private fun checkScreen(rtl: Boolean) {
        val app = watchFixture()
        val hello = Hello(WearIds.newOperationId(), "2", 2, 36, listOf("arm64-v8a"), true)
        val inventory = listOf(InventoryEntry(app.packageName, 1234567, "1.5", listOf(PUBLIC_SIGNER)))
        val rows = WatchReleases(CachedCatalog(listOf(app)), WatchTrust.published).apps(hello, inventory, emptyMap())
        val device = WatchDevice(WatchNode("node", "Galaxy", true, true), Connection.CHECKING, hello, rows, inventory)
        val op = WatchOp(hello.watchInstallId, app.id, app.packageName, WearIds.newOperationId(), Channel.STABLE,
            app.wear!!.stable!!, true, "r", Step.WAITING, Phase.AWAITING_CONFIRMATION)
        val displayed = mutableStateOf(op)
        var cancelled = false
        var installed = false
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                PampaTheme(StorePreferences(themeMode = (if (rtl) AppThemeMode.DARK else AppThemeMode.LIGHT).name)) {
                    FluidScreenSurface {
                        WatchScreen(WatchState(listOf(device), listOf(displayed.value)), app.packageName, app.name,
                            {}, {}, {}, { _, _ -> }, { _, _ -> installed = true }, {}, { watch, id ->
                                cancelled = watch == hello.watchInstallId && id == app.id
                            }, { _, _, _ -> }, { watch, appId ->
                                if (watch == op.watchId && appId == op.appId) displayed.value = displayed.value.copy(dismissed = true)
                            })
                    }
                }
            }
        }
        fun show(matcher: SemanticsMatcher): SemanticsNodeInteraction {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
            return compose.onNode(matcher).performScrollTo().assertIsDisplayed()
        }
        show(hasText("Galaxy")).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        show(hasText("1.5", substring = true))
        show(hasText(compose.activity.getString(R.string.wrist_awaiting_confirmation)))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        val label = compose.activity.getString(R.string.wrist_action,
            compose.activity.getString(R.string.action_cancel), app.name, "Galaxy")
        show(hasContentDescription(label) and hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        assertTrue(cancelled)
        assertFalse(installed)
        compose.runOnIdle { displayed.value = op.copy(step = Step.DONE, phase = Phase.FAILED, reason = Reason.NETWORK) }
        val error = hasText(compose.activity.getString(R.string.wrist_network))
        show(error).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        val hide = compose.activity.getString(R.string.wrist_action,
            compose.activity.getString(R.string.wrist_dismiss), app.name, "Galaxy")
        show(hasContentDescription(hide) and hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        compose.onNode(error).assertDoesNotExist()
        show(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
    }
}
