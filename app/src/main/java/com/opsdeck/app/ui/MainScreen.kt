package com.opsdeck.app.ui

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.work.WorkManager
import com.opsdeck.app.model.LockScope
import com.opsdeck.app.MainActivity
import com.opsdeck.app.ui.components.AppSnackbarHost
import com.opsdeck.app.ui.components.ErrorBoundaryBanner
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.QuickFixState
import com.opsdeck.app.ui.components.TransferMessages
import com.opsdeck.app.ui.components.isOnline
import com.opsdeck.app.ui.components.rememberAppMessenger
import com.opsdeck.app.ui.components.rememberErrorBoundary
import com.opsdeck.app.ui.components.rememberPhoneStatus
import com.opsdeck.app.ui.components.splitBannerMessage
import com.opsdeck.app.ui.screens.SecurityLockScreen
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.work.FleetSyncWorker
import com.opsdeck.app.work.FleetWorkScheduler
import com.opsdeck.app.work.FleetWorkUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Five top-level destinations (Material guidance is 3–5); Settings lives behind the top-bar gear. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MainScreen(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    onThemeModeChange: (ThemeMode) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fleetViewModel: FleetViewModel = viewModel()
    val errorBoundary = rememberErrorBoundary()
    val securityPrefs = remember { com.opsdeck.app.model.AppContainer.get(context).securityPreferences }
    val snackbarHostState = remember { SnackbarHostState() }
    val messenger = rememberAppMessenger(snackbarHostState)
    val phoneStatus by rememberPhoneStatus()

    // Maintenance-first bootstrap: initialize SshEngine credentials and idle session timeout in memory
    // WITHOUT opening any SSH connections or scheduling background work unless the user explicitly enabled it.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            fleetViewModel.bootstrapSshSession(
                routingMode = securityPrefs.routingMode,
                idleTimeoutMinutes = securityPrefs.sshIdleTimeoutMinutes
            )
            if (securityPrefs.periodicSyncEnabled) {
                FleetWorkScheduler.schedulePeriodicFleetSync(
                    context = context,
                    intervalMinutes = securityPrefs.periodicSyncIntervalMinutes.toLong(),
                    requireUnmeteredWifi = securityPrefs.periodicSyncWifiOnly,
                    replaceIfExists = false
                )
                FleetWorkScheduler.scheduleAiAndSslWork(
                    context = context,
                    requireUnmeteredWifi = securityPrefs.periodicSyncWifiOnly,
                    replaceIfExists = false
                )
            } else {
                WorkManager.getInstance(context).cancelUniqueWork(FleetSyncWorker.UNIQUE_PERIODIC_WORK_NAME)
                WorkManager.getInstance(context).cancelUniqueWork(FleetWorkScheduler.UNIQUE_AI_SSL_WORK_NAME)
            }
            FleetWorkScheduler.scheduleAdBlockRefresh(context, securityPrefs.loadVpnSettings().usesAdBlockLists())
        }
    }

    val lock = rememberAppLockState(securityPrefs)
    val settings = remember { MainSettings(securityPrefs) }
    val showServerTools = settings.showServerTools
    val tabs = if (showServerTools) NavTab.WITH_SERVER_TOOLS else NavTab.VPN_ONLY
    // Where the app opens and Back ends. Not a tab behind the lock when the VPN is open to everybody
    val homeTab = if (showServerTools && !lock.coversOnlyServerTools) NavTab.DASHBOARD else NavTab.VPN
    val nav = rememberMainNavigation(homeTab)
    val currentTab = nav.visibleTab(tabs, homeTab)
    val sheets = rememberOpenSheets()

    // FleetViewModel owns every piece of fleet data and rebuilds it from the disk caches after process death;
    // this screen only renders it (rotation keeps the same ViewModel, so nothing reloads).
    val fleet by fleetViewModel.fleetState.collectAsStateWithLifecycle()
    val consoleState = rememberFleetConsoleStateHolder(securityPrefs)
    val overview = rememberFleetOverview(fleet, consoleState, isAlertsOpen = sheets.isOpen<Sheet.Alerts>())
    val quickFixState = remember { QuickFixState() }
    val isPhoneOnline by rememberUpdatedState(phoneStatus.isOnline)
    val actions = remember(messenger, nav, sheets) {
        MainActions(
            context, scope, securityPrefs, fleetViewModel, consoleState, messenger, errorBoundary, nav, sheets, settings,
            isPhoneOnline = { isPhoneOnline }
        )
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    // The messages name servers. Behind the lock they wait, also where the VPN page is open to everybody
    val needsUnlock = lock.needsUnlock
    SideEffect { messenger.setLocked(needsUnlock) }
    val damagedData by com.opsdeck.app.model.SavedJson.damaged.collectAsStateWithLifecycle()
    LaunchedEffect(damagedData) {
        if (damagedData.isNotEmpty()) {
            messenger.show(
                "Some saved data could not be read: ${damagedData.sorted().joinToString()}. The rest is in use, and the old text is kept on this phone.",
                FeedbackLevel.ERROR, waitsForUnlock = true
            )
        }
    }
    LaunchedEffect(fleetViewModel, lifecycleOwner, needsUnlock) {
        if (needsUnlock) {
            snackbarHostState.currentSnackbarData?.dismiss()
            return@LaunchedEffect
        }
        lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            fleetViewModel.events.collect { event ->
                when (event) {
                    is FleetEvent.Feedback -> messenger.show(event.message, event.level)
                    is FleetEvent.Failure -> {
                        actions.onFailure(event)
                        // The banner is part of the page, which an open sheet covers
                        if (messenger.isPageCovered) errorBoundary.currentError?.let { messenger.show(splitBannerMessage(it).first, FeedbackLevel.ERROR) }
                    }
                }
            }
        }
    }
    TransferMessages(messenger, isListOpen = sheets.isOpen<Sheet.Files>())
    val workFlow = remember(context) { FleetWorkScheduler.observeFleetWorkStatus(context) }
    val workUiState by workFlow.collectAsStateWithLifecycle(initialValue = FleetWorkUiState())

    // Observe AI Gateway & SSL background Worker completion so foreground UI updates automatically
    val aiSslWorkFlow = remember(context) { FleetWorkScheduler.observeAiSslWorkTimestamp(context) }
    val aiSslWorkTimestamp by aiSslWorkFlow.collectAsStateWithLifecycle(initialValue = 0L)
    LaunchedEffect(aiSslWorkTimestamp) {
        if (aiSslWorkTimestamp > 0L) {
            fleetViewModel.onBackgroundAiSslFinished()
        }
    }

    MainLockLifecycleEffect(
        context = context,
        scope = scope,
        securityPrefs = securityPrefs,
        phoneStatus = phoneStatus,
        liveRefreshSeconds = if (showServerTools) settings.liveRefreshSeconds else 0,
        isWorkRunning = workUiState.isRunning,
        lock = lock,
        onTriggerLiveFleetProbe = { actions.checkNodes(isAutomatic = true) }
    )

    // Behind the lock no sheet is on the screen, also where the VPN page is open to everybody
    val isSheetOpen = !needsUnlock && sheets.visible(fleet.nodes).isNotEmpty()

    val requestedPage by MainActivity.requestedPage.collectAsStateWithLifecycle()
    LaunchedEffect(requestedPage, needsUnlock) {
        if (requestedPage == null || needsUnlock) return@LaunchedEffect
        when {
            requestedPage == MainActivity.ServerPage.ALERTS -> sheets.open(Sheet.Alerts)
            showServerTools -> nav.show(NavTab.SERVICES)
            else -> messenger.show("Services are hidden. Turn on Show server tools in Settings to see them", FeedbackLevel.WARNING)
        }
        MainActivity.requestedPage.value = null
    }
    val isOpenToAll = lock.coversOnlyServerTools && requestedPage == null && !nav.isSettingsOpen && (currentTab == NavTab.VPN || currentTab == NavTab.ADBLOCK)
    val isLocked = needsUnlock && !isOpenToAll
    // Under the lock screen a page stays as it was left. One that is opened while locked is not drawn at all, and neither
    // is one that fades out on the way back to the VPN
    var staysUnderLock by remember { mutableStateOf(false) }
    val hidesLockedPages = needsUnlock && (isOpenToAll || !staysUnderLock)
    SideEffect { if (!needsUnlock) staysUnderLock = true else if (isOpenToAll) staysUnderLock = false }

    MainScreenSecurityWindowEffect(context = context, isLockEnabled = lock.isEnabled, isLocked = isLocked)

    // The arrow of the top bar does what the Back button does: a settings page returns to the list first
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val terminalFullScreenActive = nav.isTerminalFullScreen && currentTab == NavTab.TOOLS

    // Dismiss child modal sheets/dialogs first, then unmaximize terminal, then pop Settings or return to Dashboard
    BackHandler(enabled = nav.isSettingsOpen && !isSheetOpen && !isLocked) {
        nav.closeSettings()
        if (!showServerTools) nav.show(NavTab.VPN)
    }
    BackHandler(enabled = !nav.isSettingsOpen && !isSheetOpen && !terminalFullScreenActive && currentTab != homeTab && !isLocked) {
        nav.select(homeTab)
    }

    fun onUnlocked() {
        lock.onUnlocked()
        actions.askForPin(AppLockSetupFlow.afterUnlock(securityPrefs))
    }
    if (isLocked && !lock.wasUnlockedInThisProcess && lock.scope == LockScope.APP) {
        SecurityLockScreen(
            expectedPinLength = remember(lock.pinVersion) { securityPrefs.pinLength },
            onVerifyPin = { candidate -> securityPrefs.verifyPin(candidate) },
            onUnlockSuccess = ::onUnlocked
        )
        return
    }

    val onlineCount = remember(fleet.nodes) { fleet.nodes.count { it.isOnline } }
    val isRefreshingFleet by fleetViewModel.isRefreshingFleet.collectAsStateWithLifecycle()
    val imeVisible = WindowInsets.isImeVisible
    // Wide windows (landscape phones, tablets) get a side rail instead of the bottom bar; it stays put while typing
    // Settings are a tab of their own without the server tools, but an open page of them has only its way back
    val barTab = if (nav.isSettingsOpen) NavTab.SETTINGS else currentTab
    val barAllowed = !nav.isSettingsOpen || (!showServerTools && !nav.isSettingsPageOpen)
    val railVisible = useNavigationRail() && barAllowed
    val hasCriticalAlerts = !needsUnlock && overview.hasCritical

    Box(modifier = Modifier.fillMaxSize()) {
    CompositionLocalProvider(LocalAppMessenger provides messenger, com.opsdeck.app.ui.components.LocalAppLocked provides isLocked) {
        Scaffold(
            modifier = if (isLocked) Modifier.clearAndSetSemantics {} else Modifier,
            contentWindowInsets = if (terminalFullScreenActive) androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0) else androidx.compose.material3.ScaffoldDefaults.contentWindowInsets,
            topBar = {
                MainScreenTopBar(
                    context = context,
                    terminalFullScreenActive = terminalFullScreenActive,
                    showSettings = nav.isSettingsOpen,
                    showServerTools = showServerTools,
                    isLocked = needsUnlock,
                    isSettingsRoot = !showServerTools && !nav.isSettingsPageOpen,
                    currentTab = currentTab,
                    onlineCount = onlineCount,
                    totalNodes = fleet.nodes.size,
                    incidentCount = overview.incidents.size,
                    isRefreshing = isRefreshingFleet || workUiState.isRunning,
                    onCloseSettings = { backDispatcher?.onBackPressed() ?: nav.closeSettings() },
                    onRefresh = { actions.checkAll() },
                    onOpenAlerts = { sheets.open(Sheet.Alerts) },
                    onOpenSettings = { nav.openSettings() }
                )
            },
            bottomBar = {
                // Hidden while typing so the keyboard doesn't squeeze the terminal between two bars
                if (!railVisible && barAllowed && !imeVisible && !terminalFullScreenActive) {
                    AppBottomBar(currentTab = barTab, hasCriticalAlerts = hasCriticalAlerts, tabs = tabs, onTabSelected = { nav.select(it) })
                }
            },
            snackbarHost = { AppSnackbarHost(snackbarHostState) },
            containerColor = AppColors.background
        ) { paddingValues ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .consumeWindowInsets(paddingValues)
            ) {
                if (railVisible && !terminalFullScreenActive) {
                    AppNavigationRail(currentTab = barTab, hasCriticalAlerts = hasCriticalAlerts, tabs = tabs, onTabSelected = { nav.select(it) })
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        // Keeps focused inputs (terminal command line, SSH key fields) above the keyboard
                        .imePadding()
                ) {
                    if (showServerTools && !needsUnlock) ErrorBoundaryBanner(
                        controller = errorBoundary,
                        onRetry = actions.failedCheck?.let { check -> { actions.retry(check) } },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )

                    // Hoisted above the Settings branch so per-tab saved state isn't disposed when Settings opens
                    val tabStateHolder = rememberSaveableStateHolder()
                    Box(modifier = Modifier.weight(1f)) {
                        if (nav.isSettingsOpen) {
                            if (!hidesLockedPages) MainScreenSettings(
                                prefs = securityPrefs,
                                nav = nav,
                                sheets = sheets,
                                actions = actions,
                                settings = settings,
                                lock = lock,
                                viewModel = fleetViewModel,
                                themeMode = themeMode,
                                onThemeModeChange = onThemeModeChange,
                                workUiState = workUiState
                            )
                        } else {
                            MainScreenTabContent(
                                currentTab = currentTab,
                                hidesServerTabs = hidesLockedPages,
                                isLocked = needsUnlock,
                                tabStateHolder = tabStateHolder,
                                fleet = fleet,
                                overview = overview,
                                viewModel = fleetViewModel,
                                nav = nav,
                                sheets = sheets,
                                actions = actions,
                                settings = settings,
                                phoneStatus = phoneStatus,
                                isTerminalFullScreen = terminalFullScreenActive,
                                scope = scope
                            )
                        }
                    }
                }
            }

            MainSheets(
                sheets = sheets,
                fleet = fleet,
                overview = overview,
                viewModel = fleetViewModel,
                console = consoleState,
                actions = actions,
                lock = lock,
                prefs = securityPrefs,
                scope = scope,
                quickFixState = quickFixState
            )
        }
    }
    if (isLocked) {
        MainScreenLockDialogOverlay(
            onBackToVpn = if (lock.coversOnlyServerTools) ({
                MainActivity.requestedPage.value = null
                nav.show(NavTab.VPN)
            }) else null,
            expectedPinLength = remember(lock.pinVersion) { securityPrefs.pinLength },
            onVerifyPin = { candidate -> securityPrefs.verifyPin(candidate) },
            onUnlockSuccess = ::onUnlocked
        )
    }
    }
}
