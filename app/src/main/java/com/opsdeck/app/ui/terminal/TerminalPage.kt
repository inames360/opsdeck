package com.opsdeck.app.ui.terminal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.opsdeck.app.domain.HostStartupCommandPolicy
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.PersistentTerminalSession
import com.opsdeck.app.model.SshQuickConnectParser
import com.opsdeck.app.model.SshQuickConnectTarget
import com.opsdeck.app.model.isSameSshTarget
import com.opsdeck.app.ui.screens.ActionsViewModel

private const val MAX_HISTORY = 100

/** What is being typed on one tab. */
@Stable
internal class TerminalInput(savedCommand: MutableState<String>, private val history: MutableList<String>) {
    var command by savedCommand
    /** Not null while a password is being typed. Never saved, and never added to the history. */
    var secret by mutableStateOf<String?>(null)
    private var historyIndex by mutableIntStateOf(history.size)

    fun addToHistory(line: String) {
        if (history.size >= MAX_HISTORY) history.removeAt(0)
        history.add(line)
        historyIndex = history.size
    }

    fun showOlder() {
        val index = historyIndex.coerceIn(0, history.size)
        if (index == 0) return
        historyIndex = index - 1
        command = history[historyIndex]
    }

    fun showNewer() {
        val index = historyIndex.coerceIn(0, history.size)
        val isNewest = index >= history.size - 1
        historyIndex = if (isNewest) history.size else index + 1
        command = if (isNewest) "" else history[historyIndex]
    }
}

/** A command that waits for the connection it asked for. */
@Stable
internal class WaitingCommand {
    var line by mutableStateOf<String?>(null)
        private set
    private var host = ""

    fun set(command: String, hostname: String) {
        line = command
        host = hostname
    }

    fun drop() {
        line = null
    }

    fun dropUnlessFor(hostname: String) {
        if (!host.equals(hostname, ignoreCase = true)) drop()
    }
}

/** Which question or dialog of the terminal page is open. */
@Stable
internal class TerminalQuestions {
    var isQuickConnectOpen by mutableStateOf(false)
    var isStartupCommandOpen by mutableStateOf(false)
    var hostSwitch by mutableStateOf<FleetNode?>(null)
    var adHocRemoval by mutableStateOf<FleetNode?>(null)
    var tabClose by mutableStateOf<PersistentTerminalSession?>(null)
}

