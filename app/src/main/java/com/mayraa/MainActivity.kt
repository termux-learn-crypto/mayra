package com.mayraa

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.mayraa.theme.GeminiTheme
import com.mayraa.ui.chat.ChatScreen
import com.mayraa.ui.browser.BrowserScreen
import com.mayraa.ui.chat.ChatViewModel
import com.mayraa.ui.chat.ChatViewModelHolder
import com.mayraa.ui.ide.IdeScreen
import com.mayraa.ui.components.pageSnapshotSource
import com.mayraa.ui.components.hiddenWhileOffscreen
import com.mayraa.i18n.L

enum class AppViewMode {
    CHAT,
    IDE,
    TERMINAL,
    BROWSER,
    NOTES,
    FILES,
    /** The Run screen: a folder's commands and their live output (runs keep going on other screens) */
    RUN,
    /** Private Space: passwords, API keys, 2FA and private notes, encrypted; composed only while shown */
    PRIVATE_SPACE,
    /** The Network Interceptor: capture apps' traffic, inspect, edit and resend (kept once opened, like Run) */
    NETWORK
} 

class MainActivity : ComponentActivity() {

    companion object {
        private var instanceRef: java.lang.ref.WeakReference<MainActivity>? = null

        val currentInstance: MainActivity?
            get() = instanceRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

        fun showToast(message: String) {
            com.mayraa.ui.components.AppToastHelper.showToast(message)
        }
    }

    private val chatViewModel: ChatViewModel by lazy { ChatViewModelHolder.get(application) }

    /** The window's own splash (logo + wordmark), on screen until the app has drawn once; see [showStartupSplash]. */
    private var startupSplashView: android.view.View? = null

    /** A two-finger tap anywhere opens/closes the page overview (only while the overview is in use, see setContent). */
    private val twoFingerTaps = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    @Volatile private var twoFingerTapEnabled = false
    private val twoFingerTapDetector by lazy {
        com.mayraa.ui.components.TwoFingerTapDetector(android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat())
    }

