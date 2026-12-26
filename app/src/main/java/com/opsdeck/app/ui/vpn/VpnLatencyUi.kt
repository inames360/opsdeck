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
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerSwitchEngine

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
