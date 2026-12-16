package com.opsdeck.app.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Restores the Xray-core VPN tunnel automatically after a device reboot when the user has enabled
 * [VpnSettings.autoConnectOnBoot] and Android VPN permission is already granted.
 */
class VpnBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return

        val appCtx = context.applicationContext ?: context
        val pendingResult = goAsync()
        bootScope.launch {
            try {
                SafeLog.init(appCtx)
                val settings = runCatching {
                    com.opsdeck.app.model.AppContainer.get(appCtx).securityPreferences.loadVpnSettings()
                }.getOrNull() ?: return@launch
                // prepare() makes an already-approved app the active VPN (revoking e.g. Tailscale or a work VPN),
                // so only call it when the user actually asked for auto-connect and a TUN interface is needed
                if (!settings.autoConnectOnBoot) return@launch
                val startRequest = TunnelRouter.startRequest(settings)
                val needsTun = startRequest.needsTun
                val hasVpnPermission = !needsTun || runCatching { VpnService.prepare(appCtx) == null }.getOrDefault(false)

                if (!shouldAutoStartOnBoot(settings, hasVpnPermission)) {
                    if (settings.autoConnectOnBoot && !hasVpnPermission) {
                        SafeLog.w(TAG, "Skipped boot auto-connect: Android VPN permission not yet granted")
                    }
                    return@launch
                }

                SafeLog.i(TAG, "Boot completed -> auto-starting ${if (settings.adBlockOnlyMode) "Block Ad Only" else "Xray VPN (${settings.switchRule.shortLabel})"}")
                runCatching {
                    OpsDeckVpnService.startVpn(
                        context = appCtx,
                        profileId = startRequest.profileId,
                        honorSwitchRule = startRequest.honorSwitchRule
                    )
                }.onFailure { err ->
                    SafeLog.e(TAG, "Failed to auto-start VPN on boot", err)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "VpnBootReceiver"
        private val bootScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun shouldAutoStartOnBoot(
            settings: VpnSettings,
            vpnPermissionGranted: Boolean
        ): Boolean {
            if (!settings.autoConnectOnBoot) return false
            if (settings.adBlockOnlyMode) return vpnPermissionGranted
            if (settings.tunnelMode != VpnTunnelMode.PROXY_ONLY && !vpnPermissionGranted) return false
            return settings.profiles.any { VpnServerSwitchEngine.isSyncedProfile(it) }
        }
    }
}
