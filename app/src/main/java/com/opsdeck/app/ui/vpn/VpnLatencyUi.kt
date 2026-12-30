package com.opsdeck.app.ui.vpn

import com.opsdeck.app.R
import androidx.compose.ui.res.stringResource
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import com.opsdeck.app.ui.components.AppMessenger
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.textOnTint
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.VpnLatencyHistoryStore
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.XrayCoreBridge
import com.opsdeck.app.vpn.carriesOnly
import com.opsdeck.app.vpn.info
import com.opsdeck.app.vpn.routeWays
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val STALE_AFTER_MS = 24 * 60 * 60_000L

/** Short age such as "5m", "3h" or "2d"; null for a result from the last minute or without a time. */
internal fun latencyAge(checkedAtMs: Long, nowMs: Long): String? {
    if (checkedAtMs <= 0L) return null
    val minutes = (nowMs - checkedAtMs) / 60_000L
    return when {
        minutes < 1 -> null
        minutes < 60 -> "${minutes}m"
        minutes < 24 * 60 -> "${minutes / 60}h"
        else -> "${minutes / (24 * 60)}d"
    }
}

/** Last speed result with its age. A result older than a day is shown without a verdict colour. */
@Composable
internal fun VpnLatencyText(profile: VpnProfile, nowMs: Long = System.currentTimeMillis()) {
    val delayMs = profile.lastRealDelayMs
    val isDown = delayMs == VpnServerSwitchEngine.DELAY_UNREACHABLE
    if (delayMs <= 0L && !isDown) return
    val age = latencyAge(profile.lastDelayCheckedAtMs, nowMs)
    val isStale = nowMs - profile.lastDelayCheckedAtMs > STALE_AFTER_MS
    val level = when {
        isStale -> StatusLevel.UNKNOWN
        isDown -> StatusLevel.CRITICAL
        delayMs < 180L -> StatusLevel.OK
        delayMs < 350L -> StatusLevel.WARNING
        else -> StatusLevel.CRITICAL
    }
    Column(horizontalAlignment = Alignment.End) {
        Text(
            text = if (isDown) stringResource(R.string.vpn_down) else "$delayMs ms",
            style = MaterialTheme.typography.labelLarge,
            color = level.textOnTint(),
            maxLines = 1
        )
        if (age != null) Text(age, style = MaterialTheme.typography.labelSmall, color = AppColors.textMuted, maxLines = 1)
    }
}

/**
 * Where nothing uses the main server, its delay says nothing. This tests the servers that carry the traffic now:
 * "AI · United States 1: 180 ms". The second value is false when one of them does not answer.
 */
internal suspend fun testServersInUse(context: Context, settings: VpnSettings, tunnel: VpnRuntimeSnapshot): Pair<String, Boolean> {
    val main = settings.profiles.find { it.id == tunnel.activeProfileId } ?: settings.activeProfile
    val inUse = tunnel.carriesOnly.orEmpty().mapNotNull { kind ->
        val options = main?.let { settings.routeWays(kind, it) }?.options.orEmpty().map { it.server }
        val standIn = tunnel.standIns.find { it.kind == kind }?.via
        (options.find { VpnServerSwitchEngine.inferCountryCode(it) == standIn } ?: options.firstOrNull())?.let { kind to it }
    }
    if (inUse.isEmpty()) return context.getString(R.string.vpn_only_none) to false
    val now = System.currentTimeMillis()
    val measured = withContext(Dispatchers.IO) {
        val networks = phoneNetworks(context)
        XrayCoreBridge.initCoreEnv(context.filesDir.absolutePath)
        VpnServerSwitchEngine.probeProfilesRealDelay(inUse.map { it.second }.distinctBy { it.id }, settings.probeTestUrl).also { results ->
            // Without internet every server fails, which says nothing about them
            if (results.values.none { it > 0L } && !hasInternet(context)) return@also
            if (phoneNetworks(context) != networks) return@also
            VpnLatencyHistoryStore.recordBatch(context, results, now)
            AppContainer.get(context).securityPreferences.updateVpnSettings { cur ->
                cur.copy(profiles = cur.profiles.map { p -> results[p.id]?.let { p.copy(lastRealDelayMs = it, lastDelayCheckedAtMs = now) } ?: p })
            }
        }
    }
    val lines = inUse.map { (kind, server) ->
        val ms = measured[server.id] ?: VpnServerSwitchEngine.DELAY_UNREACHABLE
        "${context.getString(kind.info.titleRes)} · ${server.name}: ${if (ms > 0L) "$ms ms" else context.getString(R.string.vpn_fix_unreachable)}"
    }
    return lines.joinToString("\n") to inUse.all { (measured[it.second.id] ?: 0L) > 0L }
}

/** Tests every server and reports the result; the switch rule may then move a running VPN to a better server. */
internal fun runLatencyTest(vpnViewModel: VpnViewModel, context: Context, messenger: AppMessenger?) {
    vpnViewModel.probeAllServersRealDelay(applyRuleIfConnected = true) { reachable, total, decision ->
        val msg = when {
            total == 0 -> context.getString(R.string.vpn_test_none)
            decision != null && decision.shouldSwitch && decision.targetProfile != null ->
                context.getString(R.string.vpn_test_switched, reachable, total, decision.reason)
            reachable == 0 && VpnServerSwitchEngine.lastProbeError.isNotBlank() ->
                context.getString(R.string.vpn_test_failed, total, VpnServerSwitchEngine.lastProbeError.take(90))
            else -> context.getString(R.string.vpn_test_done, reachable, total)
        }
        messenger.notify(context, msg, if (reachable > 0) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING)
    }
}
