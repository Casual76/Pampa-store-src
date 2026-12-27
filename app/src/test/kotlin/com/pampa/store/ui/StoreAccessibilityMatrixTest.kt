package com.pampa.store.ui

import androidx.test.core.app.ApplicationProvider
import android.content.res.Configuration
import android.os.Looper
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.pampa.store.ComposeHostRule
import com.pampa.store.R
import com.pampa.store.account.AccountTestApplication
import com.pampa.store.account.Friend
import com.pampa.store.account.MailPackage
import com.pampa.store.account.PeoplePhone
import com.pampa.store.account.TestCredentials
import com.pampa.store.data.AccentPresetId
import com.pampa.store.data.AppEntry
import com.pampa.store.data.AppThemeMode
import com.pampa.store.data.DownloadState
import com.pampa.store.data.StoreApp
import com.pampa.store.data.StoreEvent
import com.pampa.store.data.StoreEventTone
import com.pampa.store.data.StorePreferences
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.VersionInfo
import com.pampa.store.platform.StoreNotifyChannels
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferControls
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferOverview
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.people.testing.FakePeopleServer
import dev.antigravity.fluidengine.qr.ProvideFluidQr
import dev.antigravity.fluidengine.ui.R as FluidR
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicyProvider
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHealthPage
import dev.antigravity.fluidengine.ui.fluid.FluidNotifyPageTags
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.transfer.FluidTransfersPage
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.navigation.FluidNavHost
import dev.antigravity.fluidengine.ui.navigation.composable
import dev.antigravity.fluidengine.ui.page.rememberFluidPageHostState
import dev.antigravity.fluidengine.ui.theme.FluidScreenSurface
import java.time.Duration
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-mdpi", application = AccountTestApplication::class)
class StoreAccessibilityMatrixTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule(order = 0) val composeHost = ComposeHostRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transfers = MutableStateFlow(FluidTransferOverview())
    private val events = MutableSharedFlow<StoreEvent>(extraBufferCapacity = 4)
    private lateinit var navigator: NavHostController
    private val route get() = navigator.currentDestination?.route
    private var wide: Boolean? = null
    private var observedMotionPolicy: FluidMotionPolicy? = null

    @Before
    fun setUp() {
        FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = false)
        compose.mainClock.autoAdvance = false
        // La pagina degli avvisi si prova intera, con le righe che lo Store aggiunge quando le offre.
        StoreNotifyChannels.offer(ApplicationProvider.getApplicationContext(), account = true, watch = true)
    }

    @After
    fun tearDown() {
        scope.cancel()
        FluidGlassDiagnostics.resetForTesting()
    }

    @Test
    fun wcagContrastMeets4Point5AcrossAllAccentsInLightDarkAndAmoled() {
        val schemes = LinkedHashMap<String, ColorScheme>()
        compose.setContent {
            for (preset in AccentPresetId.entries) {
                for ((label, prefs) in listOf(
                    "light" to StorePreferences(themeMode = AppThemeMode.LIGHT.name, accentPreset = preset.storageName),
                    "dark" to StorePreferences(themeMode = AppThemeMode.DARK.name, accentPreset = preset.storageName, pureBlack = false),
                    "amoled" to StorePreferences(themeMode = AppThemeMode.DARK.name, accentPreset = preset.storageName, pureBlack = true),
                )) {
                    PampaTheme(prefs) {
                        val scheme = MaterialTheme.colorScheme
                        SideEffect { schemes["${preset.storageName}/$label"] = scheme }
                    }
                }
            }
        }
        settle(frames = 8)
        assertEquals(AccentPresetId.entries.size * 3, schemes.size)

        schemes.forEach { (id, s) ->
            assertContrast("$id onBackground/background", s.onBackground, s.background)
            assertContrast("$id onSurface/surface", s.onSurface, s.surface)
            assertContrast("$id onSurfaceVariant/surface", s.onSurfaceVariant, s.surface)
            assertContrast("$id onPrimary/primary", s.onPrimary, s.primary)
            assertContrast("$id onPrimaryContainer/primaryContainer", s.onPrimaryContainer, s.primaryContainer)
            assertContrast("$id onSecondaryContainer/secondaryContainer", s.onSecondaryContainer, s.secondaryContainer)
            assertContrast("$id onError/error", s.onError, s.error)
            assertContrast("$id onErrorContainer/errorContainer", s.onErrorContainer, s.errorContainer)
        }
    }

    @Test
    fun italianCompactPhoneLight200FullCoverage() = verifyMatrixCell(
        widthDp = 360,
        theme = AppThemeMode.LIGHT,
        rtl = false,
        reducedMotion = false,
        fullHubSweep = true,
    )

    @Test
    fun italianCompactPhoneDark200() = verifyMatrixCell(
        widthDp = 360,
        theme = AppThemeMode.DARK,
        rtl = false,
        reducedMotion = false,
        fullHubSweep = false,
    )

    @Test
    fun italianCompactPhoneReducedMotion200() = verifyMatrixCell(
        widthDp = 360,
        theme = AppThemeMode.LIGHT,
        rtl = false,
        reducedMotion = true,
        fullHubSweep = false,
    )

    @Test
    @Config(qualifiers = "it-rIT-w840dp-h1200dp-mdpi")
    fun italianTabletDark200() = verifyMatrixCell(
        widthDp = 840,
        theme = AppThemeMode.DARK,
        rtl = false,
        reducedMotion = false,
        fullHubSweep = false,
    )

    @Test
    @Config(qualifiers = "ar-ldrtl-w360dp-h800dp-mdpi")
    fun rtlCompactPhoneLight200() = verifyMatrixCell(
        widthDp = 360,
        theme = AppThemeMode.LIGHT,
        rtl = true,
        reducedMotion = false,
        fullHubSweep = false,
    )

    @Test
    @Config(qualifiers = "ar-ldrtl-w840dp-h1200dp-mdpi")
    fun rtlTabletDark200() = verifyMatrixCell(
        widthDp = 840,
        theme = AppThemeMode.DARK,
        rtl = true,
        reducedMotion = false,
        fullHubSweep = false,
    )

    private fun verifyMatrixCell(
        widthDp: Int,
        theme: AppThemeMode,
        rtl: Boolean,
        reducedMotion: Boolean,
        fullHubSweep: Boolean,
    ) {
        val activity = compose.activity
        val config = activity.resources.configuration
        assertEquals(widthDp, config.screenWidthDp)
        val expectedDir = if (rtl) Configuration.SCREENLAYOUT_LAYOUTDIR_RTL else Configuration.SCREENLAYOUT_LAYOUTDIR_LTR
        assertEquals(expectedDir, config.screenLayout and Configuration.SCREENLAYOUT_LAYOUTDIR_MASK)

        val server = FakePeopleServer()
        val phone = PeoplePhone(activity.applicationContext, folder.newFolder(), server, scope)
        phone.account.extraRoutes = populatedHubRoutes()
        val friend = Friend(server, folder.newFolder(), "Ada Rossi")

        val preferences = StorePreferences(themeMode = theme.name)
        val state = fixtureState(preferences)
        val detailRoute = Routes.detail("notes")
        val personRoute = Routes.personDetail(friend.code)
        val motionPolicy = if (reducedMotion) FluidMotionPolicy(durationScale = 0f, clockScale = 0f) else FluidMotionPolicy.Default

        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                PampaTheme(preferences) {
                    ProvideFluidQr {
                        FluidMotionPolicyProvider(motionPolicy) {
                            val currentPolicy = LocalFluidMotionPolicy.current
                            SideEffect { observedMotionPolicy = currentPolicy }
                            FluidScreenSurface(Modifier.fillMaxSize()) {
                                val navController = rememberNavController()
                                SideEffect { navigator = navController }
                                val entry by navController.currentBackStackEntryAsState()
                                val pages = rememberFluidPageHostState()
                                val session by phone.host.session.state.collectAsStateWithLifecycle()
                                val accountState by phone.host.controller.state.collectAsStateWithLifecycle()
                                val context = LocalContext.current
                                PampaNavigationSuite(
                                    currentRoute = entry?.destination?.route,
                                    pages = pages,
                                    events = events,
                                    onEventAction = {},
                                    pendingUpdates = 1,
                                    transferOverview = transfers,
                                    transferControls = NoTransfers,
                                    onOpenTransfers = { navController.navigate(Routes.Transfers) },
                                    onSelect = { navController.navigate(it) },
                                ) { shell ->
                                    wide = LocalStoreLayout.current.wide
                                    FluidNavHost(navController, Routes.Home, modifier = Modifier.fillMaxSize(), state = pages) {
                                        composable(Routes.Home) {
                                            TabPage(shell) {
                                                HomeScreen(
                                                    state = state,
                                                    onRefresh = {},
                                                    onOpenApp = { navController.navigate(Routes.detail(it)) },
                                                    onOpenCatalog = { navController.navigate(Routes.Catalog) },
                                                    onShowUpdates = { navController.navigate(Routes.Updates) },
                                                    onLaunchApp = {},
                                                    onOpenAccount = { navController.navigate(Routes.Account) },
                                                    onOpenTransfers = { navController.navigate(Routes.Transfers) },
                                                )
                                            }
                                        }
                                        composable(Routes.Catalog) {
                                            TabPage(shell) {
                                                CatalogScreen(
                                                    state = state,
                                                    onRefresh = {},
                                                    onSearch = {},
                                                    onCategory = {},
                                                    onOwnership = {},
                                                    onOpenApp = { navController.navigate(Routes.detail(it)) },
                                                    onLaunchApp = {},
                                                    onOpenAccount = { navController.navigate(Routes.Account) },
                                                )
                                            }
                                        }
                                        composable(Routes.Updates) {
                                            TabPage(shell) {
                                                UpdatesScreen(
                                                    state = state,
                                                    onRefresh = {},
                                                    onUpdateAll = {},
                                                    onUpdateOne = {},
                                                    onInstallStoreUpdate = {},
                                                    onRetryFailed = {},
                                                    onClearQueue = {},
                                                    onOpenApp = { navController.navigate(Routes.detail(it)) },
                                                    onOpenCatalog = { navController.navigate(Routes.Catalog) },
                                                    onOpenInstallSettings = {},
                                                    onOpenTransfers = { navController.navigate(Routes.Transfers) },
                                                    onOpenAccount = { navController.navigate(Routes.Account) },
                                                )
                                            }
                                        }
                                        composable(Routes.Account) {
                                            TabPage(shell) {
                                                val signedIn = session is HostSession.SignedIn
                                                AccountScreen(
                                                    state = state,
                                                    onRefresh = {},
                                                    open = { navController.navigate(it) },
                                                    account = session.asAccountState(accountState),
                                                    hub = accountState,
                                                    overview = rememberAccountOverview(phone.host, signedIn),
                                                    people = rememberPeopleSummary(phone.host, signedIn),
                                                )
                                            }
                                        }
                                        composable(Routes.StoreSettings) {
                                            PushedPage(shell) {
                                                StoreSettingsPage(state, { navController.popBackStack() }, { navController.navigate(it) }, {}, {}, {}, {}, {}, {})
                                            }
                                        }
                                        composable(Routes.StoreDownloads) {
                                            PushedPage(shell) {
                                                StoreDownloadsPage(state, { navController.popBackStack() }, { navController.navigate(it) }, {})
                                            }
                                        }
                                        composable(detailRoute) {
                                            PushedPage(shell) {
                                                DetailScreen(
                                                    app = state.apps.first(),
                                                    preferences = preferences,
                                                    prerequisites = state.prerequisites,
                                                    onBack = { navController.popBackStack() },
                                                    onInstall = {},
                                                    onInstallVersion = {},
                                                    onOpen = {},
                                                    onOpenInstallSettings = {},
                                                    onRefresh = {},
                                                )
                                            }
                                        }
                                        composable(Routes.Transfers) {
                                            PushedPage(shell) {
                                                FluidTransfersPage(
                                                    items = emptyList(),
                                                    controls = NoTransfers,
                                                    onBack = { navController.popBackStack() },
                                                )
                                            }
                                        }
                                        composable(Routes.Notifications) {
                                            PushedPage(shell) {
                                                StoreNotificationSettingsPage(
                                                    onBack = { navController.popBackStack() },
                                                    onOpenHealth = { navController.navigate(Routes.NotificationHealth) },
                                                )
                                            }
                                        }
                                        composable(Routes.NotificationHealth) {
                                            PushedPage(shell) {
                                                FluidNotificationHealthPage(
                                                    center = remember(context) { FluidNotify.get(context).center },
                                                    onBack = { navController.popBackStack() },
                                                )
                                            }
                                        }
                                        for (accountRoute in Routes.accountPages) {
                                            composable(accountRoute) {
                                                PushedPage(shell) {
                                                    AccountHubPage(
                                                        route = accountRoute,
                                                        host = phone.host,
                                                        storeState = state,
                                                        lock = null,
                                                        open = { navController.navigate(it) },
                                                        back = { navController.popBackStack() },
                                                    )
                                                }
                                            }
                                        }
                                        composable(personRoute) {
                                            PushedPage(shell) {
                                                AccountHubPage(
                                                    route = Routes.AccountPersonDetail,
                                                    host = phone.host,
                                                    storeState = state,
                                                    lock = null,
                                                    open = { navController.navigate(it) },
                                                    back = { navController.popBackStack() },
                                                    argument = friend.code,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        settle()
        assertEquals(widthDp >= 600, wide)
        assertEquals(reducedMotion, observedMotionPolicy?.reducedMotion)
        if (reducedMotion) {
            assertFalse(checkNotNull(observedMotionPolicy).allowDecorativeMotion)
            assertEquals(0f, checkNotNull(observedMotionPolicy).specScale, 0.001f)
        }

        // Verifica liveRegion sulla notifica in-app (FluidNotificationHost) tramite StoreEvent reale.
        assertTrue(events.tryEmit(StoreEvent(id = "a11y-event", title = "Catalogo aggiornato", message = "Tutto pronto", tone = StoreEventTone.Info)))
        settle(frames = 24)
        val liveBanners = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)).fetchSemanticsNodes()
        assertTrue("Il banner StoreEvent deve esporre LiveRegion", liveBanners.isNotEmpty())

        // 1. Scheda Home: pillola, controlli ≥ 48 dp, riga singola TalkBack.
        checkTabs(rtl)
        checkVisibleControls()
        val notesRow = reachable(hasText("Pampa Notes") and hasClickAction()).fetchSemanticsNode()
        assertTrue(
            "La riga app deve restare un solo nodo TalkBack cliccabile senza figli cliccabili duplicati",
            notesRow.children.none { SemanticsActions.OnClick in it.config },
        )
        reachable(action(R.string.action_show_updates))

        // 2. DetailScreen (raggiunto davvero tramite PushedPage): LiveRegion sullo stato download + cronologia.
        show(detailRoute)
        checkPushedPage()
        val downloadStatus = reachable(hasTestTag("download-status")).fetchSemanticsNode()
        assertEquals(
            "DownloadStatusCard deve esporre LiveRegion Polite per TalkBack",
            LiveRegionMode.Polite,
            downloadStatus.config.getOrNull(SemanticsProperties.LiveRegion),
        )
        reachable(hasTestTag("detail-channel"))
        reachable(hasTestTag("history-1.0.0"))
        compose.runOnIdle { navigator.popBackStack() }
        settle(frames = 48)

        // 3. Scheda Catalogo.
        tapTab(R.string.tab_catalog)
        reachable(hasSetTextAction() and hasText(string(R.string.catalog_search_placeholder)))
        reachable(action(R.string.catalog_category))
        reachable(action(R.string.catalog_sort))
        checkVisibleControls()

        // 4. Scheda Aggiornamenti.
        tapTab(R.string.tab_updates)
        reachable(action(R.string.updates_select_all))
        checkVisibleControls()

        // 5. Scheda Account (+ sezione Licenze e nota GPL-3.0 § 7 a 200%).
        tapTab(R.string.tab_account)
        checkVisibleControls()
        if (fullHubSweep) {
            show(Routes.StoreDownloads)
            checkPushedPage()
            reachable(action(R.string.action_transfers))
            show(Routes.StoreSettings)
            checkPushedPage()
            val gplNode = reachable(hasTestTag("account-gpl"), allowTallerThanViewport = true).fetchSemanticsNode()
            assertNoTextTruncation("account-gpl", gplNode, checkHeight = true)
            compose.runOnIdle { navigator.popBackStack(Routes.Account, inclusive = false) }
            settle(frames = 48)
        }

        // 6. AccountSignIn (da disconnesso, attraverso AccountHubPage + PushedPage veri).
        reachable(action(R.string.acct_entry_have)).performClick()
        settle(frames = 48)
        checkPushedPage()
        reachable(action(R.string.hub_signin_passkey))
        reachable(action(R.string.hub_signin_recovery))
        show(Routes.AccountRegister)
        checkPushedPage()
        reachable(hasText(string(R.string.hub_create_passkey)))

        // Accediamo e attiviamo Persone per collaudare tutte le pagine dell'Hub da connesso.
        runBlocking {
            phone.signIn()
            // Con i dati cifrati aperti qui: è lo stato in cui le pagine mostrano tutto quello che hanno.
            val controller = phone.host.controller
            assertNotNull(controller.perform { controller.startEncryption(TestCredentials()) })
            assertNotNull(controller.perform { controller.recoveryCodeSeen() })
            val people = phone.host.people
            assertTrue(people.activate("Maria Verdi"))
            friend.client.publish()
            friend.client.request(friend.client.lookup(checkNotNull(people.view.value.code)), "Ciao")
            people.ring()
            assertNotNull(people.accept(people.view.value.requests.single().n))
            friend.client.pickup()
            people.ring()
        }
        settle(frames = 16)

        show(Routes.Notifications)
        checkPushedPage()
        val watch = reachable(hasTestTag(FluidNotifyPageTags.channel(StoreNotifyChannels.WATCH)),
            allowTallerThanViewport = true).fetchSemanticsNode()
        assertNoTextTruncation("notifications-watch", watch, checkHeight = true)

        if (fullHubSweep) {
            show(Routes.Transfers)
            checkPushedPage()

            show(Routes.NotificationHealth)
            checkPushedPage()

            show(Routes.AccountGoogle)
            checkPushedPage()
            reachable(action(R.string.hub_continue_google).or(hasText(string(R.string.hub_google_disabled))))

            show(Routes.AccountProfile)
            checkPushedPage()
            reachable(action(R.string.hub_signout))

            show(Routes.AccountMethods)
            checkPushedPage()
            reachable(action(R.string.hub_add_passkey))

            show(Routes.AccountDevices)
            checkPushedPage()
            reachable(action(R.string.hub_signout_others))

            show(Routes.AccountPlaces)
            checkPushedPage()
            reachable(action(R.string.hub_place_add))
            reachable(action(R.string.hub_place_access))

            show(Routes.AccountPlaceAccess)
            checkPushedPage()

            show(Routes.AccountAppearance)
            checkPushedPage()

            show(Routes.AccountBackup)
            checkPushedPage()
            reachable(action(R.string.hub_backup_now))

            show(Routes.AccountActivity)
            checkPushedPage()

            show(Routes.AccountApps)
            checkPushedPage()

            show(Routes.AccountPeopleAdd)
            checkPushedPage()
            compose.onNode(hasSetTextAction() and hasContentDescription(string(R.string.people_code_field))).assertIsEnabled()
            compose.onNode(action(R.string.hub_cancel)).performClick()
            settle()
            reachable(action(R.string.people_scan))
        }

        show(Routes.AccountSecurity)
        checkPushedPage()
        reachable(action(R.string.hub_methods))
        reachable(action(R.string.acct_transfer_title))

        show(Routes.AccountRecoveryCode)
        checkPushedPage(secure = true)
        reachable(action(R.string.hub_create_recovery).or(action(R.string.acct_code_replace)))

        show(Routes.AccountQrTransfer)
        checkPushedPage(secure = true)
        // Chi i dati li legge già può solo darli: un'azione sola, quella giusta.
        reachable(action(R.string.hub_scan_qr))
        assertTrue(compose.onAllNodes(action(R.string.hub_show_qr)).fetchSemanticsNodes().isEmpty())

        show(Routes.AccountPeople)
        checkPushedPage()
        reachable(action(R.string.people_findable))
        reachable(action(R.string.people_show_qr)).performClick()
        settle()
        checkPushedPage(secure = true)
        val qr = hasContentDescription(string(R.string.people_qr_description))
        // newQr termina su IO. Con autoAdvance disattivato, senza un frame dopo la risposta
        // la ricomposizione resta in attesa anche se il QR è già pronto.
        compose.waitUntil(5_000) {
            settle(frames = 1)
            compose.onAllNodes(qr).fetchSemanticsNodes().isNotEmpty()
        }
        reachable(qr)

        show(personRoute)
        checkPushedPage()
        reachable(action(R.string.people_block))
        reachable(action(R.string.people_remove))

        show(Routes.AccountChat)
        checkPushedPage()
        reachable(action(R.string.chat_grant))
        reachable(action(R.string.chat_receipts))

        compose.runOnIdle { navigator.popBackStack(Routes.Account, inclusive = false) }
        settle(frames = 48)
        checkTabs(rtl)
    }

    private fun assertContrast(label: String, fg: Color, bg: Color) {
        val ratio = contrastRatio(fg, bg)
        assertTrue(
            "$label contrasto WCAG troppo basso: %.2f < 4.50".format(ratio),
            ratio >= 4.5,
        )
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val l1 = a.luminance().toDouble()
        val l2 = b.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun checkTabs(rtl: Boolean) {
        val pill = compose.onNode(hasTestTag("store-tab-bar"), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val root = rootBounds()
        val tabs = listOf(R.string.tab_home, R.string.tab_catalog, R.string.tab_updates, R.string.tab_account)
            .map { compose.onNode(tab(it)).assertIsEnabled().fetchSemanticsNode() }
        assertEquals(4, compose.onAllNodes(tabRole).fetchSemanticsNodes().size)
        assertTrue("Tabs must share a bottom pill: $pill in $root", pill.center.y > root.height * 0.75f)
        val minTouchPx = 48f * compose.density.density - 1f
        tabs.forEach { node ->
            assertTrue("Tab outside pill: ${node.boundsInRoot} in $pill", fullyInside(node.boundsInRoot, pill))
            assertTrue(
                "Tab target below 48 dp: ${node.touchBoundsInRoot} (min $minTouchPx px)",
                node.touchBoundsInRoot.width >= minTouchPx && node.touchBoundsInRoot.height >= minTouchPx,
            )
            // FT-02a (R36): nessuna etichetta della barra può essere tagliata in altezza o oltre il box;
            // su telefono 360 dp al 200% l'etichetta lunga può ellissare pulitamente a destra, su tablet mai.
            assertNoTextTruncation("tab", node, checkHeight = true, allowEllipsis = wide != true)
        }
        tabs.map { it.boundsInRoot }.zipWithNext().forEach { (start, end) ->
            assertEquals(start.center.y, end.center.y, 1f)
            if (rtl) {
                assertTrue("Tabs must follow RTL order without overlap: $start -> $end", start.left >= end.right - 1f)
            } else {
                assertTrue("Tabs must follow LTR order without overlap: $start -> $end", start.right <= end.left + 1f)
            }
        }
    }

    private fun checkPushedPage(secure: Boolean = false) {
        assertEquals(secure, compose.runOnIdle { compose.activity.window.attributes.flags and FLAG_SECURE != 0 })
        assertTrue(compose.onAllNodes(hasTestTag("store-tab-bar"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        val back = hasContentDescription(string(FluidR.string.fluid_label_back)) and hasClickAction()
        compose.onNode(back).assertIsEnabled()
        checkVisibleControls()
    }

    private fun checkVisibleControls() {
        val visible = compose.onAllNodes(hasClickAction() or hasSetTextAction()).fetchSemanticsNodes()
            .filter { !it.boundsInRoot.isEmpty }
        assertTrue("$route has no visible controls", visible.isNotEmpty())
        val minTouchPx = 48f * compose.density.density - 1f
        val root = rootBounds()
        visible.forEach { node ->
            val config = node.config
            val hasName = config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.isNotBlank() } ||
                config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any(String::isNotBlank)
            assertTrue("$route has an unlabeled TalkBack control: $config", hasName)

            val bounds = node.boundsInRoot
            val fullyOnScreen = bounds.top >= root.top + 4f && bounds.bottom <= root.bottom - 4f &&
                bounds.left >= root.left + 4f && bounds.right <= root.right - 4f
            if (fullyOnScreen) {
                val touch = node.touchBoundsInRoot
                assertTrue(
                    "$route control below 48 dp touch target (${touch.width}x${touch.height} px < $minTouchPx): $config",
                    touch.width >= minTouchPx && touch.height >= minTouchPx,
                )
            }
            val role = config.getOrNull(SemanticsProperties.Role)
            if (role == Role.Button) {
                assertNoTextTruncation(route.orEmpty(), node, checkHeight = true)
            }
        }
    }

    private fun assertNoTextTruncation(
        where: String,
        node: SemanticsNode,
        checkHeight: Boolean,
        allowEllipsis: Boolean = false,
    ) {
        val getLayout = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return
        val results = mutableListOf<TextLayoutResult>()
        getLayout(results)
        results.forEach { layout ->
            val ellipsized = !allowEllipsis && (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
            val drawnWidth = (0 until layout.lineCount)
                .maxOfOrNull { layout.getLineRight(it) - layout.getLineLeft(it) } ?: 0f
            val clippedWidth = drawnWidth > layout.size.width + 1f
            val clippedHeight = checkHeight &&
                ((!allowEllipsis && layout.didOverflowHeight) || layout.multiParagraph.height > layout.size.height + 1f)
            assertFalse(
                "$where: testo troncato nel controllo '${layout.layoutInput.text}' " +
                    "(ellipsized=$ellipsized, drawnW=$drawnWidth, box=${layout.size}, " +
                    "hOverflow=${layout.didOverflowHeight}, paraH=${layout.multiParagraph.height})",
                ellipsized || clippedWidth || clippedHeight,
            )
        }
    }

    private fun reachable(
        matcher: SemanticsMatcher,
        allowTallerThanViewport: Boolean = false,
    ): SemanticsNodeInteraction {
        val root = rootBounds()
        repeat(60) {
            val topInset = topToolbarBottom(root)
            val pill = compose.onAllNodes(hasTestTag("store-tab-bar"), useUnmergedTree = true)
                .fetchSemanticsNodes().singleOrNull()?.boundsInRoot
            val bottomInset = pill?.takeUnless { it.isEmpty }?.top ?: root.bottom
            val viewport = Rect(root.left, topInset, root.right, bottomInset)
            val match = compose.onAllNodes(matcher).fetchSemanticsNodes().firstOrNull()
            val bounds = match?.let(::unclippedBounds)
            if (bounds != null) {
                val fitsHorizontally = bounds.left >= viewport.left - 1f && bounds.right <= viewport.right + 1f
                val visibleVertically = if (allowTallerThanViewport && bounds.height > viewport.height) {
                    bounds.top < viewport.bottom && bounds.bottom > viewport.top
                } else {
                    bounds.top >= viewport.top - 1f && bounds.bottom <= viewport.bottom + 1f
                }
                if (fitsHorizontally && visibleVertically) {
                    return compose.onNode(matcher)
                }
            }
            val scroll = when {
                bounds == null -> viewport.height * 0.7f
                bounds.top < viewport.top -> bounds.top - viewport.top - 24f
                else -> (bounds.bottom - viewport.bottom + 24f).coerceAtLeast(24f)
            }
            scrollBy(scroll)
        }
        throw AssertionError("$route at ${root.width} dp: unreachable ${matcher.description}")
    }

    /** Limite inferiore reale della barra superiore di vetro, così nessun controllo nascosto sotto la toolbar passa. */
    private fun topToolbarBottom(root: Rect): Float {
        val topZone = root.top + 120f * compose.density.density
        val toolbarButtons = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
            .filter { node ->
                val b = node.boundsInRoot
                !b.isEmpty && b.top >= root.top - 1f && b.bottom <= topZone &&
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { desc ->
                        desc == string(FluidR.string.fluid_label_back) ||
                            desc == string(R.string.action_refresh_catalog) ||
                            desc == string(R.string.action_check_updates) ||
                            desc == string(R.string.tab_account)
                    }
            }
        return toolbarButtons.maxOfOrNull { it.boundsInRoot.bottom } ?: root.top
    }

    private fun unclippedBounds(node: SemanticsNode): Rect = Rect(
        node.positionInRoot.x, node.positionInRoot.y,
        node.positionInRoot.x + node.size.width, node.positionInRoot.y + node.size.height,
    )

    private fun fullyInside(bounds: Rect, container: Rect): Boolean = !bounds.isEmpty &&
        bounds.left >= container.left - 1f && bounds.right <= container.right + 1f &&
        bounds.top >= container.top - 1f && bounds.bottom <= container.bottom + 1f

    private fun rootBounds() = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun tab(@StringRes res: Int) = tabRole and action(res)
    private fun action(@StringRes res: Int) = (hasText(string(res)) or hasContentDescription(string(res))) and hasClickAction()
    private fun string(@StringRes res: Int) = compose.activity.getString(res)

    private fun tapTab(@StringRes res: Int) {
        if (compose.onAllNodes(tab(res)).fetchSemanticsNodes().isEmpty()) {
            scrollBy(-rootBounds().height)
        }
        compose.onNode(tab(res)).performTouchInput { click() }
        settle(frames = 48)
    }

    private fun scrollBy(pixels: Float) {
        val list = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val nodes = compose.onAllNodes(list).fetchSemanticsNodes()
        if (nodes.isNotEmpty()) {
            compose.onNode(list).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, pixels) }
            settle()
        }
    }

    private fun show(next: String) {
        compose.runOnIdle {
            navigator.navigate(next) { popUpTo(Routes.Account) }
        }
        settle(frames = 48)
    }

    private fun settle(frames: Int = 24) {
        repeat(frames) {
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        compose.waitForIdle()
    }

    private fun populatedHubRoutes() = mapOf(
        "GET /v1/methods" to buildJsonObject {
            put("recovery", false)
            put("passkeys", JsonArray(listOf(buildJsonObject {
                put("id", "cred-1")
                put("nickname", "Passkey Tab S9")
                put("provider", "samsung")
                put("createdAt", 1_700_000_000_000L)
            })))
        },
        "GET /v1/devices" to buildJsonObject {
            put("devices", JsonArray(listOf(buildJsonObject {
                put("id", "dev-1")
                put("name", "Galaxy Tab S9")
                put("current", true)
                put("lastSeenDay", 20_400L)
            }, buildJsonObject {
                put("id", "dev-2")
                put("name", "Pixel di casa")
                put("lastSeenDay", 20_390L)
            })))
        },
        "GET /v1/security-events" to buildJsonObject {
            put("events", JsonArray(listOf(buildJsonObject {
                put("id", "evt-1")
                put("kind", "sign_in")
                put("at", 1_700_000_000_000L)
                put("deviceId", "dev-2")
            })))
        },
        "GET /v1/apps" to buildJsonObject {
            put("apps", JsonArray(listOf(buildJsonObject {
                put("package", MailPackage)
                put("name", "Pampa Mail")
                put("connected", true)
            })))
        },
    )

    private fun fixtureState(preferences: StorePreferences) = StoreUiState(
        apps = listOf(
            StoreApp(
                entry = AppEntry(
                    id = "notes",
                    name = "Pampa Notes",
                    description = "Note e promemoria",
                    packageName = "dev.pampa.pampanotes",
                    category = "Produttività",
                    stable = VersionInfo(
                        version = "2.0.0",
                        apkAsset = "notes.apk",
                        releaseTag = "v2.0.0",
                        releaseDate = "2026-12-01",
                        changelog = "Nuova interfaccia in vetro liquido e sincronizzazione offline.",
                        sizeBytes = 12_500_000L,
                    ),
                    beta = VersionInfo(
                        version = "2.1.0-beta.1",
                        apkAsset = "notes-beta.apk",
                        releaseTag = "v2.1.0-beta.1",
                        releaseDate = "2026-12-07",
                        changelog = "Anteprima beta.",
                        sizeBytes = 12_800_000L,
                    ),
                    history = listOf(
                        VersionInfo(
                            version = "2.0.0",
                            apkAsset = "notes.apk",
                            releaseTag = "v2.0.0",
                            releaseDate = "2026-12-01",
                        ),
                        VersionInfo(
                            version = "1.0.0",
                            apkAsset = "notes-1.0.0.apk",
                            releaseTag = "v1.0.0",
                            releaseDate = "2026-06-01",
                        ),
                    ),
                ),
                installedVersion = "1.0.0",
                availableVersion = "2.0.0",
                hasUpdate = true,
                downloadState = DownloadState.Downloading(
                    progress = 0.42f,
                    downloaded = 5_250_000L,
                    total = 12_500_000L,
                    transferId = "t-notes",
                ),
            ),
        ),
        preferences = preferences,
        isLoading = false,
    )

    private object NoTransfers : FluidTransferControls {
        override fun pause(id: String) = Unit
        override fun resume(id: String) = Unit
        override fun retry(id: String) = Unit
        override fun force(id: String) = Unit
        override fun cancel(id: String) = Unit
        override fun clearFinished() = Unit
    }
}