    // The first finger of a two-finger tap was lifted: the page got a cancel, the rest of this touch is kept from it
    private var twoFingerTapSwallowing = false

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) twoFingerTapSwallowing = false
        val tap = twoFingerTapDetector.onTouch(ev)
        if (twoFingerTapSwallowing) {
            if (tap) twoFingerTaps.tryEmit(Unit)
            val action = ev.actionMasked
            if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) {
                twoFingerTapSwallowing = false
            }
            return true
        }
        // The first lift of a two-finger tap: the page gets a cancel instead, before any lift reaches it. Each finger
        // can be on a different button or card, and the one under the first lifted finger would take it as its tap.
        // Off in Settings; TalkBack owns multi-finger gestures (both checked only here, not on every touch).
        if (ev.actionMasked == android.view.MotionEvent.ACTION_POINTER_UP && twoFingerTapDetector.isTapCandidate(ev) &&
            twoFingerTapEnabled && chatViewModel.authPreferences.getPageOverviewTwoFingerTapSync() &&
            (getSystemService(ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager)
                ?.isTouchExplorationEnabled != true
        ) {
            val cancel = android.view.MotionEvent.obtain(ev).apply { action = android.view.MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            twoFingerTapSwallowing = true
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    /** The app text size this activity started with (Settings → Appearance → App text size), and the saved one then. */
    private var appFontScale = 1f
    private var appFontScaleSaved = 1f

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase)
        appFontScaleSaved = com.mayraa.theme.AppFontScale.read(newBase)
        appFontScale = com.mayraa.theme.AppFontScale.applyTo(this, newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        instanceRef = java.lang.ref.WeakReference(this)
        // A crash while the app was in the background could not open the crash screen: show its saved report now,
        // once (CrashActivity removes the marker as soon as it is on screen).
        if (savedInstanceState == null && com.mayraa.crash.CrashHandler.pendingFile(this).exists()) {
            runCatching { startActivity(Intent(this, com.mayraa.crash.CrashActivity::class.java)) }
        }
        com.mayraa.data.jarvis.JarvisPreferences.init(this)
        com.mayraa.data.context.GlobalContext.init(this)
        com.mayraa.data.memory.AgentMemory.init(this)
        com.mayraa.data.egm.EgmManager.init(this)
        com.mayraa.data.remote.inspector.NetworkInspectorManager.isEnabled =
            chatViewModel.authPreferences.getNetworkInspectorEnabledSync()
        com.mayraa.data.remote.inspector.NetworkInspectorManager.isFloatingBubbleEnabled =
            chatViewModel.authPreferences.getFloatingNetworkInspectorEnabledSync()

        try {
            android.webkit.WebView.enableSlowWholeDocumentDraw()
        } catch (_: Exception) {
        }
        // web data in a spare folder because an old Mayra process is stuck closing: says so once
        com.mayraa.ui.browser.WebViewDataDir.noticeIfSpare(this)

        if (com.mayraa.ui.components.PermissionUtils.hasNotificationPermission(this)) {
            com.mayraa.data.service.MayraService.start(this, fromForeground = true)
            com.mayraa.data.local.LocalServerManager.autoStartOnAppLaunch(this)
        }
        com.mayraa.data.daemon.IdeDaemonManager.init(this)
        com.mayraa.ui.browser.BrowserSessionManager.instance.init(this)
        com.mayraa.data.local.LocalTerminalBridge.instance.init(this)
        com.mayraa.data.notes.NotesRepository.init(this)
        com.mayraa.data.files.ExplorerPrefs.init(this)
        // temporary video / attachment / share copies left from earlier runs
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { com.mayraa.data.files.CacheJanitor.trimAll(applicationContext, force = true) }
        resetTerminalLauncherOnce()
        com.mayraa.data.preferences.TerminalLauncherManager.restoreTerminalActivity(this)
        // the Network Interceptor's on/off switch (its page, MCP presets and switcher item follow it)
        com.mayraa.data.netcap.NetcapFeature.init(this)
        com.mayraa.data.remote.AndroidLocalBridgeServer.instance.start(this)
        com.mayraa.data.jarvis.JarvisController.attach(application, chatViewModel)
        // Mayra over other apps (Settings → Mayra → Screen & look → Float over other apps)
        com.mayraa.ui.jarvis.JarvisFloating.attach(this)
        // the pet over other apps (Settings → Pets → Outside Mayra)
        com.mayraa.ui.components.pet.PetFloating.attach(this, chatViewModel)
        com.mayraa.data.agent.ChatCompletionMonitor.start(application, chatViewModel)
        com.mayraa.data.memory.MemorySync.start(chatViewModel)
        handleIncomingFileIntent(intent)
        handleJarvisIntent(intent)
        handleVoiceCallIntent(intent)
        // the capture notification's tap: the Network page (also on a cold start, through the first page shown)
        if (com.mayraa.ui.netcap.NetFloating.handleIntent(intent)) chatViewModel.requestViewMode("NETWORK")
        // Home-screen shortcuts and widgets: the chat / page / script they asked for (not again when recreated); the
        // chat list they show is kept up to date from here on
        if (savedInstanceState == null) com.mayraa.data.homescreen.HomeRouter.handle(this, chatViewModel, intent)
        com.mayraa.data.homescreen.HomeSnapshot.start(application, chatViewModel)
        // links are signed one by one now: shortcuts and widgets made before get their signature once
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { com.mayraa.data.homescreen.HomeLinks.resignOnce(applicationContext) }
        com.mayraa.ui.homescreen.HomeWidgets.publishPreviews(this)
        com.mayraa.ui.homescreen.HomeWidgets.redrawOncePerVersion(this)
        // Voice call tile / shortcut: the floating call window stays away while this screen is up; the long-press menu
        // of the app icon gets "Voice call"
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> com.mayraa.data.voice.VoiceCallLauncher.setAppVisible(true)
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> com.mayraa.data.voice.VoiceCallLauncher.setAppVisible(false)
                else -> Unit
            }
        })
        com.mayraa.data.voice.AgyVoicePreferences.init(this)
        com.mayraa.data.voice.VoiceCallLauncher.publishShortcut(this)
        com.mayraa.ui.voice.AgyVoiceBubble.attach(this)

        // Back that no screen handles (the chat root) puts the app in the background instead of closing it, on every
        // Android version. Registered before setContent, so every screen's own BackHandler still runs first.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                moveTaskToBack(true)
            }
        })

        // Android 7-8 focus the first focusable view on their own (when the window opens and every time focus is
        // cleared). Inside Compose that is the first text field on screen, e.g. the Browser's address bar, whose search
        // panel and keyboard then open by themselves and come back after every Back. The plain content frame takes that
        // focus instead, so nothing is focused until the user taps, as on Android 9+.
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) {
            findViewById<android.view.View>(android.R.id.content).isFocusableInTouchMode = true
        }

        setContent {
            val initialThemeMode = remember { chatViewModel.authPreferences.getThemeModeSync() }
            val themeMode by chatViewModel.themeMode.collectAsState(initial = initialThemeMode)
            val isSystemDark = com.mayraa.theme.isSystemInDarkThemeRobust()
            val useDarkTheme = when (themeMode) {
                "DARK" -> true
                "LIGHT" -> false
                else -> isSystemDark
            }
            // the startup splash follows the app's own light / dark mode
            LaunchedEffect(themeMode) { com.mayraa.theme.ThemeManager.syncSystemNightMode(themeMode) }

            val requestedMode by chatViewModel.requestedViewMode.collectAsState()
            val initialViewMode = remember {
                when (chatViewModel.requestedViewMode.value) {
                    "IDE" -> AppViewMode.IDE
                    "TERMINAL" -> AppViewMode.TERMINAL
                    "BROWSER" -> AppViewMode.BROWSER
                    "NOTES" -> AppViewMode.NOTES
                    "FILES" -> AppViewMode.FILES
                    "RUN" -> AppViewMode.RUN
                    "PRIVATE_SPACE" -> AppViewMode.PRIVATE_SPACE
                    "NETWORK" -> if (com.mayraa.data.netcap.NetcapFeature.isActive(this@MainActivity)) AppViewMode.NETWORK else AppViewMode.CHAT
                    else -> AppViewMode.CHAT
                }
            }
            // The page overview: a card per page, opened from the switcher's pill or the overview pill
            var showPageOverview by remember { mutableStateOf(false) }
            // Every page change goes through here. While the overview can be opened, the page being left is pictured for
            // its card (not while the overview covers it: it pictured that page when it opened)
            var currentViewMode by remember {
                com.mayraa.ui.components.PageChangeState(initialViewMode) { left ->
                    if (!showPageOverview && chatViewModel.authPreferences.isPageOverviewInUseSync()) {
                        com.mayraa.ui.components.PageSnapshots.capture(this@MainActivity, left)
                    }
                }
            }
            var previousViewMode by remember { mutableStateOf(AppViewMode.CHAT) }

            LaunchedEffect(requestedMode) {
                requestedMode?.let { mode ->
                    when (mode) {
                        "IDE" -> {
                            previousViewMode = currentViewMode
                            currentViewMode = AppViewMode.IDE
                        }

                        "CHAT" -> {
                            previousViewMode = currentViewMode
                            currentViewMode = AppViewMode.CHAT
                        }

                        "TERMINAL" -> {
                            previousViewMode = currentViewMode
                            currentViewMode = AppViewMode.TERMINAL
                        }

                        "BROWSER" -> {
                            previousViewMode = currentViewMode
                            currentViewMode = AppViewMode.BROWSER
                        }

                        "NOTES" -> {
                            previousViewMode = currentViewMode
                            currentViewMode = AppViewMode.NOTES
                        }

                        "FILES" -> {
                            previousViewMode = currentViewMode
                            currentViewMode = AppViewMode.FILES
                        }

                        "RUN" -> {
                            previousViewMode = currentViewMode
                            currentViewMode = AppViewMode.RUN
                        }

                        "PRIVATE_SPACE" -> {
                            previousViewMode = currentViewMode
                            currentViewMode = AppViewMode.PRIVATE_SPACE
                        }

                        "NETWORK" -> if (com.mayraa.data.netcap.NetcapFeature.isActive(this@MainActivity)) {
                            previousViewMode = currentViewMode
                            currentViewMode = AppViewMode.NETWORK
                        }
                    }
                    chatViewModel.consumeRequestedViewMode()
                }
            }

            val floatingSwitcherOrientation by chatViewModel.floatingSwitcherOrientation.collectAsState()
            val savedSwitcherItems by chatViewModel.floatingSwitcherItems.collectAsState()
            // the Network page shows in the switcher and the page overview only while the Network Interceptor is on
            // (Settings → Network Interceptor) and its engine is on the phone
            val networkActive by com.mayraa.data.netcap.NetcapFeature.active.collectAsState()
            val floatingSwitcherItems = remember(savedSwitcherItems, networkActive) {
                if (networkActive) savedSwitcherItems else savedSwitcherItems.filter { it != "network" }
            }
            LaunchedEffect(networkActive) {
                // just turned on (and downloaded): the page joins the switcher once (the user can take it out again)
                if (networkActive && com.mayraa.data.netcap.NetcapFeature.takeAddToSwitcher(this@MainActivity)) {
                    val cur = chatViewModel.authPreferences.getFloatingSwitcherItemsSync()
                    if ("network" !in cur) chatViewModel.setFloatingSwitcherItems(cur + "network")
                }
            }
            val floatingSwitcherAutoCollapseSec by chatViewModel.floatingSwitcherAutoCollapseSec.collectAsState()
            val floatingSwitcherPosX by chatViewModel.floatingSwitcherPosX.collectAsState()
            val floatingSwitcherPosY by chatViewModel.floatingSwitcherPosY.collectAsState()
            val floatingSwitcherHandleIcon by chatViewModel.floatingSwitcherHandleIcon.collectAsState()
            val switcherPrefs = chatViewModel.authPreferences
            // The page overview opens from a tap on the switcher's pill ("SWITCHER"), from its own pill ("OWN_PILL"), or is off
            val pageOverviewMode by switcherPrefs.pageOverviewMode
                .collectAsState(initial = switcherPrefs.getPageOverviewModeSync())
            val pageOverviewKeepScroll by switcherPrefs.pageOverviewKeepScroll
                .collectAsState(initial = switcherPrefs.getPageOverviewKeepScrollSync())
            // off: the pills only keep above the keyboard, not above the chat's input box (Settings → Appearance)
            val switcherKeepAboveInput by switcherPrefs.floatingSwitcherKeepAboveInput
                .collectAsState(initial = switcherPrefs.getFloatingSwitcherKeepAboveInputSync())
            val switcherTapOpensOverview = pageOverviewMode == "SWITCHER"
            val overviewPillEnabled = pageOverviewMode == "OWN_PILL"
            val floatingSwitcherScale by switcherPrefs.floatingSwitcherScale
                .collectAsState(initial = switcherPrefs.getFloatingSwitcherScaleSync())
            val overviewPillScale by switcherPrefs.overviewPillScale
                .collectAsState(initial = switcherPrefs.getOverviewPillScaleSync())
            val overviewPillPosX by switcherPrefs.overviewPillPosX
                .collectAsState(initial = switcherPrefs.getOverviewPillPositionSync().first)
            val overviewPillPosY by switcherPrefs.overviewPillPosY
                .collectAsState(initial = switcherPrefs.getOverviewPillPositionSync().second)
            val pageOverviewLayout by switcherPrefs.pageOverviewLayout
                .collectAsState(initial = switcherPrefs.getPageOverviewLayoutSync())
            // the page overview can be opened (from the switcher's tap or the overview pill): record the pages for it
            val pageOverviewInUse = switcherTapOpensOverview || overviewPillEnabled
            // Where the chat's bottom input area starts (root px); read only inside the switcher, so updates don't
            // recompose this whole screen.
            val chatBottomAreaTop = remember { mutableStateOf<Float?>(null) }
            val isFloatingDiagnosticsEnabled by chatViewModel.isFloatingDiagnosticsEnabled.collectAsState()
            val isNetworkInspectorEnabled by chatViewModel.isNetworkInspectorEnabled.collectAsState()
            val isFloatingNetworkInspectorEnabled by chatViewModel.isFloatingNetworkInspectorEnabled.collectAsState()
            var showNetworkInspectorDialog by remember { mutableStateOf(false) }

            var pendingUpdateInfo by remember { mutableStateOf<com.mayraa.data.updater.AppUpdateInfo?>(null) }
            val updateManager = remember { com.mayraa.data.updater.AppUpdateManager(this@MainActivity) }

            var appUpdateCheckDone by remember { mutableStateOf(false) }
            // beta updates turned off by themselves with this stable version: told once, after the app's update dialog
            var showBetaOffNotice by remember { mutableStateOf(com.mayraa.data.updater.BetaUpdates.offNoticeDue(this@MainActivity)) }
            // the settings file was found damaged and rebuilt (AuthPreferences.rebuildSettings): told once, after the update notices
            val settingsResetNotice by com.mayraa.data.preferences.AuthPreferences.settingsResetNotice.collectAsState()

            LaunchedEffect(Unit) {
                updateManager.checkForUpdates().onSuccess { info ->
                    pendingUpdateInfo = info
                }
                appUpdateCheckDone = true
            }

            // The app in a community language: its update is looked for in the background each time the app comes to the
            // foreground (at most every 30 minutes), and offered only once the app's own check is done and its dialog is
            // closed (one dialog at a time)
            androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START) {
                com.mayraa.i18n.LanguageUpdateCheck.start(this@MainActivity)
            }
            val languageUpdateOffer = com.mayraa.i18n.LanguageUpdateCheck.offer
            var languageUpdateTurn by remember { mutableStateOf(false) }
            LaunchedEffect(appUpdateCheckDone, pendingUpdateInfo == null, showBetaOffNotice, languageUpdateOffer) {
                languageUpdateTurn = false
                if (appUpdateCheckDone && pendingUpdateInfo == null && !showBetaOffNotice && languageUpdateOffer != null) {
                    // a moment after the app's dialog closed, so it doesn't look like the same dialog coming back
                    kotlinx.coroutines.delay(600)
                    languageUpdateTurn = true
                }
            }

            LaunchedEffect(isFloatingDiagnosticsEnabled) {
                if (isFloatingDiagnosticsEnabled) {
                    com.mayraa.data.remote.core.MayraLiveDiagnostics.start()
                } else {
                    com.mayraa.data.remote.core.MayraLiveDiagnostics.stop()
                }
            }

            // Mayra (voice mode) needs to know which screen the user is on
            LaunchedEffect(currentViewMode) {
                com.mayraa.data.jarvis.JarvisController.screen.value = currentViewMode.name.lowercase()
            }

            // Any page change (a pill's icon panel, a notification, a screen's own button) closes the page overview
            LaunchedEffect(currentViewMode) { showPageOverview = false }
            // A two-finger tap opens the overview only while it is in use (Settings: the switcher pill or its own pill)
            SideEffect { twoFingerTapEnabled = switcherTapOpensOverview || overviewPillEnabled }
            // Overview turned off in Settings: free its page pictures
            LaunchedEffect(switcherTapOpensOverview, overviewPillEnabled) {
                if (!switcherTapOpensOverview && !overviewPillEnabled) {
                    com.mayraa.ui.components.PageSnapshots.shots.clear()
                    showPageOverview = false
                }
            }

            val context = androidx.compose.ui.platform.LocalContext.current
            val view = androidx.compose.ui.platform.LocalView.current
            DisposableEffect(currentViewMode, useDarkTheme) {
                val window = (context as? android.app.Activity)?.window
                if (window != null && !view.isInEditMode) {
                    val insetsController = androidx.core.view.WindowCompat.getInsetsController(window, view)
                    if (currentViewMode == AppViewMode.TERMINAL) {
                        window.statusBarColor = android.graphics.Color.TRANSPARENT
                        window.navigationBarColor = android.graphics.Color.TRANSPARENT
                        insetsController.isAppearanceLightStatusBars = false
                        insetsController.isAppearanceLightNavigationBars = false
                    } else {
                        val bgArgb =
                            if (useDarkTheme) com.mayraa.theme.ClaudeDarkBg.toArgb() else com.mayraa.theme.ClaudeCream.toArgb()
                        // Transparent like Theme.kt: screens draw their own background behind it, and the
                        // sidebar + scrim can extend over it.
                        window.statusBarColor = android.graphics.Color.TRANSPARENT
                        window.navigationBarColor = bgArgb
                        insetsController.isAppearanceLightStatusBars = !useDarkTheme
                        insetsController.isAppearanceLightNavigationBars = !useDarkTheme
                    }
                }
                onDispose {}
            }

            var showPermissionsDialog by remember {
                mutableStateOf(!com.mayraa.ui.components.PermissionUtils.hasNotificationPermission(context))
            }

            var isInstalledState by remember {
                mutableStateOf(
                    com.mayraa.data.local.LocalEnvironmentManager.isInstalled(
                        context
                    )
                )
            }
            var hasSkippedInstaller by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

            // Remote mode runs everything on the server: nothing to install on the phone
            val showFullScreenInstaller = !isInstalledState && !hasSkippedInstaller &&
                !com.mayraa.data.preferences.AuthPreferences.currentRemoteMode

            // chat messages divide the app text size out again (Settings → Appearance; see AppFontScale)
            androidx.compose.runtime.CompositionLocalProvider(com.mayraa.theme.LocalAppFontScale provides appFontScale) {
            GeminiTheme(darkTheme = useDarkTheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    if (showPermissionsDialog) {
                        com.mayraa.ui.components.AppPermissionsDialog(
                            onDismissOrCompleted = {
                                showPermissionsDialog = false
                                com.mayraa.data.service.MayraService.start(context, fromForeground = true)
                                com.mayraa.data.local.LocalServerManager.autoStartOnAppLaunch(context)
                            }
                        )
                    } else if (showFullScreenInstaller) {
                        BackHandler {
                            hasSkippedInstaller = true
                        }
                        com.mayraa.ui.settings.FullScreenLocalToolsInstaller(
                            authPreferences = chatViewModel.authPreferences,
                            onSkip = { hasSkippedInstaller = true },
                            onComplete = {
                                isInstalledState = true
                                hasSkippedInstaller = true
                                // before the first agent choice the server waits (the choice dialog starts it)
                                if (com.mayraa.data.local.LocalServerManager.hasServerScript(context) &&
                                    com.mayraa.data.agent.AgentPreferences.hasChosenSync(context)
                                ) {
                                    com.mayraa.data.local.LocalServerManager.startServer(
                                        context,
                                        forceRestart = false
                                    )
                                }
                            }
                        )
                    } else {
                        BackHandler(enabled = currentViewMode != AppViewMode.CHAT && currentViewMode != AppViewMode.BROWSER) {
                            currentViewMode =
                                if (previousViewMode != currentViewMode && previousViewMode != AppViewMode.BROWSER) previousViewMode else AppViewMode.CHAT
                        }

                        val terminalSessions by com.mayraa.data.local.LocalTerminalManager.sessions.collectAsState()
                        var hasEverOpenedTerminal by remember { mutableStateOf(false) }
                        if (currentViewMode == AppViewMode.TERMINAL) {
                            hasEverOpenedTerminal = true
                        }

                        val focusCoordinator = remember { com.mayraa.ui.components.AppFocusCoordinator() }
                        val density = androidx.compose.ui.platform.LocalDensity.current
                        val imeInsets = androidx.compose.foundation.layout.WindowInsets.ime

                        var previousModeForFocus by remember { mutableStateOf(currentViewMode) }

                        LaunchedEffect(currentViewMode) {
                            if (previousModeForFocus != currentViewMode) {
                                val isKeyboardOpen = imeInsets.getBottom(density) > 0
                                focusCoordinator.onScreenLeaving(previousModeForFocus, isKeyboardOpen)
                                focusCoordinator.onScreenEntering(currentViewMode, isKeyboardOpen)
                                previousModeForFocus = currentViewMode
                            }
                        }

                        CompositionLocalProvider(
                            com.mayraa.ui.components.LocalAppFocusCoordinator provides focusCoordinator
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                // Persistent Chat Screen (Never destroyed on toggle)
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            val isVisible = currentViewMode == AppViewMode.CHAT
                                            alpha = if (isVisible) 1f else 0f
                                            translationX = if (isVisible) 0f else -20000f
                                        }
                                        // its drawing, for its picture in the page overview (without the floating pills over it)
                                        .pageSnapshotSource(AppViewMode.CHAT, pageOverviewInUse)
                                        // hidden: out of TalkBack's and the keyboard's reach (draws the same)
                                        .hiddenWhileOffscreen(currentViewMode == AppViewMode.CHAT)
                                ) {
                                    ChatScreen(
                                        viewModel = chatViewModel,
                                        onNavigateToIde = {
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.IDE
                                        },
                                        onNavigateToTerminal = {
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.TERMINAL
                                        },
                                        onNavigateToBrowser = {
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.BROWSER
                                        },
                                        onNavigateToNotes = {
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.NOTES
                                        },
                                        onNavigateToFiles = {
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.FILES
                                        },
                                        onBottomAreaTopChanged = { chatBottomAreaTop.value = it }
                                    )
                                }

                                // Persistent IDE Screen (Retains open tabs, daemon connection & state)
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            val isVisible = currentViewMode == AppViewMode.IDE
                                            alpha = if (isVisible) 1f else 0f
                                            translationX = if (isVisible) 0f else 20000f
                                        }
                                        // its drawing, for its picture in the page overview (without the floating pills over it)
                                        .pageSnapshotSource(AppViewMode.IDE, pageOverviewInUse)
                                        // hidden: out of TalkBack's and the keyboard's reach (draws the same)
                                        .hiddenWhileOffscreen(currentViewMode == AppViewMode.IDE)
                                ) {
                                    IdeScreen(
                                        viewModel = chatViewModel,
                                        isVisible = currentViewMode == AppViewMode.IDE,
                                        onNavigateToChat = {
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.CHAT
                                        },
                                        onExecuteRunCommand = { cmd ->
                                            // Connect with terminal / chat execution
                                        },
                                        onNavigateToTerminal = {
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.TERMINAL
                                        },
                                        onNavigateToBrowser = {
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.BROWSER
                                        }
                                    )
                                }

                                // Persistent Terminal Screen (Retains terminal tmux sessions & state)
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            val isVisible = currentViewMode == AppViewMode.TERMINAL
                                            alpha = if (isVisible) 1f else 0f
                                            translationX = if (isVisible) 0f else 20000f
                                        }
                                        // its drawing, for its picture in the page overview (without the floating pills over it)
                                        .pageSnapshotSource(AppViewMode.TERMINAL, pageOverviewInUse)
                                        // hidden: out of TalkBack's and the keyboard's reach (draws the same)
                                        .hiddenWhileOffscreen(currentViewMode == AppViewMode.TERMINAL)
                                ) {
                                    if (currentViewMode == AppViewMode.TERMINAL || (hasEverOpenedTerminal && terminalSessions.isNotEmpty())) {
                                        com.mayraa.ui.components.LocalTerminalContent(
                                            onClose = {
                                                currentViewMode =
                                                    if (previousViewMode == AppViewMode.TERMINAL) AppViewMode.CHAT else previousViewMode
                                            },
                                            isVisible = currentViewMode == AppViewMode.TERMINAL,
                                            // the drawer's gear: Settings lives on the chat screen
                                            onOpenSettings = {
                                                previousViewMode = currentViewMode
                                                currentViewMode = AppViewMode.CHAT
                                                chatViewModel.requestSettingsSection("TERMINAL")
                                            }
                                        )
                                    }
                                }

                                // Persistent Web Preview Browser Screen (Retains open tabs, WebViews, state & navigation)
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            val isVisible = currentViewMode == AppViewMode.BROWSER
                                            alpha = if (isVisible) 1f else 0f
                                            translationX = if (isVisible) 0f else 20000f
                                        }
                                        // its drawing, for its picture in the page overview (without the floating pills over it)
                                        .pageSnapshotSource(AppViewMode.BROWSER, pageOverviewInUse)
                                        // hidden: out of TalkBack's and the keyboard's reach (draws the same)
                                        .hiddenWhileOffscreen(currentViewMode == AppViewMode.BROWSER)
                                ) {
                                    BrowserScreen(
                                        isVisible = currentViewMode == AppViewMode.BROWSER,
                                        onClose = {
                                            currentViewMode =
                                                if (previousViewMode == AppViewMode.BROWSER) AppViewMode.CHAT else previousViewMode
                                        }
                                    )
                                }

                                // Persistent Notes Screen (Notes & to-do lists; open note and scroll survive switching away)
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            val isVisible = currentViewMode == AppViewMode.NOTES
                                            alpha = if (isVisible) 1f else 0f
                                            translationX = if (isVisible) 0f else 20000f
                                        }
                                        // its drawing, for its picture in the page overview (without the floating pills over it)
                                        .pageSnapshotSource(AppViewMode.NOTES, pageOverviewInUse)
                                        // hidden: out of TalkBack's and the keyboard's reach (draws the same)
                                        .hiddenWhileOffscreen(currentViewMode == AppViewMode.NOTES)
                                ) {
                                    com.mayraa.ui.notes.NotesScreen(
                                        isVisible = currentViewMode == AppViewMode.NOTES,
                                        onClose = {
                                            currentViewMode =
                                                if (previousViewMode == AppViewMode.NOTES) AppViewMode.CHAT else previousViewMode
                                        }
                                    )
                                }

                                // Persistent Files Screen (file explorer: folder, history and clipboard survive switching away)
                                var hasEverOpenedFiles by remember { mutableStateOf(false) }
                                if (currentViewMode == AppViewMode.FILES) hasEverOpenedFiles = true
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            val isVisible = currentViewMode == AppViewMode.FILES
                                            alpha = if (isVisible) 1f else 0f
                                            translationX = if (isVisible) 0f else 20000f
                                        }
                                        // its drawing, for its picture in the page overview (without the floating pills over it)
                                        .pageSnapshotSource(AppViewMode.FILES, pageOverviewInUse)
                                        // hidden: out of TalkBack's and the keyboard's reach (draws the same)
                                        .hiddenWhileOffscreen(currentViewMode == AppViewMode.FILES)
                                ) {
                                    if (hasEverOpenedFiles) {
                                        com.mayraa.ui.files.FileExplorer(
                                            stateKey = "screen",
                                            // server / PC: a "This phone" tab too, to copy and move files between them
                                            allowPhoneTab = true,
                                            isVisible = currentViewMode == AppViewMode.FILES,
                                            onClose = {
                                                currentViewMode =
                                                    if (previousViewMode == AppViewMode.FILES) AppViewMode.CHAT else previousViewMode
                                            },
                                            onOpenedInIde = {
                                                previousViewMode = currentViewMode
                                                currentViewMode = AppViewMode.IDE
                                            },
                                            onOpenFolderInIde = { folder ->
                                                com.mayraa.data.files.IdeFileLauncher.openFolderAsProject(folder)
                                                chatViewModel.onProjectChanged(folder)
                                                previousViewMode = currentViewMode
                                                currentViewMode = AppViewMode.IDE
                                            },
                                            onProjectCreated = { proj ->
                                                com.mayraa.data.daemon.IdeDaemonManager.setActiveProject(proj)
                                                chatViewModel.onProjectChanged(proj.path)
                                                previousViewMode = currentViewMode
                                                currentViewMode = AppViewMode.IDE
                                            }
                                        )
                                    }
                                }

                                // Persistent Run Screen (a folder's commands and their live output; runs keep going on other screens)
                                var hasEverOpenedRun by remember { mutableStateOf(false) }
                                if (currentViewMode == AppViewMode.RUN) hasEverOpenedRun = true
                                LaunchedEffect(currentViewMode) {
                                    com.mayraa.data.run.RunPanel.setVisible(currentViewMode == AppViewMode.RUN)
                                }
                                // the chat header's Run icon, the IDE's "Open Run panel" and the bubble ask for it
                                LaunchedEffect(Unit) {
                                    com.mayraa.data.run.RunPanel.openRequests.collect {
                                        if (currentViewMode != AppViewMode.RUN) {
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.RUN
                                        }
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            val isVisible = currentViewMode == AppViewMode.RUN
                                            alpha = if (isVisible) 1f else 0f
                                            translationX = if (isVisible) 0f else 20000f
                                        }
                                        // its drawing, for its picture in the page overview (without the floating pills over it)
                                        .pageSnapshotSource(AppViewMode.RUN, pageOverviewInUse)
                                        // hidden: out of TalkBack's and the keyboard's reach (draws the same)
                                        .hiddenWhileOffscreen(currentViewMode == AppViewMode.RUN)
                                ) {
                                    if (hasEverOpenedRun) {
                                        com.mayraa.ui.run.RunScreen(
                                            isVisible = currentViewMode == AppViewMode.RUN,
                                            onClose = {
                                                currentViewMode =
                                                    if (previousViewMode == AppViewMode.RUN) AppViewMode.CHAT else previousViewMode
                                            },
                                            onSendToChat = {
                                                previousViewMode = currentViewMode
                                                currentViewMode = AppViewMode.CHAT
                                            }
                                        )
                                    }
                                }

                                // Network Interceptor page: composed once opened, then kept (the list, filters and scroll stay); the
                                // capture bubble and the capture notification open it
                                var hasEverOpenedNetwork by remember { mutableStateOf(false) }
                                // switched off: the page goes away (back to the chat if it was showing)
                                LaunchedEffect(networkActive) {
                                    if (!networkActive) {
                                        if (currentViewMode == AppViewMode.NETWORK) {
                                            currentViewMode = if (previousViewMode == AppViewMode.NETWORK) AppViewMode.CHAT else previousViewMode
                                        }
                                        hasEverOpenedNetwork = false
                                    }
                                }
                                if (currentViewMode == AppViewMode.NETWORK && networkActive) hasEverOpenedNetwork = true
                                val networkPageWanted by com.mayraa.ui.netcap.NetFloating.pageWanted.collectAsState()
                                LaunchedEffect(networkPageWanted) {
                                    if (networkPageWanted) {
                                        if (currentViewMode != AppViewMode.NETWORK && networkActive) {
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.NETWORK
                                        }
                                        com.mayraa.ui.netcap.NetFloating.pageShown()
                                    }
                                }
                                val networkScope = rememberCoroutineScope()
                                val openNetworkFileInIde: (String) -> Unit = { path ->
                                    networkScope.launch {
                                        val f = java.io.File(path)
                                        val textual = f.extension.lowercase() in setOf("json", "txt", "html", "xml", "js", "css", "http", "md", "csv", "svg")
                                        when (val r = com.mayraa.data.files.IdeFileLauncher.openLocal(path, f.name, f.length(), textual)) {
                                            is com.mayraa.data.files.IdeFileLauncher.Outcome.Opened -> {
                                                previousViewMode = currentViewMode
                                                currentViewMode = AppViewMode.IDE
                                            }
                                            is com.mayraa.data.files.IdeFileLauncher.Outcome.Failed -> showToast(r.message)
                                            is com.mayraa.data.files.IdeFileLauncher.Outcome.NeedsConfirm -> showToast(com.mayraa.i18n.L.netcap.ui.notTextFile)
                                        }
                                    }
                                }
                                val askAiFromNetwork: (String) -> Unit = { text ->
                                    com.mayraa.data.run.RunPanel.chatHandoff.value = text
                                    previousViewMode = currentViewMode
                                    currentViewMode = AppViewMode.CHAT
                                }
                                // Settings lives on the chat screen: show the chat first (else it opens behind this page)
                                val openNetworkSettings: (Boolean) -> Unit = { cert ->
                                    if (cert) com.mayraa.ui.netcap.NetSettingsJump.toCert()
                                    previousViewMode = currentViewMode
                                    currentViewMode = AppViewMode.CHAT
                                    chatViewModel.requestSettingsSection("NETWORK_INTERCEPTOR")
                                }
                                // the separate Interceptor window asks for the IDE, the chat or Settings here
                                val handoff by com.mayraa.ui.netcap.NetHandoff.req.collectAsState()
                                LaunchedEffect(handoff) {
                                    when (val h = handoff ?: return@LaunchedEffect) {
                                        is com.mayraa.ui.netcap.NetHandoff.Req.Ide -> openNetworkFileInIde(h.path)
                                        is com.mayraa.ui.netcap.NetHandoff.Req.AskAi -> askAiFromNetwork(h.text)
                                        is com.mayraa.ui.netcap.NetHandoff.Req.Settings -> openNetworkSettings(h.cert)
                                    }
                                    com.mayraa.ui.netcap.NetHandoff.consume()
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            val isVisible = currentViewMode == AppViewMode.NETWORK
                                            alpha = if (isVisible) 1f else 0f
                                            translationX = if (isVisible) 0f else 20000f
                                        }
                                        .pageSnapshotSource(AppViewMode.NETWORK, pageOverviewInUse)
                                        .hiddenWhileOffscreen(currentViewMode == AppViewMode.NETWORK)
                                ) {
                                    if (hasEverOpenedNetwork) {
                                        com.mayraa.ui.netcap.NetworkScreen(
                                            isVisible = currentViewMode == AppViewMode.NETWORK,
                                            onClose = {
                                                currentViewMode =
                                                    if (previousViewMode == AppViewMode.NETWORK) AppViewMode.CHAT else previousViewMode
                                            },
                                            onOpenInIde = openNetworkFileInIde,
                                            onAskAi = askAiFromNetwork,
                                            onOpenSettings = openNetworkSettings,
                                            onMinimize = { explicit ->
                                                com.mayraa.ui.netcap.NetFloating.minimize(this@MainActivity, com.mayraa.ui.netcap.NetHostKind.MAIN, explicit)
                                            }
                                        )
                                    }
                                }

                                // Private Space (passwords, keys, private notes): composed only while it is the page shown, so nothing of
                                // it exists off screen, and never pictured for the page overview (PageSnapshots skips it)
                                if (currentViewMode == AppViewMode.PRIVATE_SPACE) {
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        com.mayraa.ui.privatespace.PrivateSpaceScreen(
                                            onClose = {
                                                currentViewMode =
                                                    if (previousViewMode == AppViewMode.PRIVATE_SPACE) AppViewMode.CHAT else previousViewMode
                                            }
                                        )
                                    }
                                }

                                // Floating App Switcher Across Whole App (always on; renders on top of Chat, IDE, Terminal, Browser)
                                // Its Terminal needs a shell: SSH, server mode, or the local Linux tools (turned on here when
                                // installed but off); without any, it offers to install the Linux tools instead.
                                val switcherUseSsh by chatViewModel.useSshTerminal.collectAsState(initial = false)
                                val switcherToolsInstalled by chatViewModel.isLocalToolsInstalled.collectAsState(initial = false)
                                val switcherToolsEnabled by chatViewModel.isLocalToolsEnabled.collectAsState(initial = false)
                                var showSwitcherToolsInstall by remember { mutableStateOf(false) }
                                val openTerminalFromSwitcher: () -> Unit = {
                                    val ready = switcherUseSsh ||
                                        com.mayraa.data.preferences.AuthPreferences.currentRemoteMode ||
                                        (switcherToolsInstalled && switcherToolsEnabled)
                                    when {
                                        ready -> {
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.TERMINAL
                                        }
                                        switcherToolsInstalled -> {
                                            chatViewModel.setLocalToolsEnabled(true)
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.TERMINAL
                                        }
                                        else -> showSwitcherToolsInstall = true
                                    }
                                }
                                // Double-tap "back" target: the screen shown just before the current one, however we
                                // got here (switcher, close buttons, other in-app navigation). Tracked separately from
                                // previousViewMode because the close handlers don't update that.
                                var switcherBackTarget by remember { mutableStateOf<AppViewMode?>(null) }
                                var switcherLastSeenMode by remember { mutableStateOf(currentViewMode) }
                                LaunchedEffect(currentViewMode) {
                                    if (currentViewMode != switcherLastSeenMode) {
                                        switcherBackTarget = switcherLastSeenMode
                                        switcherLastSeenMode = currentViewMode
                                    }
                                }
                                // Double-tap on a pill: back to the page shown before (closing the overview if a tap opened it)
                                val switcherNavigateBack: () -> Unit = {
                                    val target = switcherBackTarget
                                    when {
                                        target == null || target == currentViewMode -> Unit
                                        target == AppViewMode.TERMINAL -> openTerminalFromSwitcher()
                                        else -> {
                                            previousViewMode = currentViewMode
                                            currentViewMode = target
                                        }
                                    }
                                    // after the page change, so the overview on screen isn't pictured as the page that was left
                                    showPageOverview = false
                                }
                                // A pill tap (overview mode): open the overview, picturing the shown page first; again closes it
                                val togglePageOverview: () -> Unit = {
                                    if (showPageOverview) {
                                        showPageOverview = false
                                    } else {
                                        com.mayraa.ui.components.PageSnapshots.capture(this@MainActivity, currentViewMode)
                                        showPageOverview = true
                                    }
                                }
                                // A two-finger tap anywhere (see dispatchTouchEvent): same as a tap on the pill
                                val currentTogglePageOverview by rememberUpdatedState(togglePageOverview)
                                LaunchedEffect(Unit) { twoFingerTaps.collect { currentTogglePageOverview() } }
                                val openPageFromOverview: (String) -> Unit = { id ->
                                    val mode = when (id) {
                                        "chat" -> AppViewMode.CHAT
                                        "ide" -> AppViewMode.IDE
                                        "browser" -> AppViewMode.BROWSER
                                        "notes" -> AppViewMode.NOTES
                                        "files" -> AppViewMode.FILES
                                        "run" -> AppViewMode.RUN
                                        "private" -> AppViewMode.PRIVATE_SPACE
                                        "network" -> AppViewMode.NETWORK
                                        else -> null
                                    }
                                    when {
                                        id == "terminal" -> openTerminalFromSwitcher()
                                        mode != null && mode != currentViewMode -> {
                                            previousViewMode = currentViewMode
                                            currentViewMode = mode
                                        }
                                    }
                                    showPageOverview = false // after the page change (see switcherNavigateBack)
                                }
                                val pageOverviewScope = rememberCoroutineScope()
                                com.mayraa.ui.components.PageOverview(
                                    visible = showPageOverview,
                                    currentViewMode = currentViewMode,
                                    items = floatingSwitcherItems,
                                    layout = pageOverviewLayout,
                                    chatWorking = chatViewModel.isStreaming,
                                    chatConversation = chatViewModel.currentConversation,
                                    onOpenPage = openPageFromOverview,
                                    onLayoutChange = { layout ->
                                        pageOverviewScope.launch { switcherPrefs.savePageOverviewLayout(layout) }
                                    },
                                    // a tile held and dragged to a new place: the switcher's order (its panel and Settings follow)
                                    onReorder = { order -> chatViewModel.setFloatingSwitcherItems(order) },
                                    onDismiss = { showPageOverview = false },
                                    keepScroll = pageOverviewKeepScroll
                                )
                                com.mayraa.ui.components.FloatingSwitcherWidget(
                                    currentViewMode = currentViewMode,
                                    orientation = floatingSwitcherOrientation,
                                    items = floatingSwitcherItems,
                                    autoCollapseTimeoutSec = floatingSwitcherAutoCollapseSec,
                                    savedPosXRatio = floatingSwitcherPosX,
                                    savedPosYRatio = floatingSwitcherPosY,
                                    handleIcon = floatingSwitcherHandleIcon,
                                    scale = floatingSwitcherScale,
                                    tapOpensOverview = switcherTapOpensOverview,
                                    onOpenOverview = togglePageOverview,
                                    // the chat stays composed (moved off-screen) under other screens: use it only when shown
                                    bottomAreaTopPx = {
                                        if (currentViewMode == AppViewMode.CHAT && switcherKeepAboveInput) chatBottomAreaTop.value else null
                                    },
                                    onNavigateToChat = {
                                        previousViewMode = currentViewMode
                                        currentViewMode = AppViewMode.CHAT
                                    },
                                    onNavigateToIde = {
                                        previousViewMode = currentViewMode
                                        currentViewMode = AppViewMode.IDE
                                    },
                                    onNavigateToBrowser = {
                                        previousViewMode = currentViewMode
                                        currentViewMode = AppViewMode.BROWSER
                                    },
                                    onNavigateToTerminal = openTerminalFromSwitcher,
                                    onNavigateToNotes = {
                                        previousViewMode = currentViewMode
                                        currentViewMode = AppViewMode.NOTES
                                    },
                                    onNavigateToFiles = {
                                        previousViewMode = currentViewMode
                                        currentViewMode = AppViewMode.FILES
                                    },
                                    onNavigateToRun = {
                                        previousViewMode = currentViewMode
                                        currentViewMode = AppViewMode.RUN
                                    },
                                    onNavigateToPrivateSpace = {
                                        previousViewMode = currentViewMode
                                        currentViewMode = AppViewMode.PRIVATE_SPACE
                                    },
                                    onNavigateToNetwork = {
                                        previousViewMode = currentViewMode
                                        currentViewMode = AppViewMode.NETWORK
                                    },
                                    onNavigateBack = switcherNavigateBack,
                                    onPositionSaved = { x, y ->
                                        chatViewModel.saveFloatingSwitcherPosition(x, y)
                                    },
                                    onOrientationChange = { chatViewModel.setFloatingSwitcherOrientation(it) }
                                )
                                // The overview pill: a second pill that only opens the page overview (Settings → Appearance)
                                if (overviewPillEnabled) {
                                    val overviewPillScope = rememberCoroutineScope()
                                    com.mayraa.ui.components.FloatingSwitcherWidget(
                                        currentViewMode = currentViewMode,
                                        orientation = floatingSwitcherOrientation,
                                        items = floatingSwitcherItems,
                                        autoCollapseTimeoutSec = 0,
                                        savedPosXRatio = overviewPillPosX,
                                        savedPosYRatio = overviewPillPosY,
                                        handleIconOverride = com.mayraa.ui.components.PageOverviewPillIcon,
                                        scale = overviewPillScale,
                                        tapOpensOverview = true,
                                        onOpenOverview = togglePageOverview,
                                        bottomAreaTopPx = {
                                            if (currentViewMode == AppViewMode.CHAT && switcherKeepAboveInput) chatBottomAreaTop.value else null
                                        },
                                        // it never opens the icon panel
                                        onNavigateToChat = {},
                                        onNavigateToIde = {},
                                        onNavigateToBrowser = {},
                                        onNavigateToTerminal = {},
                                        onNavigateBack = switcherNavigateBack,
                                        onPositionSaved = { x, y ->
                                            overviewPillScope.launch { switcherPrefs.saveOverviewPillPosition(x, y) }
                                        }
                                    )
                                }
                                if (showSwitcherToolsInstall) {
                                    com.mayraa.ui.settings.LocalToolsInstallDialog(
                                        authPreferences = chatViewModel.authPreferences,
                                        onOpenTerminal = {
                                            showSwitcherToolsInstall = false
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.TERMINAL
                                        },
                                        onDismiss = { showSwitcherToolsInstall = false }
                                    )
                                }

                                // Commands running: the screen stays on, and on other screens a bubble shows them (tap → Run)
                                com.mayraa.ui.run.RunBubbleHost(isRunScreen = currentViewMode == AppViewMode.RUN)

                                // the built-in video player, full screen (from chat videos, tapped paths and Files)
                                com.mayraa.ui.components.FullscreenVideoHost()

                                // Files shared or opened from other apps: ask what to do (open in the editor, save to a folder)
                                val incomingFiles by com.mayraa.data.files.IncomingShare.pending.collectAsState()
                                val shareScope = rememberCoroutineScope()
                                incomingFiles?.let { items ->
                                    com.mayraa.ui.files.IncomingShareDialog(
                                        items = items,
                                        onOpenInEditor = { item -> openIncomingInEditor(item) },
                                        onPreviewMarkdown = { item -> item.uri?.let { chatViewModel.loadMarkdownFromUri(context, it) } },
                                        onOpenSavedInIde = { path, name, size ->
                                            shareScope.launch {
                                                when (val r = com.mayraa.data.files.IdeFileLauncher.open(path, name, size)) {
                                                    is com.mayraa.data.files.IdeFileLauncher.Outcome.Opened -> {
                                                        previousViewMode = currentViewMode
                                                        currentViewMode = AppViewMode.IDE
                                                    }
                                                    is com.mayraa.data.files.IdeFileLauncher.Outcome.Failed ->
                                                        com.mayraa.ui.components.AppToastHelper.showToast(r.message, com.mayraa.ui.components.ChatToastType.ERROR)
                                                    is com.mayraa.data.files.IdeFileLauncher.Outcome.NeedsConfirm -> {
                                                        com.mayraa.data.files.ExplorerNav.open("screen", path.substringBeforeLast('/'))
                                                        previousViewMode = currentViewMode
                                                        currentViewMode = AppViewMode.FILES
                                                    }
                                                }
                                            }
                                        },
                                        onShowInFiles = { folder ->
                                            com.mayraa.data.files.ExplorerNav.open("screen", folder)
                                            previousViewMode = currentViewMode
                                            currentViewMode = AppViewMode.FILES
                                        },
                                        onDismiss = { com.mayraa.data.files.IncomingShare.clear() }
                                    )
                                }

                                // Floating Video Player Overlay for active background/in-app playback controls
                                com.mayraa.ui.components.FloatingVideoPlayerOverlay()

                                // Mayra: voice orb (only when Mayra is turned on in Settings)
                                com.mayraa.ui.jarvis.JarvisOverlay()

                                // questions only the user may answer (Mayra's looser approval modes, the AI reply language…)
                                com.mayraa.ui.components.UserConfirmHost()

                                // Real-time floating live diagnostics overlay (JVM Threads, OkHttp queues, connections, lag)
                                if (isFloatingDiagnosticsEnabled) {
                                    com.mayraa.ui.components.FloatingDiagnosticsOverlay(
                                        onDismiss = {
                                            chatViewModel.setFloatingDiagnosticsEnabled(false)
                                        }
                                    )
                                }

                                // Floating Network Inspector Bubble (In-app draggable bubble across all screens)
                                if (isNetworkInspectorEnabled && isFloatingNetworkInspectorEnabled) {
                                    com.mayraa.ui.components.FloatingNetworkInspectorBubble(
                                        onClick = { showNetworkInspectorDialog = true }
                                    )
                                }

                                // Gemmy's old spot: the floating voice mic button (drag it to either edge; tap to
                                // talk, long-press for Mayra settings). Once Mayra's voice is on, its own orb is
                                // the mic and this button steps aside. Pets still float over other apps.
                                com.mayraa.ui.components.FloatingVoiceMic()

                                // Global Network Inspector Dialog
                                if (showNetworkInspectorDialog) {
                                    com.mayraa.ui.components.NetworkInspectorDialog(
                                        onDismiss = { showNetworkInspectorDialog = false }
                                    )
                                }

                                // Centralized In-App Update Dialog
                                pendingUpdateInfo?.let { updateInfo ->
                                    com.mayraa.ui.updater.AppUpdateDialog(
                                        updateInfo = updateInfo,
                                        onDismiss = { pendingUpdateInfo = null }
                                    )
                                }

                                // Beta updates turned off by this stable version (once, after the app's update dialog)
                                if (showBetaOffNotice && appUpdateCheckDone && pendingUpdateInfo == null) {
                                    com.mayraa.ui.updater.BetaOffNoticeDialog(onDismiss = {
                                        com.mayraa.data.updater.BetaUpdates.offNoticeShown(this@MainActivity)
                                        showBetaOffNotice = false
                                    })
                                }

                                // The settings file was damaged and rebuilt (once, after the update notices)
                                if (settingsResetNotice && appUpdateCheckDone && pendingUpdateInfo == null && !showBetaOffNotice) {
                                    com.mayraa.ui.components.SettingsResetNoticeDialog(onDismiss = {
                                        chatViewModel.authPreferences.dismissSettingsResetNotice()
                                    })
                                }

                                // A newer version of the community language on screen (never together with the app's)
                                if (languageUpdateTurn && pendingUpdateInfo == null && !showBetaOffNotice && !settingsResetNotice) languageUpdateOffer?.let { offer ->
                                    com.mayraa.ui.updater.LanguageUpdateDialog(
                                        offer = offer,
                                        onNotNow = { com.mayraa.i18n.LanguageUpdateCheck.notNow(this@MainActivity) },
                                        onDone = { com.mayraa.i18n.LanguageUpdateCheck.clear() }
                                    )
                                }

                                // Themes with a wallpaper are new: told once, the last of the start-up notices, only when no other
                                // dialog is open (it waits a moment, then shows the wallpaper themes of the side on screen)
                                com.mayraa.ui.settings.WallpaperThemesIntro(
                                    free = appUpdateCheckDone && pendingUpdateInfo == null && !showBetaOffNotice && !settingsResetNotice &&
                                        languageUpdateOffer == null && !showNetworkInspectorDialog && !showSwitcherToolsInstall &&
                                        incomingFiles == null
                                )
                            }
                        }
                    }
                }
            }
            }
        }
        // Guards Android's copy/paste bar bug (crash in LocalFloatingToolbarPopup), see SafeActionModeLayout
        com.mayraa.ui.components.SafeActionModeLayout.wrapContent(this)
        // The window's first frame: the logo on the splash colour. Some devices show only the splash colour (or drop
        // the system splash early), which looked blank; this keeps the logo up until the app has had a moment to draw.
        showStartupSplash()
    }

    /**
     * Adds the splash (the same logo and wordmark as the system splash) on top of the app's first frame, then fades it
     * out and removes it. Called after setContent, so it belongs to the same window/first frame as the Compose UI.
     */
    private fun showStartupSplash() {
        val root = findViewById<android.view.ViewGroup>(android.R.id.content) ?: return
        if (startupSplashView != null) return
        val splash = layoutInflater.inflate(R.layout.startup_splash, root, false)
        root.addView(splash)
        startupSplashView = splash
        // a short hold: long enough to see the mark on a fast start, short enough not to get in the way
        splash.postDelayed({ hideStartupSplash() }, 800)
    }

    private fun hideStartupSplash() {
        val splash = startupSplashView ?: return
        startupSplashView = null
        if (isFinishing || isDestroyed) {
            (splash.parent as? android.view.ViewGroup)?.removeView(splash)
            return
        }
        splash.animate().alpha(0f).setDuration(280).withEndAction {
            (splash.parent as? android.view.ViewGroup)?.removeView(splash)
        }.start()
    }


    override fun onDestroy() {
        // the splash's delayed fade finds no view after this (and must not keep a finished screen's view around)
        (startupSplashView?.parent as? android.view.ViewGroup)?.removeView(startupSplashView)
        startupSplashView = null
        super.onDestroy()
    }

    // A view the app does not own (e.g. one the system puts in the window) can leave state that
    // cannot be read back on recreate; drop the old view state instead of crashing. Compose
    // rememberSaveable state is restored separately (SavedStateRegistry), so it is not lost.
    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        try {
            super.onRestoreInstanceState(savedInstanceState)
        } catch (e: RuntimeException) {
            android.util.Log.w("MainActivity", "Skipped restoring view state", e)
        }
    }

    override fun onResume() {
        super.onResume()
        instanceRef = java.lang.ref.WeakReference(this)
        // the app text size was changed in the floating chat's Settings: start again with it
        if (com.mayraa.theme.AppFontScale.read(this) != appFontScaleSaved) {
            recreate()
            return
        }
        if (com.mayraa.ui.components.PermissionUtils.hasNotificationPermission(this)) {
            com.mayraa.data.service.MayraService.start(this, fromForeground = true)
            com.mayraa.data.local.LocalServerManager.autoStartOnAppLaunch(this)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingFileIntent(intent)
        handleJarvisIntent(intent)
        handleVoiceCallIntent(intent)
        // the capture notification's tap: the Network page (also on a cold start, through the first page shown)
        if (com.mayraa.ui.netcap.NetFloating.handleIntent(intent)) chatViewModel.requestViewMode("NETWORK")
        com.mayraa.data.homescreen.HomeRouter.handle(this, chatViewModel, intent)
    }

    /**
     * One time after the update that made the separate terminal icon opt-in: if the icon is on (most users only got it by
     * confirming the old first-launch dialog, which had it preselected), switch it off and show that dialog again with
     * "hidden" preselected, so people who really use it can turn it back on with one tap.
     */
    private fun resetTerminalLauncherOnce() {
        val prefs = chatViewModel.authPreferences
        if (!prefs.takeTerminalLauncherResetSync()) return
        val launcher = com.mayraa.data.preferences.TerminalLauncherManager
        if (!launcher.isLauncherEnabled(this)) return
        launcher.applyLauncherSetting(this, enabled = false, style = launcher.getLauncherStyle(this))
        lifecycleScope.launch {
            prefs.setTerminalLauncherEnabled(false)
            prefs.setHasSeenTerminalLauncherOnboarding(false)
        }
    }

    /**
     * The Mayra Quick Settings tile opened the app: start listening once the window is in front. Only for an intent
     * the app signed: this screen is exported, and another app must not switch the microphone on.
     */
    private fun handleJarvisIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(com.mayraa.data.jarvis.JarvisTileService.EXTRA_TALK, false) != true) return
        intent.removeExtra(com.mayraa.data.jarvis.JarvisTileService.EXTRA_TALK)
        if (!com.mayraa.data.security.AppIntentKey.isTrusted(this, intent, com.mayraa.data.security.AppIntentKey.JARVIS_TALK)) return
        window.decorView.postDelayed({
            if (com.mayraa.data.jarvis.JarvisController.isAttached) com.mayraa.data.jarvis.JarvisController.startListening()
        }, 700)
    }

    /** The Voice call tile or shortcut opened the app: the chat screen starts the call once the server is up (signed only). */
    private fun handleVoiceCallIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(com.mayraa.data.voice.VoiceCallLauncher.EXTRA_START_CALL, false) != true) return
        intent.removeExtra(com.mayraa.data.voice.VoiceCallLauncher.EXTRA_START_CALL)
        if (!com.mayraa.data.security.AppIntentKey.isTrusted(this, intent, com.mayraa.data.security.AppIntentKey.VOICE_CALL)) return
        com.mayraa.data.voice.VoiceCallLauncher.requestStart()
    }

    /**
     * Files opened with or shared to Mayra. Shared conversations (.mayra) import directly; everything else (one file,
     * many files, or plain text / code) asks first: open in the code editor, preview, or save to a folder.
     */
    private fun handleIncomingFileIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        if (action != Intent.ACTION_VIEW && action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return
        val share = com.mayraa.data.files.IncomingShare
        // links (OAuth callbacks, web pages) are not files
        val fileUris = share.urisOf(intent).filter { it.scheme == "content" || it.scheme == "file" }
        // another app can't make Mayra open Mayra's own private files (logins, keys, settings) for it
        val uris = fileUris.filter { com.mayraa.data.files.IncomingUriGuard.allowed(this, intent, it) }
        if (uris.size < fileUris.size) com.mayraa.data.files.IncomingUriGuard.toastRefused(this)
        if (fileUris.isNotEmpty() && uris.isEmpty()) return
        if (uris.isEmpty()) {
            if (action == Intent.ACTION_SEND) {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                if (!text.isNullOrBlank()) share.offer(listOf(share.textItem(text, intent.getStringExtra(Intent.EXTRA_SUBJECT))))
            }
            return
        }
        val items = uris.map { share.describe(this, it, intent.type) }
        if (items.size == 1) {
            val item = items.first()
            val lower = item.name.lowercase()
            if (lower.endsWith(".mayra")) {
                chatViewModel.loadSharedConversationFromUri(this, item.uri!!, item.name)
                return
            }
            // a mini app package opened with / shared to "Mayra" instead of "Mini app installer": install it
            if (lower.endsWith(".agapp") || intent.type == com.mayraa.data.miniapps.MiniAppSigning.MIME) {
                val install = Intent(this, com.mayraa.ui.miniapps.MiniAppInstallActivity::class.java).setAction(Intent.ACTION_VIEW)
                    .setDataAndType(item.uri, com.mayraa.data.miniapps.MiniAppSigning.MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                // a private uri got here only from Mayra itself (checked above): the installer may open it too
                if (com.mayraa.data.files.IncomingUriGuard.isMayraPrivate(this, item.uri!!)) com.mayraa.data.files.IncomingUriGuard.signOwn(this, install)
                startActivity(install)
                return
            }
            // exported trajectories can arrive without the .mayra name: peek at the header
            val kind = item.kind
            if (kind == com.mayraa.data.files.FileKind.DATA || kind == com.mayraa.data.files.FileKind.TEXT ||
                kind == com.mayraa.data.files.FileKind.BINARY
            ) {
                val header = try {
                    contentResolver.openInputStream(item.uri!!)?.bufferedReader(Charsets.UTF_8)?.use {
                        val chars = CharArray(150)
                        val read = it.read(chars, 0, 150)
                        if (read > 0) String(chars, 0, read) else ""
                    } ?: ""
                } catch (_: Exception) {
                    ""
                }
                if (header.contains("\"mayra_trajectory\"")) {
                    chatViewModel.loadSharedConversationFromUri(this, item.uri!!, item.name)
                    return
                }
            }
        }
        share.offer(items)
    }

    /** "Open in code editor" from the share dialog. */
    private fun openIncomingInEditor(item: com.mayraa.data.files.IncomingItem) {
        val uri = item.uri
        when {
            item.text != null -> {
                com.mayraa.data.daemon.IdeDaemonManager.openOrSelectTab(
                    path = "shared-text:${System.currentTimeMillis()}/${item.name}",
                    name = item.name,
                    content = item.text,
                    isExternal = true
                )
                chatViewModel.requestViewMode("IDE")
            }
            // the IDE's image viewer reads a file path: keep a private copy for it
            item.kind == com.mayraa.data.files.FileKind.IMAGE && uri != null -> lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    val dir = java.io.File(cacheDir, "shared_open").apply { mkdirs() }
                    val dest = java.io.File(dir, item.name)
                    contentResolver.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        com.mayraa.data.daemon.IdeDaemonManager.openOrSelectTab(dest.absolutePath, item.name, "")
                        chatViewModel.requestViewMode("IDE")
                    }
                } catch (e: Exception) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        com.mayraa.ui.components.AppToastHelper.showToast(L.app.mainActivity.couldNotOpenName(item.name), com.mayraa.ui.components.ChatToastType.ERROR)
                    }
                }
            }
            uri != null -> chatViewModel.openFileInIdeDirectly(this, uri)
        }
    }
}
