package com.pampa.store.ui

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.produceState
import com.pampa.store.watch.detailWatchVersions
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.pampa.store.R
import com.pampa.store.StoreDestination
import com.pampa.store.needsAccount
import com.pampa.store.opensWatch
import com.pampa.store.platform.StoreNotifyChannels
import com.pampa.store.PampaStoreApplication
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.Channel
import com.pampa.store.data.enumOrDefault
import com.pampa.store.watch.adb.Step
import com.pampa.store.watch.adb.prepareStore
import com.pampa.store.account.StoreAccountHost
import com.pampa.store.account.StoreAccountState
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.security.FluidAppLockHost
import dev.antigravity.fluidengine.security.FluidAppLockState
import com.pampa.store.data.StoreEvent
import com.pampa.store.data.StoreEventAction
import com.pampa.store.data.StoreEventTone
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.currentWatchTrust
import com.pampa.store.viewmodel.StoreViewModel
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferControls
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferOverview
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.qr.ProvideFluidQr
import dev.antigravity.fluidengine.ui.fluid.FluidChromeController
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingTabBar
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingTabBarDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicyProvider
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationAction
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHealthPage
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHost
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationSettingsPage
import dev.antigravity.fluidengine.ui.fluid.FluidNotifyPageLabels
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidScrollToTopBus
import dev.antigravity.fluidengine.ui.fluid.FluidSelectHost
import dev.antigravity.fluidengine.ui.fluid.FluidSweepHost
import dev.antigravity.fluidengine.ui.fluid.FluidTabBadge
import dev.antigravity.fluidengine.ui.fluid.FluidTabItem
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.ProvideFluidChrome
import dev.antigravity.fluidengine.ui.fluid.activity.FluidActivityHost
import dev.antigravity.fluidengine.ui.fluid.activity.FluidActivityHostState
import dev.antigravity.fluidengine.ui.fluid.activity.rememberFluidActivityHostState
import dev.antigravity.fluidengine.ui.fluid.fluidChromePages
import dev.antigravity.fluidengine.ui.fluid.fluidGlassModalObscured
import dev.antigravity.fluidengine.ui.fluid.icons.Apps
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Home
import dev.antigravity.fluidengine.ui.fluid.icons.Person
import dev.antigravity.fluidengine.ui.fluid.icons.Settings
import dev.antigravity.fluidengine.ui.fluid.rememberFluidChromeController
import dev.antigravity.fluidengine.ui.fluid.rememberFluidFloatingTabBarScrollConnection
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidSweepController
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.transfer.FluidTransferActivity
import dev.antigravity.fluidengine.ui.fluid.transfer.FluidTransfersPage
import dev.antigravity.fluidengine.ui.fluidphysics.FluidMorphMenuHost
import dev.antigravity.fluidengine.ui.fluidphysics.LocalFluidMorphMenuState
import dev.antigravity.fluidengine.ui.fluidphysics.rememberFluidMorphMenuState
import dev.antigravity.fluidengine.ui.navigation.FluidNavHost
import dev.antigravity.fluidengine.ui.navigation.composable
import dev.antigravity.fluidengine.ui.page.FluidPageHostState
import dev.antigravity.fluidengine.ui.page.FluidPeerMove
import dev.antigravity.fluidengine.ui.page.rememberFluidPageHostState
import dev.antigravity.fluidengine.ui.theme.FluidScreenSurface
import kotlin.math.roundToInt
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

internal object Routes {
    val Home = StoreDestination.Tab.Home.route
    val Catalog = StoreDestination.Tab.Catalog.route
    val Updates = StoreDestination.Tab.Updates.route
    val Account = StoreDestination.Tab.Account.route
    const val Detail = "detail/{appId}"
    const val WatchSetup = "watch"
    const val WatchInstall = "watch-install"
    const val WatchPage = "watch?pkg={pkg}"
    fun watch(pkg: String) = "watch?pkg=${Uri.encode(pkg)}"
    const val Transfers = "transfers"
    const val Notifications = "notifications"
    const val NotificationHealth = "notifications/health"
    /** Quello che stava in fondo alla scheda Account: scaricamenti e avvisi, e le impostazioni dello Store. */
    const val StoreDownloads = "store/downloads"
    const val StoreSettings = "store/settings"
    const val AccountSignIn = "account/signin"
    const val AccountRegister = "account/register"
    const val AccountGoogle = "account/google"
    const val AccountProfile = "account/profile"
    const val AccountSecurity = "account/security"
    const val AccountMethods = "account/methods"
    const val AccountDevices = "account/devices"
    const val AccountPlaces = "account/places"
    const val AccountPlaceAccess = "account/places/access"
    const val AccountAppearance = "account/appearance"
    const val AccountBackup = "account/backup"
    const val AccountActivity = "account/activity"
    const val AccountApps = "account/apps"
    const val AccountRecoveryCode = "account/recovery"
    const val AccountQrTransfer = "account/transfer"
    const val AccountLost = "account/lost"
    /** Fase 4 · «Persone e rubrica», aggiunta rapida F7, il dettaglio di un contatto e «Chat e permessi». */
    const val AccountPeople = "account/people"
    const val AccountPeopleAdd = "account/people.add"
    const val AccountChat = "account/chat"
    const val AccountPersonDetail = "account/people/person/{code}"

