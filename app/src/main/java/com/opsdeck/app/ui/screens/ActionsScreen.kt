package com.opsdeck.app.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.PersistentTerminalSession
import com.opsdeck.app.model.SshQuickConnectParser
import com.opsdeck.app.domain.HostStartupCommandPolicy
import com.opsdeck.app.model.SshAdHocBookmarkStore
import com.opsdeck.app.model.SshQuickConnectTarget
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.StatusDot
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.terminal.FreeSshQuickConnectDialog
import com.opsdeck.app.ui.terminal.MuxShortcut
import com.opsdeck.app.ui.terminal.TerminalMuxBar
import com.opsdeck.app.ui.terminal.TerminalAccessoryAndCommandBar
import com.opsdeck.app.ui.terminal.isSecretPrompt
import com.opsdeck.app.ui.terminal.TerminalStartupCommandDialog
import com.opsdeck.app.ui.terminal.TerminalTabStrip
import com.opsdeck.app.ui.terminal.arrowsGoToShell
import com.opsdeck.app.ui.terminal.terminalArrowSequence
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.DarkAppPalette

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionsScreen(
    nodes: List<FleetNode>,
    modifier: Modifier = Modifier,
    initialTargetNode: FleetNode? = null,
    isFullScreen: Boolean = false,
    onToggleFullScreen: () -> Unit = {},
    onCopyText: (String) -> Unit = {},
    onTargetNodeConsumed: () -> Unit = {},
    actionsViewModel: ActionsViewModel = viewModel()
) {
    BackHandler(enabled = isFullScreen) {
        onToggleFullScreen()
    }
    val hostView = LocalView.current
    DisposableEffect(isFullScreen, hostView) {
        val window = generateSequence(hostView.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>()
            .firstOrNull()
            ?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, hostView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (isFullScreen) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (isFullScreen && window != null) {
                WindowCompat.getInsetsController(window, hostView).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
    val context = LocalContext.current
    val view = LocalView.current
    val terminalTabs = actionsViewModel.terminalTabs
    val activeTabId = actionsViewModel.activeTerminalTabId
    val termSession = terminalTabs.firstOrNull { it.sessionId == activeTabId } ?: terminalTabs.first()

    // Never crash on an empty fleet (e.g. after a Replace import): fall back to a blank target
    val fallbackNode = remember(nodes) { actionsViewModel.initialFallbackNode(nodes) }
    var selectedHostname by rememberSaveable(activeTabId) {
        mutableStateOf(
            initialTargetNode?.hostname
                ?: termSession.connectedHostname
                ?: actionsViewModel.restoredTab(activeTabId)?.host
                ?: (nodes.firstOrNull() ?: fallbackNode).hostname
        )
    }
    val recentAdHocNodes = termSession.recentAdHocNodes
    val activeTargetNode = termSession.activeTargetNode
    val adHocSnapshot = recentAdHocNodes.toList()
    val selectedNode = remember(activeTabId, nodes, adHocSnapshot, activeTargetNode, selectedHostname, initialTargetNode?.hostname) {
        nodes.find { it.hostname.equals(selectedHostname, ignoreCase = true) }
            ?: adHocSnapshot.find { it.hostname.equals(selectedHostname, ignoreCase = true) }
            ?: activeTargetNode?.takeIf { it.hostname.equals(selectedHostname, ignoreCase = true) }
            ?: initialTargetNode
            ?: nodes.firstOrNull()
            ?: fallbackNode
    }

    var showQuickConnectDialog by remember { mutableStateOf(false) }
    var pendingHostSwitch by remember { mutableStateOf<FleetNode?>(null) }
    var pendingTabClose by remember { mutableStateOf<PersistentTerminalSession?>(null) }
    var showMuxBar by rememberSaveable { mutableStateOf(true) }
    val isConnected = termSession.isConnected &&
        (termSession.connectedHostname == null || termSession.connectedHostname.equals(selectedNode.hostname, ignoreCase = true))
    val isConnecting = termSession.isConnecting &&
        (termSession.connectedHostname == null || termSession.connectedHostname.equals(selectedNode.hostname, ignoreCase = true))
    val isReconnecting = termSession.isReconnecting &&
        (termSession.connectedHostname == null || termSession.connectedHostname.equals(selectedNode.hostname, ignoreCase = true))
    val securityPrefs = remember(context) { com.opsdeck.app.model.AppContainer.get(context).securityPreferences }
    LaunchedEffect(activeTabId, securityPrefs) {
        val savedBookmarks = SshAdHocBookmarkStore.loadNodes(securityPrefs)
        if (savedBookmarks.isNotEmpty()) {
            termSession.hydrateAdHocBookmarks(savedBookmarks)
        }
    }
    var terminalFontSp by remember { mutableIntStateOf(securityPrefs.terminalFontSizeSp) }
    var commandInput by rememberSaveable(activeTabId) { mutableStateOf("") }
    // Non-null while a password is being typed. Never saved, and never added to the command history.
    var secretInput by remember(activeTabId) { mutableStateOf<String?>(null) }

    val commandHistory = termSession.commandHistory
    var historyIndex by remember(activeTabId) { mutableIntStateOf(commandHistory.size) }

    val gridPresets = remember { listOf("80×24" to (80 to 24), "100×30" to (100 to 30), "120×36" to (120 to 36)) }
    val selectedGridPreset = termSession.selectedGridPreset
    val terminalText = termSession.terminalText
    val asksForSecret = remember(terminalText, isConnected) { isConnected && isSecretPrompt(termSession.emulator.cursorLineText()) }
    LaunchedEffect(asksForSecret, activeTabId) { secretInput = if (asksForSecret) "" else null }
    val verticalScrollState = rememberScrollState()
    val horizontalScrollState = rememberScrollState()

    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val sshRevision by actionsViewModel.connectionStateRevision.collectAsStateWithLifecycle()
    val serverStatus = remember(selectedNode, sshRevision, isConnected, isReconnecting) {
        actionsViewModel.connectionStatus(selectedNode)
    }

    var pendingCmd by remember(activeTabId) { mutableStateOf<String?>(null) }
    var pendingStartupCmd by remember(activeTabId) { mutableStateOf<String?>(null) }
    var startupCommandsMap by remember(securityPrefs) {
        mutableStateOf(HostStartupCommandPolicy.decode(securityPrefs.hostStartupCommandsJson))
    }
    var showStartupCmdDialog by remember { mutableStateOf(false) }
    LaunchedEffect(activeTabId, selectedHostname) {
        pendingCmd = null
    }

    fun connectPtySession(target: FleetNode) {
        if (!selectedHostname.equals(target.hostname, ignoreCase = true)) {
            pendingCmd = null
        }
        pendingStartupCmd = HostStartupCommandPolicy.resolveForHost(target.hostname, startupCommandsMap)
        selectedHostname = target.hostname
        termSession.connect(target, context)
    }

    fun connectAdHocTarget(
        target: SshQuickConnectTarget,
        password: String? = null,
        pinBookmark: Boolean = true
    ) {
        val adHocNode = target.toAdHocNode()
        if (pinBookmark) {
            SshAdHocBookmarkStore.saveTarget(securityPrefs, target)
            terminalTabs.forEach { it.rememberAdHocTarget(adHocNode) }
        }
        // Typing "ssh user@host" without a password must not wipe a password entered earlier for that host
        if (!password.isNullOrEmpty()) actionsViewModel.setAdHocPassword(adHocNode.hostname, password)
        connectPtySession(adHocNode)
    }

    fun removeAdHocHost(adHoc: FleetNode) {
        val wasSelected = selectedHostname.equals(adHoc.hostname, ignoreCase = true)
        SshAdHocBookmarkStore.removeNode(securityPrefs, adHoc)
        terminalTabs.forEach { it.removeAdHocTarget(adHoc) }
        if (wasSelected) {
            selectedHostname = (nodes.firstOrNull() ?: fallbackNode).hostname
        }
    }

    fun clearAllAdHocHosts() {
        val wasAdHocSelected = selectedNode.provider == SshQuickConnectTarget.AD_HOC_PROVIDER
        SshAdHocBookmarkStore.clearAll(securityPrefs)
        terminalTabs.forEach { it.clearAdHocTargets() }
        if (wasAdHocSelected) {
            selectedHostname = (nodes.firstOrNull() ?: fallbackNode).hostname
        }
    }

    // Keep the cursor line in view. The text is the whole PTY grid (24+ rows), so scrolling to the bottom showed
    // empty rows while fresh output sat scrolled off above the viewport.
    // Must match the terminal Text's lineHeight ((font + 2).sp), or A+/A- scroll the cursor out of view
    val terminalLineHeightPx = with(LocalDensity.current) { (terminalFontSp + 2).sp.toPx() }
    val cursorRow = termSession.cursorRow
    LaunchedEffect(terminalText, cursorRow, terminalLineHeightPx) {
        val viewport = verticalScrollState.viewportSize
        val cursorBottomPx = ((cursorRow + 1) * terminalLineHeightPx).toInt()
        val target = (cursorBottomPx - viewport).coerceAtLeast(0)
        verticalScrollState.scrollTo(target) // ScrollState clamps to its max
    }

    LaunchedEffect(isConnected, pendingCmd, pendingStartupCmd) {
        if (isConnected && pendingCmd != null) {
            pendingCmd?.let { actionsViewModel.writeToShell(it, appendCarriageReturn = true, sessionId = termSession.sessionId) }
            pendingCmd = null
            pendingStartupCmd = null
        } else if (isConnected && !pendingStartupCmd.isNullOrBlank()) {
            pendingStartupCmd?.let {
                actionsViewModel.writeToShell(it, appendCarriageReturn = true, sessionId = termSession.sessionId)
            }
            pendingStartupCmd = null
        }
    }

    var lastAutoConnectedHost by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(initialTargetNode?.hostname) {
        if (shouldAutoConnectTerminal(initialTargetNode?.hostname, lastAutoConnectedHost)) {
            lastAutoConnectedHost = initialTargetNode?.hostname
            onTargetNodeConsumed()
            val target = initialTargetNode ?: selectedNode
            selectedHostname = target.hostname
            val alreadyConnectedToTarget = termSession.isConnected &&
                termSession.connectedHostname.equals(target.hostname, ignoreCase = true)
            if (!alreadyConnectedToTarget) {
                connectPtySession(target)
            }
        } else if (initialTargetNode == null) {
            lastAutoConnectedHost = null
        }
    }

    // Tabs restored after Android killed the process: reconnect a saved fleet node the tab was using.
    // Ad-hoc hosts are only re-selected, because their password lived in memory and is gone.
    LaunchedEffect(activeTabId, nodes) {
        val saved = actionsViewModel.restoredTab(activeTabId) ?: return@LaunchedEffect
        if (initialTargetNode != null || termSession.isConnected || termSession.isConnecting) return@LaunchedEffect
        val fleetTarget = saved.host?.let { host -> nodes.find { it.hostname.equals(host, ignoreCase = true) } }
        if (saved.wantsConnection && fleetTarget != null) {
            connectPtySession(fleetTarget)
        } else if (saved.host == null || nodes.isNotEmpty()) {
            actionsViewModel.forgetRestoredTab(activeTabId)
        }
    }
    val tabLayout = actionsViewModel.currentTabLayout()
    LaunchedEffect(tabLayout) {
        tabLayout?.let { actionsViewModel.saveTabLayout(it) }
    }

    // NOTE: Do NOT close the PTY shell when ActionsScreen leaves composition (tab switch, Settings, rotation, split-screen).
    // PersistentTerminalSession keeps the interactive PTY shell alive until explicit Disconnect or server switch.

    fun executeCommand(cmd: String) {
        if (cmd.isBlank()) {
            // A bare Enter must reach the remote prompt ([Y/n], "Press ENTER to continue", ...)
            if (isConnected) actionsViewModel.writeToShell("", appendCarriageReturn = true, sessionId = termSession.sessionId)
            commandInput = ""
            return
        }
        val trimmed = cmd.trim()
        if (trimmed.equals("clear", ignoreCase = true)) {
            termSession.clearScreen()
            commandInput = ""
            return
        }

        if (commandHistory.size >= 100) commandHistory.removeAt(0)
        commandHistory.add(trimmed)
        historyIndex = commandHistory.size
        commandInput = ""

        // When disconnected, typing `ssh username@ip -p xxxx` connects directly to that host from this terminal.
        if (!isConnected && !isReconnecting && SshQuickConnectParser.isDirectSshCommand(trimmed)) {
            val parsed = SshQuickConnectParser.parse(trimmed)
            if (parsed != null) {
                connectAdHocTarget(parsed)
                return
            }
        }

        if ((isConnected || isReconnecting) && actionsViewModel.writeToShell(trimmed, appendCarriageReturn = true, sessionId = termSession.sessionId)) {
            return
        }

        // If disconnected when the user sends a command, queue the command and connect the interactive PTY session
        termSession.appendOutput("\n$ $trimmed\n")
        pendingCmd = trimmed
        if (!isConnecting && !isReconnecting) {
            connectPtySession(selectedNode)
        }
    }

    fun handleSpecialKey(key: String) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (arrowsGoToShell(isConnected, commandInput)) {
            terminalArrowSequence(key, termSession.emulator.applicationCursorKeys)?.let {
                actionsViewModel.writeToShell(it, appendCarriageReturn = false, sessionId = termSession.sessionId)
                return
            }
        }
        when (key) {
            "CTRL+C" -> {
                if (isConnected) actionsViewModel.writeToShell("\u0003", appendCarriageReturn = false, sessionId = termSession.sessionId)
            }
            "CTRL+B" -> {
                if (isConnected) actionsViewModel.writeToShell("\u0002", appendCarriageReturn = false, sessionId = termSession.sessionId)
            }
            "CTRL+D" -> {
                if (isConnected) actionsViewModel.writeToShell("\u0004", appendCarriageReturn = false, sessionId = termSession.sessionId)
            }
            "CTRL+Z" -> {
                if (isConnected) actionsViewModel.writeToShell("\u001A", appendCarriageReturn = false, sessionId = termSession.sessionId)
            }
            "ESC" -> {
                if (isConnected) actionsViewModel.writeToShell("\u001B", appendCarriageReturn = false, sessionId = termSession.sessionId)
                else commandInput += "^["
            }
            "TAB" -> {
                if (isConnected) {
                    if (commandInput.isNotEmpty()) {
                        actionsViewModel.writeToShell(commandInput + "\t", appendCarriageReturn = false, sessionId = termSession.sessionId)
                        commandInput = ""
                    } else {
                        actionsViewModel.writeToShell("\t", appendCarriageReturn = false, sessionId = termSession.sessionId)
                    }
                } else {
                    commandInput += "\t"
                }
            }
            "|", "/" -> secretInput?.let { secretInput = it + key } ?: run { commandInput += key }
            "↑" -> {
                if (commandHistory.isNotEmpty()) {
                    val clamped = historyIndex.coerceIn(0, commandHistory.size)
                    if (clamped > 0) {
                        historyIndex = clamped - 1
                        commandInput = commandHistory[historyIndex]
                    }
                }
            }
            "↓" -> {
                if (commandHistory.isNotEmpty()) {
                    val clamped = historyIndex.coerceIn(0, commandHistory.size)
                    if (clamped < commandHistory.size - 1) {
                        historyIndex = clamped + 1
                        commandInput = commandHistory[historyIndex]
                    } else {
                        historyIndex = commandHistory.size
                        commandInput = ""
                    }
                } else {
                    historyIndex = 0
                    commandInput = ""
                }
            }
        }
    }

    fun sendMuxShortcut(shortcut: MuxShortcut) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (shortcut.shellCommand != null) {
            executeCommand(shortcut.shellCommand)
        } else if (shortcut.rawSequence != null && isConnected) {
            actionsViewModel.writeToShell(shortcut.rawSequence, appendCarriageReturn = false, sessionId = termSession.sessionId)
        }
    }

    val quickCommands = remember {
        listOf(
            "tmux new -As main",
            "ls -la",
            "sudo -i",
            "pwd",
            "uptime",
            "sudo docker ps",
            "free -h",
            "sudo ufw status",
            "tailscale status",
            "df -h",
            "clear"
        )
    }

    val sshHeaderStatusText = when {
        isReconnecting -> termSession.statusText
        isConnected && (serverStatus?.reuseCount ?: 0) > 0 -> "SSH Reusing Session (${serverStatus?.reuseCount}×)"
        isConnected -> "SSH Connected"
        isConnecting -> "SSH Connecting…"
        else -> termSession.statusText.ifBlank { "SSH Disconnected" }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(if (isFullScreen) 0.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(if (isFullScreen) 4.dp else 10.dp)
    ) {
        AnimatedVisibility(
            visible = !isImeVisible && !isFullScreen,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            ActionsHostPickerBar(
                selectedNode = selectedNode,
                nodes = nodes,
                recentAdHocNodes = recentAdHocNodes,
                isConnected = isConnected,
                isConnecting = isConnecting,
                isReconnecting = isReconnecting,
                onOpenQuickConnect = { showQuickConnectDialog = true },
                onRemoveAdHoc = { adHoc -> removeAdHocHost(adHoc) },
                onPickAdHoc = { adHoc ->
                    if (isConnected || isReconnecting) pendingHostSwitch = adHoc else connectPtySession(adHoc)
                },
                onPickNode = { node ->
                    val isSameHost = selectedNode.hostname.equals(node.hostname, ignoreCase = true)
                    if (!isSameHost && (isConnected || isReconnecting)) {
                        // Switching host ends the live shell and clears its screen: ask first
                        pendingHostSwitch = node
                    } else {
                        selectedHostname = node.hostname
                        if (!isSameHost || (!isConnected && !isConnecting)) connectPtySession(node)
                    }
                },
                onConnect = { connectPtySession(selectedNode) },
                onDisconnect = { termSession.disconnect("user_disconnect_button") }
            )
        }

        if (!isFullScreen) {
            TerminalTabStrip(
                tabs = terminalTabs,
                activeTabId = activeTabId,
                onSelectTab = { tabId -> actionsViewModel.selectTab(tabId) },
                onAddTab = {
                    val created = actionsViewModel.openNewTab()
                    created.hydrateAdHocBookmarks(SshAdHocBookmarkStore.loadNodes(securityPrefs))
                },
                onCloseTab = { tabId ->
                    val tab = terminalTabs.firstOrNull { it.sessionId == tabId }
                    // Closing a live tab kills its shell and scrollback, so a connected tab asks first
                    if (tab != null && (tab.isConnected || tab.isConnecting || tab.isReconnecting)) {
                        pendingTabClose = tab
                    } else {
                        actionsViewModel.closeTab(tabId)
                    }
                }
            )
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = if (isFullScreen) RectangleShape else RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = AppColors.terminalBackground)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(if (isFullScreen) 4.dp else 12.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusDot(
                                level = when {
                                    isConnected -> StatusLevel.OK
                                    isReconnecting || isConnecting -> StatusLevel.WARNING
                                    else -> StatusLevel.UNKNOWN
                                },
                                pulse = isConnected || isReconnecting || isConnecting
                            )
                            Text(
                                text = "${selectedNode.sshUser}@${selectedNode.hostname}:${selectedNode.sshPort} · $sshHeaderStatusText",
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                color = if (isReconnecting) AppColors.warning else DarkAppPalette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isFullScreen) {
                                SuggestionChip(
                                    onClick = { showMuxBar = !showMuxBar },
                                    label = { Text("tmux", fontSize = 12.sp) },
                                    colors = SuggestionChipDefaults.suggestionChipColors(
                                        containerColor = if (showMuxBar) AppColors.primary.copy(alpha = 0.22f) else AppColors.terminalSurface,
                                        labelColor = if (showMuxBar) AppColors.primary else DarkAppPalette.textSecondary
                                    )
                                )
                            }
                            SuggestionChip(
                                onClick = onToggleFullScreen,
                                icon = {
                                    Icon(
                                        imageVector = if (isFullScreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                        contentDescription = if (isFullScreen) "Exit full screen terminal" else "Full screen terminal",
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text(if (isFullScreen) "Exit" else "Full screen", fontSize = 12.sp) },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = if (isFullScreen) AppColors.primary.copy(alpha = 0.22f) else AppColors.terminalSurface,
                                    labelColor = if (isFullScreen) AppColors.primary else DarkAppPalette.textSecondary,
                                    iconContentColor = if (isFullScreen) AppColors.primary else DarkAppPalette.textSecondary
                                )
                            )
                        }
                    }
                    if (!isFullScreen) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        SuggestionChip(
                            onClick = { showMuxBar = !showMuxBar },
                            label = { Text("tmux", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                            colors = SuggestionChipDefaults.suggestionChipColors(
                                containerColor = if (showMuxBar) AppColors.primary.copy(alpha = 0.22f) else AppColors.terminalSurface,
                                labelColor = if (showMuxBar) AppColors.primary else DarkAppPalette.textSecondary
                            )
                        )
                        val activeHostStartup = HostStartupCommandPolicy.resolveForHost(selectedNode.hostname, startupCommandsMap)
                        SuggestionChip(
                            onClick = { showStartupCmdDialog = true },
                            label = {
                                Text(
                                    if (activeHostStartup != null) "Startup: on" else "Startup",
                                    fontSize = 12.sp
                                )
                            },
                            colors = SuggestionChipDefaults.suggestionChipColors(
                                containerColor = if (activeHostStartup != null) AppColors.primary.copy(alpha = 0.18f) else AppColors.terminalSurface,
                                labelColor = if (activeHostStartup != null) AppColors.primary else DarkAppPalette.textSecondary
                            )
                        )
                        gridPresets.forEach { (label, dims) ->
                            SuggestionChip(
                                onClick = {
                                    termSession.resizeGrid(label, dims.first, dims.second)
                                },
                                label = { Text(label, fontSize = 12.sp) },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = if (selectedGridPreset == label) AppColors.primary.copy(alpha = 0.2f) else AppColors.terminalSurface,
                                    labelColor = if (selectedGridPreset == label) AppColors.primary else DarkAppPalette.textSecondary
                                )
                            )
                        }
                        SuggestionChip(
                            onClick = {
                                val next = (terminalFontSp - 1).coerceAtLeast(9)
                                terminalFontSp = next
                                securityPrefs.terminalFontSizeSp = next
                            },
                            label = { Text("A-", fontSize = 12.sp) },
                            colors = SuggestionChipDefaults.suggestionChipColors(
                                containerColor = AppColors.terminalSurface,
                                labelColor = DarkAppPalette.textSecondary
                            )
                        )
                        SuggestionChip(
                            onClick = {
                                val next = (terminalFontSp + 1).coerceAtMost(18)
                                terminalFontSp = next
                                securityPrefs.terminalFontSizeSp = next
                            },
                            label = { Text("A+", fontSize = 12.sp) },
                            colors = SuggestionChipDefaults.suggestionChipColors(
                                containerColor = AppColors.terminalSurface,
                                labelColor = DarkAppPalette.textSecondary
                            )
                        )
                        IconButton(
                            onClick = { onCopyText(selectedNode.formattedSshCommand) },
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy SSH command",
                                tint = DarkAppPalette.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    }

                    AnimatedVisibility(
                        visible = showMuxBar,
                        enter = expandVertically(),
                        exit = shrinkVertically()
                    ) {
                        TerminalMuxBar(onShortcutClick = ::sendMuxShortcut)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(AppColors.terminalSurface)
                        .verticalScroll(verticalScrollState)
                        .horizontalScroll(horizontalScrollState)
                ) {
                    Text(
                        text = terminalText,
                        color = AppColors.terminalText,
                        fontFamily = FontFamily.Monospace,
                        fontSize = terminalFontSp.sp,
                        lineHeight = (terminalFontSp + 2).sp,
                        softWrap = false
                    )
                }
            }
        }

        if (!isFullScreen) {
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(quickCommands, key = { it }) { cmd ->
                SuggestionChip(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        executeCommand(cmd)
                    },
                    label = { Text(cmd, fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                    colors = SuggestionChipDefaults.suggestionChipColors(
                        containerColor = AppColors.surface,
                        labelColor = if (cmd == "sudo -i") AppColors.danger else AppColors.primary
                    )
                )
            }
        }
        }

        TerminalAccessoryAndCommandBar(
            isImeVisible = isImeVisible,
            isConnected = isConnected,
            commandInput = commandInput,
            onCommandInputChange = { commandInput = it },
            onSpecialKey = { handleSpecialKey(it) },
            onExecuteCommand = { executeCommand(it) },
            secretInput = secretInput,
            onSecretInputChange = { secretInput = it },
            onToggleSecret = { secretInput = if (secretInput == null) "" else null },
            onSendSecret = {
                actionsViewModel.writeToShell(secretInput.orEmpty(), appendCarriageReturn = true, sessionId = termSession.sessionId)
                // Stay hidden while the prompt is still up: a wrong password asks again
                secretInput = if (asksForSecret) "" else null
            }
        )
    }

    if (showQuickConnectDialog) {
        FreeSshQuickConnectDialog(
            recentNodes = recentAdHocNodes.toList(),
            onDismiss = { showQuickConnectDialog = false },
            onConnect = { target, password, pinBookmark ->
                showQuickConnectDialog = false
                connectAdHocTarget(target, password, pinBookmark)
            },
            onRemoveRecent = { adHoc -> removeAdHocHost(adHoc) },
            onClearRecent = { clearAllAdHocHosts() }
        )
    }

    pendingHostSwitch?.let { target ->
        ConfirmActionDialog(
            title = "Switch to ${target.hostname}?",
            message = "This ends the session on ${selectedNode.hostname} in this tab and clears its screen. " +
                "Use + Tab to keep both open.",
            confirmLabel = "Switch",
            onConfirm = {
                if (nodes.any { it.hostname.equals(target.hostname, ignoreCase = true) }) selectedHostname = target.hostname
                connectPtySession(target)
            },
            onDismiss = { pendingHostSwitch = null }
        )
    }

    pendingTabClose?.let { tab ->
        val label = tab.connectedHostname ?: "this tab"
        ConfirmActionDialog(
            title = "Close terminal tab?",
            message = "The SSH session on $label ends and its output is lost.",
            confirmLabel = "Close tab",
            onConfirm = { actionsViewModel.closeTab(tab.sessionId) },
            onDismiss = { pendingTabClose = null }
        )
    }

    if (showStartupCmdDialog) {
        TerminalStartupCommandDialog(
            hostname = selectedNode.hostname,
            initialCommand = HostStartupCommandPolicy.resolveForHost(selectedNode.hostname, startupCommandsMap).orEmpty(),
            onDismiss = { showStartupCmdDialog = false },
            onSave = { cmdDraft ->
                val updated = HostStartupCommandPolicy.updateForHost(startupCommandsMap, selectedNode.hostname, cmdDraft)
                startupCommandsMap = updated
                securityPrefs.hostStartupCommandsJson = HostStartupCommandPolicy.encode(updated)
                showStartupCmdDialog = false
            }
        )
    }
}

/**
 * Pure helper for Invariant 1 verification: switching to the Terminal tab (initialTargetHostname == null)
 * must NOT auto-open an SSH session; only an explicit 1-tap node terminal request auto-connects once.
 */
internal fun shouldAutoConnectTerminal(initialTargetHostname: String?, lastAutoConnectedHost: String?): Boolean =
    !initialTargetHostname.isNullOrBlank() && !initialTargetHostname.equals(lastAutoConnectedHost, ignoreCase = true)
