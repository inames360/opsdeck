package com.opsdeck.app.ui.screens

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.terminal.HideSystemBarsEffect
import com.opsdeck.app.ui.terminal.OpenServerEffects
import com.opsdeck.app.ui.terminal.TerminalAccessoryAndCommandBar
import com.opsdeck.app.ui.terminal.TerminalCard
import com.opsdeck.app.ui.terminal.TerminalPage
import com.opsdeck.app.ui.terminal.TerminalQuestionDialogs
import com.opsdeck.app.ui.terminal.TerminalTabStrip
import com.opsdeck.app.ui.terminal.TypedInputEffects
import com.opsdeck.app.ui.terminal.rememberTerminalPage
import com.opsdeck.app.ui.theme.AppColors

private val QUICK_COMMANDS = listOf(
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

/**
 * The terminal page. Leaving it (tab switch, Settings, rotation, split-screen) does not close the shell: the session
 * keeps it alive until Disconnect or a switch to another server.
 */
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
    HideSystemBarsEffect(isFullScreen)
    val view = LocalView.current
    val page = rememberTerminalPage(actionsViewModel, nodes, initialTargetNode)
    TypedInputEffects(page)
    OpenServerEffects(page, actionsViewModel, initialTargetNode, onTargetNodeConsumed)
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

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
            HostPicker(page)
        }

        if (!isFullScreen) {
            TerminalTabStrip(
                tabs = actionsViewModel.terminalTabs,
                activeTabId = actionsViewModel.activeTerminalTabId,
                onSelectTab = { tabId -> actionsViewModel.selectTab(tabId) },
                onAddTab = { actionsViewModel.addBookmarksTo(actionsViewModel.openNewTab()) },
                onCloseTab = { tabId -> page.closeTab(tabId) }
            )
        }

        TerminalCard(
            page = page,
            model = actionsViewModel,
            isFullScreen = isFullScreen,
            onToggleFullScreen = onToggleFullScreen,
            onCopyText = onCopyText,
            onShortcut = { shortcut ->
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                page.shortcut(shortcut)
            },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )

        if (!isFullScreen) {
            QuickCommands(
                onRun = { command ->
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    page.execute(command)
                }
            )
        }

        TerminalAccessoryAndCommandBar(
            isImeVisible = isImeVisible,
            isConnected = page.isConnected,
            commandInput = page.input.command,
            onCommandInputChange = { page.input.command = it },
            onSpecialKey = { key ->
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                page.specialKey(key)
            },
            onExecuteCommand = { page.execute(it) },
            secretInput = page.input.secret,
            onSecretInputChange = { page.input.secret = it },
            onToggleSecret = { page.input.secret = if (page.input.secret == null) "" else null },
            onSendSecret = { page.sendSecret() }
        )
    }

    TerminalQuestionDialogs(page, onCloseTab = { tabId -> actionsViewModel.closeTab(tabId) })
}

@Composable
private fun HostPicker(page: TerminalPage) {
    ActionsHostPickerBar(
        selectedNode = page.selectedNode,
        nodes = page.nodes,
        recentAdHocNodes = page.session.recentAdHocNodes,
        isConnected = page.isConnected,
        isConnecting = page.isConnecting,
        isReconnecting = page.isReconnecting,
        onOpenQuickConnect = { page.questions.isQuickConnectOpen = true },
        onRemoveAdHoc = { adHoc -> page.askOrRemoveAdHoc(adHoc) },
        onPickAdHoc = { adHoc -> page.pickAdHoc(adHoc) },
        onPickNode = { node -> page.pickNode(node) },
        onConnect = { page.connectSelected() },
        onDisconnect = { page.session.disconnect("user_disconnect_button") }
    )
}

@Composable
private fun QuickCommands(onRun: (String) -> Unit) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(QUICK_COMMANDS, key = { it }) { command ->
            SuggestionChip(
                onClick = { onRun(command) },
                label = { Text(command, fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                colors = SuggestionChipDefaults.suggestionChipColors(
                    containerColor = AppColors.surface,
                    labelColor = if (command == "sudo -i") AppColors.danger else AppColors.primary
                )
            )
        }
    }
}

/**
 * Pure helper for Invariant 1 verification: switching to the Terminal tab (initialTargetHostname == null)
 * must NOT auto-open an SSH session; only an explicit 1-tap node terminal request auto-connects once.
 */
internal fun shouldAutoConnectTerminal(initialTargetHostname: String?, lastAutoConnectedHost: String?): Boolean =
    !initialTargetHostname.isNullOrBlank() && !initialTargetHostname.equals(lastAutoConnectedHost, ignoreCase = true)