    val accountPages = listOf(
        AccountSignIn, AccountRegister, AccountGoogle, AccountProfile, AccountSecurity, AccountMethods, AccountDevices,
        AccountPlaces, AccountPlaceAccess, AccountAppearance, AccountBackup, AccountActivity, AccountApps,
        AccountRecoveryCode, AccountQrTransfer, AccountLost, AccountPeople, AccountPeopleAdd, AccountChat,
    )
    fun detail(appId: String) = "detail/${Uri.encode(appId)}"
    fun personDetail(code: String) = "account/people/person/${Uri.encode(code)}"
}

/** Le quattro schede, nell'ordine della pillola: Home, Catalogo, Aggiornamenti, Account (D1). */
internal val topLevelRouteOrder = listOf(Routes.Home, Routes.Catalog, Routes.Updates, Routes.Account)

private fun topLevelRouteFor(route: String): String? = topLevelRouteOrder.firstOrNull { it == route }

/** Le schede con le parole della lingua e il segno sugli aggiornamenti in attesa. */
@Composable
internal fun storeTabItems(pendingUpdates: Int): List<FluidTabItem> {
    val home = stringResource(R.string.tab_home)
    val catalog = stringResource(R.string.tab_catalog)
    val updates = stringResource(R.string.tab_updates)
    // Senza account da offrire, la scheda è solo il posto delle impostazioni.
    val offered = LocalAccountOffered.current
    val account = stringResource(if (offered) R.string.tab_account else R.string.tab_settings)
    val badgeDescription = if (pendingUpdates > 0) {
        pluralStringResource(R.plurals.badge_updates_ready, pendingUpdates, pendingUpdates)
    } else {
        null
    }
    return remember(home, catalog, updates, account, offered, pendingUpdates, badgeDescription) {
        listOf(
            FluidTabItem(Routes.Home, home, FluidIcons.Home, filledIcon = FluidIcons.Filled.Home),
            FluidTabItem(Routes.Catalog, catalog, FluidIcons.Apps, filledIcon = FluidIcons.Filled.Apps),
            FluidTabItem(
                Routes.Updates,
                updates,
                FluidIcons.Download,
                badge = if (pendingUpdates > 0) {
                    FluidTabBadge(count = pendingUpdates, contentDescription = badgeDescription)
                } else {
                    null
                },
                filledIcon = FluidIcons.Filled.Download,
            ),
            if (offered) FluidTabItem(Routes.Account, account, FluidIcons.Person, filledIcon = FluidIcons.Filled.Person)
            else FluidTabItem(Routes.Account, account, FluidIcons.Settings, filledIcon = FluidIcons.Filled.Settings),
        )
    }
}

/** Gli aggiornamenti in attesa, il segno sulla scheda: le app più lo Store stesso. */
internal val StoreUiState.pendingUpdates: Int get() = updateCount + if (storeUpdate != null) 1 else 0

internal suspend fun Flow<StoreUiState>.watchRoute(target: StoreDestination.App): String {
    val pkg = requireNotNull(target.watchPackageName)
    val app = withTimeoutOrNull(15_000) { awaitCatalogAppId(target.packageName, pkg) }
    return Routes.watch(if (app == null) "unknown" else pkg)
}

internal suspend fun Flow<StoreUiState>.awaitCatalogAppId(
    packageName: String,
    watchPackageName: String? = null,
): String? {
    val state = first { state ->
        state.apps.any { it.entry.packageName == packageName } || (!state.isLoading && !state.isRefreshing)
    }
    if (watchPackageName == null) return state.apps.firstOrNull { it.entry.packageName == packageName }?.entry?.id
    val entry = state.apps.singleOrNull { it.entry.packageName == packageName }?.entry ?: return null
    val repository = entry.repository
    return entry.id.takeIf {
        currentWatchTrust.matchesRepository(watchPackageName, repository.repoOwner, repository.repoName)
    }
}

