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
import androidx.compose.material3.Text
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.opsdeck.app.ui.screens.ServerToolsSettings
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.LockScope
import com.opsdeck.app.model.AlertSeverity
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetHealthMonitor
import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.MainActivity
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.IncidentTriageEngine
import com.opsdeck.app.ui.components.AppSnackbarHost
import com.opsdeck.app.ui.components.ErrorBoundaryBanner
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.QuickFixState
import com.opsdeck.app.ui.components.isOnline
import com.opsdeck.app.ui.components.level
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.components.rememberAppMessenger
import com.opsdeck.app.ui.components.rememberErrorBoundary
import com.opsdeck.app.ui.components.rememberPhoneStatus
import com.opsdeck.app.ui.components.splitBannerMessage
import com.opsdeck.app.ui.screens.CONFIG_SECTION_ALL
import com.opsdeck.app.ui.screens.CONFIG_SECTION_BACKUP
import com.opsdeck.app.ui.screens.DashboardAction
import com.opsdeck.app.ui.screens.SecurityLockScreen
import com.opsdeck.app.ui.screens.ToolsSegment
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.work.FleetSyncWorker
import com.opsdeck.app.work.FleetWorkScheduler
import com.opsdeck.app.work.FleetWorkUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val PROCESS_TOKEN: String = java.util.UUID.randomUUID().toString()

/**
 * Saved state also survives the end of the process. An unlock must not: the relock comes after the first frame, and
 * the restored sheets would show over the lock screen until then.
 */
