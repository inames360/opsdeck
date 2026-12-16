package com.opsdeck.app.vpn

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.opsdeck.app.MainActivity
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Android Quick Settings Tile for 1-tap Xray-core VPN toggle directly from the notification shade.
 *
 * - Reflects live connection state, active server name, and last real-ms delay (API 29+ subtitle).
 * - Toggles VPN immediately when Android VPN permission is already granted; otherwise opens
 *   [MainActivity] cleanly using Android 14+ PendingIntent-based `startActivityAndCollapse`.
 */
class VpnQuickSettingsTileService : TileService() {

    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectJob: Job? = null
    private var cachedFallbackProfileName: String? = null

    override fun onTileAdded() {
        super.onTileAdded()
        renderTile(OpsDeckVpnService.state.value)
    }

    override fun onStartListening() {
        super.onStartListening()
        collectJob?.cancel()
        collectJob = tileScope.launch {
            OpsDeckVpnService.state.collect { snapshot ->
                renderTile(snapshot)
            }
        }
    }

    override fun onStopListening() {
        collectJob?.cancel()
        collectJob = null
        cachedFallbackProfileName = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { handleTileClick() }
        } else {
            handleTileClick()
        }
    }

    private fun handleTileClick() {
        val current = OpsDeckVpnService.state.value
        val isActive = current.state == VpnConnectionState.CONNECTED || current.state == VpnConnectionState.CONNECTING
        if (!isActive && !XrayCoreBridge.isCoreAvailable()) {
            SafeLog.w(TAG, "Quick Settings tile tapped without libv2ray.aar; opening app")
            openAppForVpnSetup()
            return
        }
        if (isActive) {
            SafeLog.i(TAG, "Quick Settings tile tapped -> stopping VPN")
            OpsDeckVpnService.stopVpn(applicationContext)
            renderTile(current.copy(state = VpnConnectionState.DISCONNECTED, statusMessage = "Disconnecting…"))
            return
        }

        val prefs = com.opsdeck.app.model.AppContainer.get(applicationContext).securityPreferences
        val settings = prefs.loadVpnSettings()
        val activeProfile = settings.activeProfile
        val anySynced = settings.profiles.any { VpnServerSwitchEngine.isSyncedProfile(it) }
        val needsTun = TunnelRouter.needsTun(settings)
        val prepIntent = if (!needsTun) null else runCatching { VpnService.prepare(applicationContext) }.getOrNull()

        // Same rule as the boot receiver: a persisted Block Ad Only mode is restored as Block Ad Only
        if (settings.adBlockOnlyMode && prepIntent == null) {
            SafeLog.i(TAG, "Quick Settings tile tapped -> starting Block Ad Only")
            val ok = runCatching {
                OpsDeckVpnService.startVpn(applicationContext, OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, honorSwitchRule = false)
            }.onFailure { openAppForVpnSetup() }.isSuccess
            if (ok) renderTile(current.copy(state = VpnConnectionState.CONNECTING, activeProfileName = "Block Ad Only", activeProfileId = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY))
            return
        }
        if (prepIntent != null && (settings.adBlockOnlyMode || (activeProfile != null && anySynced))) {
            SafeLog.i(TAG, "Quick Settings tile opening VpnToggleActivity for VPN consent")
            openConsentActivity()
            return
        }
        if (prepIntent != null || activeProfile == null || !anySynced) {
            SafeLog.i(TAG, "Quick Settings tile opening MainActivity for VPN permission/setup")
            openAppForVpnSetup()
            return
        }

        SafeLog.i(TAG, "Quick Settings tile tapped -> starting VPN (${activeProfile.name})")
        val started = runCatching {
            OpsDeckVpnService.startVpn(
                context = applicationContext,
                profileId = activeProfile.id,
                honorSwitchRule = true
            )
        }.onFailure { err ->
            SafeLog.e(TAG, "Quick tile failed to start VPN foreground service; opening app", err)
            openAppForVpnSetup()
        }.isSuccess
        if (!started) return
        renderTile(
            current.copy(
                state = VpnConnectionState.CONNECTING,
                activeProfileName = activeProfile.name,
                activeProfileId = activeProfile.id
            )
        )
    }

    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openConsentActivity() {
        val consentIntent = Intent(applicationContext, VpnToggleActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(VpnToggleActivity.EXTRA_LAUNCH_SOURCE, "qs_tile")
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    applicationContext,
                    9403,
                    consentIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(consentIntent)
            }
        } catch (e: Exception) {
            SafeLog.w(TAG, "Could not launch VpnToggleActivity from tile; falling back to MainActivity", e)
            openAppForVpnSetup()
        }
    }

    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openAppForVpnSetup() {
        val launchIntent = Intent(applicationContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    applicationContext,
                    9402,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(launchIntent)
            }
        } catch (t: Throwable) {
            SafeLog.w(TAG, "openAppForVpnSetup", t)
        }
    }

    private fun renderTile(snapshot: VpnRuntimeSnapshot) {
        val tile = qsTile ?: return
        val fallbackName = if (snapshot.activeProfileName.isNotBlank()) {
            cachedFallbackProfileName = snapshot.activeProfileName
            snapshot.activeProfileName
        } else {
            cachedFallbackProfileName ?: runCatching {
                val s = com.opsdeck.app.model.AppContainer.get(applicationContext).securityPreferences.loadVpnSettings()
                if (s.adBlockOnlyMode) "Block Ad Only" else s.activeProfile?.name.orEmpty()
            }.getOrDefault("").also { cachedFallbackProfileName = it }
        }

        tile.state = when (snapshot.state) {
            VpnConnectionState.CONNECTED, VpnConnectionState.CONNECTING -> Tile.STATE_ACTIVE
            VpnConnectionState.DISCONNECTED, VpnConnectionState.ERROR -> Tile.STATE_INACTIVE
        }
        tile.label = when (snapshot.state) {
            VpnConnectionState.CONNECTING -> "Connecting…"
            else -> "OpsDeck VPN"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = formatTileSubtitle(snapshot, fallbackName)
        }
        runCatching { tile.updateTile() }
    }

    override fun onDestroy() {
        collectJob?.cancel()
        tileScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "VpnQuickTile"

        fun requestTileSync(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, VpnQuickSettingsTileService::class.java)
                )
            }
        }

        internal fun formatTileSubtitle(snapshot: VpnRuntimeSnapshot, fallbackProfileName: String): String {
            val shortName = (snapshot.activeProfileName.ifBlank { fallbackProfileName })
                .substringAfter("·")
                .trim()
                .ifBlank { snapshot.activeProfileName.ifBlank { fallbackProfileName } }
                .take(22)
            return when (snapshot.state) {
                VpnConnectionState.CONNECTED -> {
                    val healthSuffix = VpnHealthPolicy.connectedHealthSuffix(snapshot.health)
                    when {
                        healthSuffix != null -> if (shortName.isNotBlank()) "$shortName · $healthSuffix" else healthSuffix
                        snapshot.lastDelayMs > 0L -> "$shortName · ${snapshot.lastDelayMs}ms"
                        else -> shortName.ifBlank { "Connected" }
                    }
                }
                VpnConnectionState.CONNECTING -> shortName.ifBlank { "Starting Xray…" }
                VpnConnectionState.ERROR -> "Error"
                VpnConnectionState.DISCONNECTED -> if (shortName.isNotBlank()) "Off · $shortName" else "Off"
            }
        }
    }
}
