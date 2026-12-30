package com.opsdeck.app

import android.app.Application
import com.opsdeck.app.model.CoreLog
import com.opsdeck.app.model.OwnVpn
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.vpn.OwnVpnSource
import com.opsdeck.app.vpn.ServerTestClient
import com.opsdeck.app.vpn.VpnQuickSettingsTileService
import com.opsdeck.app.vpn.VpnStatusWidgetProvider
import com.opsdeck.app.vpn.XrayCoreBridge

/**
 * Re-syncs the VPN widget and Quick Settings tile whenever the process starts. If Android killed the
 * process while the VPN was on, onDestroy never ran and the widget would otherwise keep showing "ON".
 */
class OpsDeckApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // :core:ssh and :core:vpn log through CoreLog; route it to SafeLog so redaction and log settings apply
        CoreLog.debugSink = { tag, message -> SafeLog.d(tag, message) }
        if (!AppProcess.isMain(this)) return
        OwnVpn.plugIn(OwnVpnSource)
        XrayCoreBridge.serverTests = ServerTestClient(this)
        VpnStatusWidgetProvider.updateAfterProcessStart(this)
        VpnQuickSettingsTileService.requestTileSync(this)
    }
}
