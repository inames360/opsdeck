package com.opsdeck.app.ui.terminal

import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.PersistentTerminalSession
import com.opsdeck.app.model.SshQuickConnectTarget
import com.opsdeck.app.model.isSameSshTarget

/** What to do when a server is opened from another page or from "Connect to another host". */
internal sealed interface TerminalOpenStep {
    data object Stay : TerminalOpenStep
    data class SelectTab(val tabId: String) : TerminalOpenStep
    /** The tab has a session on another server, which would end. */
    data object AskToSwitch : TerminalOpenStep
    data object Connect : TerminalOpenStep
}

internal fun terminalOpenStep(
    target: FleetNode,
    current: PersistentTerminalSession,
    tabs: List<PersistentTerminalSession>
): TerminalOpenStep {
    if (current.isLive && current.isOn(target)) {
        return if (current.isConnected) TerminalOpenStep.Stay else TerminalOpenStep.Connect
    }
    val others = tabs.filter { it !== current && it.isLive && it.isOn(target) }
    val other = others.firstOrNull { it.isConnected } ?: others.firstOrNull()
    return when {
        other != null -> TerminalOpenStep.SelectTab(other.sessionId)
        current.isConnected || current.isReconnecting -> TerminalOpenStep.AskToSwitch
        else -> TerminalOpenStep.Connect
    }
}

/** A saved node is known by its name; another host by user, host and port. */
private fun PersistentTerminalSession.isOn(target: FleetNode): Boolean =
    if (target.provider == SshQuickConnectTarget.AD_HOC_PROVIDER) {
        activeTargetNode?.isSameSshTarget(target) == true
    } else {
        connectedHostname.equals(target.hostname, ignoreCase = true)
    }
