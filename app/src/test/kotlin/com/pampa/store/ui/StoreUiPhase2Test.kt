package com.pampa.store.ui

import androidx.test.core.app.ApplicationProvider
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.pampa.store.BuildConfig
import com.pampa.store.ComposeHostRule
import com.pampa.store.R
import com.pampa.store.StoreDeepLinks
import com.pampa.store.StoreDestination
import com.pampa.store.data.AppEntry
import com.pampa.store.data.AppThemeMode
import com.pampa.store.data.CatalogSort
import com.pampa.store.data.Channel
import com.pampa.store.data.DownloadState
import com.pampa.store.data.InstallPrerequisites
import com.pampa.store.data.OwnershipFilter
import com.pampa.store.data.QueueEntry
import com.pampa.store.data.STORE_APP_ID
import com.pampa.store.data.StoreApp
import com.pampa.store.data.StorePreferences
import com.pampa.store.data.StoreReleaseChannels
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.VersionInfo
import com.pampa.store.data.accountOpen
import com.pampa.store.data.resolveStoreApps
import com.pampa.store.data.sortedFor
import com.pampa.store.data.watchFixture
import com.pampa.store.needsAccount
import com.pampa.store.watch.watchVersions
import com.pampa.store.wear.protocol.WearInfo
import com.pampa.store.wear.protocol.WearRelease
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistClientConfig
import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferControls
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferOverview
import dev.antigravity.fluidengine.qr.FluidQrLicenses
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.FluidSelectHost
import dev.antigravity.fluidengine.ui.fluid.FluidTabItem
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluidphysics.FluidMorphMenuHost
import dev.antigravity.fluidengine.ui.fluidphysics.LocalFluidMorphMenuState
import dev.antigravity.fluidengine.ui.fluidphysics.rememberFluidMorphMenuState
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.page.rememberFluidPageHostState
import java.time.Duration
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Fase 2 · Salto Estetico 4.0 R35: le quattro schede e la pillola unica (D1, D2), le schermate migrate ai
 * componenti 4.0 (toolbar dichiarata, `FluidGlassTabs`, `FluidSelect`, `FluidDropletActionButton`,
 * `FluidCheckbox`, `FluidAlert`, sezione Aspetto col vetro, licenze con la GPL-3.0 § 7) e la matrice di
 * accessibilità (testo al 200%, da destra a sinistra, chiaro e scuro, movimento ridotto).
 *
 * In italiano (`it`), la lingua dello Store; il telefono a 400 dp, il tablet a 800 dp.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "it-w400dp-h900dp-mdpi")