/**
 * Di quanto si sposta chi passa da una scheda all'altra, nell'ordine della barra: positivo se
 * [toRoute] sta dopo [fromRoute], negativo se sta prima, zero se non sono due schede (il dettaglio, i
 * trasferimenti e le notifiche non sono schede, e un passo laterale verso di loro direbbe «sei
 * tornato» mentre si va avanti).
 *
 * È il `peer` di `FluidNavHost`: due schede fanno il passo laterale, nel verso che la barra implica;
 * tutto il resto è una pagina che si apre da destra e si chiude sotto il dito.
 */
internal fun tabStep(fromRoute: String?, toRoute: String?): Int {
    val from = topLevelRouteOrder.indexOf(fromRoute)
    val to = topLevelRouteOrder.indexOf(toRoute)
    return if (from < 0 || to < 0) 0 else (to - from).coerceIn(-1, 1)
}

/** Una pagina spinta da destra (dettaglio, trasferimenti, notifiche): la pillola delle schede le esce di sotto. */
internal fun String?.hidesTabBar(): Boolean = this != null && topLevelRouteFor(this) == null

/**
 * Passa a un'altra scheda.
 *
 * Com'era con `NavHost`: la pila resta `[Home, scheda]`, e il back da una scheda torna a Home prima
 * di uscire. Si risale fino alla radice e si salva lo stato di quelle lasciate, così tornandoci la
 * lista è dov'era.
 */
private fun NavHostController.selectTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

private fun NavHostController.push(route: String) = navigate(route) { launchSingleTop = true }