/** The terminal page for one tab: which server is chosen, and what happens to a tap or a typed line. */
@Stable
internal class TerminalPage(
    private val model: ActionsViewModel,
    val session: PersistentTerminalSession,
    val nodes: List<FleetNode>,
    private val initialTargetNode: FleetNode?,
    private val fallbackNode: FleetNode,
    hostname: MutableState<String>,
    startupCommands: MutableState<Map<String, String>>,
    val input: TerminalInput,
    val waiting: WaitingCommand,
    val questions: TerminalQuestions
) {
    var selectedHostname by hostname
        private set
    private var startupCommands by startupCommands

    val selectedNode: FleetNode
        get() = nodes.find { it.isSelected() }
            ?: session.recentAdHocNodes.find { it.isSelected() }
            ?: session.activeTargetNode?.takeIf { it.isSelected() }
            ?: initialTargetNode
            ?: nodes.firstOrNull()
            ?: fallbackNode

    private fun FleetNode.isSelected() = hostname.equals(selectedHostname, ignoreCase = true)

    private val isOnSelected: Boolean
        get() = session.connectedHostname == null || session.connectedHostname.equals(selectedNode.hostname, ignoreCase = true)
    val isConnected: Boolean get() = session.isConnected && isOnSelected
    val isConnecting: Boolean get() = session.isConnecting && isOnSelected
    val isReconnecting: Boolean get() = session.isReconnecting && isOnSelected

    val statusText: String
        get() = when {
            isReconnecting -> session.statusText
            isConnected -> "Connected"
            isConnecting -> "Connecting…"
            else -> session.statusText.removePrefix("SSH ").ifBlank { "Not connected" }
        }

    /** The command that runs after each Connect on the chosen server, or null. */
    val startupCommand: String? get() = HostStartupCommandPolicy.resolveForHost(selectedNode.hostname, startupCommands)

    fun saveStartupCommand(command: String) {
        startupCommands = HostStartupCommandPolicy.updateForHost(startupCommands, selectedNode.hostname, command)
        model.saveStartupCommands(startupCommands)
    }

    /** True while the server waits for a password. */
    fun asksForSecret(): Boolean = isConnected && isSecretPrompt(session.emulator.cursorLineText())

    fun connect(target: FleetNode) {
        if (!selectedHostname.equals(target.hostname, ignoreCase = true)) waiting.drop()
        selectedHostname = target.hostname
        model.connect(session, target, HostStartupCommandPolicy.resolveForHost(target.hostname, startupCommands))
    }

    /** Connects to the chosen server. Without one there is nothing to connect to yet. */
    fun connectSelected() {
        if (selectedNode.hostname.isBlank()) questions.isQuickConnectOpen = true else connect(selectedNode)
    }

    fun open(target: FleetNode) {
        when (val step = terminalOpenStep(target, session, model.terminalTabs)) {
            TerminalOpenStep.Stay -> selectedHostname = target.hostname
            is TerminalOpenStep.SelectTab -> model.selectTab(step.tabId)
            TerminalOpenStep.AskToSwitch -> {
                session.connectedHostname?.let { selectedHostname = it }
                questions.hostSwitch = target
            }
            TerminalOpenStep.Connect -> connect(target)
        }
    }

    fun pickNode(node: FleetNode) {
        val isSameHost = selectedNode.hostname.equals(node.hostname, ignoreCase = true)
        if (!isSameHost && (isConnected || isReconnecting)) {
            // Switching host ends the live shell and clears its screen: ask first
            questions.hostSwitch = node
        } else {
            selectedHostname = node.hostname
            if (!isSameHost || (!isConnected && !isConnecting)) connect(node)
        }
    }

    fun pickAdHoc(adHoc: FleetNode) {
        if (isConnected || isReconnecting) questions.hostSwitch = adHoc else connect(adHoc)
    }

    fun switchTo(target: FleetNode) {
        if (nodes.any { it.hostname.equals(target.hostname, ignoreCase = true) }) selectedHostname = target.hostname
        connect(target)
    }

    fun openAdHoc(target: SshQuickConnectTarget, password: String? = null, pinBookmark: Boolean = true) {
        val adHocNode = target.toAdHocNode()
        if (pinBookmark) {
            model.saveBookmark(target)
            model.terminalTabs.forEach { it.rememberAdHocTarget(adHocNode) }
        }
        // Typing "ssh user@host" without a password must not wipe a password entered earlier for that host
        if (!password.isNullOrEmpty()) model.setAdHocPassword(adHocNode.hostname, password)
        open(adHocNode)
    }

    fun removeAdHoc(adHoc: FleetNode) {
        val inUse = session.activeTargetNode?.takeIf { it.isSelected() } ?: selectedNode
        val wasSelected = inUse.isSameSshTarget(adHoc)
        model.removeBookmark(adHoc)
        model.terminalTabs.forEach { it.removeAdHocTarget(adHoc) }
        if (wasSelected) selectFirstNode()
    }

    fun askOrRemoveAdHoc(adHoc: FleetNode) {
        if (model.terminalTabs.any { it.isLive && it.activeTargetNode?.isSameSshTarget(adHoc) == true }) {
            questions.adHocRemoval = adHoc
        } else {
            removeAdHoc(adHoc)
        }
    }

    fun clearAdHocHosts() {
        val wasAdHocSelected = selectedNode.provider == SshQuickConnectTarget.AD_HOC_PROVIDER
        model.clearBookmarks()
        model.terminalTabs.forEach { it.clearAdHocTargets() }
        if (wasAdHocSelected) selectFirstNode()
    }

    private fun selectFirstNode() {
        selectedHostname = (nodes.firstOrNull() ?: fallbackNode).hostname
    }

    fun closeTab(tabId: String) {
        val tab = model.terminalTabs.firstOrNull { it.sessionId == tabId }
        // Closing a live tab kills its shell and its output, so a connected tab asks first
        if (tab != null && tab.isLive) questions.tabClose = tab else model.closeTab(tabId)
    }

    private fun send(text: String, isLine: Boolean): Boolean =
        model.writeToShell(text, appendCarriageReturn = isLine, sessionId = session.sessionId)

    fun execute(typed: String) {
        session.followOutput()
        if (typed.isBlank()) {
            // A bare Enter must reach the remote prompt ([Y/n], "Press ENTER to continue", ...)
            if (isConnected) send("", isLine = true)
            input.command = ""
            return
        }
        val trimmed = typed.trim()
        // In a full-screen program such as tmux "clear" is a line like any other: only the program can draw its screen again
        val isFullScreenProgram = isConnected && session.emulator.isAlternateScreen
        if (trimmed.equals("clear", ignoreCase = true) && !isFullScreenProgram) {
            val hadSecretPrompt = asksForSecret()
            session.clearScreen()
            // Ctrl+L: the shell shows its prompt again. A password prompt would take it as part of the password
            if (isConnected && !hadSecretPrompt) send("\u000C", isLine = false)
            input.command = ""
            return
        }
        // Spaces at the start matter to the remote side (Python, YAML in a heredoc)
        val line = typed.trimEnd('\r', '\n')
        if (session.isWaitingForNetwork) {
            input.command = line
            session.appendOutput("\r\nNo network, so this was not sent: $trimmed\r\n")
            return
        }
        input.addToHistory(line)
        input.command = ""

        // When disconnected, typing `ssh username@ip -p xxxx` connects directly to that host from this terminal.
        if (!isConnected && !isReconnecting && SshQuickConnectParser.isDirectSshCommand(trimmed)) {
            SshQuickConnectParser.parse(trimmed)?.let {
                openAdHoc(it)
                return
            }
        }
        if ((isConnected || isReconnecting) && send(line, isLine = true)) return
        if (selectedNode.hostname.isBlank()) {
            input.command = line
            questions.isQuickConnectOpen = true
            return
        }
        connectAndRun(line)
    }

    private fun connectAndRun(line: String) {
        session.appendOutput("\n$ ${line.trim()}\n")
        if (!isConnecting && !isReconnecting) connect(selectedNode)
        // After connecting, which drops a command that waits for another host. The command runs instead of the startup command
        session.dropStartupCommand()
        waiting.set(line, selectedNode.hostname)
    }

    fun sendWaitingCommand() {
        waiting.line?.let { send(it, isLine = true) }
        waiting.drop()
    }

    /** A command waits only for the connection it asked for. Kept after a failure, a restart typed now could run hours later. */
    fun giveUpWaitingCommand() {
        val line = waiting.line ?: return
        waiting.drop()
        session.appendOutput("\nNot connected, so this was not sent: $line\n")
    }

    fun sendSecret() {
        send(input.secret.orEmpty(), isLine = true)
        // Stay hidden while the prompt is still up: a wrong password asks again
        input.secret = if (asksForSecret()) "" else null
    }

    fun shortcut(shortcut: MuxShortcut) {
        if (shortcut.shellCommand != null) {
            execute(shortcut.shellCommand)
        } else if (shortcut.rawSequence != null && isConnected) {
            send(shortcut.rawSequence, isLine = false)
        }
    }

    fun specialKey(key: String) {
        if (arrowsGoToShell(isConnected, input.command)) {
            terminalArrowSequence(key, session.emulator.applicationCursorKeys)?.let {
                send(it, isLine = false)
                return
            }
        }
        val control = CONTROL_KEYS[key]
        when {
            control != null -> if (isConnected) send(control, isLine = false) else if (key == "ESC") input.command += "^["
            key == "TAB" -> if (isConnected) {
                send(input.command + "\t", isLine = false)
                input.command = ""
            } else {
                input.command += "\t"
            }
            key == "|" || key == "/" -> input.secret?.let { input.secret = it + key } ?: run { input.command += key }
            key == "↑" -> input.showOlder()
            key == "↓" -> input.showNewer()
        }
    }

    private companion object {
        val CONTROL_KEYS = mapOf("CTRL+C" to "\u0003", "CTRL+B" to "\u0002", "CTRL+D" to "\u0004", "CTRL+Z" to "\u001A", "ESC" to "\u001B")
    }
}

