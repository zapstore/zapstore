package dev.zapstore.app

import dev.zapstore.app.screens.rememberBookmarkedApps
import dev.zapstore.app.screens.BookmarksScreen
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOf
import dev.zapstore.iolite.toNpub
import dev.zapstore.iolite.Query
import dev.zapstore.app.components.NavAvatar
import dev.zapstore.app.components.ToastHost
import dev.zapstore.app.screens.SignedOutProfile
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableIntStateOf
import dev.zapstore.app.account.Nip55Bridge
import dev.zapstore.app.install.ApkExport
import dev.zapstore.app.install.UpdateNotifier
import java.io.File
import android.content.ClipData
import dev.zapstore.app.screens.OnboardingViewModel
import dev.zapstore.app.screens.OnboardingScreen
import dev.zapstore.app.screens.CatalogGateScreen
import dev.zapstore.app.screens.CatalogGateUi
import dev.zapstore.app.screens.CatalogGateViewModel
import dev.zapstore.app.catalog.CatalogGate
import androidx.compose.foundation.layout.Box
import kotlinx.coroutines.delay
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import android.os.Build
import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import dev.zapstore.app.components.LocalInstalledCodes
import dev.zapstore.app.components.LocalInstalledVersions
import dev.zapstore.app.components.LocalPendingUpdates
import dev.zapstore.app.components.LocalSocial
import dev.zapstore.app.components.ZapNavigationBar
import kotlinx.coroutines.flow.MutableSharedFlow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.net.toUri
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.zapstore.app.install.hasOtherProfiles
import dev.zapstore.app.install.uninstallIntent
import dev.zapstore.app.screens.AppDetailScreen
import dev.zapstore.app.screens.AppDetailViewModel
import dev.zapstore.app.screens.HomeScreen
import dev.zapstore.app.screens.HomeViewModel
import dev.zapstore.app.screens.ProfileScreen
import dev.zapstore.app.screens.ProfileViewModel
import dev.zapstore.app.screens.Routes
import dev.zapstore.app.screens.SettingsSection
import dev.zapstore.app.screens.SettingsViewModel
import dev.zapstore.app.screens.StackDetailScreen
import dev.zapstore.app.screens.DiagnosticsScreen
import dev.zapstore.app.screens.DiagnosticsViewModel
import dev.zapstore.app.screens.StackDetailViewModel
import dev.zapstore.app.screens.StackEditorHost
import dev.zapstore.app.screens.StackEditorViewModel
import dev.zapstore.app.screens.StacksScreen
import dev.zapstore.app.screens.StacksViewModel
import dev.zapstore.app.screens.ReinstallDialog
import dev.zapstore.app.screens.UpdatesScreen
import dev.zapstore.app.screens.UpdatesViewModel
import dev.zapstore.iolite.AppRecord

class MainActivity : ComponentActivity() {
    private val zapstore: ZapstoreApplication get() = application as ZapstoreApplication

    /** Emits a tab route when its tab is tapped while already showing; the screen scrolls to top. */
    private val reselected = MutableSharedFlow<String>(extraBufferCapacity = 1)

    /** A link the app was opened with, until the nav host has shown it. */
    private val pendingLink = MutableStateFlow<DeepLink?>(null)

    /**
     * Home has been composed with all of its local data. Set by Home, and cleared by [CatalogGated] when the app
     * leaves for the catalog screen, so the next time Home returns it is covered again until it has its data.
     */
    private var homeShown by mutableStateOf(false)

    /** The catalog screen is on screen, so Home is not composing and nothing is left to wait for. */
    private var gateShowing by mutableStateOf(false)

