package com.opsdeck.app.ui.terminal

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.screens.ActionsViewModel
import com.opsdeck.app.ui.screens.shouldAutoConnectTerminal
import kotlinx.coroutines.delay

/** Long enough for a connection to begin after a command asked for it. */
private const val UNSENT_COMMAND_GRACE_MS = 1_500L

/** Hides the system bars while the terminal fills the screen. */
@Composable
internal fun HideSystemBarsEffect(isFullScreen: Boolean) {
    val view = LocalView.current
    DisposableEffect(isFullScreen, view) {
        val window = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>()
            .firstOrNull()
            ?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (isFullScreen) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (isFullScreen && window != null) {
                WindowCompat.getInsetsController(window, view).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}

/** Opens a password field when the shell asks for one, and sends or gives up a command that waits for its connection. */
@Composable
internal fun TypedInputEffects(page: TerminalPage) {
    val session = page.session
    val isConnected = page.isConnected
    val frame = session.frame
    val asksForSecret = remember(frame, isConnected) { page.asksForSecret() }
    // Also when the connection comes or goes: without one there is nothing to type a password for
    LaunchedEffect(asksForSecret, isConnected, session.sessionId) { page.input.secret = if (asksForSecret) "" else null }

    LaunchedEffect(session.sessionId, page.selectedHostname) { page.waiting.dropUnlessFor(page.selectedHostname) }
    LaunchedEffect(isConnected, page.waiting.line) {
        if (isConnected && page.waiting.line != null) page.sendWaitingCommand()
    }
    val isTrying = page.isConnecting || page.isReconnecting
    LaunchedEffect(page.waiting.line, isConnected, isTrying) {
        if (page.waiting.line != null && !isConnected && !isTrying) {
            delay(UNSENT_COMMAND_GRACE_MS)
            page.giveUpWaitingCommand()
        }
    }
}

/** Connects when another page opened the terminal for a server, or when a tab came back after Android ended the app. */
@Composable
internal fun OpenServerEffects(page: TerminalPage, model: ActionsViewModel, initialTargetNode: FleetNode?, onTargetNodeConsumed: () -> Unit) {
    val session = page.session
    LaunchedEffect(session.sessionId, model) { model.addBookmarksTo(session) }

    var lastAutoConnectedHost by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(initialTargetNode?.hostname) {
        if (shouldAutoConnectTerminal(initialTargetNode?.hostname, lastAutoConnectedHost)) {
            lastAutoConnectedHost = initialTargetNode?.hostname
            onTargetNodeConsumed()
            page.open(initialTargetNode ?: page.selectedNode)
        } else if (initialTargetNode == null) {
            lastAutoConnectedHost = null
        }
    }

    // Tabs restored after Android killed the process: reconnect a saved fleet node the tab was using.
    // Ad-hoc hosts are only re-selected, because their password lived in memory and is gone.
    LaunchedEffect(session.sessionId, page.nodes) {
        val saved = model.restoredTab(session.sessionId) ?: return@LaunchedEffect
        if (initialTargetNode != null || session.isConnected || session.isConnecting) return@LaunchedEffect
        val fleetTarget = saved.host?.let { host -> page.nodes.find { it.hostname.equals(host, ignoreCase = true) } }
        if (saved.wantsConnection && fleetTarget != null) {
            page.connect(fleetTarget)
        } else if (saved.host == null || page.nodes.isNotEmpty()) {
            model.forgetRestoredTab(session.sessionId)
        }
    }
    val tabLayout = model.currentTabLayout()
    LaunchedEffect(tabLayout) {
        tabLayout?.let { model.saveTabLayout(it) }
    }
}
