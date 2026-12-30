package com.opsdeck.app.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.opsdeck.app.MainActivity
import com.opsdeck.app.R

/**
 * Dedicated notification builder for [OpsDeckVpnService] foreground & live-metrics notifications.
 */
internal object VpnNotificationFactory {

    const val CHANNEL_ID = "opsdeck_xray_vpn_channel"
    const val NOTIFICATION_ID = 9401
    const val CONSENT_NOTIFICATION_ID = 9402
    const val STOPPED_NOTIFICATION_ID = 9403

    /** Removes the live-metrics card ([NOTIFICATION_ID], re-posted by VpnTrafficMonitor) after the tunnel stops. */
    fun cancelLiveMetricsNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.cancel(NOTIFICATION_ID) }
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "OpsDeck Xray VPN Tunnel",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent notification while the built-in Xray-core VPN tunnel is active."
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    /**
     * The card of a running tunnel: a line for the VPN and a line for what goes direct. It names no server and no route;
     * the app has those.
     */
    fun buildForegroundNotification(
        context: Context,
        tunnel: VpnRuntimeSnapshot,
        /** Null = no speed in the notification. */
        speed: VpnServiceRuntimeSupport.TrafficNotificationPayload? = null
    ): Notification {
        val isAdsOnly = tunnel.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
        val vpn = if (tunnel.isPartlyDown) context.getString(R.string.vpn_notif_partly_down) else "VPN"
        return build(
            context = context,
            title = if (isAdsOnly) context.getString(R.string.vpn_title_adonly) else listOfNotNull(vpn, speed?.vpn).joinToString(" "),
            contentText = when {
                speed != null -> "${context.getString(R.string.vpn_notif_direct)} ${speed.direct}"
                isAdsOnly -> ""
                tunnel.carriesOnly?.isEmpty() == true -> context.getString(R.string.vpn_only_none)
                else -> context.getString(R.string.vpn_notif_connected)
            }
        )
    }

    fun build(
        context: Context,
        title: String,
        contentText: String
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            context,
            1,
            Intent(context, OpsDeckVpnService::class.java).setAction(OpsDeckVpnService.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setColor(0xFF0A84FF.toInt())
            .setContentTitle(title)
            .setContentText(contentText)
            .setShowWhen(false)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(0, context.getString(R.string.vpn_notif_disconnect), stopIntent)
            .build()
    }

    fun postConsentRequiredNotification(context: Context) =
        postToggleNotification(context, CONSENT_NOTIFICATION_ID, context.getString(R.string.vpn_notif_allow), context.getString(R.string.vpn_notif_allow_hint))

    /** The VPN ended although the user did not turn it off. Without this it would only show inside the app. */
    fun postVpnStoppedNotification(context: Context, reason: String) =
        postToggleNotification(context, STOPPED_NOTIFICATION_ID, context.getString(R.string.vpn_notif_off), "$reason ${context.getString(R.string.vpn_notif_tap_connect)}")

    /** Both offer to connect, so they must be gone once the VPN is started or stopped another way. */
    fun cancelConnectNotifications(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.cancel(STOPPED_NOTIFICATION_ID)
            nm.cancel(CONSENT_NOTIFICATION_ID)
        }
    }

    /** Posts a dismissible notification whose tap launches [VpnToggleActivity], which also asks for VPN consent. */
    private fun postToggleNotification(context: Context, id: Int, title: String, text: String) {
        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val consentIntent = Intent(context, VpnToggleActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(VpnToggleActivity.EXTRA_LAUNCH_SOURCE, VpnToggleActivity.SOURCE_NOTIFICATION)
        }
        val pi = PendingIntent.getActivity(
            context,
            id,
            consentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setColor(0xFF0A84FF.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(id, notif) }
    }
}
