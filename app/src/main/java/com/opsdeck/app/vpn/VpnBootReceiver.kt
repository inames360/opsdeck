package com.opsdeck.app.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Restores the Xray-core VPN tunnel after a device reboot when the user has enabled [VpnSettings.autoConnectOnBoot],
 * and after an app update when the VPN was on: Android ends the service for the update and does not start it again.
 */
class VpnBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val isAppUpdate = intent?.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED && !isAppUpdate) return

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
                val startRequest = TunnelRouter.startRequest(settings)
                val needsTun = startRequest.needsTun
                if (isAppUpdate) {
                    // The local proxy works next to another VPN
                    if (!VpnServiceRuntimeSupport.userWantsVpn(appCtx) || (needsTun && isAnotherVpnActive(appCtx))) return@launch
                } else if (!settings.autoConnectOnBoot) {
                    return@launch
                }
                // Always-on VPN starts it by itself; a second start would cut every connection again
                if (OpsDeckVpnService.isOnOrStarting) return@launch
                val hasVpnPermission = !needsTun || runCatching { VpnService.prepare(appCtx) == null }.getOrDefault(false)

                if (!canAutoStart(settings, hasVpnPermission)) {
                    if (!hasVpnPermission) {
                        SafeLog.w(TAG, "Skipped auto-connect: Android VPN permission not yet granted")
                    }
                    return@launch
                }

                SafeLog.i(TAG, "${if (isAppUpdate) "App updated" else "Boot completed"} -> auto-starting ${if (settings.adBlockOnlyMode) "Block Ad Only" else "Xray VPN (${settings.switchRule})"}")
                runCatching {
                    OpsDeckVpnService.startVpn(
                        context = appCtx,
                        profileId = startRequest.profileId,
                        honorSwitchRule = startRequest.honorSwitchRule,
                        unattended = true
                    )
                }.onFailure { err ->
                    SafeLog.e(TAG, "Failed to auto-start VPN", err)
                    VpnNotificationFactory.postVpnStoppedNotification(appCtx, "Android did not let it start.")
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
        ): Boolean = settings.autoConnectOnBoot && canAutoStart(settings, vpnPermissionGranted)

        /** Android allows one VPN at a time: starting ours would end the one the user has changed to. */
        private fun isAnotherVpnActive(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }

        private fun canAutoStart(settings: VpnSettings, vpnPermissionGranted: Boolean): Boolean {
            if (settings.adBlockOnlyMode) return vpnPermissionGranted
            if (settings.tunnelMode != VpnTunnelMode.PROXY_ONLY && !vpnPermissionGranted) return false
            return settings.profiles.any { VpnServerSwitchEngine.isSyncedProfile(it) }
        }
    }
}