@Composable
internal fun PampaStoreApp(
    viewModel: StoreViewModel,
    pendingRoute: StoreDestination? = null,
    onRouteConsumed: () -> Unit = {},
    appLock: FluidAppLock? = null,
    accountHost: StoreAccountHost? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val session = accountHost?.session?.state?.collectAsStateWithLifecycle()?.value ?: HostSession.SignedOut
    val accountState = accountHost?.controller?.state?.collectAsStateWithLifecycle()?.value ?: StoreAccountState()
    val signedIn = session is HostSession.SignedIn
    // Un accesso che adesso non si legge resta un accesso: la scheda Account non sparisce.
    val accountOffered = state.accountOffered || signedIn || session is HostSession.Unreadable
    // Chi ha già l'account lo usa anche se per tutti è chiuso, e lo ritrova anche dopo essere uscito.
    LaunchedEffect(signedIn, state.preferences.accountUnlocked) {
        if (signedIn && !state.preferences.accountUnlocked) viewModel.unlockAccount()
    }
    val content: @Composable () -> Unit = {
        val transferItems by viewModel.transfers.items.collectAsStateWithLifecycle()
        val context = LocalContext.current
        ProvideFluidQr {
            FluidMotionPolicyProvider {
                FluidScreenSurface(modifier = Modifier.fillMaxSize()) {
                    val navController = rememberNavController()
                    val pages = rememberFluidPageHostState()
                    val backStackEntry by navController.currentBackStackEntryAsState()
                    val route = backStackEntry?.destination?.route
                    val openApp: (String) -> Unit = { navController.push(Routes.detail(it)) }
                    val openTransfers: () -> Unit = { navController.push(Routes.Transfers) }
                    val openAccount: () -> Unit = { navController.selectTab(Routes.Account) }

                    LaunchedEffect(accountOffered, state.watchReady) {
                        StoreNotifyChannels.offer(context, account = accountOffered, watch = state.watchReady)
                    }

                    LaunchedEffect(pendingRoute, accountHost) {
                        val target = pendingRoute ?: return@LaunchedEffect
                        if ((target is StoreDestination.AccountSection || target is StoreDestination.PeopleContact) && accountHost == null) {
                            return@LaunchedEffect
                        }
                        // Le pagine nascono con la prima misura: chi arriva prima di loro le aspetta.
                        navController.currentBackStackEntryFlow.first()
                        if (target.needsAccount && accountHost?.signedIn() == null && accountHost?.sessionUnreadable != true) {
                            // La copia salvata può essere di prima dell'apertura: il no si dice solo dopo aver chiesto alla rete.
                            navController.selectTab(Routes.Account)
                            if (!viewModel.settled { it.accountOffered }) {
                                // Dura pochi secondi: con lo Store bloccato dal codice passerebbe senza che nessuno lo veda.
                                appLock?.state?.first { it == FluidAppLockState.Unlocked }
                                viewModel.announceAccountClosed()
                                onRouteConsumed()
                                return@LaunchedEffect
                            }
                        }
                        // Senza uno Store per orologio nel catalogo quelle pagine non hanno niente da portargli.
                        val watch = target.opensWatch && viewModel.settled { it.watchReady }
                        when (target) {
                            StoreDestination.WatchSetup -> if (watch) navController.push(Routes.WatchSetup)
                            is StoreDestination.UnknownWatch -> if (watch) navController.push(Routes.watch("unknown"))
                            is StoreDestination.Tab -> navController.selectTab(target.route)
                            is StoreDestination.AccountSection -> {
                                navController.selectTab(Routes.Account)
                                navController.push("account/${target.section}")
                            }
                            is StoreDestination.PeopleContact -> {
                                val resolvedCode = accountHost?.people?.resolveContactCodeForPid(target.pid)
                                navController.selectTab(Routes.Account)
                                if (resolvedCode != null) {
                                    navController.push(Routes.personDetail(resolvedCode))
                                } else {
                                    navController.push(Routes.AccountPeople)
                                }
                            }
                            is StoreDestination.App -> {
                                if (watch) {
                                    navController.push(viewModel.uiState.watchRoute(target))
                                } else {
                                    val appId = viewModel.uiState.awaitCatalogAppId(target.packageName)
                                    navController.selectTab(Routes.Catalog)
                                    if (appId != null) navController.push(Routes.detail(appId))
                                }
                            }
                        }
                        onRouteConsumed()
                    }

                    // Fra due schede la pagina fa il passo laterale nel verso della barra.
                    val peer = remember {
                        FluidPeerMove<NavBackStackEntry> { from, to ->
                            tabStep(from.destination.route, to.destination.route)
                        }
                    }

                    PampaNavigationSuite(
                        currentRoute = route,
                        pages = pages,
                        events = viewModel.events,
                        onEventAction = { action -> when (action) { StoreEventAction.InstallSettings -> viewModel.openInstallSettings() } },
                        pendingUpdates = state.pendingUpdates,
                        transferOverview = viewModel.transfers.overview,
                        transferControls = viewModel.transfers,
                        onOpenTransfers = openTransfers,
                        onSelect = navController::selectTab,
                    ) { shell ->
                        FluidNavHost(
                            navController = navController,
                            startDestination = Routes.Home,
                            modifier = Modifier.fillMaxSize(),
                            peer = peer,
                            state = pages,
                        ) {
                            composable(Routes.Home) {
                                TabPage(shell) {
                                    HomeScreen(
                                        state = state,
                                        onRefresh = viewModel::refreshCatalog,
                                        onOpenApp = openApp,
                                        onOpenCatalog = { navController.selectTab(Routes.Catalog) },
                                        onShowUpdates = { navController.selectTab(Routes.Updates) },
                                        onLaunchApp = viewModel::openApp,
                                        onOpenAccount = openAccount,
                                        onOpenTransfers = openTransfers,
                                    )
                                }
                            }
                            composable(Routes.Catalog) {
                                TabPage(shell) {
                                    CatalogScreen(
                                        state = state,
                                        onRefresh = viewModel::refreshCatalog,
                                        onSearch = viewModel::setSearchQuery,
                                        onCategory = viewModel::setCategory,
                                        onOwnership = viewModel::setOwnershipFilter,
                                        onOpenApp = openApp,
                                        onLaunchApp = viewModel::openApp,
                                        onOpenAccount = openAccount,
                                    )
                                }
                            }
                            composable(Routes.Updates) {
                                TabPage(shell) {
                                    UpdatesScreen(
                                        state = state,
                                        onRefresh = viewModel::refreshCatalog,
                                        onUpdateAll = viewModel::updateAll,
                                        onUpdateOne = viewModel::updateOne,
                                        onInstallStoreUpdate = viewModel::installStoreUpdate,
                                        onRetryFailed = viewModel::retryFailed,
                                        onClearQueue = viewModel::clearQueue,
                                        onOpenApp = openApp,
                                        onOpenCatalog = { navController.selectTab(Routes.Catalog) },
                                        onOpenInstallSettings = viewModel::openInstallSettings,
                                        onPauseTransfer = viewModel::pauseTransfer,
                                        onResumeTransfer = viewModel::resumeTransfer,
                                        onForceTransfer = viewModel::forceTransfer,
                                        onForceQueue = viewModel::forceQueue,
                                        onRetryApp = { viewModel.retryApp(it) },
                                        onCancelTransfer = viewModel::cancelTransfer,
                                        onUpdateSelected = viewModel::updateSelected,
                                        onOpenTransfers = openTransfers,
                                        onOpenAccount = openAccount,
                                    )
                                }
                            }
                            composable(Routes.Account) {
                                TabPage(shell) {
                                    accountHost?.let { ObserveDeletionDeadline(it, accountState) }
                                    AccountScreen(
                                        state = state,
                                        onRefresh = {
                                            viewModel.refreshCatalog()
                                            accountHost?.controller?.reload()
                                        },
                                        open = navController::push,
                                        account = session.asAccountState(accountState),
                                        hub = accountState,
                                        overview = rememberAccountOverview(accountHost, signedIn),
                                        people = rememberPeopleSummary(accountHost, signedIn),
                                        ready = accountHost != null,
                                        unreadable = (session as? HostSession.Unreadable)?.why ?: HostSession.Why.RETRY,
                                        onReread = { accountHost?.reread() ?: true },
                                    )
                                }
                            }
                            composable(Routes.StoreDownloads) {
                                PushedPage(shell) {
                                    StoreDownloadsPage(
                                        state, back = { navController.popBackStack() }, open = navController::push,
                                        onOpenNotificationSettings = viewModel::openNotificationSettings,
                                    )
                                }
                            }
                            composable(Routes.StoreSettings) {
                                PushedPage(shell) {
                                    StoreSettingsPage(
                                        state, back = { navController.popBackStack() }, open = navController::push,
                                        onDefaultChannel = viewModel::setDefaultChannel,
                                        onStoreChannel = viewModel::setStoreUpdateChannel,
                                        onAutoCheck = viewModel::setAutoCheckStoreUpdates,
                                        onCheckStoreUpdate = viewModel::checkStoreUpdateNow,
                                        onInstallStoreUpdate = viewModel::installStoreUpdate,
                                        onOpenInstallSettings = viewModel::openInstallSettings,
                                        onUnlockAccount = viewModel::unlockAccount,
                                    )
                                }
                            }
                            // Le pagine ci sono sempre, anche mentre il portachiavi dell'account si prepara: se comparissero dopo, Android
                            // non potrebbe rimettere quella aperta quando fa ripartire lo Store, e chi è altrove tornerebbe a Home.
                            for (accountRoute in Routes.accountPages) {
                                composable(accountRoute) {
                                    PushedPage(shell) {
                                        when {
                                            accountHost != null -> AccountHubPage(
                                                accountRoute, accountHost, state, viewModel, appLock,
                                                open = navController::push,
                                                back = { navController.popBackStack() },
                                            )
                                            // L'aspetto intanto funziona da solo, senza sincronizzare.
                                            accountRoute == Routes.AccountAppearance -> AppearancePage(
                                                state, back = { navController.popBackStack() }, message = null, onRefresh = null,
                                                onAppearanceChange = { next -> viewModel.updatePreferences { it.withEngineSettings(next) } },
                                                onGlassPreferenceChange = viewModel::setGlassPreference,
                                                onGlassMotionLightChange = viewModel::setGlassMotionLight,
                                            )
                                            else -> AccountPreparingPage { navController.popBackStack() }
                                        }
                                    }
                                }
                            }
                            composable(
                                route = Routes.AccountPersonDetail,
                                arguments = listOf(navArgument("code") { type = NavType.StringType }),
                            ) { entry ->
                                val code = entry.arguments?.getString("code").orEmpty()
                                PushedPage(shell) {
                                    if (accountHost == null) AccountPreparingPage { navController.popBackStack() } else AccountHubPage(
                                        Routes.AccountPersonDetail, accountHost, state, viewModel, appLock,
                                        open = navController::push,
                                        back = { navController.popBackStack() },
                                        argument = code,
                                    )
                                }
                            }
                            // Il dettaglio non è una scheda: si apre da destra sopra la scheda da cui si
                            // arriva e si chiude col dito. La pillola gli esce di sotto insieme alla pagina.
                            composable(
                                route = Routes.Detail,
                                arguments = listOf(navArgument("appId") { type = NavType.StringType }),
                            ) { entry ->
                                val appId = entry.arguments?.getString("appId").orEmpty()
                                PushedPage(shell) {
                                    val detail = state.apps.firstOrNull { it.entry.id == appId }
                                    val versions by produceState<Map<Channel, String>>(emptyMap(), detail?.entry, state.watchReady) {
                                        value = detail?.takeIf { state.watchReady }?.let { detailWatchVersions(context.applicationContext, it.entry) }.orEmpty()
                                    }
                                    DetailScreen(
                                        app = detail,
                                        watchVersions = versions,
                                        preferences = state.preferences,
                                        prerequisites = state.prerequisites,
                                        onBack = { navController.popBackStack() },
                                        onInstall = { channel -> viewModel.installApp(appId, channel) },
                                        onWatch = { navController.push(Routes.watch(it)) },
                                        onInstallVersion = { version -> viewModel.installVersion(appId, version) },
                                        onRetryApp = { viewModel.retryApp(appId) },
                                        onOpen = viewModel::openApp,
                                        onOpenInstallSettings = viewModel::openInstallSettings,
                                        onPauseTransfer = viewModel::pauseTransfer,
                                        onResumeTransfer = viewModel::resumeTransfer,
                                        onForceTransfer = viewModel::forceTransfer,
                                        onCancelTransfer = viewModel::cancelTransfer,
                                        onRefresh = viewModel::refreshCatalog,
                                    )
                                }
                            }
                            composable(
                                route = Routes.WatchPage,
                                arguments = listOf(navArgument("pkg") { type = NavType.StringType; nullable = true }),
                            ) { entry ->
                                PushedPage(shell) {
                                    val watches = (context.applicationContext as PampaStoreApplication).watches
                                    val snapshot by watches.state.collectAsStateWithLifecycle()
                                    val focus = entry.arguments?.getString("pkg")
                                    val base = focus?.let { currentWatchTrust.catalogPackageName(it) ?: it }
                                    val name = state.apps.singleOrNull { it.entry.packageName == base }?.entry?.name
                                    WatchRecheck({ watches.state.value.checking }) { watches.refresh() }
                                    WatchScreen(snapshot, focus, name, { navController.popBackStack() },
                                        { watches.refresh() }, { navController.push(Routes.WatchInstall) },
                                        watches::associate, watches::installApp, watches::installUpdates,
                                        watches::cancelApp, watches::choose, watches::dismissResult)
                                }
                            }
                            composable(Routes.WatchInstall) {
                                PushedPage(shell) {
                                    val app = context.applicationContext as PampaStoreApplication
                                    val installer = app.watchInstaller
                                    val setup by installer.state.collectAsStateWithLifecycle()
                                    val candidates = if (setup.step == Step.Ready) {
                                        installer.found.collectAsStateWithLifecycle().value
                                    } else emptyList()
                                    WatchInstallScreen(
                                        setup, candidates,
                                        onBegin = {
                                            val catalog = CachedCatalog(state.apps.map { it.entry }, state.storeReleases)
                                            val channel = enumOrDefault(state.preferences.storeUpdateChannel, Channel.STABLE)
                                            installer.begin { prepareStore(app, catalog, channel) }
                                        },
                                        onPair = installer::pair,
                                        onPort = installer::retryPort,
                                        onConfirm = installer::confirm,
                                        onCancel = installer::cancel,
                                        onBack = { navController.popBackStack() },
                                    )
                                }
                            }
                            // La pagina «Trasferimenti» dell'engine: pausa, ripresa, «Fallo comunque», velocità
                            // e tempo che manca, dalla coda vera di engine-transfer.
                            composable(Routes.Transfers) {
                                PushedPage(shell) {
                                    FluidTransfersPage(
                                        items = transferItems,
                                        controls = viewModel.transfers,
                                        onBack = { navController.popBackStack() },
                                    )
                                }
                            }
                            composable(Routes.Notifications) {
                                PushedPage(shell) {
                                    StoreNotificationSettingsPage(
                                        onBack = { navController.popBackStack() },
                                        onOpenHealth = { navController.push(Routes.NotificationHealth) },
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
                        }
                    }
                }
            }
        }
    }
    CompositionLocalProvider(LocalAccountOffered provides accountOffered) {
        PampaTheme(preferences = state.preferences) {
            if (appLock == null) content() else FluidAppLockHost(lock = appLock, content = content)
        }
    }
}

/** Quello che le pagine prendono dal guscio: il registro della barra e il «torna in cima». */
internal class StoreShell(
    val chrome: FluidChromeController,
    val scrollToTop: FluidScrollToTopBus,
)

/**
 * Una scheda: la lista lascia in fondo lo spazio della pillola, che la copre. Per pagina e non per
 * guscio: mentre il dettaglio si apre la scheda sotto è ancora composta, e deve tenere i suoi margini
 * finché non è coperta.
 */
@Composable
internal fun TabPage(shell: StoreShell, content: @Composable () -> Unit) {
    ProvideFluidChrome(
        controller = shell.chrome,
        bottomInset = FluidFloatingTabBarDefaults.ContentInset,
        scrollToTop = shell.scrollToTop,
        content = content,
    )
}

/** Una pagina spinta da destra: niente pillola sotto. */
@Composable
internal fun PushedPage(shell: StoreShell, content: @Composable () -> Unit) {
    ProvideFluidChrome(
        controller = shell.chrome,
        bottomInset = 0.dp,
        scrollToTop = shell.scrollToTop,
        content = content,
    )
}

/**
 * Il guscio, nella forma che ha un'app vera.
 *
 * **Una sola pillola flottante in basso, su ogni schermo** (D2, come ClasseViva in Fase 12): niente rail
 * sul tablet, dove lo spazio in più va alle pagine (colonne e misura più larga, [LocalStoreLayout]).
 *
 * Gli host stanno tutti qui, fratelli del contenuto e sopra la pillola, e leggono lo stesso backdrop:
 * - l'host delle attività ([FluidActivityHost]), **dentro** quello dei modali perché la sua card è un
 *   popover: la pillola dei trasferimenti ([FluidTransferActivity]) prende il posto del titolo in ogni
 *   barra dichiarata;
 * - le tendine `FluidSelect` ([FluidSelectHost]), nella stessa finestra del contenuto così rifrangono;
 * - l'onda delle conferme ([FluidSweepHost]) intorno alle pagine;
 * - modali, menu che si trasforma e notifiche in cima, sopra la pillola: un pannello su cui la barra
 *   può appoggiarsi non è un modale.
 *
 * La pillola sta ferma fuori dall'host delle pagine: esce insieme a una pagina spinta da destra e
 * rientra con quella che si chiude, **col dito**, perché legge l'avanzamento dell'host (vedi [tabBarHidden]).
 */
@Composable
internal fun PampaNavigationSuite(
    currentRoute: String?,
    pages: FluidPageHostState,
    events: Flow<StoreEvent>,
    onEventAction: (StoreEventAction) -> Unit,
    pendingUpdates: Int,
    /** Il flusso, non il valore: lo raccoglie solo la pillola, così l'avanzamento non ricompone il guscio. */
    transferOverview: StateFlow<FluidTransferOverview>,
    transferControls: FluidTransferControls,
    onOpenTransfers: () -> Unit,
    onSelect: (String) -> Unit,
    content: @Composable (StoreShell) -> Unit,
) {
    val controller = rememberFluidChromeController()
    val fallbackBackdrop = rememberGlassBackdrop()
    val scrollToTop = remember { FluidScrollToTopBus() }
    val modalHost = rememberFluidGlassModalHostState()
    val notificationHost = rememberFluidNotificationHostState()
    val morphMenu = rememberFluidMorphMenuState()
    val activities = rememberFluidActivityHostState()
    val sweep = rememberFluidSweepController()
    val tabBarScroll = rememberFluidFloatingTabBarScrollConnection()

    // Prima che navigation abbia una rotta si è su Home; una pagina spinta non ha una scheda.
    val tabRoute = if (currentRoute == null) Routes.Home else topLevelRouteFor(currentRoute)
    val onTab = tabRoute != null

    // L'ultima scheda davanti: mentre il dettaglio si apre e la barra se ne va, la barra resta
    // com'era invece di saltare su una scheda che non c'è.
    val lastTab = remember { LastTab() }
    if (tabRoute != null) lastTab.route = tabRoute

    // E-259: sulla scheda scelta l'engine tinge la cifra del colore del suo fondo, e non si legge. Lì la pagina il numero lo dice già.
    // Quando l'engine lo corregge basta passare `pendingUpdates`.
    val tabItems = storeTabItems(if (lastTab.route == Routes.Updates) 0 else pendingUpdates)

    // Gli avvisi del ViewModel diventano banner in vetro in cima. La coda del banner e' dell'engine
    // (deduplica per id e li presenta uno alla volta), quindi qui basta consegnare.
    val actionLabels = StoreEventAction.entries.associateWith { stringResource(when (it) { StoreEventAction.InstallSettings -> R.string.permission_open }) }
    val runEventAction by rememberUpdatedState(onEventAction)
    val labels by rememberUpdatedState(actionLabels)
    LaunchedEffect(events, notificationHost) {
        events.collect { event ->
            notificationHost.show(
                FluidNotification(
                    id = event.id,
                    title = event.title,
                    message = event.message,
                    tone = when (event.tone) {
                        StoreEventTone.Success -> FluidNotificationTone.Success
                        StoreEventTone.Warning -> FluidNotificationTone.Warning
                        StoreEventTone.Error -> FluidNotificationTone.Error
                        StoreEventTone.Info -> FluidNotificationTone.Info
                    },
                    // Con un tasto dentro serve il tempo di leggere e di arrivarci.
                    durationMillis = if (event.action == null) 6_000L else 12_000L,
                    inlineActions = listOfNotNull(event.action?.let { action -> FluidNotificationAction(labels.getValue(action)) { runEventAction(action) } }),
                ),
            )
        }
    }

    // La tab bar non si smonta al fotogramma 0 di un push (quando la rotta è già cambiata ma
    // `pages.isMoving` parte nel SideEffect): resta montata finché il movimento non si posa su
    // una pagina senza schede, così l'uscita è sempre continua e il back annullato non salta.
    var settledHidden by remember { mutableStateOf(!onTab) }
    LaunchedEffect(onTab, pages.isMoving) {
        if (!pages.isMoving) settledHidden = !onTab
    }
    val showTabBar = onTab || pages.isMoving || !settledHidden

    CompositionLocalProvider(
        LocalFluidGlassModalHostState provides modalHost,
        LocalFluidNotificationHostState provides notificationHost,
        LocalFluidMorphMenuState provides morphMenu,
    ) {
        FluidActivityHost(activities) {
            // I trasferimenti in giro nella pillola di attività, al posto del titolo; il tocco apre la pagina.
            TransferPill(activities, transferOverview, transferControls, onOpenTransfers)
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val layout = StoreLayout(wide = maxWidth >= StoreLayout.WideBreakpoint)
                val backdrop = controller.activeBackdrop.value ?: fallbackBackdrop
                val shell = remember(controller, scrollToTop) { StoreShell(controller, scrollToTop) }
                // 0 al suo posto, 1 fuori dallo schermo: letto quando si posa, mai in composizione.
                val hidden: () -> Float = {
                    tabBarHidden(
                        moving = pages.isMoving,
                        fromHidden = (pages.from as? NavBackStackEntry)?.destination?.route.hidesTabBar(),
                        toHidden = (pages.to as? NavBackStackEntry)?.destination?.route.hidesTabBar(),
                        progress = pages.progress,
                        restHidden = settledHidden,
                    )
                }

                FluidSelectHost(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        CompositionLocalProvider(LocalStoreLayout provides layout) {
                            ProvideFluidChrome(controller = controller, bottomInset = 0.dp, scrollToTop = scrollToTop) {
                                FluidSweepHost(controller = sweep, modifier = Modifier.fillMaxSize()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .fluidChromePages()
                                            .nestedScroll(tabBarScroll)
                                            .fluidGlassModalObscured(),
                                    ) { content(shell) }
                                }
                            }
                        }

                        if (showTabBar) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .slideOffBottom(hidden)
                                    .navigationBarsPadding()
                                    .padding(
                                        horizontal = FluidFloatingTabBarDefaults.HorizontalMargin,
                                        vertical = FluidFloatingTabBarDefaults.BottomMargin,
                                    )
                                    // Sul tablet la pillola resta una pillola, centrata, invece di un nastro largo
                                    // quanto lo schermo: lo spazio in più è delle pagine.
                                    .widthIn(max = TabBarMaxWidth)
                                    .testTag("store-tab-bar"),
                            ) {
                                FluidFloatingTabBar(
                                    items = tabItems,
                                    selectedRoute = lastTab.route,
                                    onSelect = { onSelect(it.route) },
                                    onReselect = { scrollToTop.request() },
                                    scrollConnection = tabBarScroll,
                                    backdrop = backdrop,
                                )
                            }
                        }
                    }
                }

                // Sopra la barra E sopra FluidSelectHost, così modali, menu MORPH e notifiche stanno
                // sempre in cima alle tendine.
                FluidGlassModalHost(state = modalHost, backdrop = backdrop)
                FluidMorphMenuHost(state = morphMenu, backdrop = backdrop)
                FluidNotificationHost(
                    state = notificationHost,
                    backdrop = backdrop,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
        }
    }
}

