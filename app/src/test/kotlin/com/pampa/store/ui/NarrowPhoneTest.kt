package com.pampa.store.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.pampa.store.ComposeHostRule
import com.pampa.store.data.AppEntry
import com.pampa.store.data.Channel
import com.pampa.store.data.DownloadState
import com.pampa.store.data.InstallPrerequisites
import com.pampa.store.data.QueueEntry
import com.pampa.store.data.STORE_APP_ID
import com.pampa.store.data.StoreApp
import com.pampa.store.data.StorePreferences
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.StoreUpdate
import com.pampa.store.data.VersionInfo
import com.pampa.store.wear.protocol.RepositoryRef
import dev.antigravity.fluidengine.ui.fluidphysics.LocalFluidMorphMenuState
import dev.antigravity.fluidengine.ui.fluidphysics.rememberFluidMorphMenuState
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I nomi veri del catalogo su un telefono da 360 dp col testo normale: nessuna parola si spezza a metà e nessun comando esce dallo schermo.
 * Lo schermo è altissimo perché ogni riga della pagina sia disegnata.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h3000dp-xhdpi", application = android.app.Application::class)
class NarrowPhoneTest {
    @get:Rule(order = 0) val host = ComposeHostRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = false)
        compose.mainClock.autoAdvance = false
    }

    @After
    fun tearDown() = FluidGlassDiagnostics.resetForTesting()

    private companion object {
        const val Notes = "Una grafica nuova, anche per i tablet.\n\n- **Vetro nuovo ovunque:** barra e menu.\n\n## Correzioni\n- Il codice `eid` si legge."
    }

    private val names = listOf("Classeviva Expressive", "Fluid Glass", "Fluid Transit", "Fluidify", "FluidWeather", "Pampa Sounds", "PampAI")

    private fun state(done: Int? = null, storeUpdate: Boolean = false): StoreUiState {
        val works = names.indices.map { i ->
            when {
                done == null -> DownloadState.Idle
                i < done -> DownloadState.Installed("8.0.0")
                i == done -> DownloadState.Downloading(0.62f, 62, 100, transferId = "t$i")
                else -> DownloadState.Queued
            }
        }
        val latest = VersionInfo("8.0.0", releaseTag = "v8", apkAsset = "a.apk", releaseDate = "2027-01-01", changelog = Notes)
        return StoreUiState(
            isLoading = false, catalogChecked = true, prerequisites = InstallPrerequisites(canInstallPackages = true),
            apps = names.mapIndexed { i, name ->
                val ready = done != null && i < done
                StoreApp(
                    AppEntry(id = "a$i", name = name, packageName = "p.a$i", category = "Strumenti", description = "Un'app Pampa per tutti i giorni.", stable = latest, history = listOf(latest.copy(version = "7.17.1", releaseTag = "v7"))),
                    installedVersion = if (ready) "8.0.0" else "7.17.1", installedChannel = Channel.STABLE, availableVersion = "8.0.0", hasUpdate = !ready, downloadState = works[i],
                )
            },
            storeUpdate = if (storeUpdate) StoreUpdate(RepositoryRef("Casual76", "Pampa-store"), latest.copy(version = "2.1.0")) else null,
            updateQueue = if (done == null) emptyList() else names.mapIndexed { i, name -> QueueEntry("a$i", name, Channel.STABLE, "8.0.0", works[i]) },
        )
    }

    @Test
    fun noWordIsBrokenInHalf() {
        val screens = linkedMapOf<String, @Composable () -> Unit>(
            "da aggiornare" to { Updates(state()) },
            "da aggiornare, e lo Store" to { Updates(state(storeUpdate = true)) },
            "a metà" to { Updates(state(done = 3)) },
            "finito" to { Updates(state(done = names.size)) },
            "home" to { HomeScreen(state(), {}, {}, {}, {}, {}) },
            "catalogo" to { CatalogScreen(state(), {}, {}, {}, {}, {}, {}) },
            "scheda" to { DetailScreen(state().apps.first(), StorePreferences(), InstallPrerequisites(canInstallPackages = true), {}, {}, {}, {}, {}) },
        )
        var now by mutableStateOf(screens.keys.first())
        show { key(now) { screens.getValue(now)() } }
        val broken = linkedMapOf<String, List<String>>()
        for (name in screens.keys) {
            compose.runOnIdle { now = name }
            settle()
            val found = brokenWords()
            assertTrue("$name: nessun testo misurato", measured > 5)
            if (found.isNotEmpty()) broken[name] = found
            // I segni con cui si scrivono le novità su GitHub non sono testo da leggere.
            assertEquals(name, emptyList<String>(), texts().map { it.layoutInput.text.text }.filter { "**" in it || "## " in it || "`" in it })
        }
        assertEquals(emptyMap<String, List<String>>(), broken)
    }

    @Test
    fun theCommandsStayOnScreenWhateverIsSelected() {
        var state by mutableStateOf(state(done = 3))
        show { Updates(state) }
        settle()
        assertCommands("tutte scelte", update = true)
        compose.onNode(hasTestTag("update-check-a4")).performClick()
        settle()
        assertCommands("una tolta", update = true)
        compose.runOnIdle { state = state(done = names.size) }
        settle()
        assertCommands("finito", update = false)
    }

    /** «Scarica comunque» e «Annulla» insieme non ci stanno: di «Annulla» si leggeva solo «A…». */
    @Test
    fun theCommandsOfAQueuedAppAreReadInFull() {
        val states = listOf(
            DownloadState.Downloading(0.62f, 62, 100, transferId = "a"),
            DownloadState.Paused(0.5f, 1, 2, transferId = "b"),
            DownloadState.Waiting("Risparmio dati attivo", "c", canForce = true),
        )
        val queue = states.mapIndexed { i, work -> QueueEntry("a$i", names[i], Channel.STABLE, "8.0.0", work) }
        var scale by mutableStateOf(1f)
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { Updates(state().copy(updateQueue = queue)) }
        }
        for ((size, tags) in listOf(1f to queue.map { "queue-${it.appId}-" }, 1.3f to listOf("queue-a2-"), 2f to listOf("queue-a2-"))) {
            compose.runOnIdle { scale = size }
            settle()
            val cut = texts { node -> generateSequence(node) { it.parent }.any { up -> tags.any { up.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(it) == true } } }
                .filter { layout -> (0 until layout.lineCount).any(layout::isLineEllipsized) }.map { it.layoutInput.text.text }
            assertTrue("$size: nessun comando misurato", measured >= tags.size)
            assertEquals("$size", emptyList<String>(), cut)
        }
        val cancel = compose.onNode(hasTestTag("queue-a2-cancel")).fetchSemanticsNode()
        assertEquals("Il segno ha un nome", listOf("Annulla"), cancel.config[SemanticsProperties.ContentDescription])
    }

    /** In Impostazioni dello Store, senza il permesso di installare, «Aggiorna alla…» non diceva niente: né perché, né dove andare. */
    @Test
    fun theStoreSettingsSayWhyTheUpdateDidNotStartAndOpenTheRightPage() {
        var opened = 0
        val blocked = DownloadState.Error("Autorizza l’installazione da Pampa Store e riprova.", "permission")
        val base = state(storeUpdate = true).copy(prerequisites = InstallPrerequisites(canInstallPackages = false))
        var now by mutableStateOf(base)
        show { StoreSettingsPage(now, {}, {}, {}, {}, {}, {}, {}, { opened++ }) }
        settle()
        assertEquals("Prima del tocco basta la riga del permesso", 0, compose.onAllNodes(hasTestTag("install-permission")).fetchSemanticsNodes().size)
        compose.runOnIdle { now = base.copy(updateQueue = listOf(QueueEntry(STORE_APP_ID, "Pampa Store", Channel.STABLE, "2.1.0", blocked))) }
        settle()
        assertTrue("La riga toccata dice com'è andata", texts().any { it.layoutInput.text.text == "Non riuscito" })
        compose.onNode(hasTestTag("install-permission")).performClick()
        settle()
        assertEquals(1, opened)
    }

    /** «Riprova» in rosso sembrava un tasto e non lo era: ora la riga dice com'è andata, e il tasto c'è. */
    @Test
    fun aFailedAppSaysHowItWentAndCanBeRetriedFromItsRow() {
        val retried = mutableListOf<String>()
        val queue = listOf("download_cancelled" to "Download annullato.", "download_failed" to "Download non riuscito.").mapIndexed { i, (code, message) ->
            QueueEntry("a$i", names[i], Channel.STABLE, "8.0.0", DownloadState.Error(message, code))
        }
        show { UpdatesScreen(state().copy(updateQueue = queue), {}, {}, {}, {}, {}, {}, {}, {}, {}, onRetryApp = { retried += it }) }
        settle()
        val shown = texts().map { it.layoutInput.text.text }
        assertEquals(listOf(1, 1, 2), listOf("Annullato", "Non riuscito", "Riprova").map { text -> shown.count { it == text } })
        compose.onNode(hasTestTag("queue-a1-retry")).performClick()
        settle()
        assertEquals(listOf("a1"), retried)
    }

    /** Un telefono alto 780 dp: in cima il tasto che galleggia copriva i comandi, con la stessa scritta. */
    @Test
    @Config(qualifiers = "it-rIT-w360dp-h780dp-xhdpi")
    fun theFloatingButtonComesOnlyWhenItsTwinsAreGone() {
        show { CompositionLocalProvider(LocalFluidMorphMenuState provides rememberFluidMorphMenuState()) { Updates(state()) } }
        settle()
        val floating = { compose.onAllNodes(hasTestTag("update-all")).fetchSemanticsNodes().size }
        val list = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy) and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val scroll = { dp: Int -> compose.onNode(list).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, dp * compose.density.density) }; settle() }
        assertEquals("in cima", 0, floating())
        assertEquals(1, compose.onAllNodes(hasTestTag("updates-update-selected")).fetchSemanticsNodes().size)
        scroll(720)
        assertEquals("in mezzo alla lista", 1, floating())
        val says = { text: String -> compose.onAllNodes(hasText(text) and hasAnyAncestor(hasTestTag("update-all")), useUnmergedTree = true).fetchSemanticsNodes().size }
        assertEquals(1, says("Aggiorna tutto"))
        // Senza più niente di scelto non resta un tasto muto: apre le opzioni della coda.
        compose.onNode(hasTestTag("updates-select-all")).performClick()
        settle()
        assertEquals(listOf(0, 1), listOf(says("Aggiorna tutto"), says("Opzioni coda")))
        scroll(-720)
        assertEquals("di nuovo in cima", 0, floating())
    }

    private fun assertCommands(case: String, update: Boolean) {
        for (tag in listOf("updates-retry-failed", "updates-clear-queue", "updates-open-transfers")) {
            val bounds = compose.onNode(hasTestTag(tag)).fetchSemanticsNode().boundsInWindow
            val density = compose.density
            with(density) {
                // L'icona è di 24 dp: sotto i 36 il gruppo la sta schiacciando, e prima della correzione una spariva del tutto.
                assertTrue("$case: $tag largo ${bounds.width.toDp()}", bounds.width.toDp() >= 36.dp)
                assertTrue("$case: $tag esce a destra (${bounds.right.toDp()})", bounds.right.toDp() <= 360.dp)
            }
        }
        assertEquals(case, if (update) 1 else 0, compose.onAllNodes(hasTestTag("updates-update-selected")).fetchSemanticsNodes().size)
    }

    private var measured = 0

    private fun texts(which: (SemanticsNode) -> Boolean = { true }): List<TextLayoutResult> =
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().filter(which).flatMap { node ->
            mutableListOf<TextLayoutResult>().also { results ->
                compose.runOnIdle { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) }
            }
        }.also { measured = it.size }

    /** Le righe che finiscono in mezzo a una parola: una lettera o una cifra da tutte e due le parti del taglio. */
    private fun brokenWords(): List<String> = texts().flatMap { layout ->
        val text = layout.layoutInput.text.text
        (0 until layout.lineCount - 1).map(layout::getLineEnd).filter { it in 1 until text.length && text[it - 1].isLetterOrDigit() && text[it].isLetterOrDigit() }
            .map { text.substring(0, it) + "|" + text.substring(it) }
    }

    @Composable
    private fun Updates(state: StoreUiState) = UpdatesScreen(state, {}, {}, {}, {}, {}, {}, {}, {}, {})

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        PampaTheme(StorePreferences()) { CompositionLocalProvider(LocalStoreLayout provides StoreLayout(wide = false), content = content) }
    }

    private fun settle() = repeat(12) { compose.mainClock.advanceTimeBy(100); compose.waitForIdle() }
}
