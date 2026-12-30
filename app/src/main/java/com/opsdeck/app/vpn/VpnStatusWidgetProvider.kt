package com.opsdeck.app.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.widget.RemoteViews
import com.opsdeck.app.MainActivity
import com.opsdeck.app.R
import com.opsdeck.app.model.SafeLog
import kotlin.concurrent.thread

/**
 * Non-exported receiver handling Home Screen Widget 1-tap toggle broadcasts so external apps
 * cannot spoof `WIDGET_TOGGLE` to silently disable the user's VPN tunnel.
 */
class VpnWidgetToggleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == VpnStatusWidgetProvider.ACTION_WIDGET_TOGGLE_VPN) {
            VpnStatusWidgetProvider.handleToggleInternal(context.applicationContext ?: context)
        }
    }
}

/**
 * Compact Home Screen Widget displaying live Xray VPN status + active server and providing
 * a 1-tap Connect / Disconnect toggle button (with zero periodic battery polling).
 */
class VpnStatusWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val snapshot = OpsDeckVpnService.state.value
        val views = buildRemoteViews(context, snapshot)
        appWidgetIds.forEach { widgetId ->
            runCatching { appWidgetManager.updateAppWidget(widgetId, views) }
        }
    }

    companion object {
        private const val TAG = "VpnStatusWidget"
        const val ACTION_WIDGET_TOGGLE_VPN = "com.opsdeck.app.vpn.WIDGET_TOGGLE"

        internal fun formatToggleSourceLabel(source: String): String =
            if (source == VpnToggleActivity.SOURCE_WIDGET) "Home widget" else "VpnToggleActivity ($source)"

        internal fun handleToggleInternal(appCtx: Context, source: String = VpnToggleActivity.SOURCE_WIDGET) {
            SafeLog.init(appCtx)
            val sourceLabel = formatToggleSourceLabel(source)
            val current = OpsDeckVpnService.state.value
            // Also between the tap and the first sign of life: a second tap then cancels
            val isActive = OpsDeckVpnService.isOnOrStarting
            if (!isActive && !XrayCoreBridge.isCoreBundled()) {
                SafeLog.w(TAG, "$sourceLabel tapped without libv2ray.aar; opening MainActivity")
                val launch = Intent(appCtx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                runCatching { appCtx.startActivity(launch) }
                return
            }
            if (isActive) {
                SafeLog.i(TAG, "$sourceLabel -> stopping VPN")
                OpsDeckVpnService.stopVpn(appCtx)
                requestWidgetUpdate(appCtx, current.copy(state = VpnConnectionState.DISCONNECTED, statusMessage = "Disconnected"))
                return
            }

            val prefs = com.opsdeck.app.model.AppContainer.get(appCtx).securityPreferences
            val settings = prefs.loadVpnSettings()
            if (!TunnelRouter.hasReadyStartTarget(settings)) {
                SafeLog.i(TAG, "$sourceLabel opening MainActivity for VPN setup")
                requestWidgetUpdate(appCtx, current)
                val launch = Intent(appCtx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                runCatching { appCtx.startActivity(launch) }
                return
            }
            val activeProfile = settings.activeProfile
            val needsTun = TunnelRouter.needsTun(settings)
            val prepIntent = if (!needsTun) null else runCatching { VpnService.prepare(appCtx) }.getOrNull()

            // Same rule as the boot receiver: a persisted Block Ad Only mode is restored as Block Ad Only
            if (settings.adBlockOnlyMode && prepIntent == null) {
                SafeLog.i(TAG, "$sourceLabel -> starting Block Ad Only")
                val ok = runCatching {
                    OpsDeckVpnService.startVpn(appCtx, OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, honorSwitchRule = false)
                }.onFailure { err -> SafeLog.e(TAG, "$sourceLabel failed to start Block Ad Only", err) }.isSuccess
                requestWidgetUpdate(
                    appCtx,
                    if (ok) current.copy(
                        state = VpnConnectionState.CONNECTING,
                        activeProfileName = "Ads only",
                        activeProfileId = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
                    ) else current
                )
                return
            }
            if (prepIntent != null || activeProfile == null) {
                SafeLog.i(TAG, "$sourceLabel opening MainActivity for VPN permission/setup")
                requestWidgetUpdate(appCtx, current)
                val launch = Intent(appCtx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                runCatching { appCtx.startActivity(launch) }
                return
            }

            SafeLog.i(TAG, "$sourceLabel -> starting VPN (${activeProfile.name})")
            val started = runCatching {
                OpsDeckVpnService.startVpn(
                    context = appCtx,
                    profileId = activeProfile.id,
                    honorSwitchRule = true
                )
            }.onFailure { err ->
                SafeLog.e(TAG, "Widget failed to start VPN foreground service; opening app", err)
                val launch = Intent(appCtx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                runCatching { appCtx.startActivity(launch) }
            }.isSuccess
            if (!started) {
                requestWidgetUpdate(appCtx, current)
                return
            }
            requestWidgetUpdate(
                appCtx,
                current.copy(
                    state = VpnConnectionState.CONNECTING,
                    activeProfileName = activeProfile.name,
                    activeProfileId = activeProfile.id
                )
            )
        }

        /** Once per process start. The name of the server comes from the encrypted settings, so not on the main thread. */
        fun updateAfterProcessStart(context: Context) {
            val ids = runCatching {
                AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, VpnStatusWidgetProvider::class.java))
            }.getOrNull()
            if (ids == null || ids.isEmpty()) return
            thread(name = "vpn-widget", isDaemon = true) { requestWidgetUpdate(context) }
        }

        // One at a time, so that an older status never replaces a newer one
        @Synchronized
        fun requestWidgetUpdate(
            context: Context,
            snapshotOverride: VpnRuntimeSnapshot? = null
        ) {
            val appCtx = context.applicationContext ?: context
            runCatching {
                val manager = AppWidgetManager.getInstance(appCtx)
                val component = ComponentName(appCtx, VpnStatusWidgetProvider::class.java)
                val ids = manager.getAppWidgetIds(component)
                if (ids.isEmpty()) return
                val views = buildRemoteViews(appCtx, snapshotOverride ?: OpsDeckVpnService.state.value)
                ids.forEach { manager.updateAppWidget(it, views) }
            }
        }

        private fun buildRemoteViews(context: Context, snapshot: VpnRuntimeSnapshot): RemoteViews {
            val fallbackName = if (snapshot.activeProfileName.isNotBlank()) {
                snapshot.activeProfileName
            } else {
                runCatching {
                    val s = com.opsdeck.app.model.AppContainer.get(context).securityPreferences.loadVpnSettings()
                    if (s.adBlockOnlyMode) "Ads only" else s.activeProfile?.name.orEmpty()
                }.getOrDefault("")
            }
            val (title, subtitle) = snapshot.onlyTexts(context) ?: formatWidgetStatus(snapshot, fallbackName)
            val isOn = snapshot.state == VpnConnectionState.CONNECTED || snapshot.state == VpnConnectionState.CONNECTING

            val views = RemoteViews(context.packageName, R.layout.widget_vpn_status)
            views.setTextViewText(R.id.vpn_widget_title, translated(context, title))
            views.setTextViewText(R.id.vpn_widget_subtitle, translated(context, subtitle))
            views.setTextViewText(
                R.id.vpn_widget_toggle,
                when {
                    snapshot.state == VpnConnectionState.CONNECTING || snapshot.phase != VpnPhase.USUAL -> "…"
                    snapshot.state == VpnConnectionState.CONNECTED -> context.getString(R.string.vpn_widget_action_on)
                    else -> context.getString(R.string.vpn_widget_action_connect)
                }
            )
            views.setInt(
                R.id.vpn_widget_toggle,
                "setBackgroundResource",
                if (isOn) R.drawable.bg_vpn_widget_btn_on else R.drawable.bg_vpn_widget_btn_off
            )
            views.setInt(
                R.id.vpn_widget_icon,
                "setColorFilter",
                when {
                    snapshot.state == VpnConnectionState.CONNECTING || snapshot.phase != VpnPhase.USUAL -> 0xFFF59E0B.toInt()
                    snapshot.state == VpnConnectionState.CONNECTED -> 0xFF22C55E.toInt()
                    snapshot.state == VpnConnectionState.ERROR -> 0xFFEF4444.toInt()
                    else -> 0xFF0A84FF.toInt()
                }
            )

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val openAppPi = PendingIntent.getActivity(
                context,
                9403,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.vpn_widget_info, openAppPi)
            views.setOnClickPendingIntent(R.id.vpn_widget_icon, openAppPi)

            // Never call VpnService.prepare() while drawing: for an approved app it takes the VPN slot from whatever VPN
            // is running. "Connect" goes to an invisible activity that asks for consent only when the user taps it.
            val needsAppForSetup = !isOn && runCatching {
                val settings = com.opsdeck.app.model.AppContainer.get(context).securityPreferences.loadVpnSettings()
                !TunnelRouter.hasReadyStartTarget(settings)
            }.getOrDefault(false)
            val togglePi = if (needsAppForSetup) {
                openAppPi
            } else if (!isOn) {
                PendingIntent.getActivity(
                    context,
                    9405,
                    Intent(context, VpnToggleActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(VpnToggleActivity.EXTRA_LAUNCH_SOURCE, VpnToggleActivity.SOURCE_WIDGET),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            } else {
                val toggleIntent = Intent(context, VpnWidgetToggleReceiver::class.java).apply {
                    action = ACTION_WIDGET_TOGGLE_VPN
                }
                PendingIntent.getBroadcast(
                    context,
                    9404,
                    toggleIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            views.setOnClickPendingIntent(R.id.vpn_widget_toggle, togglePi)

            return views
        }

        /** Fixed texts of [formatWidgetStatus]; anything else (server names, errors) is shown as it is. */
        internal val WIDGET_TEXTS: Map<String, Int> = mapOf(
            "VPN Off" to R.string.vpn_widget_status_off,
            "VPN problem" to R.string.vpn_widget_error,
            "Connecting…" to R.string.vpn_title_connecting,
            "Trying again soon…" to R.string.vpn_title_waiting,
            "Disconnecting…" to R.string.vpn_title_stopping,
            "AdBlock Active" to R.string.vpn_widget_adblock,
            "Ads only" to R.string.adb_only,
            "Direct internet (no VPN)" to R.string.vpn_widget_direct,
            "VPN Protected" to R.string.vpn_widget_protected,
            "VPN checking…" to R.string.vpn_widget_verifying,
            "VPN on, but no internet" to R.string.vpn_widget_no_traffic,
            "Tap Connect to start" to R.string.vpn_widget_subtitle_default,
            "Tap to inspect" to R.string.vpn_widget_inspect
        )

        private fun translated(context: Context, text: String): String =
            WIDGET_TEXTS[text]?.let { context.getString(it) } ?: text

        internal fun formatWidgetStatus(
            snapshot: VpnRuntimeSnapshot,
            fallbackProfileName: String
        ): Pair<String, String> {
            val shortName = (snapshot.activeProfileName.ifBlank { fallbackProfileName })
                .substringAfter("·")
                .trim()
                .ifBlank { snapshot.activeProfileName.ifBlank { fallbackProfileName } }
                .take(26)
            when (snapshot.phase) {
                VpnPhase.USUAL -> Unit
                VpnPhase.WAITING -> return "Trying again soon…" to shortName
                VpnPhase.STOPPING -> return "Disconnecting…" to shortName
            }
            return when (snapshot.state) {
                VpnConnectionState.CONNECTED -> {
                    if (snapshot.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) {
                        "AdBlock Active" to "Direct internet (no VPN)"
                    } else {
                        val sub = if (snapshot.lastDelayMs > 0L) "$shortName · ${snapshot.lastDelayMs}ms"
                        else shortName.ifBlank { "Xray-core active" }
                        VpnHealthPolicy.widgetConnectedTitle(snapshot.health) to sub
                    }
                }
                VpnConnectionState.CONNECTING -> "Connecting…" to shortName.ifBlank { "Starting Xray…" }
                VpnConnectionState.ERROR -> "VPN problem" to snapshot.statusMessage.ifBlank { "Tap to inspect" }
                VpnConnectionState.DISCONNECTED -> "VPN Off" to shortName.ifBlank { "Tap Connect to start" }
            }
        }
    }
}