private val ThisProcessOnlySaver = Saver<MutableState<Boolean>, String>(
    save = { "$PROCESS_TOKEN ${it.value}" },
    restore = { saved -> saved.takeIf { it.startsWith(PROCESS_TOKEN) }?.let { mutableStateOf(it.endsWith("true")) } }
)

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

    var pinVersion by remember { mutableIntStateOf(0) }
    var isAppUnlocked by rememberSaveable(saver = ThisProcessOnlySaver) { mutableStateOf(false) }
    var isLockEnabled by remember { mutableStateOf(securityPrefs.isLockEnabled) }
    var hasUnlockedThisProcess by rememberSaveable(saver = ThisProcessOnlySaver) { mutableStateOf(!isLockEnabled) }
    var lastBackgroundElapsedMs by rememberSaveable { mutableLongStateOf(0L) }

    var showServerTools by remember { mutableStateOf(securityPrefs.showServerTools) }
    var keepServerChecks by remember { mutableStateOf(securityPrefs.keepServerChecks) }
    var lockScope by remember { mutableStateOf(securityPrefs.lockScope) }
    val tabs = if (showServerTools) NavTab.WITH_SERVER_TOOLS else NavTab.VPN_ONLY
    val isOnlyToolsLock = isLockEnabled && lockScope == LockScope.SERVER_TOOLS
    // Where the app opens and Back ends. Not a tab behind the lock when the VPN is open to everybody
    val homeTab = if (showServerTools && !isOnlyToolsLock) NavTab.DASHBOARD else NavTab.VPN
    var currentTabName by rememberSaveable { mutableStateOf(homeTab.name) }
    val currentTab = tabs.find { it.name == currentTabName && it != NavTab.SETTINGS } ?: homeTab
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var isSettingsPageOpen by remember { mutableStateOf(false) }
    var settingsSection by rememberSaveable { mutableStateOf(CONFIG_SECTION_ALL) }
    var isTerminalFullScreen by rememberSaveable { mutableStateOf(false) }
    var toolsSegmentName by rememberSaveable { mutableStateOf(ToolsSegment.MAINTENANCE.name) }
    var fleetRegionFilter by rememberSaveable { mutableStateOf<String?>(null) }

    var selectedNodeHost by rememberSaveable { mutableStateOf<String?>(null) }
    var sshTargetHost by rememberSaveable { mutableStateOf<String?>(null) }
    var showHealthAlertsSheet by rememberSaveable { mutableStateOf(false) }
    var showDiagnosticsSheet by rememberSaveable { mutableStateOf(false) }
    var diagnosticsTargetHost by rememberSaveable { mutableStateOf<String?>(null) }
    var showDnsSheet by rememberSaveable { mutableStateOf(false) }
    var showNocConsole by rememberSaveable { mutableStateOf(false) }
    var showSslSheet by rememberSaveable { mutableStateOf(false) }
    var vpnProxyFetchHost by rememberSaveable { mutableStateOf<String?>(null) }
    val isSyncingDns by fleetViewModel.isSyncingDns.collectAsStateWithLifecycle()
    var showChangePinDialog by rememberSaveable { mutableStateOf(false) }
    var pinSetupReason by rememberSaveable { mutableStateOf<PinSetupReason?>(null) }
    fun onServerToolsChanged() {
        fleetViewModel.applyServerToolsChange()
        if (showServerTools) AppLockSetupFlow.onServerToolsShown(securityPrefs)?.let { pinSetupReason = it }
    }
    /** The lock was turned on by somebody who is in the app, so it closes only when they leave it. */
    fun adoptLockSetting() {
        if (securityPrefs.isLockEnabled && !isLockEnabled) {
            isAppUnlocked = true
            hasUnlockedThisProcess = true
            lastBackgroundElapsedMs = 0L
        }
        isLockEnabled = securityPrefs.isLockEnabled
    }
    val isRefreshingFleet by fleetViewModel.isRefreshingFleet.collectAsStateWithLifecycle()
    val isRefreshingAi by fleetViewModel.isRefreshingAi.collectAsStateWithLifecycle()
    val isRefreshingSsl by fleetViewModel.isRefreshingSsl.collectAsStateWithLifecycle()
    var pendingNodeActionName by rememberSaveable { mutableStateOf<String?>(null) }
    var sftpNodeHost by rememberSaveable { mutableStateOf<String?>(null) }
    var systemLogsHost by rememberSaveable { mutableStateOf<String?>(null) }
    var rebootCandidateHost by rememberSaveable { mutableStateOf<String?>(null) }
    var liveRefreshSeconds by remember { mutableIntStateOf(securityPrefs.liveRefreshSeconds) }
    var routingMode by remember { mutableStateOf(securityPrefs.routingMode) }

    // FleetViewModel owns every piece of fleet data and rebuilds it from the disk caches after process death;
    // this screen only renders it (rotation keeps the same ViewModel, so nothing reloads).
    val fleetState by fleetViewModel.fleetState.collectAsStateWithLifecycle()
    val nodeList = fleetState.nodes
    val aiGatewayStatus = fleetState.aiGatewayStatus
    val sslCerts = fleetState.sslCerts
    val lastFleetRefreshMs = fleetState.lastFleetRefreshMs
    val savedNodesLoaded = fleetState.savedNodesLoaded
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    // The messages name servers. Behind the lock they wait, also where the VPN page is open to everybody
    val needsUnlock = isLockEnabled && !isAppUnlocked
    var failedCheck by remember { mutableStateOf<FleetCheck?>(null) }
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
                        failedCheck = event.check
                        errorBoundary.reportError(event.error)
                        // The banner is part of the page, which an open sheet covers
                        if (messenger.isPageCovered) errorBoundary.currentError?.let { messenger.show(splitBannerMessage(it).first, FeedbackLevel.ERROR) }
                    }
                }
            }
        }
    }
    val selectedNode = remember(selectedNodeHost, nodeList) { selectedNodeHost?.let { h -> nodeList.find { it.hostname.equals(h, ignoreCase = true) } } }
    val sshTargetNode = remember(sshTargetHost, nodeList) { sshTargetHost?.let { h -> nodeList.find { it.hostname.equals(h, ignoreCase = true) } } }
    val diagnosticsTargetNode = remember(diagnosticsTargetHost, nodeList) { diagnosticsTargetHost?.let { h -> nodeList.find { it.hostname.equals(h, ignoreCase = true) } } }
    val vpnProxyFetchNode = remember(vpnProxyFetchHost, nodeList) { vpnProxyFetchHost?.let { h -> nodeList.find { it.hostname.equals(h, ignoreCase = true) } } }
    val pendingNodeAction = pendingNodeActionName?.let { name -> DashboardAction.entries.find { it.name == name } }
    val sftpNode = remember(sftpNodeHost, nodeList) { sftpNodeHost?.let { h -> nodeList.find { it.hostname.equals(h, ignoreCase = true) } } }
    val systemLogsNode = remember(systemLogsHost, nodeList) { systemLogsHost?.let { h -> nodeList.find { it.hostname.equals(h, ignoreCase = true) } } }
    val rebootCandidate = remember(rebootCandidateHost, nodeList) { rebootCandidateHost?.let { h -> nodeList.find { it.hostname.equals(h, ignoreCase = true) } } }

    val historyRevision by FleetMetricsHistory.revision.collectAsStateWithLifecycle()
    var fleetSeries by remember {
        mutableStateOf(
            if (FleetMetricsHistory.isLoadedInMemory()) FleetMetricsHistory.fleetSeries(context, nodeList.size) else emptyList()
        )
    }
    var historySamples by remember {
        mutableStateOf(
            if (FleetMetricsHistory.isLoadedInMemory()) FleetMetricsHistory.allNodeSamples(context) else emptyMap()
        )
    }
    LaunchedEffect(historyRevision, nodeList.size) {
        val (series, samples) = withContext(Dispatchers.IO) {
            FleetMetricsHistory.fleetSeries(context, nodeList.size) to FleetMetricsHistory.allNodeSamples(context)
        }
        fleetSeries = series
        historySamples = samples
    }
    val nodeBeats = remember(historySamples) {
        historySamples.mapValues { (_, samples) -> samples.takeLast(24).map { it.level() } }
    }

    // Observe WorkManager Flow so foreground UI updates automatically when a background Worker finishes
    val workFlow = remember(context) { FleetWorkScheduler.observeFleetWorkStatus(context) }
    val workUiState by workFlow.collectAsStateWithLifecycle(initialValue = FleetWorkUiState())
    // Periodic runs go RUNNING -> ENQUEUED (never SUCCEEDED), so a finished run is also detected by that transition
    var wasFleetWorkRunning by remember { mutableStateOf(false) }
    LaunchedEffect(workUiState.state, workUiState.durationMs, workUiState.isRunning) {
        val periodicRunFinished = wasFleetWorkRunning && !workUiState.isRunning
        wasFleetWorkRunning = workUiState.isRunning
        if ((periodicRunFinished || workUiState.state == WorkInfo.State.SUCCEEDED) && !isRefreshingFleet) {
            fleetViewModel.onBackgroundFleetSyncFinished()
        }
    }

    // Observe AI Gateway & SSL background Worker completion so foreground UI updates automatically
    val aiSslWorkFlow = remember(context) { FleetWorkScheduler.observeAiSslWorkTimestamp(context) }
    val aiSslWorkTimestamp by aiSslWorkFlow.collectAsStateWithLifecycle(initialValue = 0L)
    LaunchedEffect(aiSslWorkTimestamp) {
        if (aiSslWorkTimestamp > 0L) {
            fleetViewModel.onBackgroundAiSslFinished()
        }
    }

    val consoleState = rememberFleetConsoleStateHolder(securityPrefs)
    val dismissedAlertIds = consoleState.dismissedAlertIds
    fun persistDismissedAlerts() = consoleState.persistDismissedAlerts()
    val quickFixState = remember { QuickFixState() }
    fun snoozeIncidentForFourHours(id: String) = consoleState.snoozeIncidentForFourHours(id)

    val allAlerts = remember(nodeList) { FleetHealthMonitor.generateAlerts(nodeList) }
    val snoozedUntil = consoleState.snoozedUntil
    val dismissedSnapshot = consoleState.dismissedSnapshot
    val activeAlerts = remember(allAlerts, dismissedSnapshot) {
        allAlerts.filter { it.id !in dismissedSnapshot }
    }
    // Scoped remember for Predictive Incident Triage Queue (Rule 7: no .toList()/.toMap() in remember keys)
    // Expired snoozes are dropped by the state holder's minute tick, which changes snoozedUntil and re-ranks here
    val incidents = remember(nodeList, activeAlerts, historySamples, sslCerts, snoozedUntil, showHealthAlertsSheet) {
        IncidentTriageEngine.rankForNodes(
            nodes = nodeList,
            alerts = activeAlerts,
            history = historySamples,
            certs = sslCerts,
            snoozedUntil = snoozedUntil,
            nowMs = System.currentTimeMillis()
        )
    }
    // One source for severity counts everywhere (bell, dashboard chips, NOC): the triage queue, which includes TLS
    val incidentCritical = remember(incidents) { incidents.count { it.severity.equals("CRITICAL", ignoreCase = true) } }
    val incidentWarning = remember(incidents) { incidents.count { it.severity.equals("WARNING", ignoreCase = true) } }
    LaunchedEffect(allAlerts, savedNodesLoaded) {
        if (savedNodesLoaded) {
            consoleState.pruneResolvedOrExpired(allAlerts)
        }
    }
    val healthScore = remember(nodeList, activeAlerts) {
        FleetHealthMonitor.calculateHealthScore(nodeList, activeAlerts)
    }

    // Elevate benchmark state to MainScreen so it persists across tab switches
    val isBenchmarking by fleetViewModel.isBenchmarking.collectAsStateWithLifecycle()
    val testingHostName by fleetViewModel.testingHostName.collectAsStateWithLifecycle()
    val benchmarkPhase by fleetViewModel.benchmarkPhase.collectAsStateWithLifecycle()
    val liveAppToServerMbps by fleetViewModel.liveAppToServerMbps.collectAsStateWithLifecycle()
    val benchmarkVersion = fleetState.benchmarkVersion
    val liveSpeedResults = fleetState.liveSpeedResults
    val livePingMap = fleetState.livePingMap

    /** Without internet every check fails, and each node would be shown and saved as offline. The old values stay instead. */
    fun isPhoneOffline(): Boolean {
        if (phoneStatus.isOnline) return false
        // These two cover the messages of the screen
        val shown = if (showSslSheet || showNocConsole) null else messenger
        shown.notify(context, "No internet. Showing the last values", FeedbackLevel.WARNING)
        return true
    }

    // Busy flags are set before launch: set inside the coroutine, two taps in one frame both passed the guard
    fun triggerLiveFleetProbe(isAutomatic: Boolean = false) {
        if (isPhoneOffline()) return fleetViewModel.skipRefresh()
        errorBoundary.clear()
        // Without any SSH credential every node reads "offline": say why instead of only raising alerts
        val hasSshCredentials = securityPrefs.sshPrivateKey.isNotBlank() || securityPrefs.sshPassword.isNotEmpty() ||
            securityPrefs.loadHostSshOverrides().values.any { it.hasCustomAuth }
        if (!hasSshCredentials) {
            messenger.show("No SSH credentials yet: add a key or password in Settings > SSH sign-in to read node metrics", FeedbackLevel.WARNING)
        }
        fleetViewModel.refreshFleetLive(isAutomatic)
    }

    fun triggerDnsVerifyAndSync() = fleetViewModel.verifyAndSyncDns()

    fun triggerAiGatewayProbe() {
        if (!isPhoneOffline()) fleetViewModel.probeAiGateway()
    }

    fun triggerSslCertProbe() {
        if (!isPhoneOffline()) fleetViewModel.probeSslCertificates()
    }

    fun triggerAllChecks() {
        triggerLiveFleetProbe()
        // The check of the nodes has already said it
        if (!phoneStatus.isOnline) return
        triggerAiGatewayProbe()
        triggerSslCertProbe()
    }

    fun retry(check: FleetCheck) = when (check) {
        FleetCheck.NODES -> triggerLiveFleetProbe()
        FleetCheck.DNS -> triggerDnsVerifyAndSync()
        FleetCheck.AI_GATEWAY -> triggerAiGatewayProbe()
        FleetCheck.CERTIFICATES -> triggerSslCertProbe()
    }

    fun launchTerminalForNode(node: FleetNode) {
        if (!showServerTools) {
            messenger.show("Turn on Settings > Show server tools to open the terminal", FeedbackLevel.WARNING)
            return
        }
        selectedNodeHost = null
        sshTargetHost = node.hostname
        showSettings = false
        toolsSegmentName = ToolsSegment.TERMINAL.name
        currentTabName = NavTab.TOOLS.name
    }

    suspend fun handleAlertQuickFix(alert: FleetAlert): String {
        // Certificate incidents are keyed by domain host, which may not match a fleet node
        if (alert.quickFixAction == "Preview Renew") {
            showHealthAlertsSheet = false
            showSslSheet = true
            return "Opened TLS certificate inspector."
        }
        val target = fleetViewModel.currentNodes().find { it.hostname.equals(alert.hostname, ignoreCase = true) }
            ?: return "Node ${alert.hostname} not found."
        return IncidentQuickFixRunner.execute(
            alert = alert,
            target = target,
            context = context,
            currentNodes = { fleetViewModel.currentNodes() },
            onOpenNode = {
                showHealthAlertsSheet = false
                selectedNodeHost = it.hostname
            },
            onOpenSsl = {
                showHealthAlertsSheet = false
                showSslSheet = true
            },
            onUpdateNode = { fleetViewModel.updateNodeTelemetry(it) },
            onReplaceNodes = { fleetViewModel.replaceNodes(it) },
            onDismissAlert = { id ->
                snoozeIncidentForFourHours(id)
                // Under the id of the incident too, or the alerts do not say that one is snoozed
                snoozeIncidentForFourHours("${alert.hostname}|${alert.title.ifBlank { "Node Alert" }}")
            },
            onOpenTerminal = { node ->
                showHealthAlertsSheet = false
                launchTerminalForNode(node)
            }
        )
    }

    fun runBenchmark(targetBytes: Long, timeoutMs: Long, singleNode: FleetNode? = null) {
        errorBoundary.clear()
        fleetViewModel.runBenchmark(targetBytes, timeoutMs, singleNode)
    }

    fun runReboot(node: FleetNode) = fleetViewModel.rebootNode(node)

    MainLockLifecycleEffect(
        context = context,
        scope = scope,
        securityPrefs = securityPrefs,
        phoneStatus = phoneStatus,
        liveRefreshSeconds = if (showServerTools) liveRefreshSeconds else 0,
        isWorkRunning = workUiState.isRunning,
        isLockEnabled = isLockEnabled,
        isAppUnlocked = isAppUnlocked,
        lastBackgroundElapsedMs = lastBackgroundElapsedMs,
        onUpdateUnlocked = { isAppUnlocked = it },
        onUpdateLastBackgroundElapsedMs = { lastBackgroundElapsedMs = it },
        onTriggerLiveFleetProbe = { triggerLiveFleetProbe(isAutomatic = true) },
        settingsVersion = pinVersion
    )

    fun copyToClipboard(text: String, label: String = "Text") {
        com.opsdeck.app.ui.components.ShareUtils.copyToClipboard(context = context, text = text, label = label, showLegacyToast = true)
    }

    fun handleAddHost(newNode: FleetNode) = fleetViewModel.addOrUpdateCustomHost(newNode)

    fun handleRenameCustomHost(prior: FleetNode, newNode: FleetNode) {
        val savedHost = fleetViewModel.renameCustomHost(prior, newNode) ?: return
        consoleState.renameHost(prior.hostname, savedHost)
        if (selectedNodeHost.equals(prior.hostname, ignoreCase = true)) {
            selectedNodeHost = savedHost
        }
    }

    fun handleRemoveCustomHost(target: FleetNode) {
        fleetViewModel.removeCustomHost(target.hostname)
        if (selectedNodeHost.equals(target.hostname, ignoreCase = true)) {
            selectedNodeHost = null
        }
    }

    fun handleDashboardAction(action: DashboardAction) {
        dispatchDashboardAction(
            action = action,
            context = context,
            scope = scope,
            messenger = messenger,
            onPendingNodeAction = { pendingNodeActionName = it },
            onOpenNoc = { showNocConsole = true },
            onOpenDiagnostics = { showDiagnosticsSheet = true },
            onOpenSpeedTest = { toolsSegmentName = ToolsSegment.PERFORMANCE.name; currentTabName = NavTab.TOOLS.name }
        )
    }

    // Behind the lock no sheet or dialog is on the screen, also where the VPN page is open to everybody
    val anyModalOpen = !needsUnlock && (selectedNode != null ||
        showHealthAlertsSheet ||
        showDiagnosticsSheet ||
        showDnsSheet ||
        showNocConsole ||
        showSslSheet ||
        vpnProxyFetchNode != null ||
        showChangePinDialog ||
        pinSetupReason != null ||
        pendingNodeAction != null ||
        sftpNode != null ||
        systemLogsNode != null ||
        rebootCandidate != null)

    val requestedPage by MainActivity.requestedPage.collectAsStateWithLifecycle()
    LaunchedEffect(requestedPage, needsUnlock) {
        if (requestedPage == null || needsUnlock) return@LaunchedEffect
        when {
            requestedPage == MainActivity.ServerPage.ALERTS -> showHealthAlertsSheet = true
            showServerTools -> {
                showSettings = false
                currentTabName = NavTab.SERVICES.name
            }
            else -> messenger.show("Services are hidden. Turn on Show server tools in Settings to see them", FeedbackLevel.WARNING)
        }
        MainActivity.requestedPage.value = null
    }
    val isOpenToAll = isOnlyToolsLock && requestedPage == null && !showSettings && (currentTab == NavTab.VPN || currentTab == NavTab.ADBLOCK)
    val isLocked = needsUnlock && !isOpenToAll
    // Under the lock screen a page stays as it was left. One that is opened while locked is not drawn at all, and neither
    // is one that fades out on the way back to the VPN
    var staysUnderLock by remember { mutableStateOf(false) }
    val hidesLockedPages = needsUnlock && (isOpenToAll || !staysUnderLock)
    SideEffect { if (!needsUnlock) staysUnderLock = true else if (isOpenToAll) staysUnderLock = false }

    MainScreenSecurityWindowEffect(context = context, isLockEnabled = isLockEnabled, isLocked = isLocked)

    // The arrow of the top bar does what the Back button does: a settings page returns to the list first
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val terminalFullScreenActive = isTerminalFullScreen &&
        !showSettings &&
        currentTab == NavTab.TOOLS &&
        toolsSegmentName == ToolsSegment.TERMINAL.name

    // Dismiss child modal sheets/dialogs first, then unmaximize terminal, then pop Settings or return to Dashboard
    BackHandler(enabled = showSettings && !anyModalOpen && !isLocked) {
        showSettings = false
        if (!showServerTools) currentTabName = NavTab.VPN.name
    }
    BackHandler(enabled = !showSettings && !anyModalOpen && !terminalFullScreenActive && currentTab != homeTab && !isLocked) {
        sshTargetHost = null
        fleetRegionFilter = null
        currentTabName = homeTab.name
    }

    if (isLocked && !hasUnlockedThisProcess && lockScope == LockScope.APP) {
        SecurityLockScreen(
            expectedPinLength = remember(pinVersion) { securityPrefs.pinLength },
            onVerifyPin = { candidate -> securityPrefs.verifyPin(candidate) },
            onUnlockSuccess = {
                lastBackgroundElapsedMs = 0L
                hasUnlockedThisProcess = true
                isAppUnlocked = true
                pinSetupReason = AppLockSetupFlow.afterUnlock(securityPrefs)
            }
        )
        return
    }

    val onlineCount = remember(nodeList) { nodeList.count { it.isOnline } }
    val imeVisible = WindowInsets.isImeVisible
    // Wide windows (landscape phones, tablets) get a side rail instead of the bottom bar; it stays put while typing
    // Settings are a tab of their own without the server tools, but an open page of them has only its way back
    val barTab = if (showSettings) NavTab.SETTINGS else currentTab
    val barAllowed = !showSettings || (!showServerTools && !isSettingsPageOpen)
    val railVisible = useNavigationRail() && barAllowed
    fun selectTab(tab: NavTab) {
        if (tab != NavTab.TOOLS) sshTargetHost = null
        fleetRegionFilter = null
        if (tab == NavTab.SETTINGS) {
            settingsSection = CONFIG_SECTION_ALL
            showSettings = true
        } else {
            showSettings = false
            currentTabName = tab.name
        }
    }
    val hasCriticalAlerts = !needsUnlock && remember(activeAlerts, incidents) {
        activeAlerts.any { it.severity == AlertSeverity.CRITICAL } ||
            incidents.any { it.severity.equals("CRITICAL", ignoreCase = true) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    CompositionLocalProvider(LocalAppMessenger provides messenger, com.opsdeck.app.ui.components.LocalAppLocked provides isLocked) {
        Scaffold(
            modifier = if (isLocked) Modifier.clearAndSetSemantics {} else Modifier,
            contentWindowInsets = if (terminalFullScreenActive) androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0) else androidx.compose.material3.ScaffoldDefaults.contentWindowInsets,
            topBar = {
                MainScreenTopBar(
                    context = context,
                    terminalFullScreenActive = terminalFullScreenActive,
                    showSettings = showSettings,
                    showServerTools = showServerTools,
                    isLocked = needsUnlock,
                    isSettingsRoot = !showServerTools && !isSettingsPageOpen,
                    currentTab = currentTab,
                    onlineCount = onlineCount,
                    totalNodes = nodeList.size,
                    incidentCount = incidents.size,
                    isRefreshing = isRefreshingFleet || workUiState.isRunning,
                    onCloseSettings = { backDispatcher?.onBackPressed() ?: run { showSettings = false } },
                    onRefresh = { triggerAllChecks() },
                    onOpenAlerts = { showHealthAlertsSheet = true },
                    onOpenSettings = {
                        settingsSection = CONFIG_SECTION_ALL
                        showSettings = true
                    }
                )
            },
            bottomBar = {
                // Hidden while typing so the keyboard doesn't squeeze the terminal between two bars
                if (!railVisible && barAllowed && !imeVisible && !terminalFullScreenActive) {
                    AppBottomBar(currentTab = barTab, hasCriticalAlerts = hasCriticalAlerts, tabs = tabs, onTabSelected = ::selectTab)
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
                    AppNavigationRail(currentTab = barTab, hasCriticalAlerts = hasCriticalAlerts, tabs = tabs, onTabSelected = ::selectTab)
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
                        onRetry = failedCheck?.let { check -> { retry(check) } },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )

                    // Hoisted above the Settings branch so per-tab saved state isn't disposed when Settings opens
                    val tabStateHolder = rememberSaveableStateHolder()
                    Box(modifier = Modifier.weight(1f)) {
                        if (showSettings) {
                            if (!hidesLockedPages) MainScreenSettingsContent(
                                context = context,
                                scope = scope,
                                securityPrefs = securityPrefs,
                                isLockEnabled = isLockEnabled,
                                themeMode = themeMode,
                                liveRefreshSeconds = liveRefreshSeconds,
                                workUiState = workUiState,
                                onToggleLock = {
                                    // Never guard the lock with the default PIN: with a saved custom PIN it turns on now, else after a new PIN is saved
                                    pinSetupReason = AppLockSetupFlow.onToggleRequested(securityPrefs, it)
                                    adoptLockSetting()
                                },
                                onChangePinRequested = { showChangePinDialog = true },
                                onCopyText = { value, label -> copyToClipboard(value, label) },
                                onRoutingModeSync = { routingMode = it },
                                onBackupRestored = {
                                    pinVersion++
                                    adoptLockSetting()
                                    fleetViewModel.onConfigImported()
                                    lockScope = securityPrefs.lockScope
                                    keepServerChecks = securityPrefs.keepServerChecks
                                    if (showServerTools != securityPrefs.showServerTools) {
                                        showServerTools = securityPrefs.showServerTools
                                        onServerToolsChanged()
                                    }
                                    liveRefreshSeconds = securityPrefs.liveRefreshSeconds
                                    routingMode = com.opsdeck.app.model.AppContainer.get(context).sshSession.routingMode
                                },
                                onFleetInventoryReloaded = { reloaded -> fleetViewModel.replaceNodes(reloaded) },
                                onThemeModeChange = onThemeModeChange,
                                onLiveRefreshChange = {
                                    liveRefreshSeconds = it
                                    securityPrefs.liveRefreshSeconds = it
                                },
                                serverTools = ServerToolsSettings(
                                    isShown = showServerTools,
                                    onShow = { show ->
                                        securityPrefs.showServerTools = show
                                        showServerTools = show
                                        onServerToolsChanged()
                                    },
                                    keepChecks = keepServerChecks,
                                    onKeepChecks = {
                                        securityPrefs.keepServerChecks = it
                                        keepServerChecks = it
                                        fleetViewModel.applyServerToolsChange()
                                    },
                                    lockScope = lockScope,
                                    onLockScope = {
                                        securityPrefs.lockScope = it
                                        lockScope = it
                                    }
                                ),
                                onInnerPageChange = { isSettingsPageOpen = it },
                                initialSection = settingsSection
                            )
                        } else {
                            MainScreenTabContent(
                                currentTab = currentTab,
                                hidesServerTabs = hidesLockedPages,
                                tabStateHolder = tabStateHolder,
                                nodeList = nodeList,
                                vpnNodes = if (showServerTools && !needsUnlock) nodeList else emptyList(),
                                onOpenAdBlockTab = if (showServerTools) null else ({ currentTabName = NavTab.ADBLOCK.name }),
                                activeAlerts = activeAlerts,
                                aiGatewayStatus = aiGatewayStatus,
                                sslCerts = sslCerts,
                                fleetSeries = fleetSeries,
                                nodeBeats = nodeBeats,
                                phoneStatus = phoneStatus,
                                routingMode = routingMode,
                                isRefreshingFleet = isRefreshingFleet,
                                isRefreshingAi = isRefreshingAi,
                                lastFleetRefreshMs = lastFleetRefreshMs,
                                incidents = incidents,
                                fleetRegionFilter = fleetRegionFilter,
                                toolsSegmentName = toolsSegmentName,
                                terminalFullScreenActive = terminalFullScreenActive,
                                sshTargetNode = sshTargetNode,
                                isBenchmarking = isBenchmarking,
                                testingHostName = testingHostName,
                                benchmarkPhase = benchmarkPhase,
                                benchmarkVersion = benchmarkVersion,
                                liveAppToServerMbps = { liveAppToServerMbps },
                                liveSpeedResults = liveSpeedResults,
                                livePingMap = livePingMap,
                                onLivePingUpdated = { host, rtt -> fleetViewModel.recordLivePing(host, rtt) },
                                scope = scope,
                                onRefreshAll = { triggerAllChecks() },
                                onRefreshFleet = { triggerLiveFleetProbe() },
                                onRefreshAi = { triggerAiGatewayProbe() },
                                onOpenAlerts = { showHealthAlertsSheet = true },
                                onOpenNode = { selectedNodeHost = it.hostname },
                                onOpenNodesWithFilter = { region ->
                                    fleetRegionFilter = region
                                    currentTabName = NavTab.NODES.name
                                },
                                onSelectTab = { currentTabName = it.name },
                                onOpenConfigImport = {
                                    settingsSection = CONFIG_SECTION_BACKUP
                                    showSettings = true
                                },
                                onOpenSsl = { showSslSheet = true },
                                onOpenDns = { showDnsSheet = true },
                                onDashboardAction = { handleDashboardAction(it) },
                                onOpenTerminal = { node -> launchTerminalForNode(node) },
                                onCopyText = { value, label -> copyToClipboard(value, label) },
                                onAddHost = { handleAddHost(it) },
                                onRemoveCustomHost = { handleRemoveCustomHost(it) },
                                onRenameCustomHost = { prior, updated -> handleRenameCustomHost(prior, updated) },
                                onNodeUpdated = { updated -> fleetViewModel.updateNodeTelemetry(updated) },
                                onOpenVpnProxyFetch = { target -> vpnProxyFetchHost = target.hostname },
                                onToolsSegmentChange = {
                                    if (it != ToolsSegment.TERMINAL) isTerminalFullScreen = false
                                    toolsSegmentName = it.name
                                },
                                onOpenDiagnostics = { host ->
                                    diagnosticsTargetHost = host
                                    showDiagnosticsSheet = true
                                },
                                onRunBenchmark = { targetBytes, timeoutMs, targetNode -> runBenchmark(targetBytes, timeoutMs, targetNode) },
                                onCancelBenchmark = { fleetViewModel.cancelBenchmark() },
                                onToggleTerminalFullScreen = { isTerminalFullScreen = !isTerminalFullScreen },
                                onTerminalTargetConsumed = { sshTargetHost = null }
                            )
                        }
                    }
                }
            }

            MainModalSheetsHost(
                isLocked = needsUnlock,
                scope = scope,
                securityPrefs = securityPrefs,
                nodeList = nodeList,
                historySamples = historySamples,
                healthScore = healthScore,
                activeAlerts = activeAlerts,
                incidents = incidents,
                incidentCritical = incidentCritical,
                incidentWarning = incidentWarning,
                aiGatewayStatus = aiGatewayStatus,
                sslCerts = sslCerts,
                nodeBeats = nodeBeats,
                isRefreshingFleet = isRefreshingFleet,
                isRefreshingSsl = isRefreshingSsl,
                isSyncingDns = isSyncingDns,
                selectedNode = selectedNode,
                diagnosticsTargetNode = diagnosticsTargetNode,
                vpnProxyFetchNode = vpnProxyFetchNode,
                pendingNodeAction = pendingNodeAction,
                sftpNode = sftpNode,
                systemLogsNode = systemLogsNode,
                rebootCandidate = rebootCandidate,
                showHealthAlertsSheet = showHealthAlertsSheet,
                showDiagnosticsSheet = showDiagnosticsSheet,
                showSslSheet = showSslSheet,
                showDnsSheet = showDnsSheet,
                showNocConsole = showNocConsole,
                showChangePinDialog = showChangePinDialog,
                onDismissSelectedNode = { selectedNodeHost = null },
                onOpenSelectedNode = { selectedNodeHost = it.hostname },
                onUpdateNode = { updated -> fleetViewModel.updateNodeTelemetry(updated) },
                onLaunchTerminal = { target -> launchTerminalForNode(target) },
                onRemoveCustomHost = { target -> handleRemoveCustomHost(target) },
                onCopyText = { value, label -> copyToClipboard(value, label) },
                onDismissHealthAlerts = { showHealthAlertsSheet = false },
                onOpenHealthAlerts = { showHealthAlertsSheet = true },
                onSnoozeIncident = { snoozeIncidentForFourHours(it) },
                onMuteIncident = { consoleState.muteIncidentPermanently(it) },
                mutedIncidentCount = consoleState.mutedIncidentCount,
                snoozedIncidentCount = consoleState.snoozedIncidentCount,
                onUnmuteAllIncidents = { consoleState.unmuteAllPermanent() },
                onExecuteAlertQuickFix = { alert -> handleAlertQuickFix(alert) },
                quickFixState = quickFixState,
                onQuickFixResultWhenClosed = { fleetViewModel.reportQuickFixResult(it) },
                onDismissDiagnostics = {
                    showDiagnosticsSheet = false
                    diagnosticsTargetHost = null
                },
                onRefreshSsl = { triggerSslCertProbe() },
                onDismissSsl = { showSslSheet = false },
                onOpenSsl = { showSslSheet = true },
                onVerifyDns = { triggerDnsVerifyAndSync() },
                onDismissDns = { showDnsSheet = false },
                onOpenDns = { showDnsSheet = true },
                onDismissVpnProxyFetch = { vpnProxyFetchHost = null },
                onNavigateToVpn = {
                    vpnProxyFetchHost = null
                    showSettings = false
                    currentTabName = NavTab.VPN.name
                },
                onDismissPendingAction = { pendingNodeActionName = null },
                onOpenSftp = { sftpNodeHost = it.hostname },
                onDismissSftp = { sftpNodeHost = null },
                onOpenSystemLogs = { systemLogsHost = it.hostname },
                onDismissSystemLogs = { systemLogsHost = null },
                onSetRebootCandidate = { rebootCandidateHost = it.hostname },
                onConfirmReboot = { runReboot(it) },
                onDismissReboot = { rebootCandidateHost = null },
                onRefreshAll = { triggerAllChecks() },
                onDismissNoc = { showNocConsole = false },
                onDismissChangePin = { showChangePinDialog = false },
                onPinChanged = { pinVersion++ }
            )
        }
    }
    val setupReason = pinSetupReason
    if (setupReason != null && !needsUnlock) {
        AppLockPinSetupDialog(
            securityPrefs = securityPrefs,
            reason = setupReason,
            onDismiss = { pinSetupReason = null },
            onPinSet = {
                pinVersion++
                if (AppLockSetupFlow.onPinSet(securityPrefs, setupReason) && !isLockEnabled) {
                    isAppUnlocked = true
                    hasUnlockedThisProcess = true
                    lastBackgroundElapsedMs = 0L
                    isLockEnabled = true
                }
                pinSetupReason = null
            }
        )
    }
    if (isLocked) {
        MainScreenLockDialogOverlay(
            onBackToVpn = if (isOnlyToolsLock) ({
                showSettings = false
                MainActivity.requestedPage.value = null
                currentTabName = NavTab.VPN.name
            }) else null,
            expectedPinLength = remember(pinVersion) { securityPrefs.pinLength },
            onVerifyPin = { candidate -> securityPrefs.verifyPin(candidate) },
            onUnlockSuccess = {
                lastBackgroundElapsedMs = 0L
                hasUnlockedThisProcess = true
                isAppUnlocked = true
                pinSetupReason = AppLockSetupFlow.afterUnlock(securityPrefs)
            }
        )
    }
    }
}
