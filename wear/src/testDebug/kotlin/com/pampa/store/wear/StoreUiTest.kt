package com.pampa.store.wear

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import com.pampa.store.wear.protocol.Offer
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.ReleaseChannel
import com.pampa.store.wear.protocol.WearIds
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.AppScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicyProvider
import dev.antigravity.fluidengine.wear.theme.FluidWearTheme
import com.pampa.store.wear.protocol.Catalog
import com.pampa.store.wear.protocol.CatalogEntry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "it-rIT-round-watch")
class StoreUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun confermaPiccola200() = confirmation(192, LayoutDirection.Ltr)
    @Test fun confermaGrandeRtl200() = confirmation(240, LayoutDirection.Rtl)

    private fun confirmation(size: Int, direction: LayoutDirection) {
        var confirmed = false
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides direction,
            ) {
                Box(Modifier.size(size.dp)) {
                    FluidWearTheme {
                        FluidMotionPolicyProvider {
                            AppScaffold {
                                ConfirmationScreen("Fluidify", "2.7", InstallKind.ADOPTION, false, { confirmed = true }, {})
                            }
                        }
                    }
                }
            }
        }
        val list = compose.onNode(hasScrollAction())
        for (text in listOf("Fluidify", "2.7", "dati")) {
            list.performScrollToNode(hasText(text, substring = true))
            compose.onNodeWithText(text, substring = true).assertExists()
        }
        val button = hasClickAction() and hasContentDescription("Fluidify", substring = true) and
            hasContentDescription("2.7", substring = true) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        list.performScrollToNode(button)
        assertFalse(confirmed)
        compose.onNode(button).assertIsEnabled().performClick()
        compose.runOnIdle { assertTrue(confirmed) }
    }

    @Test
    @Config(qualifiers = "en-rUS-round-watch")
    fun ilCatalogoAl200PermetteLaRichiestaEsplicita() {
        val app = CatalogEntry("meteo", "dev.pampa.fluidweather.debug", "FluidWeather", "2.0", 2, 1024)
        var requested: CatalogEntry? = null
        home(StoreState(catalog = Catalog(listOf(app), "r"), allowed = true), { requested = it }, {})
        tap(hasText("Catalog"))
        tap(hasText(app.name))
        compose.runOnIdle { assertNull(requested) }
        tap(hasContentDescription("Install FluidWeather 2.0"))
        compose.runOnIdle { assertEquals(app, requested) }
    }

    private val weather = CatalogEntry("meteo", "dev.pampa.fluidweather.debug", "FluidWeather", "2.0", 2, 1024)
    private val offer = Offer(WearIds.newOperationId(), WearIds.newOperationId(), weather.packageName, 2,
        "a".repeat(64), 1024, Long.MAX_VALUE, manual = true)
    private val session = InstallSession(7, "telefono", offer, "2.0", InstallKind.FIRST, 1, 0,
        Phase.CONFIRM, Long.MAX_VALUE, 0)

    @Test fun lavvisoRestaAccantoAlToccoEdEAnnunciatoConIlNome() {
        val state = mutableStateOf(StoreState(allowed = true, catalog = Catalog(listOf(weather), "r")))
        home(state.value, { state.value = state.value.copy(notices = mapOf(weather.packageName to Reason.NETWORK)) },
            {}, current = { state.value }, dismiss = { state.value = state.value.copy(notices = state.value.notices - it) })
        tap(hasText("Catalogo"))
        tap(hasText(weather.name))
        tap(hasContentDescription("Installa FluidWeather 2.0"))
        val alert = hasText("FluidWeather", substring = true) and hasText("telefono", substring = true) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        compose.onNode(alert).assertIsDisplayed()
        tap(hasContentDescription("Nascondi avviso per FluidWeather"))
        compose.onNode(alert).assertDoesNotExist()
        compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Installa FluidWeather 2.0"))
    }

    @Test fun unAvvisoNonNascondeLAggiornamento() {
        var requested = false
        home(StoreState(allowed = true, catalog = Catalog(listOf(weather), "r"), notices = mapOf(weather.packageName to Reason.SPACE)),
            { requested = true }, {})
        tap(hasText("Catalogo"))
        tap(hasText(weather.name))
        compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Nascondi avviso per FluidWeather"))
        tap(hasContentDescription("Installa FluidWeather 2.0"))
        compose.runOnIdle { assertTrue(requested) }
    }

    @Test fun laSchedaDistingueIlCanaleMostratoDallaSceltaEsplicita() {
        val beta = weather.copy(version = "3-beta", channel = ReleaseChannel.BETA)
        home(StoreState(allowed = true, catalog = Catalog(listOf(beta), "rev"),
            channels = mapOf(beta.packageName to ReleaseChannel.STABLE)), {}, {})
        tap(hasText("Catalogo"))
        tap(hasText(beta.name))
        val list = compose.onNode(hasScrollAction())
        list.performScrollToNode(hasText("Versione 3-beta · Beta"))
        list.performScrollToNode(hasContentDescription("Installa FluidWeather · Stabile"))
        list.performScrollToNode(hasText("Canale") and hasText("Stabile"))
    }

    @Test fun esitoRimovibileAncheConTestoGrande() {
        home(StoreState(allowed = true, notices = mapOf(weather.packageName to null)), {}, {})
        tap(hasContentDescription("Nascondi avviso per FluidWeather"))
    }

    @Test fun proponeLeNotificheAllaConfermaSenzaBloccarla() {
        var requested = false
        home(StoreState(allowed = true, sessions = listOf(session)), {}, {}, notifications = { requested = true })
        tap(hasText("Serve la conferma"))
        tap(hasText("Attiva notifiche"))
        compose.runOnIdle { assertTrue(requested) }
        tap(hasContentDescription("Continua su Android", substring = true))
    }

    @Test fun aggiornamentiAutomaticiHannoRuoloEStato() {
        var enabled = false
        home(StoreState(allowed = true), {}, { enabled = it })
        tap(hasText("Impostazioni"))
        val toggle = hasText("Aggiornamenti automatici") and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        compose.onNode(hasScrollAction()).performScrollToNode(toggle)
        compose.onNode(toggle).assertIsOff().performClick()
        compose.runOnIdle { assertTrue(enabled) }
    }

    private fun tap(matcher: SemanticsMatcher) {
        compose.onNode(hasScrollAction()).performScrollToNode(matcher)
        compose.onNode(matcher).assertHasClickAction().performClick()
    }

    private fun home(state: StoreState, request: (CatalogEntry) -> Unit, automatic: (Boolean) -> Unit,
        current: () -> StoreState = { state }, notifications: () -> Unit = {}, dismiss: (String) -> Unit = {}) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Box(Modifier.size(192.dp)) {
                    FluidWearTheme {
                        FluidMotionPolicyProvider {
                            AppScaffold {
                                StoreContent(current(), null, {}, request, {}, automatic, { _, _ -> }, {}, {}, notifications, dismiss)
                            }
                        }
                    }
                }
            }
        }
    }
}