class StoreUiPhase2Test {
    @get:Rule(order = 0) val composeHost = ComposeHostRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    @Before
    fun setUp() {
        Locale.setDefault(Locale.ITALY)
        FluidGlassDiagnostics.resetForTesting()
        FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = false)
        compose.mainClock.autoAdvance = false
    }

    @After
    fun tearDown() {
        FluidGlassDiagnostics.resetForTesting()
    }

    // ---------------------------------------------------------------------------------------------
    // D1 · D2: quattro schede, nessun «Altro», una pillola sola in basso anche sul tablet
    // ---------------------------------------------------------------------------------------------

    @Test
    fun fourTabsAndNoAltroOnThePhone() {
        var items: List<FluidTabItem> = emptyList()
        compose.setContent {
            Harness {
                items = storeTabItems(pendingUpdates = 3)
                Suite(pendingUpdates = 3)
            }
        }
        advance(600)
        assertEquals(listOf("home", "catalog", "updates", "account"), items.map(FluidTabItem::route))
        assertEquals(listOf("Home", "Catalogo", "Aggiornamenti", "Account"), items.map(FluidTabItem::label))
        // Il segno sugli aggiornamenti: il numero e le parole per TalkBack.
        val badge = items.single { it.route == "updates" }.badge
        assertNotNull(badge)
        assertEquals(3, badge!!.count)
        assertEquals("3 aggiornamenti pronti", badge.contentDescription)
        assertTrue(items.filter { it.route != "updates" }.all { it.badge == null })
        assertTabsAreABottomPill()
    }

    @Test
    @Config(qualifiers = "it-w800dp-h1280dp-mdpi")
    fun theTabletKeepsTheSameBottomPillAndNoRail() {
        compose.setContent { Harness(wide = true) { Suite(pendingUpdates = 0) } }
        advance(600)
        assertTabsAreABottomPill()
    }

    /** E-259: finché l'engine tinge la cifra come il suo fondo, sulla scheda aperta il numero non c'è. */
    @Test
    fun theUpdatesTabShowsItsNumberOnlyFromTheOthers() {
        var route by mutableStateOf(Routes.Home)
        compose.setContent { Harness { Suite(pendingUpdates = 3, route = route) } }
        val number = hasStateDescription("3 aggiornamenti pronti")
        for ((next, shown) in listOf(Routes.Home to true, Routes.Updates to false, Routes.Catalog to true)) {
            compose.runOnIdle { route = next }
            advance(600)
            assertEquals(next, shown, compose.onAllNodes(number, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test
    fun noBadgeWhenNothingIsPending() {
        var items: List<FluidTabItem> = emptyList()
        compose.setContent { Harness { items = storeTabItems(pendingUpdates = 0) } }
        advance(100)
        assertTrue(items.all { it.badge == null })
    }

    /**
     * La pillola è una riga in basso: le quattro etichette stanno alla stessa altezza, nell'ultimo quarto
     * dello schermo, una accanto all'altra. Un rail le metterebbe in colonna sul lato.
     */
    private fun assertTabsAreABottomPill() {
        val labels = listOf("Home", "Catalogo", "Aggiornamenti", "Account")
        val root = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val bounds = labels.map { label ->
            val nodes = compose.onAllNodes(hasText(label) and hasAnyAncestor(hasTestTag("store-tab-bar")), useUnmergedTree = true)
                .fetchSemanticsNodes()
            assertTrue("la scheda «$label» deve esserci nella pillola", nodes.isNotEmpty())
            nodes.first().boundsInRoot
        }
        assertEquals(
            "«Altro» non è più una scheda",
            0,
            compose.onAllNodes(hasText("Altro") and hasAnyAncestor(hasTestTag("store-tab-bar")), useUnmergedTree = true)
                .fetchSemanticsNodes().size,
        )
        bounds.forEach { assertTrue("etichetta in basso: $it su $root", it.center.y > root.height * 0.75f) }
        val rows = bounds.map { it.center.y }
        assertTrue("una riga sola, non una colonna: $rows", rows.max() - rows.min() < 4f)
        val xs = bounds.map { it.center.x }
        assertEquals("da sinistra a destra nell'ordine delle schede", xs.sorted(), xs)
    }

    // ---------------------------------------------------------------------------------------------
    // Catalogo: ricerca, filtro di possesso a schede di vetro, categoria e ordine con FluidSelect
    // ---------------------------------------------------------------------------------------------

    @Test
    fun catalogSearchOwnershipTabsAndCategorySelect() {
        val searched = mutableListOf<String>()
        val owned = mutableListOf<OwnershipFilter>()
        val categories = mutableListOf<String?>()
        compose.setContent {
            Harness {
                CatalogScreen(
                    state = fixtureState(),
                    onRefresh = {},
                    onSearch = { searched += it },
                    onCategory = { categories += it },
                    onOwnership = { owned += it },
                    onOpenApp = {},
                    onLaunchApp = {},
                )
            }
        }
        advance(600)

        // La ricerca resta digitabile.
        compose.onNode(
            hasSetTextAction() and (hasTestTag("catalog-search") or hasAnyAncestor(hasTestTag("catalog-search"))),
            useUnmergedTree = true,
        ).performTextInput("key")
        advance(100)
        assertEquals("key", searched.last())

        // Il filtro di possesso sono schede di vetro (ruolo Tab): «Installate».
        assertEquals(3, count(isTab and hasAnyAncestor(hasTestTag("catalog-ownership-filter"))))
        tap(tab("catalog-ownership-filter", "Installate"))
        assertEquals(listOf(OwnershipFilter.INSTALLED), owned)

        // La categoria con la tendina GOOEY: si apre e si sceglie «Giochi».
        assertEquals(0, count(hasText("Giochi")))
        tap(isDropdown and (hasTestTag("catalog-category") or hasAnyAncestor(hasTestTag("catalog-category"))))
        advance(600)
        assertTrue("la tendina mostra le categorie", count(hasText("Giochi")) > 0)
        tap(hasText("Giochi"))
        advance(600)
        assertEquals(listOf<String?>("Giochi"), categories)
        // Le app restano nella lista di vetro.
        assertTrue(count(hasTestTag("catalog-app-list")) > 0)
    }

    @Test
    fun catalogSortIsPureAndStable() {
        // KeyVoice ha un aggiornamento, Galleria è installata e aggiornata, Pampa Invaders non c'è.
        val apps = fixtureState().apps.map { if (it.entry.id == "galleria") it.copy(hasUpdate = false) else it }.reversed()
        assertEquals(listOf("Galleria", "KeyVoice", "Pampa Invaders"), apps.sortedFor(CatalogSort.NAME).map { it.entry.name })
        assertEquals(listOf("KeyVoice", "Galleria", "Pampa Invaders"), apps.sortedFor(CatalogSort.UPDATES).map { it.entry.name })
        assertEquals(listOf("Galleria", "KeyVoice", "Pampa Invaders"), apps.sortedFor(CatalogSort.INSTALLED).map { it.entry.name })
    }

    @Test
    fun wideListsSplitInTwoColumnsTopToBottom() {
        assertEquals(listOf(listOf(1, 2), listOf(3)), listOf(1, 2, 3).inColumns(2))
        assertEquals(listOf(listOf(1, 2, 3)), listOf(1, 2, 3).inColumns(1))
        assertEquals(listOf(listOf(1)), listOf(1).inColumns(2))
        assertTrue(emptyList<Int>().inColumns(2).isEmpty())
    }

    @Test
    fun theTaglineIsTheCatalogDescriptionNotAHardcodedTable() {
        val app = fixtureState().apps.first()
        assertEquals("Voce e accessibilità", appTagline(app))
        assertEquals("Accessibilità", appTagline(app.copy(entry = app.entry.copy(description = " "))))
    }

    // ---------------------------------------------------------------------------------------------
    // Dettaglio: canale a schede di vetro, tasto a goccia per ogni stato, conferma del ritorno indietro
    // ---------------------------------------------------------------------------------------------

    @Test
    fun dettaglioMostraSoloUnaBuildOrologioValida() {
        val valid = watchFixture()
        var entry by mutableStateOf(valid)
        var paired by mutableStateOf(true)
        val looks = listOf(
            Look(fontScale = 2f, rtl = false, dark = false, reducedMotion = false),
            Look(fontScale = 2f, rtl = true, dark = true, reducedMotion = true),
        )
        var look by mutableStateOf(looks.first())
        compose.setContent {
            val preferences = StorePreferences(themeMode = if (look.dark) AppThemeMode.DARK.name else AppThemeMode.LIGHT.name)
            Harness(preferences, fontScale = look.fontScale, rtl = look.rtl, reducedMotion = look.reducedMotion) {
                DetailScreen(StoreApp(entry), preferences, InstallPrerequisites(), {}, {}, {}, {}, {},
                    watchVersions = if (paired) entry.watchVersions() else emptyMap())
            }
        }
        val label = hasText("Disponibile anche per orologio")
        for (current in looks) {
            look = current
            advance(600)
            scrollIntoView(label)
            compose.onNode(label and hasText("Versione 2.1-polso") and hasClickAction()).assertExists()
        }
        paired = false
        advance(400)
        assertEquals(0, count(label))
        paired = true
        entry = valid.copy(wear = null)
        advance(400)
        assertEquals(0, count(label))
        assertEquals(0, count(hasText("Orologio")))
        entry = valid.copy(wear = valid.wear?.copy(signers = emptyList()))
        advance(400)
        assertEquals(0, count(label))
        assertEquals(0, count(hasText("Versione 2.1-polso")))
    }

    @Test
    fun detailChannelTabsAndDropletForEveryState() {
        val calls = mutableListOf<String>()
        var app by mutableStateOf(keyVoice())
        compose.setContent {
            Harness {
                DetailScreen(
                    app = app,
                    preferences = StorePreferences(),
                    prerequisites = InstallPrerequisites(),
                    onBack = {},
                    onInstall = { calls += "install:$it" },
                    onInstallVersion = { calls += "version:${it.version}" },
                    onOpen = { calls += "open:$it" },
                    onOpenInstallSettings = {},
                    onPauseTransfer = { calls += "pause:$it" },
                    onResumeTransfer = { calls += "resume:$it" },
                    onForceTransfer = { calls += "force:$it" },
                    onCancelTransfer = { calls += "cancel:$it" },
                )
            }
        }
        advance(600)
        assertTrue(count(hasTestTag("detail-hero")) > 0)

        // Installata la 2.0.0, sul canale Stable c'è la 2.1.0.
        assertActionSays("Aggiorna a 2.1.0")
        tap(tab("detail-channel", "Beta"))
        assertActionSays("Aggiorna a 2.2.0-beta")
        tap(action)
        assertEquals("install:BETA", calls.last())

        // Scarica: la goccia lavora (non risponde), accanto Pausa e Annulla.
        app = keyVoice(DownloadState.Downloading(progress = 0.4f, downloaded = 4, total = 10, transferId = "t1"))
        advance(400)
        assertActionSays("Scaricamento 40%")
        tap(hasTestTag("detail-pause"))
        assertEquals("pause:t1", calls.last())

        // In pausa: il tasto riprende.
        app = keyVoice(DownloadState.Paused(progress = 0.4f, downloaded = 4, total = 10, transferId = "t1"))
        advance(600)
        assertActionSays("Riprendi")
        tap(action)
        assertEquals("resume:t1", calls.last())
        tap(hasTestTag("detail-cancel"))
        assertEquals("cancel:t1", calls.last())

        // In attesa del Wi-Fi, forzabile: «Scarica comunque».
        app = keyVoice(DownloadState.Waiting(reason = "Aspetto il Wi-Fi", transferId = "t1", canForce = true))
        advance(600)
        assertActionSays("Scarica comunque")
        tap(action)
        assertEquals("force:t1", calls.last())

        // La versione scelta è quella installata: «Apri».
        app = keyVoice(installed = "2.1.0")
        advance(200)
        tap(tab("detail-channel", "Stable"))
        advance(400)
        assertActionSays("Apri")
        tap(action)
        assertEquals("open:com.pampa.keyvoice", calls.last())

        // Mai installata: «Installa».
        app = keyVoice(installed = null)
        advance(600)
        assertActionSays("Installa 2.1.0")
    }

    @Test
    fun retryAfterFailureCallsOnRetryAppInsteadOfOpeningInstalledApp() {
        val calls = mutableListOf<String>()
        compose.setContent {
            Harness {
                DetailScreen(
                    app = keyVoice(download = DownloadState.Error("rete"), installed = "2.1.0"),
                    preferences = StorePreferences(),
                    prerequisites = InstallPrerequisites(),
                    onBack = {},
                    onInstall = { calls += "install:$it" },
                    onInstallVersion = { calls += "version:${it.version}" },
                    onOpen = { calls += "open:$it" },
                    onOpenInstallSettings = {},
                    onRetryApp = { calls += "retry"; true },
                )
            }
        }
        advance(600)
        tap(hasTestTag("detail-action"))
        assertEquals(listOf("retry"), calls)
    }

    @Test
    fun laCronologiaPermetteDiRisalireAUnaVersioneNuova() {
        val calls = mutableListOf<String>()
        val app = keyVoice(installed = "1.9.0")
        compose.setContent {
            Harness {
                DetailScreen(
                    app = app,
                    preferences = StorePreferences(),
                    prerequisites = InstallPrerequisites(),
                    onBack = {},
                    onInstall = { calls += "install" },
                    onInstallVersion = { calls += "version:${it.version}" },
                    onOpen = {},
                    onOpenInstallSettings = {},
                )
            }
        }
        advance(600)
        scrollIntoView(hasTestTag("history-2.0.0"))
        tap(hasTestTag("history-2.0.0"))
        advance(900)
        tap(hasTestTag("history-install"))
        advance(600)

        assertEquals(listOf("version:2.0.0"), calls)
    }

    @Test
    fun reinstallaLaVersioneDelCanaleAncheSeMancaDallaCronologia() {
        val app = keyVoice(installed = "2.1.0")
        val calls = mutableListOf<VersionInfo>()
        compose.setContent {
            Harness {
                DetailScreen(
                    app = app.copy(entry = app.entry.copy(history = emptyList())),
                    preferences = StorePreferences(),
                    prerequisites = InstallPrerequisites(),
                    onBack = {},
                    onInstall = { error("Serve la versione scelta") },
                    onInstallVersion = { calls += it },
                    onOpen = {},
                    onOpenInstallSettings = {},
                )
            }
        }
        advance(600)
        scrollIntoView(hasTestTag("history-2.1.0"))
        tap(hasTestTag("history-2.1.0"))
        advance(900)
        assertTrue(count(hasText("Reinstalla la 2.1.0")) > 0)
        tap(hasTestTag("history-install"))
        assertEquals(listOf(app.entry.stable), calls)
    }

    @Test
    fun laSchedaMostraIlNuovoCodiceDelCanaleInstallato() {
        val base = keyVoice()
        val entry = base.entry.copy(beta = base.entry.beta!!.copy(versionCode = 8))
        val app = resolveStoreApps(listOf(entry)) { entry.beta!!.copy(versionCode = 7) }.single()
        val selected = mutableListOf<Channel>()
        compose.setContent {
            Harness {
                DetailScreen(app, StorePreferences(), InstallPrerequisites(), {}, { selected += it }, {}, {}, {})
            }
        }
        advance(600)
        assertActionSays("Aggiorna a 2.2.0-beta")
        tap(action)
        assertEquals(listOf(Channel.BETA), selected)
    }

    @Test
    fun detailActionModelCoversTheTransferStates() {
        val stable = VersionInfo("2.1.0", apkAsset = "a.apk", releaseTag = "v2.1.0")
        assertEquals(DetailAction.Install("2.1.0"), detailAction(keyVoice(installed = null), stable))
        assertEquals(DetailAction.Update("2.1.0"), detailAction(keyVoice(), stable))
        assertEquals(DetailAction.Open, detailAction(keyVoice(installed = "2.1.0"), stable))
        val sameName = keyVoice(installed = "2.1.0").copy(installedVersionCode = 7)
        assertEquals(DetailAction.Update("2.1.0"), detailAction(sameName, stable.copy(versionCode = 8)))
        assertEquals(DetailAction.Open, detailAction(sameName, stable.copy(versionCode = 7)))
        assertEquals(DetailAction.Open, detailAction(sameName, stable.copy(versionCode = 6)))
        assertEquals(DetailAction.Unavailable, detailAction(keyVoice(), null))
        assertEquals(
            DetailAction.Paused(0.5f, "t"),
            detailAction(keyVoice(DownloadState.Paused(0.5f, 1, 2, "t")), stable),
        )
        // Una pausa senza trasferimento non ha niente da riprendere: niente «Riprendi» che non fa niente.
        assertTrue(detailAction(keyVoice(DownloadState.Paused(0.5f, 1, 2, null)), stable) is DetailAction.Busy)
        assertEquals(
            DetailAction.ForceDownload("Wi-Fi", "t"),
            detailAction(keyVoice(DownloadState.Waiting("Wi-Fi", "t", canForce = true)), stable),
        )
        val waiting = detailAction(keyVoice(DownloadState.Waiting("Wi-Fi", "t", canForce = false)), stable)
        assertEquals(DetailAction.Busy(BusyPhase.Waiting, "Wi-Fi", "t"), waiting)
        assertEquals("t", waiting.transferId)
        assertEquals(DetailAction.Installed("2.1.0", canOpen = false), detailAction(keyVoice(DownloadState.Installed("2.1.0")), stable))
        assertEquals(DetailAction.Failed("rete"), detailAction(keyVoice(DownloadState.Error("rete")), stable))
    }

    @Test
    fun ilBloccoDelRitornoIndietroSiVedePrimaDelTocco() {
        val calls = mutableListOf<String>()
        compose.setContent {
            Harness {
                DetailScreen(
                    app = keyVoice(installed = "2.1.0"),
                    preferences = StorePreferences(),
                    prerequisites = InstallPrerequisites(),
                    onBack = {},
                    onInstall = { calls += "install" },
                    onInstallVersion = { calls += "version:${it.version}" },
                    onOpen = {},
                    onOpenInstallSettings = {},
                )
            }
        }
        advance(600)
        scrollIntoView(hasTestTag("history-2.0.0"))
        tap(hasTestTag("history-2.0.0"))
        advance(900)
        assertEquals(0, count(hasTestTag("history-install")))
        assertTrue(count(hasText("i suoi dati restano", substring = true)) > 0)
        assertTrue(count(hasText("prima disinstalla l’app da Android", substring = true)) > 0)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun theDowngradeConfirmationInstallsOnlyOnYes() {
        val calls = mutableListOf<String>()
        compose.setContent {
            Harness {
                DowngradeConfirmation(
                    appName = "KeyVoice",
                    installedVersion = "2.1.0",
                    version = VersionInfo("2.0.0", apkAsset = "k.apk", releaseTag = "v2.0.0"),
                    onConfirm = { calls += "yes" },
                    onDismiss = { calls += "no" },
                )
            }
        }
        advance(900)
        assertTrue(count(hasText("Disinstallare KeyVoice?")) > 0)
        assertTrue(count(hasText("i suoi dati", substring = true)) > 0)
        tap(hasText("Disinstalla e installa la 2.0.0"))
        advance(600)
        assertEquals(listOf("yes"), calls)
    }

    // ---------------------------------------------------------------------------------------------
    // Aggiornamenti: scelta con le caselle, comandi della coda
    // ---------------------------------------------------------------------------------------------

    @Test
    fun updatesSelectWithCheckboxesAndControlTheQueue() {
        val calls = mutableListOf<String>()
        val queue = listOf(
            QueueEntry(
                appId = "keyvoice",
                name = "KeyVoice",
                channel = Channel.STABLE,
                targetVersion = "2.1.0",
                state = DownloadState.Downloading(0.3f, 3, 10, transferId = "t1"),
            ),
        )
        compose.setContent {
            Harness {
                UpdatesScreen(
                    state = fixtureState().copy(updateQueue = queue),
                    onRefresh = {},
                    onUpdateAll = { calls += "all" },
                    onUpdateOne = { calls += "one:$it" },
                    onInstallStoreUpdate = {},
                    onRetryFailed = { calls += "retry" },
                    onClearQueue = { calls += "clear" },
                    onOpenApp = {},
                    onOpenCatalog = {},
                    onOpenInstallSettings = {},
                    onPauseTransfer = { calls += "pause:$it" },
                    onResumeTransfer = { calls += "resume:$it" },
                    onForceTransfer = { calls += "force:$it" },
                    onCancelTransfer = { calls += "cancel:$it" },
                    onUpdateSelected = { calls += "selected:${it.sorted().joinToString(",")}" },
                    onOpenTransfers = { calls += "transfers" },
                )
            }
        }
        advance(600)

        // La coda: Pausa e Annulla in vista sulla riga che scarica.
        scrollIntoView(hasTestTag("queue-keyvoice-pause"))
        tap(hasTestTag("queue-keyvoice-pause"))
        assertEquals("pause:t1", calls.last())
        tap(hasTestTag("queue-keyvoice-cancel"))
        assertEquals("cancel:t1", calls.last())

        // All'inizio è scelto tutto; togliere Galleria lascia KeyVoice.
        scrollIntoView(hasTestTag("update-check-galleria"))
        node(hasTestTag("update-check-keyvoice")).assertIsOn()
        node(hasTestTag("update-check-galleria")).assertIsOn()
        tap(hasTestTag("update-check-galleria"))
        node(hasTestTag("update-check-galleria")).assertIsOff()

        scrollIntoView(hasTestTag("updates-update-selected"))
        tap(hasTestTag("updates-update-selected"))
        assertEquals("selected:keyvoice", calls.last())

        // «Seleziona tutte» rimette tutto, e il tasto torna «Aggiorna tutto».
        scrollIntoView(hasTestTag("updates-select-all"))
        tap(hasTestTag("updates-select-all"))
        node(hasTestTag("update-check-galleria")).assertIsOn()
        scrollIntoView(hasTestTag("updates-update-selected"))
        tap(hasTestTag("updates-update-selected"))
        assertEquals("all", calls.last())

        tap(hasTestTag("updates-open-transfers"))
        assertEquals("transfers", calls.last())
    }

    @Test
    fun unTastoSoloSbloccaTuttaLaCodaEDiceQuanteSono() {
        val calls = mutableListOf<String>()
        fun waiting(id: String) = QueueEntry(id, id, Channel.STABLE, "2.0", DownloadState.Waiting("Roaming", id, canForce = true))
        var queue by mutableStateOf(
            listOf(
                waiting("a"),
                waiting("b"),
                // Appena partita: è ancora ferma, e conta come le altre. Quella in pausa l'ha fermata la persona, e non conta.
                QueueEntry("c", "c", Channel.STABLE, "2.0", started = true),
                QueueEntry("d", "d", Channel.STABLE, "2.0", DownloadState.Paused(0.5f, 1, 2, transferId = "d")),
            ),
        )
        compose.setContent {
            Harness {
                UpdatesScreen(
                    fixtureState().copy(updateQueue = queue), {}, {}, {}, {}, {}, {}, {}, {}, {},
                    onForceTransfer = { calls += "one:$it" }, onForceQueue = { calls += "all" },
                )
            }
        }
        advance(600)
        scrollIntoView(hasTestTag("queue-force-all"))
        assertTrue(count(hasText("tutte e 3", substring = true)) > 0)
        tap(hasTestTag("queue-force-all"))
        scrollIntoView(hasTestTag("queue-b-force"))
        tap(hasTestTag("queue-b-force"))
        assertEquals("Il tasto della riga vale per quella sola", listOf("all", "one:b"), calls)

        queue = listOf(waiting("a"))
        advance(600)
        assertEquals("Per una sola basta il suo", 0, count(hasTestTag("queue-force-all")))
    }

    @Test
    fun suiDatiMobiliMostraIlPesoPrimaDelTocco() {
        val app = keyVoice()
        val known = app.copy(entry = app.entry.copy(stable = app.entry.stable!!.copy(sizeBytes = 4_500_000)))
        var apps by mutableStateOf(listOf(known))
        FluidDeviceConditions.simulate { FluidConditions(metered = true) }
        try {
            compose.setContent {
                Harness { UpdatesScreen(fixtureState().copy(apps = apps), {}, {}, {}, {}, {}, {}, {}, {}, {}) }
            }
            advance(600)
            assertTrue(count(hasText("4,5 MB", substring = true)) > 0)
            apps = listOf(known, fixtureState().apps[1])
            advance(600)
            assertEquals(0, count(hasText("4,5 MB", substring = true)))
            assertTrue(count(hasText("Non so quanti MB", substring = true)) > 0)
        } finally {
            FluidDeviceConditions.simulate(null)
        }
    }

    @Test
    fun updatesHeroRespectsCheckboxSelection() {
        val calls = mutableListOf<String>()
        compose.setContent {
            Harness {
                UpdatesScreen(
                    state = fixtureState(),
                    onRefresh = {},
                    onUpdateAll = { calls += "all" },
                    onUpdateOne = {},
                    onInstallStoreUpdate = {},
                    onRetryFailed = {},
                    onClearQueue = {},
                    onOpenApp = {},
                    onOpenCatalog = {},
                    onOpenInstallSettings = {},
                    onUpdateSelected = { calls += "selected:${it.sorted().joinToString(",")}" },
                )
            }
        }
        advance(600)
        // Deseleziona KeyVoice: la CTA dell'hero deve aggiornare solo Galleria, non tutte.
        scrollIntoView(hasTestTag("update-check-keyvoice"))
        tap(hasTestTag("update-check-keyvoice"))
        advance(300)
        val heroCta = hasClickAction() and
            (hasText("Aggiorna 1 selezionata") or hasAnyDescendant(hasText("Aggiorna 1 selezionata"))) and
            hasAnyAncestor(hasTestTag("updates-hero"))
        scrollIntoView(heroCta)
        tap(heroCta)
        assertEquals(listOf("selected:galleria"), calls)

        // Deseleziona tutto: nessun tasto resta lì a non fare niente. La capsula, in mezzo alla lista, ha la sua prova in NarrowPhoneTest.
        scrollIntoView(hasTestTag("update-check-galleria"))
        tap(hasTestTag("update-check-galleria"))
        advance(300)
        assertEquals(0, count(heroCta))
    }

    @Test
    fun theSelectionRemembersTheExcludedSoNewUpdatesArriveChosen() {
        val selection = UpdateSelection(listOf(STORE_APP_ID, "a", "b"), excluded = emptySet())
        assertTrue(selection.isAll)
        val withoutA = UpdateSelection(selection.candidates, selection.toggle("a", checked = false))
        assertEquals(setOf(STORE_APP_ID, "b"), withoutA.selected)
        assertFalse(withoutA.isAll)
        // Un aggiornamento nuovo entra già scelto.
        assertEquals(setOf(STORE_APP_ID, "b", "c"), UpdateSelection(listOf(STORE_APP_ID, "a", "b", "c"), withoutA.excluded).selected)
        // «Seleziona tutte»: con qualcosa di escluso sceglie tutto, con tutto scelto non sceglie niente.
        assertTrue(UpdateSelection(selection.candidates, withoutA.toggleAll()).isAll)
        assertTrue(UpdateSelection(selection.candidates, selection.toggleAll()).isNone)
    }

    // ---------------------------------------------------------------------------------------------
    // Account: Aspetto 4.0 col vetro e la luce, licenze con la GPL-3.0 § 7, ZXing e il Fluid Engine
    // ---------------------------------------------------------------------------------------------

    @Test
    fun theAccountTabInvitesOnceAndLeadsToTheStoreSettings() {
        val opened = mutableListOf<String>()
        compose.setContent { Harness { AccountScreen(fixtureState(), onRefresh = {}, open = { opened += it }) } }
        advance(600)
        assertTrue(count(hasTestTag("account-entry")) > 0)
        tap(hasClickAction() and hasAnyDescendant(hasText("Crea il tuo account")))
        scrollIntoView(hasText("I tuoi luoghi"))
        scrollIntoView(hasText("Aspetto"))
        tap(hasClickAction() and hasAnyDescendant(hasText("Aspetto")))
        scrollIntoView(hasText("Impostazioni dello Store"))
        tap(hasClickAction() and hasAnyDescendant(hasText("Impostazioni dello Store")))
        assertEquals(listOf(Routes.AccountRegister, Routes.AccountAppearance, Routes.StoreSettings), opened)
    }

    @Test
    fun theAccountTabWaitsForTheKeyringInsteadOfSayingSignedOut() {
        compose.setContent { Harness { AccountScreen(fixtureState(), onRefresh = {}, open = {}, ready = false) } }
        advance(600)
        assertEquals(0, count(hasTestTag("account-entry")))
        scrollIntoView(hasText("Impostazioni dello Store"))
    }

    @Test
    fun theAppearancePageHasTheGlassAndTheMovingLight() {
        val motionLight = mutableListOf<Boolean>()
        compose.setContent { Harness { AppearancePage(fixtureState(), {}, null, null, {}, {}, { motionLight += it }) } }
        advance(600)
        scrollIntoView(hasText("Aspetto del vetro"))
        scrollIntoView(hasText("Luce in movimento"))
        tap(isToggle and hasAnyDescendant(hasText("Luce in movimento")))
        assertEquals(listOf(true), motionLight)
    }

    @Test
    fun theStoreSettingsHaveTheChannelsAndTheLicences() {
        compose.setContent { Harness { StoreSettingsPage(fixtureState(), {}, {}, {}, {}, {}, {}, {}, {}) } }
        advance(600)
        scrollIntoView(hasTestTag("account-store-channel"))
        scrollIntoView(hasTestTag("account-default-channel"))
        scrollIntoView(hasText("Fluid Engine"))
        scrollIntoView(hasText("ZXing"))
        scrollIntoView(hasText("Bouncy Castle"))
        scrollIntoView(hasTestTag("account-gpl"))
        assertTrue(count(hasText("GPL-3.0", substring = true)) > 0)
        assertEquals(BuildConfig.GOOGLE_LIBRARIES, count(hasText("engine-push-fcm", substring = true)) > 0)
    }

    /** Un interruttore solo, nell'indice del catalogo: chiuso se non c'è, se è illeggibile e se vale per un'altra app. */
    @Test
    fun theAccountOpensOnlyWhenTheCatalogueSaysSo() {
        assertFalse(accountOpen("""{"apps":[],"storeReleases":{}}"""))
        assertFalse(accountOpen("non è un indice"))
        assertFalse(accountOpen("""{"apps":[],"engine":{"flags":{"accountOpen":false}}}"""))
        assertFalse(accountOpen("""{"apps":[],"engine":{"overrides":{"dev.pampa.pampai":{"flags":{"accountOpen":true}}}}}"""))
        assertTrue(accountOpen("""{"apps":[],"engine":{"flags":{"accountOpen":true}}}"""))
        assertTrue(accountOpen("""{"apps":[],"engine":{"overrides":{"com.pampa.store":{"flags":{"accountOpen":true}}}}}"""))
        assertEquals(BuildConfig.DEBUG, StoreUiState(accountOpen = false).accountOffered)
        assertTrue(StoreUiState(accountOpen = false, preferences = StorePreferences(accountUnlocked = true)).accountOffered)
    }

    /** Prima di Android 14 una passkey si crea solo con le librerie di Google: senza, l'account non si offre nemmeno se è aperto. */
    @Test
    @Config(sdk = [33])
    fun theAccountIsNotOfferedWhereAPasskeyCannotBeMade() {
        val works = BuildConfig.DEBUG || BuildConfig.GOOGLE_LIBRARIES
        assertEquals(works, StoreUiState(accountOpen = true, preferences = StorePreferences(accountUnlocked = true)).accountOffered)
    }

    @Test
    fun withTheAccountClosedTheStoreIsJustAStore() {
        var offered by mutableStateOf(false)
        var items: List<FluidTabItem> = emptyList()
        val opened = mutableListOf<String>()
        compose.setContent {
            Harness {
                CompositionLocalProvider(LocalAccountOffered provides offered) {
                    items = storeTabItems(pendingUpdates = 0)
                    AccountScreen(fixtureState(), {}, { opened += it })
                }
            }
        }
        advance(600)
        assertEquals("Impostazioni", items.last().label)
        assertEquals(0, count(hasTestTag("account-entry")))
        scrollIntoView(hasTestTag("account-local"))
        scrollIntoView(hasTestTag("account-store"))
        compose.runOnIdle { offered = true }
        advance(600)
        assertEquals("Account", items.last().label)
        scrollIntoView(hasTestTag("account-entry"))
    }

    /** Il tasto della persona nelle barre di Home, Catalogo e Aggiornamenti: c'è solo se c'è un account da offrire. */
    @Test
    fun theBarsOfferTheAccountOnlyWhenItIsOpen() {
        var offered by mutableStateOf(true)
        var page by mutableStateOf(0)
        compose.setContent {
            Harness {
                CompositionLocalProvider(LocalAccountOffered provides offered) {
                    when (page) {
                        0 -> HomeScreen(fixtureState(), {}, {}, {}, {}, {})
                        1 -> CatalogScreen(fixtureState(), {}, {}, {}, {}, {}, {})
                        else -> UpdatesScreen(fixtureState(), {}, {}, {}, {}, {}, {}, {}, {}, {})
                    }
                }
            }
        }
        val label = ApplicationProvider.getApplicationContext<Application>().getString(R.string.tab_account)
        for (next in 0..2) for (open in listOf(true, false)) {
            compose.runOnIdle { page = next; offered = open }
            advance(600)
            assertEquals("pagina $next, aperto $open", if (open) 1 else 0, count(hasContentDescription(label)))
        }
    }

    @Test
    fun sevenTapsOnTheVersionLetWhoAlreadyHasAnAccountIn() {
        var unlocked = 0
        compose.setContent {
            Harness {
                CompositionLocalProvider(LocalAccountOffered provides (unlocked > 0)) {
                    StoreSettingsPage(fixtureState(), {}, {}, {}, {}, {}, {}, {}, {}, onUnlockAccount = { unlocked++ })
                }
            }
        }
        advance(600)
        val version = hasClickAction() and hasAnyDescendant(hasText(BuildConfig.VERSION_NAME))
        scrollIntoView(version)
        repeat(UnlockTaps - 1) { tap(version) }
        assertEquals(0, unlocked)
        tap(version)
        assertEquals(1, unlocked)
    }

    /** Chi arriva da un'altra app: solo le pagine che senza account sono vuote aspettano l'apertura. */
    @Test
    fun onlyThePagesThatNeedAnAccountWaitForIt() {
        val open = StoreDestination.AccountSection.entries.filterNot { it.needsAccount }
        assertEquals(listOf(StoreDestination.AccountSection.Appearance, StoreDestination.AccountSection.Places), open)
        assertTrue(StoreDestination.PeopleContact("p1").needsAccount)
        assertFalse(StoreDestination.Tab.Account.needsAccount)
        assertFalse(StoreDestination.App("dev.pampa.pampai").needsAccount)
    }

    @Test
    fun anEntryWithoutAnApkIsNotShownUntilItHasOne() {
        val apk = VersionInfo(version = "1.0.0", releaseTag = "v1", apkAsset = "a.apk")
        val entries = listOf(
            AppEntry(id = "vuota", name = "Vuota"),
            AppEntry(id = "senza", name = "Senza APK", packageName = "p.senza", stable = VersionInfo(version = "1.0.0")),
            AppEntry(id = "stabile", name = "Stabile", packageName = "p.stabile", stable = apk),
            AppEntry(id = "beta", name = "Beta", packageName = "p.beta", beta = apk),
            AppEntry(id = "mia", name = "Installata", packageName = "p.mia"),
        )
        assertEquals(listOf("beta", "mia", "stabile"), resolveStoreApps(entries) { if (it == "p.mia") VersionInfo("0.9") else null }.map { it.entry.id })
    }

    /** Senza lo Store per orologio nel catalogo, la prima installazione non avrebbe niente da portare. */
    @Test
    fun theWatchIsOfferedOnlyWhenThereIsSomethingToPutOnIt() {
        val wrist = ApplicationProvider.getApplicationContext<Application>().getString(R.string.wrist_title)
        var state by mutableStateOf(fixtureState())
        compose.setContent { Harness { StoreSettingsPage(state, {}, {}, {}, {}, {}, {}, {}, {}) } }
        advance(600)
        scrollIntoView(hasTestTag("account-default-channel"))
        assertEquals(if (BuildConfig.DEBUG && BuildConfig.GOOGLE_LIBRARIES) 1 else 0, count(hasText(wrist)))
        compose.runOnIdle { state = state.copy(storeReleases = StoreReleaseChannels(wear = WearInfo(packageName = "com.pampa.store", stable = WearRelease(version = "0.3")))) }
        advance(600)
        assertEquals(if (BuildConfig.GOOGLE_LIBRARIES) 1 else 0, count(hasText(wrist)))
    }

    @Test
    fun theLicenceListCarriesTheEngineAndThePhaseFiveAttributions() {
        val names = (FluidQrLicenses + StoreThirdPartyLicenses).map { it.name }
        assertTrue(
            names.containsAll(
                listOf(
                    "Fluid Engine",
                    "CameraX",
                    "ZXing",
                    "Bouncy Castle",
                    "OkHttp, Okio",
                    "SLF4J",
                ),
            ),
        )
        val google = listOf("engine-auth-google", "engine-push-fcm", "play-services-wearable 20.0.1")
        assertEquals(if (BuildConfig.GOOGLE_LIBRARIES) google else emptyList(), google.filter { it in names })
        if (!BuildConfig.GOOGLE_LIBRARIES) return
        val permission = StoreThirdPartyLicenses.single { "§ 7" in it.name }
        assertTrue(
            "Pampa Store" in permission.role &&
                "Google Play services" in permission.role &&
                "Firebase Cloud Messaging" in permission.role,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Deep link: «more» e le sezioni dell'account aprono la scheda Account
    // ---------------------------------------------------------------------------------------------

    @Test
    fun moreAndTheAccountSectionsOpenTheAccountTab() {
        val viaLink = StoreDeepLinks.destination(Intent(Intent.ACTION_VIEW, Uri.parse("pampastore://more")))
        assertEquals(StoreDestination.Tab.Account, viaLink)
        assertEquals(StoreDestination.Tab.Account, StoreDeepLinks.destination(Intent(Intent.ACTION_VIEW, Uri.parse("pampastore://account"))))
        for (section in listOf("account", "signin", "google", "devices", "appearance", "places", "more")) {
            val intent = Intent(AiAssistClientConfig.StoreActionOpen).putExtra(AiAssistClientConfig.StoreExtraSection, section)
            assertEquals(section, StoreDestination.Tab.Account, StoreDeepLinks.accountDestination(intent))
        }
        assertEquals("pampastore://account", StoreDeepLinks.uri(StoreDestination.Tab.Account).toString())
        assertNull(StoreDeepLinks.destination(Intent(Intent.ACTION_VIEW, Uri.parse("pampastore://altro"))))
        assertEquals(StoreDestination.Tab.Updates, StoreDeepLinks.destination(Intent(Intent.ACTION_VIEW, Uri.parse(StoreDeepLinks.UPDATES))))
    }

    // ---------------------------------------------------------------------------------------------
    // Matrice di accessibilità: testo al 200%, da destra a sinistra, chiaro e scuro, movimento ridotto
    // ---------------------------------------------------------------------------------------------

    private data class Look(val fontScale: Float, val rtl: Boolean, val dark: Boolean, val reducedMotion: Boolean)

    private enum class Page { Home, Catalog, Updates, Detail, Account }

    @Test
    fun everyScreenRendersAtLargeTextRtlDarkAndReducedMotion() {
        val looks = listOf(
            Look(fontScale = 2f, rtl = false, dark = false, reducedMotion = false),
            Look(fontScale = 1f, rtl = true, dark = true, reducedMotion = false),
            Look(fontScale = 1f, rtl = false, dark = true, reducedMotion = true),
            Look(fontScale = 2f, rtl = true, dark = true, reducedMotion = true),
        )
        var look by mutableStateOf(looks.first())
        var page by mutableStateOf(Page.Home)
        compose.setContent {
            Harness(
                preferences = StorePreferences(themeMode = if (look.dark) AppThemeMode.DARK.name else AppThemeMode.LIGHT.name),
                fontScale = look.fontScale,
                rtl = look.rtl,
                reducedMotion = look.reducedMotion,
            ) {
                val state = fixtureState()
                when (page) {
                    Page.Home -> HomeScreen(state, {}, {}, {}, {}, {})
                    Page.Catalog -> CatalogScreen(state, {}, {}, {}, {}, {}, {})
                    Page.Updates -> UpdatesScreen(state, {}, {}, {}, {}, {}, {}, {}, {}, {})
                    Page.Detail -> DetailScreen(keyVoice(), StorePreferences(), InstallPrerequisites(), {}, {}, {}, {}, {})
                    Page.Account -> AccountScreen(state, {}, {})
                }
            }
        }
        for (current in looks) {
            look = current
            for (screen in Page.entries) {
                page = screen
                advance(500)
                val what = "$screen con $current"
                when (screen) {
                    Page.Home -> {
                        assertTagged("home-hero", what)
                        assertHasDescription("Aggiorna catalogo", what)
                        assertHasDescription("Account", what)
                    }
                    Page.Catalog -> {
                        assertTagged("catalog-search", what)
                        assertTagged("catalog-ownership-filter", what)
                        assertHasDescription("Aggiorna catalogo", what)
                    }
                    Page.Updates -> {
                        assertTagged("updates-hero", what)
                        assertHasDescription("Controlla aggiornamenti", what)
                        assertHasDescription("Trasferimenti", what)
                    }
                    Page.Detail -> {
                        assertTagged("detail-hero", what)
                        assertActionSays("Aggiorna a 2.1.0")
                    }
                    Page.Account -> {
                        assertTagged("account-entry", what)
                        assertHasDescription("Aggiorna", what)
                    }
                }
            }
        }
    }

    @Test
    fun keyInteractiveControlsMeetMinimum48dpTouchTarget() {
        compose.setContent {
            Harness {
                UpdatesScreen(
                    state = fixtureState(),
                    onRefresh = {},
                    onUpdateAll = {},
                    onUpdateOne = {},
                    onInstallStoreUpdate = {},
                    onRetryFailed = {},
                    onClearQueue = {},
                    onOpenApp = {},
                    onOpenCatalog = {},
                    onOpenInstallSettings = {},
                )
            }
        }
        advance(600)
        scrollIntoView(hasTestTag("updates-select-all"))
        val box = compose.onNode(hasTestTag("updates-select-all"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Target troppo basso: ${box.height}", box.height >= 48f)
    }

    private fun assertHasDescription(description: String, what: String) {
        assertTrue(
            "«$description» per TalkBack in $what",
            compose.onAllNodes(hasContentDescription(description), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Corredo
    // ---------------------------------------------------------------------------------------------

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val isDropdown = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)
    private val isToggle = SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)
    private val isLazyList = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)

    /** Il tasto a goccia del dettaglio: il nodo che TalkBack legge (nome e azione). */
    private val action: SemanticsMatcher =
        SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and
            (hasTestTag("detail-action") or hasAnyAncestor(hasTestTag("detail-action")))

    /** La scheda di vetro [label] dentro il selettore [tag]. */
    private fun tab(tag: String, label: String): SemanticsMatcher =
        isTab and hasAnyAncestor(hasTestTag(tag)) and (hasText(label) or hasAnyDescendant(hasText(label)))

    // Sempre l'albero non fuso: le schermate di vetro hanno migliaia di nodi, e fonderli a ogni domanda
    // (come fa performScrollToNode a ogni passo) costa minuti.
    private fun count(matcher: SemanticsMatcher): Int =
        compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun node(matcher: SemanticsMatcher): SemanticsNodeInteraction =
        compose.onAllNodes(matcher, useUnmergedTree = true)[0]

    /** Un tocco: l'azione OnClick della semantica quando il nodo ce l'ha (come TalkBack), se no il dito al centro. */
    private fun tap(matcher: SemanticsMatcher) {
        val target = node(matcher)
        if (SemanticsActions.OnClick in target.fetchSemanticsNode().config) {
            target.performSemanticsAction(SemanticsActions.OnClick)
        } else {
            target.performClick()
        }
        advance(300)
    }

    /**
     * Scorre la lista della pagina finché [matcher] non è dentro lo schermo, lontano dalla barra in alto e dalla
     * capsula in basso: a passi con `ScrollBy`, senza il giro di `performScrollToNode` sull'albero fuso. In fondo
     * (o in cima) alla lista, dove non si scorre più, basta che sia dentro lo schermo.
     */
    private fun scrollIntoView(matcher: SemanticsMatcher) {
        val root = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val top = root.top + root.height * 0.12f
        val bottom = root.bottom - root.height * 0.2f
        var previous: androidx.compose.ui.geometry.Rect? = null
        repeat(60) {
            val found = compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()
                .firstOrNull()?.boundsInRoot
            // In fondo la lista non scorre più (o cede appena, con l'elastico dell'engine): basta che sia in vista.
            val settled = found != null && previous != null && kotlin.math.abs(found.top - previous!!.top) < 8f
            if (settled && found!!.top >= root.top && found.bottom <= root.bottom) return
            previous = found
            val delta = when {
                found == null -> root.height * 0.4f
                found.top < top -> -(top - found.top + 1f)
                found.bottom > bottom -> (found.bottom - bottom + 1f).coerceAtMost(root.height * 0.4f)
                else -> return
            }
            node(isLazyList).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, delta) }
            advance(100)
        }
        throw AssertionError("non trovato scorrendo: ${matcher.description}")
    }

    private fun assertActionSays(expected: String) {
        val actual = node(action).fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
        assertEquals(listOf(expected), actual)
    }

    private fun assertTagged(tag: String, what: String) {
        assertTrue("«$tag» in $what", count(hasTestTag(tag)) > 0)
    }

    private fun advance(ms: Long) {
        var left = ms
        while (left > 0) {
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(16)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            left -= 16
        }
        compose.waitForIdle()
    }

    @Composable
    private fun Harness(
        preferences: StorePreferences = StorePreferences(),
        wide: Boolean = false,
        fontScale: Float = 1f,
        rtl: Boolean = false,
        reducedMotion: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        PampaTheme(preferences) {
            val base = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(base.density, fontScale),
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                LocalFluidMotionPolicy provides if (reducedMotion) FluidMotionPolicy(durationScale = 0f) else LocalFluidMotionPolicy.current,
                LocalStoreLayout provides StoreLayout(wide = wide),
            ) {
                val modal = rememberFluidGlassModalHostState()
                val morph = rememberFluidMorphMenuState()
                val backdrop = rememberGlassBackdrop()
                CompositionLocalProvider(
                    LocalFluidGlassModalHostState provides modal,
                    LocalFluidMorphMenuState provides morph,
                ) {
                    FluidSelectHost(modifier = Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize()) {
                            content()
                            FluidGlassModalHost(state = modal, backdrop = null)
                            FluidMorphMenuHost(state = morph, backdrop = backdrop)
                        }
                    }
                }
            }
        }
    }

    /** Il guscio vero, con una pagina vuota al posto dell'host delle pagine. */
    @Composable
    private fun Suite(pendingUpdates: Int, route: String = Routes.Home) {
        PampaNavigationSuite(
            currentRoute = route,
            pages = rememberFluidPageHostState(),
            events = emptyFlow(),
            onEventAction = {},
            pendingUpdates = pendingUpdates,
            transferOverview = MutableStateFlow(FluidTransferOverview()),
            transferControls = NoTransfers,
            onOpenTransfers = {},
            onSelect = {},
        ) { Box(Modifier.fillMaxSize()) }
    }

    private object NoTransfers : FluidTransferControls {
        override fun pause(id: String) = Unit
        override fun resume(id: String) = Unit
        override fun retry(id: String) = Unit
        override fun force(id: String) = Unit
        override fun cancel(id: String) = Unit
        override fun clearFinished() = Unit
    }

    private fun keyVoice(
        download: DownloadState = DownloadState.Idle,
        installed: String? = "2.0.0",
    ) = StoreApp(
        entry = AppEntry(
            id = "keyvoice",
            name = "KeyVoice",
            description = "Voce e accessibilità",
            packageName = "com.pampa.keyvoice",
            category = "Accessibilità",
            stable = VersionInfo("2.1.0", apkAsset = "keyvoice.apk", releaseTag = "v2.1.0"),
            beta = VersionInfo("2.2.0-beta", apkAsset = "keyvoice-beta.apk", releaseTag = "v2.2.0-beta"),
            history = listOf(
                VersionInfo("2.1.0", apkAsset = "keyvoice.apk", releaseTag = "v2.1.0", changelog = "Voci nuove"),
                VersionInfo("2.0.0", apkAsset = "keyvoice-2.0.0.apk", releaseTag = "v2.0.0", changelog = "Prima versione"),
            ),
        ),
        installedVersion = installed,
        installedChannel = installed?.let { Channel.STABLE },
        availableVersion = "2.1.0",
        hasUpdate = installed != null && installed != "2.1.0",
        downloadState = download,
    )

    private fun fixtureState() = StoreUiState(
        apps = listOf(
            keyVoice(),
            StoreApp(
                entry = AppEntry(
                    id = "galleria",
                    name = "Galleria",
                    description = "Foto organizzate con semplicità",
                    packageName = "com.pampa.galleria",
                    category = "Foto",
                    stable = VersionInfo("3.0.0", apkAsset = "galleria.apk", releaseTag = "v3.0.0"),
                ),
                installedVersion = "2.9.0",
                installedChannel = Channel.STABLE,
                availableVersion = "3.0.0",
                hasUpdate = true,
            ),
            StoreApp(
                entry = AppEntry(
                    id = "pampa-invaders",
                    name = "Pampa Invaders",
                    description = "Arcade a colpi di laser",
                    packageName = "com.pampa.invaders",
                    category = "Giochi",
                    stable = VersionInfo("1.0.0", apkAsset = "invaders.apk", releaseTag = "v1.0.0"),
                ),
            ),
        ),
        isLoading = false,
        preferences = StorePreferences(),
    )
}
