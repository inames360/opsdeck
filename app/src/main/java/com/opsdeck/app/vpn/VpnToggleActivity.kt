package com.opsdeck.app.vpn

import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SafeLog

/**
 * Invisible trampoline for the home-screen widget's "Connect" button.
 *
 * - VPN consent ([VpnService.prepare]) is only requested here, on an explicit user tap. Calling `prepare()` while
 *   drawing the widget silently took the VPN slot from another app (Tailscale, a work VPN) for an already-approved
 *   app, because `prepare()` makes the caller the active VPN.
 * - Being an activity, it can show the consent screen; a broadcast receiver cannot start activities from the
 *   background on Android 10+, so the old widget tap did nothing when consent was missing.
 */
class VpnToggleActivity : ComponentActivity() {

    private fun launchSource(): String =
        intent?.getStringExtra(EXTRA_LAUNCH_SOURCE)?.trim().orEmpty().ifEmpty { SOURCE_DIRECT }

    private val consentLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val source = launchSource()
        if (result.resultCode == RESULT_OK) {
            VpnStatusWidgetProvider.handleToggleInternal(applicationContext, source)
        } else {
            SafeLog.i(TAG, "VPN consent declined (source=$source)")
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // consent result is delivered to the recreated instance
        SafeLog.init(applicationContext)
        val source = launchSource()
        val live = OpsDeckVpnService.state.value.state
        if (source == SOURCE_NOTIFICATION && (live == VpnConnectionState.CONNECTED || live == VpnConnectionState.CONNECTING)) {
            // These notifications offer to connect; an old one must not turn a running VPN off
            finish()
            return
        }
        val settings = runCatching { AppContainer.get(applicationContext).securityPreferences.loadVpnSettings() }.getOrNull()
        if (settings != null && !TunnelRouter.hasReadyStartTarget(settings)) {
            VpnStatusWidgetProvider.handleToggleInternal(applicationContext, source)
            finish()
            return
        }
        val needsTun = TunnelRouter.needsTun(settings)
        val consentIntent = if (needsTun) runCatching { VpnService.prepare(this) }.getOrNull() else null
        if (consentIntent != null) {
            runCatching { consentLauncher.launch(consentIntent) }.onFailure {
                SafeLog.w(TAG, "Could not show VPN consent (source=$source)", it)
                finish()
            }
        } else {
            VpnStatusWidgetProvider.handleToggleInternal(applicationContext, source)
            finish()
        }
    }

    companion object {
        private const val TAG = "VpnToggleActivity"
        const val EXTRA_LAUNCH_SOURCE = "launch_source"
        const val SOURCE_WIDGET = "widget"
        const val SOURCE_NOTIFICATION = "notification"
        const val SOURCE_DIRECT = "direct"
    }
}
