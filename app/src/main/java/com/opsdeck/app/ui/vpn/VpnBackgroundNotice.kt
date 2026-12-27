package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.BackgroundLimits
import com.opsdeck.app.vpn.VpnEventTimeline
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Read again whenever the user comes back, for example from the system settings. */
@Composable
internal fun rememberBackgroundLimits(): BackgroundLimits {
    val context = LocalContext.current
    var limits by remember { mutableStateOf(BackgroundLimits()) }
    LifecycleResumeEffect(context) {
        limits = BackgroundLimits.read(context)
        onPauseOrDispose { }
    }
    return limits
}

/** On the VPN page only when it matters: the phone forbids background use, or it did end the VPN not long ago. */
@Composable
internal fun VpnBackgroundNotice() {
    val context = LocalContext.current
    val limits = rememberBackgroundLimits()
    val events by VpnEventTimeline.events.collectAsStateWithLifecycle()
    val hiddenAtMs by VpnEventTimeline.noticeHiddenAtMs.collectAsStateWithLifecycle()
    val ended = BackgroundLimits.recentEnd(events, hiddenAtMs, System.currentTimeMillis())
    if (!limits.isBackgroundBlocked && ended == null) return
    AppCard {
        Text(
            text = stringResource(if (limits.isBackgroundBlocked) R.string.vpn_background_blocked_title else R.string.vpn_background_ended_title),
            style = MaterialTheme.typography.titleSmall,
            color = AppColors.warning
        )
        Text(
            text = when {
                limits.isBackgroundBlocked -> stringResource(R.string.vpn_background_blocked_body)
                ended != null -> stringResource(
                    if (limits.isBatteryLimited) R.string.vpn_background_ended_body else R.string.vpn_background_ended_body_autostart,
                    SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(ended.timestampMs))
                )
                else -> ""
            },
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!limits.isBackgroundBlocked) {
                TextButton(onClick = { VpnEventTimeline.hideEndedNotice() }) { Text(stringResource(R.string.vpn_background_hide)) }
            }
            OutlinedButton(onClick = { limits.openSettings(context) }) { Text(stringResource(R.string.vpn_battery_limit_open)) }
        }
    }
}
