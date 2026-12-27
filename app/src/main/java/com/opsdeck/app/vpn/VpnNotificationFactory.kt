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

    fun shortRoutingLabel(routingMode: VpnRoutingMode): String =
        if (OpsDeckVpnService.activeLocalHttpProxy.restDirect) "Chosen routes" else routingMode.shortLabel

    fun buildForegroundNotification(
        context: Context,
        profileName: String,
        routingMode: VpnRoutingMode,
        adBlockOn: Boolean,
        lowPower: Boolean
    ): Notification {
        val subMeta = buildString {
            append(shortRoutingLabel(routingMode))
            if (adBlockOn) append(" · AdBlock")
            if (lowPower) append(" · Eco")
        }
        return build(
            context = context,
            title = profileName,
            subText = subMeta,
            contentText = "Connected · Monitoring Proxy & Direct traffic"
        )
    }

    fun build(
        context: Context,
        title: String,
        subText: String,
        contentText: String,
        inboxLines: List<String> = emptyList()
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
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setColor(0xFF0A84FF.toInt())
            .setContentTitle(title)
            .setSubText(subText)
            .setContentText(contentText)
            .setShowWhen(false)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(0, "Disconnect", stopIntent)
        if (inboxLines.isNotEmpty()) {
            val style = NotificationCompat.InboxStyle()
            inboxLines.forEach { style.addLine(it) }
            builder.setStyle(style)
        }
        return builder.build()
    }

    fun postConsentRequiredNotification(context: Context) =
        postToggleNotification(context, CONSENT_NOTIFICATION_ID, "VPN consent required", "Tap to grant Android VPN permission and connect.")

    /** The VPN ended although the user did not turn it off. Without this it would only show inside the app. */
    fun postVpnStoppedNotification(context: Context, reason: String) =
        postToggleNotification(context, STOPPED_NOTIFICATION_ID, "VPN is off", "Tap to connect again. $reason")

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
