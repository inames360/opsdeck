package com.opsdeck.app

import android.app.Application
import com.opsdeck.app.model.CoreLog
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.vpn.VpnQuickSettingsTileService
import com.opsdeck.app.vpn.VpnStatusWidgetProvider

/**
 * Re-syncs the VPN widget and Quick Settings tile whenever the process starts. If Android killed the
 * process while the VPN was on, onDestroy never ran and the widget would otherwise keep showing "ON".
 */
class OpsDeckApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // :core:ssh and :core:vpn log through CoreLog; route it to SafeLog so redaction and log settings apply
        CoreLog.debugSink = { tag, message -> SafeLog.d(tag, message) }
        VpnStatusWidgetProvider.requestWidgetUpdate(this)
        VpnQuickSettingsTileService.requestTileSync(this)
    }
}