/** The page for the active tab. A typed command and the chosen server survive a restart of the activity. */
@Composable
internal fun rememberTerminalPage(model: ActionsViewModel, nodes: List<FleetNode>, initialTargetNode: FleetNode?): TerminalPage {
    val tabId = model.activeTerminalTabId
    val session = model.terminalTabs.firstOrNull { it.sessionId == tabId } ?: model.terminalTabs.first()
    // Never crash on an empty fleet (e.g. after a Replace import): fall back to a blank target
    val fallbackNode = remember(nodes) { model.initialFallbackNode(nodes) }
    val hostname = rememberSaveable(tabId) {
        mutableStateOf(
            initialTargetNode?.hostname
                ?: session.connectedHostname
                ?: model.restoredTab(tabId)?.host
                ?: (nodes.firstOrNull() ?: fallbackNode).hostname
        )
    }
    val command = rememberSaveable(tabId) { mutableStateOf("") }
    val input = remember(session, command) { TerminalInput(command, session.commandHistory) }
    val waiting = remember(tabId) { WaitingCommand() }
    val questions = remember { TerminalQuestions() }
    val startupCommands = remember(model) { mutableStateOf(model.startupCommands()) }
    return remember(model, session, nodes, initialTargetNode, fallbackNode, hostname, startupCommands, input, waiting, questions) {
        TerminalPage(model, session, nodes, initialTargetNode, fallbackNode, hostname, startupCommands, input, waiting, questions)
    }
}
