package com.opsdeck.app.config

import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Tells the VPN screen that the running tunnel still uses the settings from before an import. */
object VpnImportSignal {

    private val _changedDuringSession = MutableStateFlow(0L)

    /** The tunnel session that was running when settings were imported; a later session already uses them. */
    val changedDuringSession: StateFlow<Long> = _changedDuringSession.asStateFlow()

    /** Returns true when a tunnel is running and needs a reconnect. */
    internal fun markChanged(): Boolean {
        val vpn = OpsDeckVpnService.state.value
        if (vpn.state != VpnConnectionState.CONNECTED) return false
        _changedDuringSession.value = vpn.sessionId
        return true
    }
}