    /** The launch splash is still holding the first frame for Home, so nothing else needs to cover it. */
    @Volatile private var splashCovers = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        applyEdgeToEdge(zapstore.settings.state.value.themeMode.isDark(systemDark))
        zapstore.account.bridge.attach(this)
        if (savedInstanceState == null) pendingLink.value = intent.deepLink()
        // Recreated (rotation, theme, process restore): the user was already looking at the app, maybe not at Home.
        if (savedInstanceState != null) homeShown = true
        setContent {
            val deviceSettings by zapstore.settings.state.collectAsStateWithLifecycle()
            val darkTheme = deviceSettings.themeMode.isDark(isSystemInDarkTheme())
            DisposableEffect(darkTheme) {
                applyEdgeToEdge(darkTheme)
                onDispose {}
            }
            ZapstoreTheme(darkTheme = darkTheme) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { testTagsAsResourceId = true },
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                ) {
                    var onboarding by remember { mutableStateOf(!zapstore.onboarding.done) }
                    // The last slide stays on screen, touches blocked, until what follows is ready to be seen: Home
                    // with its data, or the catalog screen. A blank screen between the two would be a loading state.
                    var leaving by remember { mutableStateOf(false) }
                    LaunchedEffect(leaving) {
                        if (leaving) {
                            withTimeoutOrNull(LAUNCH_HOLD_MILLIS) { snapshotFlow { homeShown || gateShowing }.first { it } }
                            leaving = false
                        }
                    }
                    Box(Modifier.fillMaxSize()) {
                        if (!onboarding) CatalogGated { ZapstoreNavHost(rememberNavController()) }
                        if (onboarding || leaving) {
                            OnboardingFlow(onFinished = { onboarding = false; leaving = true })
                            if (leaving) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } })
                        }
                    }
                }
            }
        }
        if (savedInstanceState == null) holdForFirstScreen()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.deepLink()?.let { pendingLink.value = it }
    }

    /** Keeps status and navigation bar icons legible against whichever theme Zapstore is actually drawing. */
    private fun applyEdgeToEdge(darkTheme: Boolean) {
        val style = if (darkTheme) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        window.isNavigationBarContrastEnforced = false
    }

    /**
     * Home's stacks, apps and activity come from SQLite a moment after launch, so its first frame is empty. Hold
     * the first frame, and with it the system splash, until Home has them. Onboarding has nothing to wait for.
     */
    private fun holdForFirstScreen() {
        if (!zapstore.onboarding.done) return
        splashCovers = true
        LaunchHold(findViewById(android.R.id.content), LAUNCH_HOLD_MILLIS, onRelease = { splashCovers = false }) {
            homeShown || gateShowing
        }.attach()
    }

    private fun Intent.deepLink(): DeepLink? =
        if (action == UpdateNotifier.ACTION_SHOW_UPDATES) DeepLink.MyApps
        else dataString?.takeIf { action == Intent.ACTION_VIEW }?.let(DeepLink::parse)

    override fun onDestroy() {
        zapstore.account.bridge.detach(this)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        zapstore.installer.setVisible(true)
    }

    override fun onStop() {
        zapstore.installer.setVisible(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        zapstore.installer.setResumed(true)
        zapstore.iolite.refreshConnections()
        UpdateNotifier.clear(this)
    }

    override fun onPause() {
        zapstore.installer.setResumed(false)
        super.onPause()
    }

    @androidx.compose.runtime.Composable
    private fun OnboardingFlow(onFinished: () -> Unit) {
        val viewModel: OnboardingViewModel = viewModel(factory = OnboardingViewModel.factory(zapstore))
        val state by viewModel.uiState.collectAsStateWithLifecycle()
        val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.next() }
        LaunchedEffect(state.finished) { if (state.finished) onFinished() }
        LifecycleResumeEffect(viewModel) {
            viewModel.refreshPermissions()
            onPauseOrDispose {}
        }
        OnboardingScreen(
            state = state,
            onNext = viewModel::next,
            onSkipAll = viewModel::skipAll,
            onBack = viewModel::back,
            onNetworkModeChange = viewModel::setNetworkMode,
            onBugReportsChange = viewModel::setBugReports,
            onConnectSigner = viewModel::connectSigner,
            onOpenInstallSettings = ::openUnknownSourcesSettings,
            onRequestNotifications = {
                if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS) else viewModel.next()
            },
        )
    }

    /**
     * Opens [content] once there is app data, and shows the catalog screen while there is none. A first
     * install that has not finished onboarding reaches this screen as its last step: if the download is
     * already in, it never appears. After "Clear local storage" it takes the place of the app until the
     * catalog is back.
     */
    @androidx.compose.runtime.Composable
    private fun CatalogGated(content: @androidx.compose.runtime.Composable () -> Unit) {
        val viewModel: CatalogGateViewModel = viewModel(factory = CatalogGateViewModel.factory(zapstore))
        val ui by viewModel.uiState.collectAsStateWithLifecycle()
        val gate = ui.gate
        val blocking = gate is CatalogGate.Loading || gate is CatalogGate.Failed || gate is CatalogGate.NoCatalog
        // An import that is over in a blink does not deserve a screen. Failure and a missing catalog show at once.
        var graceOver by remember { mutableStateOf(false) }
        LaunchedEffect(blocking) {
            if (blocking) {
                delay(GATE_GRACE_MILLIS)
                graceOver = true
            } else {
                graceOver = false
            }
        }
        var opened by remember { mutableStateOf(false) }
        LaunchedEffect(gate) { if (gate is CatalogGate.Ready) opened = true }
        val visible = blocking && (graceOver || gate !is CatalogGate.Loading)
        // The app is open, or was open when the data went away and the wait has not outlasted the grace.
        val contentShown = !visible && (gate is CatalogGate.Ready || (blocking && opened))
        // While the catalog screen is up Home is not composing, so the launch splash has nothing to wait for.
        SideEffect { gateShowing = visible }
        // Home comes back covered each time the app leaves for the catalog screen.
        LaunchedEffect(contentShown) { if (!contentShown) homeShown = false }
        // A read that stalls must not trap anyone behind the cover.
        var coverExpired by remember { mutableStateOf(false) }
        LaunchedEffect(contentShown) {
            coverExpired = false
            if (contentShown) {
                delay(LAUNCH_HOLD_MILLIS)
                coverExpired = true
            }
        }
        // The catalog screen as it was last drawn: what covers Home when it is the screen the app is coming from.
        var lastGate by remember { mutableStateOf<CatalogGateUi?>(null) }
        LaunchedEffect(ui, visible) { if (visible) lastGate = ui }
        LaunchedEffect(homeShown) { if (homeShown) lastGate = null }
        when {
            visible -> {
                ToastHost()
                val scope = rememberCoroutineScope()
                CatalogGateScreen(
                    ui = ui,
                    onNetworkModeChange = viewModel::setNetworkMode,
                    onRetry = viewModel::retry,
                    onClearAndRetry = viewModel::clearAndRetry,
                    onRestore = viewModel::restoreDefault,
                    onContinue = viewModel::continueWithBundled,
                    onCopyDiagnostics = {
                        scope.launch {
                            getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText(getString(R.string.diagnostics), viewModel.diagnostics()))
                            Toasts.show(getString(R.string.gate_diagnostics_copied))
                        }
                    },
                )
            }
            contentShown -> Box(Modifier.fillMaxSize()) {
                // Home composes under the cover and is shown once it has its stacks, apps and activity: on a regular
                // launch the system splash is that cover. Coming from onboarding or the catalog screen, it is the
                // last thing on screen: the catalog screen as it was, or the plain canvas.
                content()
                if (!homeShown && !coverExpired && !splashCovers) {
                    Box(Modifier.fillMaxSize().background(ZapTheme.colors.canvas).pointerInput(Unit) { detectTapGestures { } }) {
                        lastGate?.let { CatalogGateScreen(it, {}, {}, {}, {}, {}) }
                    }
                }
            }
            else -> Box(Modifier.fillMaxSize().background(ZapTheme.colors.canvas))
        }
    }

    private fun openUnknownSourcesSettings() {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:$packageName".toUri())
        runCatching { startActivity(intent) }
    }

    @androidx.compose.runtime.Composable
    private fun ZapstoreNavHost(navController: NavHostController) {
        val iolite = zapstore.iolite
        val openApp = { app: AppRecord -> navController.navigate(Routes.app(app.appId)) }
        val openComment = { app: AppRecord, commentId: String -> navController.navigate(Routes.app(app.appId, commentId)) }
        val openProfile = { pubkey: String -> navController.navigate(Routes.profile(pubkey)) }
        var reinstallPrompt by remember { mutableStateOf<AppRecord?>(null) }
        // Uninstalled for a reinstall: once Android's dialog is gone and so is the package, install the listed build.
        var reinstalling by remember { mutableStateOf<AppRecord?>(null) }
        val uninstallLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            zapstore.catalogSync.refreshInstalled()
            val app = reinstalling ?: return@rememberLauncherForActivityResult
            reinstalling = null
            val gone = runCatching { packageManager.getPackageInfo(app.appId, 0) }.isFailure
            if (gone) zapstore.installer.install(app)
        }
        // Android asks before it removes anything, so there is no question of ours first.
        val requestUninstall = { packageId: String, _: String -> uninstallLauncher.launch(uninstallIntent(packageId)) }
        val requestReinstall = { app: AppRecord ->
            if (packageManager.canRequestPackageInstalls()) reinstallPrompt = app else openUnknownSourcesSettings()
        }

        val backStack by navController.currentBackStack.collectAsStateWithLifecycle()
        val graphReady = backStack.isNotEmpty()
        val link by pendingLink.collectAsStateWithLifecycle()
        // Scaffold subcomposes NavHost during layout, after the first composition's LaunchedEffect runs.
        // Wait until NavHost has attached the graph and start destination before navigating.
        LaunchedEffect(link, graphReady) {
            if (!graphReady) return@LaunchedEffect
            val target = link ?: return@LaunchedEffect
            pendingLink.value = null
            when (target) {
                is DeepLink.App -> {
                    navController.navigate(Routes.app(target.appId))
                    homeShown = true
                }
                is DeepLink.Stack -> {
                    navController.navigate(Routes.stack(target.pubkey, target.identifier))
                    homeShown = true
                }
                is DeepLink.Profile -> {
                    navController.navigate(Routes.profile(target.pubkey))
                    homeShown = true
                }
                is DeepLink.Search -> {
                    showTab(navController, Routes.HOME)
                    if (target.query.isNotEmpty()) openHomeSearch(navController, target.query)
                }
                DeepLink.Stacks -> {
                    showTab(navController, Routes.HOME)
                    // That screen is everyone's stacks. With social off, Home's shelf is the list.
                    if (zapstore.settings.state.value.social) {
                        navController.navigate(Routes.STACKS) { launchSingleTop = true }
                        homeShown = true
                    }
                }
                DeepLink.MyApps -> {
                    showTab(navController, Routes.UPDATES)
                    homeShown = true
                }
                is DeepLink.External -> openExternal(target.url)
            }
        }
        val currentTab = backStack.lastOrNull { it.destination.route in Routes.TABS }?.destination?.route ?: Routes.HOME
        val updates by zapstore.catalogSync.updates.collectAsStateWithLifecycle(emptyList())
        val updateCount = updates.size
        val pendingUpdates = remember(updates) { updates.associate { it.app.appId to it.installedVersion } }
        val installedApps by zapstore.catalogSync.installedApps.collectAsStateWithLifecycle()
        val installedVersions = remember(installedApps) { installedApps.associate { it.packageId to it.versionName } }
        val installedCodes = remember(installedApps) { installedApps.associate { it.packageId to it.versionCode } }
        val selectTab: (String) -> Unit = { route ->
            if (graphReady) {
                if (route == currentTab && backStack.lastOrNull()?.destination?.route == route) {
                    reselected.tryEmit(route)
                } else if (route == currentTab) {
                    navController.popBackStack(route, inclusive = false)
                } else {
                    showTab(navController, route)
                }
            }
        }

        // Loaded from launch, so My apps opens on finished content.
        val updatesModel: UpdatesViewModel = viewModel(factory = UpdatesViewModel.factory(zapstore))
        val updatesState = updatesModel.uiState.collectAsStateWithLifecycle()

        val signedIn by zapstore.account.account.collectAsStateWithLifecycle()
        val navAvatar by remember(signedIn?.pubkey) {
            val pubkey = signedIn?.pubkey
            if (pubkey == null) flowOf(null)
            else zapstore.iolite.query(Query.profile(pubkey), AppConfig.profileQuery)
                .map { NavAvatar(pubkey, it.items?.picture, it.items?.eventId) }
        }.collectAsStateWithLifecycle(null)

        val settings by zapstore.settings.state.collectAsStateWithLifecycle()
        val social = settings.social

        ToastHost()
        CompositionLocalProvider(
            LocalPendingUpdates provides pendingUpdates,
            LocalInstalledVersions provides installedVersions,
            LocalInstalledCodes provides installedCodes,
            LocalSocial provides social,
        ) {
        Scaffold(
            containerColor = ZapTheme.colors.canvas,
            bottomBar = { ZapNavigationBar(currentTab, updateCount, selectTab, avatar = navAvatar) },
        ) { inner ->
        NavHost(
            navController = navController,
            startDestination = Routes.HOME,
            modifier = Modifier.padding(inner).consumeWindowInsets(inner),
            enterTransition = { if (switchingTabs()) fadeIn(tween(NAVIGATION_TRANSITION_DURATION)) else slide(AnimatedContentTransitionScope.SlideDirection.Left) },
            exitTransition = { if (switchingTabs()) fadeOut(tween(NAVIGATION_TRANSITION_DURATION)) else slideOut(AnimatedContentTransitionScope.SlideDirection.Left) },
            popEnterTransition = { if (switchingTabs()) fadeIn(tween(NAVIGATION_TRANSITION_DURATION)) else slide(AnimatedContentTransitionScope.SlideDirection.Right) },
            popExitTransition = { if (switchingTabs()) fadeOut(tween(NAVIGATION_TRANSITION_DURATION)) else slideOut(AnimatedContentTransitionScope.SlideDirection.Right) },
        ) {
            composable(Routes.HOME) {
                val viewModel: HomeViewModel = viewModel(factory = HomeViewModel.factory(iolite, zapstore.settings, zapstore.queryEncoder::encode))
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                // Set here, and on recreation: going deeper and coming back must not cover Home again.
                SideEffect { if (state.ready) homeShown = true }
                HomeScreen(
                    state = state,
                    onSearchQueryChanged = viewModel::onSearchQueryChanged,
                    onSearchSubmitted = viewModel::submitSearch,
                    onSearchCleared = viewModel::clearSearch,
                    onAppClick = openApp,
                    onCommentClick = openComment,
                    onStackClick = { navController.navigate(Routes.stack(it.pubkey, it.identifier)) },
                    onDeveloperClick = openProfile,
                    onSeeAllStacks = { navController.navigate(Routes.STACKS) },
                    onRemoveFilter = viewModel::removeFilter,
                    onToggleFilter = viewModel::toggleFilter,
                    onActivityFilter = viewModel::setActivityFilter,
                    onLoadMoreStacks = viewModel::loadMoreStacks,
                    onLoadMoreActivity = viewModel::loadMoreActivity,
                    reselected = reselected,
                )
            }

            composable(Routes.STACKS) {
                // See all is everyone's stacks. Social is switched in Settings, on another tab, so this screen
                // can still be on the Home tab's back stack when it turns off.
                if (!social) {
                    LaunchedEffect(Unit) { navController.popBackStack(Routes.STACKS, inclusive = true) }
                    return@composable
                }
                val viewModel: StacksViewModel = viewModel(factory = StacksViewModel.factory(iolite))
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                val editor: StackEditorViewModel = viewModel(factory = StackEditorViewModel.factory(zapstore))
                val editorState by editor.uiState.collectAsStateWithLifecycle()
                var creatingStack by rememberSaveable { mutableStateOf(false) }
                StacksScreen(
                    state = state,
                    onStackClick = { navController.navigate(Routes.stack(it.pubkey, it.identifier)) },
                    onProfileClick = openProfile,
                    onLoadMore = viewModel::loadMore,
                    onCreateStack = { creatingStack = true },
                )
                if (creatingStack) {
                    StackEditorHost(
                        viewModel = editor,
                        state = editorState,
                        onDismiss = { creatingStack = false },
                        onSaved = { saved -> navController.navigate(Routes.stack(saved.pubkey, saved.identifier)) },
                    )
                }
            }

            composable(Routes.UPDATES) {
                val viewModel = updatesModel
                UpdatesScreen(
                    state = updatesState.value,
                    onSync = viewModel::sync,
                    onAppClick = openApp,
                    onUninstall = { requestUninstall(it.appId, it.name) },
                    onUninstallInstalled = { packageId, name -> requestUninstall(packageId, name) },
                    onUpdateAll = { group ->
                        if (packageManager.canRequestPackageInstalls()) viewModel.prepareUpdateAll(group)
                        else openUnknownSourcesSettings()
                    },
                    onUpdateOne = { update ->
                        if (packageManager.canRequestPackageInstalls()) viewModel.updateOne(update)
                        else openUnknownSourcesSettings()
                    },
                    onDismissAwayUpdates = viewModel::dismissAwayUpdates,
                    onConfirmUpdateAll = viewModel::confirmUpdateAll,
                    onDismissUpdateAll = viewModel::dismissUpdateAll,
                    onResumeUpdates = viewModel::resumeUpdates,
                    onIgnoreUpdates = viewModel::ignoreUpdates,
                    onPause = viewModel::pause,
                    onInstall = { app ->
                        if (packageManager.canRequestPackageInstalls()) viewModel.install(app)
                        else openUnknownSourcesSettings()
                    },
                    onCancelInstall = viewModel::cancelInstall,
                    onReinstall = requestReinstall,
                    onSearchQueryChanged = viewModel::onSearchQueryChanged,
                    onSearchSubmitted = viewModel::submitSearch,
                    onSearchCleared = viewModel::clearSearch,
                    onRemoveFilter = viewModel::removeFilter,
                    onToggleFilter = viewModel::toggleFilter,
                )
            }

            composable(Routes.SETTINGS) {
                val settingsModel: SettingsViewModel =
                    viewModel(
                        factory = SettingsViewModel.factory(
                            iolite,
                            zapstore.catalogSync,
                            zapstore.network,
                            zapstore.settings,
                            zapstore.account,
                            applicationContext::localStorageBytes,
                            zapstore.keyBackup,
                            ::getString,
                            zapstore.deviceSigner.publicKey,
                            zapstore.wallet,
                        ),
                    )
                val settingsState by settingsModel.uiState.collectAsStateWithLifecycle()
                SettingsSection(
                    state = settingsState,
                    onNetworkModeChange = settingsModel::setNetworkMode,
                    onSync = settingsModel::sync,
                    onWipe = settingsModel::wipe,
                    onSignOut = settingsModel::signOut,
                    onThemeModeChange = settingsModel::setThemeMode,
                    onUpdateIntervalChange = settingsModel::setUpdateInterval,
                    onSyncIntervalChange = settingsModel::setSyncInterval,
                    onAnyNetworkChange = settingsModel::setAnyNetwork,
                    onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) },
                    onBugReportsChange = settingsModel::setBugReports,
                    onSocialChange = settingsModel::setSocial,
                    onBackUpKey = settingsModel::backUpKey,
                    onRestoreFromSigner = settingsModel::restoreFromSigner,
                    onCopyKey = {
                        copySecret(getString(R.string.device_key), settingsModel.keyNsec())
                        settingsModel.keyCopied()
                    },
                    onOpenPaste = settingsModel::openPaste,
                    onClosePaste = settingsModel::closePaste,
                    onSubmitPaste = settingsModel::submitPaste,
                    onConfirmReplace = settingsModel::confirmReplace,
                    onDismissReplace = settingsModel::dismissReplace,
                    onOpenWallet = settingsModel::openWallet,
                    onCloseWallet = settingsModel::closeWallet,
                    onConnectWallet = settingsModel::connectWallet,
                    onDisconnectWallet = { settingsModel.disconnectWallet() },
                    onOpenAddCatalog = settingsModel::openAddCatalog,
                    onCloseAddCatalog = settingsModel::closeAddCatalog,
                    onAddCatalog = settingsModel::addCatalog,
                    onAskRemoveCatalog = settingsModel::askRemoveCatalog,
                    onCancelRemoveCatalog = settingsModel::cancelRemoveCatalog,
                    onConfirmRemoveCatalog = settingsModel::confirmRemoveCatalog,
                    onOpenUrl = ::openUrl,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ZapTheme.colors.canvas)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .verticalScroll(rememberScrollState())
                        .padding(top = ZapSpacing.space2, bottom = ZapSpacing.space8),
                )
            }

            composable(Routes.ME) {
                val account by zapstore.account.account.collectAsStateWithLifecycle()
                val openSettings = { navController.navigate(Routes.SETTINGS) }
                val bookmarks by rememberBookmarkedApps(iolite, zapstore.lists.bookmarks)
                val openBookmarks = { navController.navigate(Routes.BOOKMARKS) }
                val pubkey = account?.pubkey
                if (pubkey != null) {
                    val viewModel: ProfileViewModel = viewModel(key = "me:$pubkey", factory = ProfileViewModel.factory(zapstore, pubkey))
                    val state by viewModel.uiState.collectAsStateWithLifecycle()
                    val editor: StackEditorViewModel = viewModel(factory = StackEditorViewModel.factory(zapstore))
                    val editorState by editor.uiState.collectAsStateWithLifecycle()
                    var creatingStack by rememberSaveable { mutableStateOf(false) }
                    ProfileScreen(
                        state = state,
                        onOpenUrl = ::openUrl,
                        onAppClick = openApp,
                        onCommentClick = openComment,
                        onStackClick = { navController.navigate(Routes.stack(it.pubkey, it.identifier)) },
                        onSettings = openSettings,
                        bookmarks = bookmarks,
                        onBookmarksClick = openBookmarks,
                        onLoadMoreActivity = viewModel::loadMoreActivity,
                        onShare = { shareProfile(pubkey) },
                        onCreateStack = if (social) ({ creatingStack = true }) else null,
                    )
                    if (creatingStack && social) {
                        StackEditorHost(
                            viewModel = editor,
                            state = editorState,
                            onDismiss = { creatingStack = false },
                            onSaved = { saved -> navController.navigate(Routes.stack(saved.pubkey, saved.identifier)) },
                        )
                    }
                } else {
                    var resumed by remember { mutableIntStateOf(0) }
                    LifecycleResumeEffect(Unit) {
                        resumed++
                        onPauseOrDispose {}
                    }
                    val hasSigner = remember(resumed) { zapstore.account.bridge.installedSigners().isNotEmpty() }
                    var signingIn by remember { mutableStateOf(false) }
                    var signInError by remember { mutableStateOf<String?>(null) }
                    val scope = rememberCoroutineScope()
                    SignedOutProfile(
                        hasSigner = hasSigner,
                        signingIn = signingIn,
                        error = signInError,
                        onSignIn = {
                            signingIn = true
                            signInError = null
                            scope.launch {
                                signInError = runCatching { zapstore.account.signIn() }.exceptionOrNull()?.let { it.message ?: getString(R.string.key_action_failed) }
                                signingIn = false
                            }
                        },
                        onGetAmber = { navController.navigate(Routes.app(Nip55Bridge.AMBER)) },
                        bookmarks = bookmarks,
                        onBookmarksClick = openBookmarks,
                        onSettings = openSettings,
                    )
                }
            }

            composable(Routes.BOOKMARKS) {
                val bookmarks by rememberBookmarkedApps(iolite, zapstore.lists.bookmarks)
                BookmarksScreen(
                    bookmarks = bookmarks,
                    onAppClick = openApp,
                    onUnbookmark = { app ->
                        zapstore.lists.setBookmarked(app.appId, false)
                        Toasts.show(getString(R.string.toast_unbookmarked))
                    },
                )
            }

            composable(Routes.DIAGNOSTICS) {
                val viewModel: DiagnosticsViewModel = viewModel()
                val log by viewModel.log.collectAsStateWithLifecycle()
                DiagnosticsScreen(
                    log = log,
                    onShare = ::shareDiagnostics,
                    onClear = {
                        viewModel.clear()
                        DiagnosticsExport.clear(this@MainActivity)
                    },
                )
            }

            composable(
                route = Routes.STACK,
                arguments = listOf(
                    navArgument(Routes.STACK_AUTHOR_ARG) { type = NavType.StringType },
                    navArgument(Routes.STACK_ID_ARG) { type = NavType.StringType },
                ),
            ) {
                val viewModel: StackDetailViewModel = viewModel(factory = StackDetailViewModel.factory(zapstore))
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                val editor: StackEditorViewModel = viewModel(factory = StackEditorViewModel.factory(zapstore))
                val editorState by editor.uiState.collectAsStateWithLifecycle()
                var editingStack by rememberSaveable { mutableStateOf(false) }
                StackDetailScreen(
                    state = state,
                    onAppClick = openApp,
                    onProfileClick = openProfile,
                    onRemoveApp = viewModel::removeApp,
                    onEdit = { editingStack = true },
                    onLoadMoreComments = viewModel::loadMoreComments,
                    onPostComment = viewModel::postComment,
                    onSignIn = viewModel::signIn,
                    onOpenUrl = ::openUrl,
                    onShare = state.stack?.let { stack ->
                        { shareText("${WEB_URL}stacks/${stack.pubkey.toNpub()}/${stack.identifier}", stack.name) }
                    },
                )
                val editingTarget = state.stack
                if (editingStack && state.own && editingTarget != null) {
                    StackEditorHost(
                        viewModel = editor,
                        state = editorState,
                        onDismiss = { editingStack = false },
                        existing = editingTarget,
                        initialApps = state.apps.apps,
                    )
                }
            }

            composable(
                route = Routes.APP,
                arguments = listOf(
                    navArgument(Routes.APP_ID_ARG) { type = NavType.StringType },
                    navArgument(Routes.COMMENT_ARG) { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                val viewModel: AppDetailViewModel = viewModel(factory = AppDetailViewModel.factory(zapstore))
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                val bookmarks by zapstore.lists.bookmarks.collectAsStateWithLifecycle()
                val appId = state.app?.appId
                val scope = rememberCoroutineScope()
                // The APK files are read when the person has picked where they go.
                var apkToSave by remember { mutableStateOf<File?>(null) }
                val apkTarget = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
                    val file = apkToSave
                    apkToSave = null
                    if (uri == null || file == null) return@rememberLauncherForActivityResult
                    scope.launch {
                        val ok = ApkExport.write(this@MainActivity, file, uri)
                        Toasts.show(
                            getString(if (ok) R.string.toast_apk_saved else R.string.toast_apk_save_failed),
                            if (ok) ToastKind.Success else ToastKind.Error,
                        )
                    }
                }
                AppDetailScreen(
                    state = state,
                    onSaveApk = {
                        state.app?.let { app ->
                            val file = ApkExport.file(this@MainActivity, app.appId)
                            if (file == null) {
                                Toasts.show(getString(R.string.toast_apk_save_failed), ToastKind.Error)
                            } else {
                                apkToSave = file
                                apkTarget.launch(ApkExport.fileName(app.appId, installedVersions[app.appId]))
                            }
                        }
                    },
                    focusComment = entry.arguments?.getString(Routes.COMMENT_ARG),
                    bookmarked = appId != null && appId in bookmarks,
                    onBookmark = { on ->
                        appId?.let {
                            zapstore.lists.setBookmarked(it, on)
                            Toasts.show(getString(if (on) R.string.toast_bookmarked else R.string.toast_unbookmarked))
                        }
                    },
                    onShare = {
                        state.app?.let { app ->
                            // The page, then the source when the listing names one.
                            val source = app.repository?.takeIf { it.isNotBlank() }
                            shareText(listOfNotNull("${app.name}\n${WEB_URL}apps/${app.appId}", source).joinToString("\n"), app.name)
                        }
                    },
                    onPostComment = viewModel::postComment,
                    onReport = viewModel::report,
                    onReportClosed = viewModel::clearReport,
                    onZap = viewModel::zap,
                    onZapClosed = viewModel::clearZap,
                    onSignIn = viewModel::signIn,
                    onConnectWallet = viewModel::connectWallet,
                    onPayInvoice = ::payInvoice,
                    onToggleStack = viewModel::toggleInStack,
                    onCreateStack = viewModel::createStack,
                    onOpenUrl = ::openUrl,
                    onProfileClick = openProfile,
                    onRetryComments = viewModel::retryComments,
                    onSettingsClick = { selectTab(Routes.ME) },
                    onInstall = {
                        if (packageManager.canRequestPackageInstalls()) viewModel.prepareInstall()
                        else openUnknownSourcesSettings()
                    },
                    onPauseInstall = viewModel::pauseInstall,
                    onCancelInstall = viewModel::cancelInstall,
                    onStartInstall = viewModel::startInstall,
                    onDismissInstallError = viewModel::dismissError,
                    onConfirmInstall = viewModel::confirmInstall,
                    onDismissInstall = viewModel::dismissInstall,
                    onPersonalizeTrust = viewModel::checkTrustPersonally,
                    onUninstall = { state.app?.let { requestUninstall(it.appId, it.name) } },
                    onReinstall = { state.app?.let(requestReinstall) },
                    onOpenApp = { state.app?.let { app -> packageManager.getLaunchIntentForPackage(app.appId)?.let(::startActivity) } },
                )
            }

            composable(
                route = Routes.PROFILE,
                arguments = listOf(navArgument(Routes.PUBKEY_ARG) { type = NavType.StringType }),
            ) {
                val viewModel: ProfileViewModel = viewModel(factory = ProfileViewModel.factory(zapstore))
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                ProfileScreen(
                    state = state,
                    onOpenUrl = ::openUrl,
                    onAppClick = openApp,
                    onCommentClick = openComment,
                    onStackClick = { navController.navigate(Routes.stack(it.pubkey, it.identifier)) },
                    onLoadMoreActivity = viewModel::loadMoreActivity,
                    onShare = { shareProfile(state.pubkey) },
                    // Signed out, the check starts from the Profile tab, where signing in lives.
                    onPersonalizeTrust = { if (zapstore.account.signer() != null) viewModel.checkTrustPersonally() else selectTab(Routes.ME) },
                )
            }
        }
        }
        }

        reinstallPrompt?.let { app ->
            ReinstallDialog(
                name = app.name,
                otherProfiles = hasOtherProfiles(),
                onConfirm = {
                    reinstallPrompt = null
                    reinstalling = app
                    uninstallLauncher.launch(uninstallIntent(app.appId))
                },
                onDismiss = { reinstallPrompt = null },
            )
        }
    }

    private fun openUrl(value: String) {
        when (val target = DeepLink.parse(value)) {
            null -> if (isHttpUrl(value)) openExternal(value)
            is DeepLink.External -> openExternal(target.url)
            else -> pendingLink.value = target
        }
    }

    private fun openExternal(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
    }

    /** Selects a bottom-bar destination, keeping the other tabs' back stacks. */
    private fun showTab(navController: NavHostController, route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    /** Puts [query] into the home search after [showTab] has the home entry on the stack. */
    private fun openHomeSearch(navController: NavHostController, query: String) {
        val owner = navController.getBackStackEntry(Routes.HOME)
        ViewModelProvider(owner, HomeViewModel.factory(zapstore.iolite, zapstore.settings, zapstore.queryEncoder::encode))
            .get(HomeViewModel::class.java)
            .openSearch(query)
    }

    /** Hands a Lightning invoice to whichever wallet app the person picks. */
    private fun payInvoice(invoice: String) {
        val view = Intent(Intent.ACTION_VIEW, "lightning:$invoice".toUri())
        runCatching { startActivity(Intent.createChooser(view, getString(R.string.zap_pick_wallet))) }
    }

    /** Copies a secret; Android 13+ hides it from the clipboard preview. */
    private fun copySecret(label: String, value: String) {
        if (value.isEmpty()) return
        val clip = ClipData.newPlainText(label, value)
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }

    private fun shareProfile(pubkey: String) =
        shareText("${WEB_URL}profile/${pubkey.toNpub()}", getString(R.string.action_share))

    private fun shareText(text: String, title: String = getString(R.string.diagnostics)) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        runCatching { startActivity(Intent.createChooser(send, title)) }
    }

    private fun shareDiagnostics() {
        val uri = DiagnosticsExport.export(this) ?: return
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(send, getString(R.string.diagnostics))) }
    }

    private fun AnimatedContentTransitionScope<NavBackStackEntry>.switchingTabs(): Boolean =
        initialState.destination.route in Routes.TABS && targetState.destination.route in Routes.TABS

    private fun AnimatedContentTransitionScope<*>.slide(direction: AnimatedContentTransitionScope.SlideDirection) =
        slideIntoContainer(direction, tween(NAVIGATION_TRANSITION_DURATION, easing = FastOutSlowInEasing))

    private fun AnimatedContentTransitionScope<*>.slideOut(direction: AnimatedContentTransitionScope.SlideDirection) =
        slideOutOfContainer(direction, tween(NAVIGATION_TRANSITION_DURATION, easing = FastOutSlowInEasing))

    private companion object {
        const val NAVIGATION_TRANSITION_DURATION = 150

        /** The longest the splash waits for the first screen; a stalled read must not trap the user behind it. */
        const val LAUNCH_HOLD_MILLIS = 2_000L
        const val GATE_GRACE_MILLIS = 500L
        const val WEB_URL = "https://zapstore.dev/"
    }
}