/** La pillola dei trasferimenti, in un punto suo: è l'unica a leggere l'avanzamento, che cambia di continuo. */
@Composable
private fun TransferPill(
    activities: FluidActivityHostState,
    overview: StateFlow<FluidTransferOverview>,
    controls: FluidTransferControls,
    onOpen: () -> Unit,
) {
    val current by overview.collectAsStateWithLifecycle()
    FluidTransferActivity(activities, current, controls, onOpen = onOpen)
}

/** Quanto può allargarsi la pillola delle schede: quattro schede comode, non tutto lo schermo del tablet. */
private val TabBarMaxWidth = 520.dp

/** Un valore ricordato fuori dallo stato di Compose: si scrive durante la composizione senza riscriverla. */
private class LastTab {
    var route: String = Routes.Home
}

/**
 * Sposta in basso, fuori dallo schermo, di [hidden] volte la propria altezza: 0 è al suo posto, 1 è via.
 * È un offset di posizione, letto quando si posa: il vetro della barra sa dov'è davvero, e non c'è mai
 * un layer traslato sopra una lastra che rifrange.
 */
private fun Modifier.slideOffBottom(hidden: () -> Float): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        placeable.place(0, (placeable.height * hidden().coerceIn(0f, 1f)).roundToInt())
    }
}

@Composable
internal fun StoreNotificationSettingsPage(onBack: () -> Unit, onOpenHealth: () -> Unit) {
    val context = LocalContext.current
    val labels = FluidNotifyPageLabels.of(fluidLanguage())
    // Il contrassegno laterale prende spazio prima del titolo e non va a capo.
    val compact = LocalDensity.current.fontScale >= 1.5f
    FluidNotificationSettingsPage(
        center = remember(context) { FluidNotify.get(context).center },
        onBack = onBack,
        onOpenHealth = onOpenHealth,
        labels = if (!compact) labels else labels.copy(
            urgent = stringResource(R.string.notify_delivery_urgent),
            immediate = stringResource(R.string.notify_delivery_now),
            inDigest = stringResource(R.string.notify_delivery_later),
        ),
    )
}
