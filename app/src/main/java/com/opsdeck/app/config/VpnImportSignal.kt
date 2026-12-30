package com.opsdeck.app.config

import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tells the VPN screen that the running tunnel still uses the settings from before a change. Kept here and not in the
 * screen, because the tunnel goes on when the app is closed.
 */
object VpnImportSignal {

    private val _changedDuringSession = MutableStateFlow(0L)

    /** The tunnel session that was running when settings were changed; a later session already uses them. */
    val changedDuringSession: StateFlow<Long> = _changedDuringSession.asStateFlow()

    /** Returns true when a tunnel is running and needs a reconnect. */
    internal fun markChanged(): Boolean {
        val vpn = OpsDeckVpnService.state.value
        _changedDuringSession.value = when (vpn.state) {
            VpnConnectionState.CONNECTED -> vpn.sessionId
            // It has read its settings already and gets the next number once it is up
            VpnConnectionState.CONNECTING -> OpsDeckVpnService.sessionCounter.get() + 1L
            else -> return false
        }
        return true
    }

    /** The settings are about to be used by a new start, or there is no tunnel any more. */
    internal fun clear() {
        _changedDuringSession.value = 0L
    }

    /** True while [vpn] is the tunnel that runs without the change of [changedSessionId]. */
    internal fun isWaiting(changedSessionId: Long, vpn: VpnRuntimeSnapshot): Boolean =
        changedSessionId > 0L && vpn.state == VpnConnectionState.CONNECTED && vpn.sessionId == changedSessionId
}
