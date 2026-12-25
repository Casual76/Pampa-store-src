package com.pampa.store.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.pampa.store.ComposeHostRule
import com.pampa.store.R
import com.pampa.store.data.StoreUiState
import dev.antigravity.fluidengine.account.AccountProfile
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.rememberFluidScreenMetrics
import dev.antigravity.fluidengine.ui.theme.FluidScreenSurface
import org.junit.Assert.*
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h600dp-mdpi", application = android.app.Application::class)
class AccountHeaderTest {
    @get:Rule(order = 0) val host = ComposeHostRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private val name = "Marta Bianchi"
    private val profile = AccountProfile("sample", name, "MB", true)
    private val account = mutableStateOf<AccountState>(AccountState.SignedIn(profile))
    private var opened: String? = null
    private var refreshes = 0

    private fun show(rtl: Boolean = false, reduced: Boolean = false) {
        val state = StoreUiState(isLoading = false)
        compose.setContent {
            PampaTheme(state.preferences) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                    LocalDensity provides Density(1f, if (rtl) 2f else 1f),
                    LocalFluidMotionPolicy provides FluidMotionPolicy(if (reduced) 0f else 1f),
                ) {
                    FluidScreenSurface(Modifier.fillMaxSize()) {
                        AccountScreen(state, { refreshes++ }, { opened = it }, account.value)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun withoutAPhotoTheAvatarOpensTheProfileInsteadOfAnEmptyCover() {
        show()
        val avatar = compose.onNodeWithTag("account-avatar")
        val width = avatar.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.width
        assertFalse("Il nome subito sotto fa la stessa cosa: due voci uguali di fila", SemanticsActions.OnClick in avatar.fetchSemanticsNode().config)
        avatar.performClick()
        compose.mainClock.advanceTimeBy(800)
        assertEquals(Routes.AccountProfile, opened)
        assertEquals(width, avatar.fetchSemanticsNode().boundsInRoot.width, 1f)
        assertEquals(0, refreshes)
        opened = null
        compose.runOnIdle { account.value = AccountState.SignedIn(profile.copy(id = "other", displayName = "Ada")) }
        compose.onNodeWithText(name).assertDoesNotExist()
        compose.onNodeWithTag("account-identity").performClick()
        assertEquals(Routes.AccountProfile, opened)
        compose.runOnIdle { account.value = AccountState.SignedOut }
        avatar.assertDoesNotExist()
        compose.onNodeWithTag("account-entry").assertExists()
    }

    @Test fun withAPhotoTheCoverTogglesBackClosesItAndAnotherAccountStartsClosed() {
        showArtwork(900)
        val avatar = compose.onNodeWithTag("account-avatar")
        fun width() = avatar.fetchSemanticsNode().boundsInRoot.width
        val closed = width()
        fun tap() {
            avatar.performClick()
            compose.mainClock.advanceTimeBy(800)
        }
        tap()
        assertTrue(width() > closed * 2)
        tap()
        assertEquals(closed, width(), 1f)
        tap()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(800)
        assertEquals(closed, width(), 1f)
        assertNull(opened)
        tap()
        compose.runOnIdle { account.value = AccountState.SignedIn(profile.copy(id = "other")) }
        assertEquals(closed, width(), 1f)
    }

    @Test fun dockAndReturn() = verifyDock(false)

    @Test fun dockWithDoubleTextRtlAndReducedMotion() = verifyDock(true)

    private fun showArtwork(vararg sectionHeights: Int) {
        compose.setContent {
            PampaTheme(StoreUiState().preferences) {
                FluidScreenSurface(Modifier.fillMaxSize()) {
                    StoreAccountHeader(
                        identity = (account.value as AccountState.SignedIn).profile.id, name = name, supporting = "Pampa", badge = {},
                        metrics = rememberFluidScreenMetrics(), refreshing = false, onRefresh = {}, onProfile = { opened = Routes.AccountProfile },
                        avatar = ColorPainter(Color.Magenta), cover = ColorPainter(Color.Cyan),
                    ) {
                        sectionHeights.forEachIndexed { idx, h ->
                            Spacer(Modifier.fillMaxWidth().height(h.dp).testTag("artwork-section-$idx"))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun theCoverUsesItsOwnImageAndTheBarUsesTheSmallOne() {
        fun checkColor(tag: String, expected: Color) {
            compose.waitForIdle()
            val center = compose.onNodeWithTag(tag, useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInWindow.center
            compose.waitUntil(3_000) {
                val image = photograph(compose.activity.window)
                val pixel = image.getPixel(center.x.toInt(), center.y.toInt())
                image.recycle()
                pixel == expected.toArgb()
            }
        }
        showArtwork(900)
        checkColor("account-avatar", Color.Magenta)
        compose.onNodeWithTag("account-avatar").performClick()
        compose.mainClock.advanceTimeBy(800)
        checkColor("account-avatar", Color.Cyan)
        compose.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 420f) }
        compose.mainClock.advanceTimeBy(800)
        checkColor("account-avatar-docked", Color.Magenta)
    }

    @Test fun shortMultiSectionPageKeepsHeaderIntactAndReachesLastRowWithoutJump() {
        // Caso multi-sezione corto (260 + 140 su 600dp) con testata alta (copertina aperta):
        // la corsa (~190px) è inferiore a fullDistance (~270px) ma il corpo è misurato al fotogramma 0,
        // quindi trascinando fino in fondo non c'è alcun salto di progresso, buco vuoto né ritorno in cima.
        showArtwork(260, 140)
        compose.onNodeWithTag("account-avatar").performClick()
        compose.mainClock.advanceTimeBy(800)
        val list = compose.onNode(hasScrollToIndexAction())
        val listBounds = list.fetchSemanticsNode().boundsInRoot
        fun lastSection() = compose.onNodeWithTag("artwork-section-1", useUnmergedTree = true).fetchSemanticsNode()
        val beforeNode = lastSection()
        val lastTopBefore = beforeNode.positionInRoot.y
        val lastHeight = beforeNode.size.height.toFloat()
        assertTrue("La sezione deve avere larghezza piena", beforeNode.size.width > 100)
        assertTrue(
            "L'ultima sezione deve partire sotto il bordo inferiore della lista (bottom=${lastTopBefore + lastHeight}, listBottom=${listBounds.bottom})",
            lastTopBefore + lastHeight > listBounds.bottom,
        )
        for (delta in listOf(-40f, -50f, -250f)) {
            list.performTouchInput {
                down(center)
                moveBy(Offset(0f, delta), delayMillis = 200)
                advanceEventTime(150)
                up()
            }
            compose.mainClock.advanceTimeBy(1_200)
            compose.waitForIdle()
            compose.onNodeWithTag("account-identity").assertIsDisplayed()
            compose.onAllNodesWithText(name).assertCountEquals(1)
        }
        val afterNode = lastSection()
        val lastTopAfter = afterNode.positionInRoot.y
        val lastBottomAfter = lastTopAfter + afterNode.size.height
        assertTrue(
            "L'ultima riga deve essersi spostata verso l'alto senza ritorno in cima (prima=$lastTopBefore, dopo=$lastTopAfter)",
            lastTopAfter < lastTopBefore - 10f,
        )
        assertTrue(
            "Il fondo reale (non ritagliato) dell'ultima riga deve entrare interamente nella lista (bottom=$lastBottomAfter, listBottom=${listBounds.bottom})",
            lastBottomAfter <= listBounds.bottom + 1f,
        )
    }

    @Test fun dockableMultiSectionPageAnimatesContinuouslyAndDocksWithoutBlankGap() {
        showArtwork(320, 320)
        val list = compose.onNode(hasScrollToIndexAction())
        fun firstSection() = compose.onNodeWithTag("artwork-section-0", useUnmergedTree = true).fetchSemanticsNode()
        val avatarNode = compose.onNodeWithTag("account-avatar").fetchSemanticsNode()
        val identityNode = compose.onNodeWithTag("account-identity").fetchSemanticsNode()
        val expectedTravel = (identityNode.positionInRoot.y + identityNode.size.height) - avatarNode.positionInRoot.y
        val sec0StartNode = firstSection()
        val sec0Start = sec0StartNode.positionInRoot.y
        assertTrue("La sezione deve avere larghezza piena", sec0StartNode.size.width > 100)
        // Due passi intermedi nello stesso trascinamento (entrambi misurati su nodo stabile PRIMA di up()): moto continuo e monotono.
        compose.mainClock.autoAdvance = false
        try {
            list.performTouchInput {
                down(center)
                moveBy(Offset(0f, -48f), delayMillis = 120)
            }
            compose.mainClock.advanceTimeBy(16)
            val mid1 = firstSection().positionInRoot.y
            assertTrue("Primo passo intermedio (start=$sec0Start, mid1=$mid1)", mid1 < sec0Start - 15f)
            list.performTouchInput {
                moveBy(Offset(0f, -68f), delayMillis = 120)
            }
            compose.mainClock.advanceTimeBy(16)
            val mid2 = firstSection().positionInRoot.y
            assertTrue("Secondo passo intermedio monotono prima di up() (mid1=$mid1, mid2=$mid2)", mid2 < mid1 - 30f)
            list.performTouchInput {
                advanceEventTime(200)
                up()
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        // Rilascio oltre metà corsa: settle aggancia esattamente a `headerHeight` senza vuoto né overshoot.
        compose.mainClock.advanceTimeBy(1_200)
        compose.waitForIdle()
        compose.onNodeWithTag("account-identity").assertDoesNotExist()
        compose.onNodeWithTag("account-avatar-docked", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(name).assertIsDisplayed()
        val sec0Docked = firstSection().positionInRoot.y
        val actualTravel = sec0Start - sec0Docked
        assertEquals(
            "Lo scorrimento finale deve coincidere con l'altezza misurata della testata",
            expectedTravel,
            actualTravel,
            4f,
        )
    }

    @Test fun scrollingWithoutFlingDoesNotStrandTheAvatar() {
        show()
        val avatar = compose.onNodeWithTag("account-avatar")
        val start = avatar.fetchSemanticsNode().boundsInRoot
        compose.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 48f) }
        compose.mainClock.advanceTimeBy(1_200)
        assertEquals(start, avatar.fetchSemanticsNode().boundsInRoot)
    }

    @Test fun releasingTheDragSettlesOnEitherSide() {
        show()
        val list = compose.onNode(hasScrollToIndexAction())
        val avatar = compose.onNodeWithTag("account-avatar")
        val start = avatar.fetchSemanticsNode().boundsInRoot
        fun drag(pixels: Float) {
            list.performTouchInput {
                down(center)
                moveBy(Offset(0f, pixels), delayMillis = 250)
                advanceEventTime(200)
                up()
            }
            compose.mainClock.advanceTimeBy(1_200)
            compose.waitForIdle()
        }
        drag(-52f)
        assertEquals(start, avatar.fetchSemanticsNode().boundsInRoot)
        drag(-112f)
        avatar.assertDoesNotExist()
        compose.onNodeWithTag("account-identity").assertDoesNotExist()
        compose.onNodeWithText(name).assertIsDisplayed()
        drag(106f)
        assertEquals(start, avatar.fetchSemanticsNode().boundsInRoot)
        assertNull(opened)
        assertEquals(0, refreshes)
    }

    private fun verifyDock(rtl: Boolean) {
        show(rtl, rtl)
        val list = compose.onNode(hasScrollToIndexAction())
        val avatar = compose.onNodeWithTag("account-avatar")
        val start = avatar.fetchSemanticsNode().boundsInRoot
        val heading = hasText(name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        assertEquals(180f, start.center.x, 2f)
        compose.onNode(heading).assertIsDisplayed()
        compose.onAllNodesWithText(name).assertCountEquals(1)
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 420f) }
        compose.mainClock.advanceTimeBy(800)
        val compact = compose.onNodeWithTag("account-avatar-docked", useUnmergedTree = true)
        val end = compact.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(if (rtl) end.center.x < 60 else end.center.x > 300)
        assertTrue(end.width < start.width && end.center.y < start.center.y)
        compose.onNode(heading).assertIsDisplayed()
        compose.onAllNodesWithText(name).assertCountEquals(1)
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.acct_profile_title)).performClick()
        assertEquals(Routes.AccountProfile, opened)
        list.performScrollToIndex(0)
        compose.mainClock.advanceTimeBy(800)
        assertEquals(start, avatar.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.acct_refresh)).performClick()
        assertEquals(1, refreshes)
    }
}
