package com.pampa.store.watch.adb

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.pampa.store.ComposeHostRule
import com.pampa.store.data.AppThemeMode
import com.pampa.store.data.StorePreferences
import com.pampa.store.ui.PampaTheme
import com.pampa.store.ui.WatchInstallScreen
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
class WatchInstallScreenTest {
    @get:Rule(order = 0) val host = ComposeHostRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun `testo doppio campi e consenso in chiaro`() = verify(false)

    @Test @Config(qualifiers = "ar-ldrtl-w360dp-h800dp-mdpi")
    fun `testo doppio campi e consenso in scuro RTL`() = verify(true)

    @Test @Config(sdk = [30])
    fun `prima di Android 12 mostra il requisito e non offre la preparazione`() {
        compose.setContent {
            PampaTheme(StorePreferences()) {
                FluidScreenSurface {
                    WatchInstallScreen(AdbState(), emptyList(), {}, { _, _ -> }, {}, {}, {}, {})
                }
            }
        }
        compose.onNodeWithText("Serve un telefono con Android 12 o successivo", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Prepara").assertDoesNotExist()
    }

    @Test @Config(sdk = [31])
    fun `Android 12 offre la preparazione`() {
        var started = false
        compose.setContent {
            PampaTheme(StorePreferences()) {
                FluidScreenSurface {
                    WatchInstallScreen(AdbState(), emptyList(), { started = true }, { _, _ -> }, {}, {}, {}, {})
                }
            }
        }
        compose.onNodeWithText("Prepara").performClick()
        assertTrue(started)
    }

    private fun verify(rtl: Boolean) {
        val state = mutableStateOf(AdbState(Step.Ready))
        var consent: Boolean? = null
        var paired = false
        var cancelled = false
        var restart = false
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                PampaTheme(StorePreferences(themeMode = (if (rtl) AppThemeMode.DARK else AppThemeMode.LIGHT).name)) {
                    FluidScreenSurface {
                        WatchInstallScreen(state.value, emptyList(), { restart = true }, { _, _ -> paired = true }, {},
                            { consent = it }, { cancelled = true }, {})
                    }
                }
            }
        }
        fun show(tag: String): SemanticsNodeInteraction {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(tag))
            return compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }
        show("watch-status").assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        show("watch-pair").performClick()
        assertFalse(paired)
        show("watch-address")
        show("watch-code")
        compose.runOnIdle { state.value = AdbState(Step.Port, WatchAdbFailure.NotFound, "192.168.1.40") }
        show("watch-port").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        compose.onNodeWithTag("watch-code").assertDoesNotExist()
        compose.runOnIdle { state.value = AdbState(Step.Confirm, model = "Watch7") }
        show("watch-confirm").performClick()
        assertEquals(false, consent)
        val message = compose.activity.getString(com.pampa.store.R.string.watch_consent)
        show("watch-consent").assert(hasContentDescription(message, substring = true)).performClick()
        show("watch-confirm").performClick()
        assertEquals(true, consent)
        compose.runOnIdle { state.value = AdbState(Step.Installing) }
        show("watch-cancel").performClick()
        assertTrue(cancelled)
        compose.runOnIdle { state.value = AdbState(Step.Done) }
        show("watch-another").performClick()
        assertTrue(restart)
    }
}
