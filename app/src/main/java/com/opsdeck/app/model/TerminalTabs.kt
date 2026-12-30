package com.opsdeck.app.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.ConcurrentHashMap

/**
 * The tabs of the terminal. They live as long as the app, so that
 * - Switching bottom navigation tabs (Home, Nodes, Services, Tools <-> Terminal)
 * - Opening/closing Settings (ConfigScreen)
 * - Rotating the screen, resizing split-screen, or folding/unfolding on Android 17
 * - Locking/unlocking the app or briefly minimizing to background
 * NEVER destroys the active PTY session or wipes the terminal screen buffer.
 */
internal class TerminalTabs(private val ssh: SshPool) {
    val first = PersistentTerminalSession(ssh, DEFAULT_SHELL_SESSION_ID)
    val all = mutableStateListOf(first)
    var activeId by mutableStateOf(DEFAULT_SHELL_SESSION_ID)
    private var nextSeq = 2

    fun active(): PersistentTerminalSession = all.firstOrNull { it.sessionId == activeId } ?: all.first()

    fun openNew(): PersistentTerminalSession {
        if (all.size >= MAX_TERMINAL_TABS) return active()
        val id = "tab-${nextSeq++}"
        val session = PersistentTerminalSession(ssh, id)
        all.add(session)
        activeId = id
        return session
    }

    /** Host each restored tab pointed at before the process was killed, for the terminal screen to pick up. */
    val restoredHosts = ConcurrentHashMap<String, TerminalTabLayoutStore.SavedTab>()
    private var isLayoutRestored = false

    /**
     * Recreates the tabs saved by [TerminalTabLayoutStore] after Android killed the process.
     * Runs once per process, and only while the terminal is still in its fresh single-tab state.
     */
    fun restore(layout: TerminalTabLayoutStore.Layout?): Boolean {
        if (isLayoutRestored) return false
        isLayoutRestored = true
        if (layout == null || all.size != 1 || first.activeTargetNode != null) return false
        layout.tabs.forEach { saved ->
            if (saved.id != DEFAULT_SHELL_SESSION_ID) all.add(PersistentTerminalSession(ssh, saved.id))
            restoredHosts[saved.id] = saved
        }
        val maxSeq = layout.tabs.mapNotNull { it.id.removePrefix("tab-").toIntOrNull() }.maxOrNull() ?: 1
        nextSeq = maxOf(nextSeq, maxSeq + 1)
        activeId = layout.activeId
        return true
    }

    fun layout(): TerminalTabLayoutStore.Layout = TerminalTabLayoutStore.Layout(
        activeId = activeId,
        tabs = all.map { tab ->
            TerminalTabLayoutStore.SavedTab(
                id = tab.sessionId,
                host = tab.connectedHostname ?: restoredHosts[tab.sessionId]?.host,
                wantsConnection = tab.isConnected || tab.isConnecting || tab.isReconnecting ||
                    restoredHosts[tab.sessionId]?.wantsConnection == true
            )
        }
    )

    fun close(sessionId: String) {
        if (all.size <= 1) return
        val idx = all.indexOfFirst { it.sessionId == sessionId }
        if (idx < 0) return
        all[idx].close("tab_closed")
        ssh.shells.forget(sessionId)
        restoredHosts.remove(sessionId)
        all.removeAt(idx)
        if (activeId == sessionId) activeId = all[(idx - 1).coerceAtLeast(0)].sessionId
    }

    companion object {
        const val DEFAULT_SHELL_SESSION_ID = "tab-1"
        const val MAX_TERMINAL_TABS = 3
    }
}
