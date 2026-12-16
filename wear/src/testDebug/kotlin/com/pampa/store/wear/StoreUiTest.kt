package com.pampa.store.wear

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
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
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides direction,
            ) {
                Box(Modifier.size(size.dp)) {
                    FluidWearTheme {
                        FluidMotionPolicyProvider {
                            AppScaffold {
                                ConfirmationScreen("Fluidify", "2.7", InstallKind.ADOPTION, false, {}, {})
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
        compose.onNode(button).assertIsEnabled().performClick()
    }
}
