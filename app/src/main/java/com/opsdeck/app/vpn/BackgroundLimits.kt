package com.opsdeck.app.vpn

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.opsdeck.app.model.SafeLog

/** What the phone may do to the app while the screen is off. */
internal data class BackgroundLimits(
    /** The user or the phone forbids background use, so the VPN can end as soon as the app is left. */
    val isBackgroundBlocked: Boolean = false,
    /** The usual battery saving of Android applies. */
    val isBatteryLimited: Boolean = false
) {
    /** Opens the page where this can be changed; some phones do not have the first one. */
    fun openSettings(context: Context) {
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        val pages = if (isBackgroundBlocked || !isBatteryLimited) listOf(details)
        else listOf(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), details)
        for (page in pages) {
            val opened = runCatching { context.startActivity(page) }.onFailure { SafeLog.d("BackgroundLimits", "${page.action}: ${it.message}") }
            if (opened.isSuccess) return
        }
    }

    companion object {
        /** How long the VPN page says that Android ended the app. */
        private const val NOTICE_MS = 3 * 24 * 3_600_000L

        fun read(context: Context): BackgroundLimits {
            val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            return BackgroundLimits(
                isBackgroundBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && manager?.isBackgroundRestricted == true,
                isBatteryLimited = power?.isIgnoringBatteryOptimizations(context.packageName) == false
            )
        }

        /** The last time Android ended the app with the VPN on, if that is recent and the user has not hidden it. */
        fun recentEnd(events: List<VpnEvent>, hiddenAtMs: Long, nowMs: Long): VpnEvent? = events.firstOrNull {
            it.kind == VpnEventKind.APP_ENDED && it.timestampMs > hiddenAtMs && nowMs - it.timestampMs < NOTICE_MS
        }
    }
}
