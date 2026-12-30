package com.opsdeck.app.work

import androidx.core.content.edit
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.opsdeck.app.MainActivity
import com.opsdeck.app.model.AiGatewayProbeEngine
import com.opsdeck.app.model.FleetDataRepository
import com.opsdeck.app.model.HealthStatus
import com.opsdeck.app.model.IncidentTriageEngine
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AiHealthAndSslWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val context = applicationContext
            SafeLog.init(context)
            val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
            val dedupPrefs = context.getSharedPreferences("ai_ssl_alert_dedup", Context.MODE_PRIVATE)
            val nowMs = System.currentTimeMillis()
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val interactive = pm?.isInteractive ?: true
            val deviceIdle = pm?.isDeviceIdleMode == true
            val lowPower = prefs.loadVpnSettings().lowPowerBatteryMode
            val vpnProbeActive = com.opsdeck.app.vpn.OpsDeckVpnService.isProbeOrFailoverActive
            val decision = FleetSyncBatteryPolicy.evaluate(
                nowMs = nowMs,
                lastSuccessMs = dedupPrefs.getLong(KEY_LAST_SUCCESS_MS, 0L),
                interactive = interactive,
                deviceIdle = deviceIdle,
                lowPower = lowPower,
                vpnProbeActive = vpnProbeActive,
                maxSkipAgeMs = FleetSyncBatteryPolicy.DEFAULT_AI_SSL_MAX_SKIP_AGE_MS,
                osPowerSaveMode = pm?.isPowerSaveMode == true
            )
            if (decision != FleetSyncBatteryPolicy.Decision.RUN) {
                SafeLog.d("AiHealthAndSslWorker", "Skipping periodic AI/SSL check: decision=$decision interactive=$interactive idle=$deviceIdle lowPower=$lowPower vpnProbe=$vpnProbeActive")
                return@withContext Result.success()
            }
            val nodes = FleetDataRepository.loadSavedNodes(context)
            val gateway = com.opsdeck.app.config.AppCatalog.current.aiGateway
            val aiConfigured = gateway.liteLlm.hostname.isNotBlank() || gateway.liteLlm.fallbackHosts.isNotEmpty() ||
                gateway.ollama.hostname.isNotBlank() || gateway.ollama.fallbackHosts.isNotEmpty()
            if (!aiConfigured && !AiGatewayProbeEngine.hasDomainsToCheck(nodes)) {
                return@withContext Result.success()
            }

            val workerRoutingMode = com.opsdeck.app.model.SshRuntimeContext.normalizeRoutingMode(prefs.routingMode)
            com.opsdeck.app.model.SshRuntimeContext.ensureInitialized(context, workerRoutingMode)
            com.opsdeck.app.model.AppContainer.get(context).ssh.loadIdentity()
            val aiStatus = if (aiConfigured) {
                com.opsdeck.app.model.SshRuntimeContext.withRoutingMode(workerRoutingMode) {
                    AiGatewayProbeEngine.probeAiGatewayHealth(nodes, context)
                }
            } else {
                com.opsdeck.app.model.AiGatewayStatus()
            }
            if (aiConfigured) FleetDataRepository.saveAiGatewayCache(context, aiStatus)

            if (aiConfigured && aiStatus.overallStatus != HealthStatus.HEALTHY) {
                val aiSig = "${aiStatus.overallStatus}|${aiStatus.liteLlmStatus}|${aiStatus.ollamaStatus}"
                val prevAiSig = dedupPrefs.getString("last_ai_alert_sig", null)
                if (prefs.backgroundNotificationsEnabled && aiSig != prevAiSig) {
                    val posted = postNotification(
                        context = context,
                        title = "AI Gateway Status Degraded",
                        message = "LiteLLM: ${aiStatus.liteLlmStatus} (${aiStatus.liteLlmLatencyMs}ms) • Ollama: ${aiStatus.ollamaStatus} (${aiStatus.ollamaLatencyMs}ms)",
                        notificationId = 8801,
                        opens = MainActivity.ServerPage.SERVICES
                    )
                    if (posted) {
                        dedupPrefs.edit { putString("last_ai_alert_sig", aiSig) }
                    }
                }
            } else {
                dedupPrefs.edit { remove("last_ai_alert_sig") }
            }

            val sslCerts = AiGatewayProbeEngine.fetchSslCertificates(
                customDomains = AiGatewayProbeEngine.nodeDomains(nodes),
                known = FleetDataRepository.getSslCertificatesCache(context)
            )
            FleetDataRepository.saveSslCertificatesCache(context, sslCerts)

            val snoozedUntil = IncidentTriageEngine.parseSnoozedJson(prefs.dismissedAlertsJson)
            val alertCerts = sslCerts.filter {
                (!it.isReachable || !it.isTrustedChain || it.remainingDays < 14) &&
                    !it.maybeNoWebsite && !IncidentTriageEngine.isHiddenByUser(it, snoozedUntil, System.currentTimeMillis())
            }
            if (alertCerts.isNotEmpty()) {
                val certAlerts = alertCerts.map {
                    when {
                        !it.isReachable -> "${it.domain} (unreachable)"
                        !it.isTrustedChain -> "${it.domain} (untrusted TLS)"
                        else -> "${it.domain} (${it.remainingDays}d)"
                    }
                }
                val domainsList = certAlerts.joinToString(", ")
                val toldBefore = dedupPrefs.getString("last_ssl_alert_sig", null).orEmpty().split(", ")
                // One less is no news: the others were told before
                if (toldBefore.containsAll(certAlerts)) {
                    dedupPrefs.edit { putString("last_ssl_alert_sig", domainsList) }
                } else if (prefs.backgroundNotificationsEnabled) {
                    val posted = postNotification(
                        context = context,
                        title = "WARNING: SSL Certificate Issue",
                        message = "SSL Certificate alerts (<14d expiry, untrusted chain, or unreachable): $domainsList",
                        notificationId = SSL_NOTIFICATION_ID
                    )
                    if (posted) {
                        dedupPrefs.edit { putString("last_ssl_alert_sig", domainsList) }
                    }
                }
            } else {
                if (dedupPrefs.contains("last_ssl_alert_sig")) {
                    (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(SSL_NOTIFICATION_ID)
                }
                dedupPrefs.edit { remove("last_ssl_alert_sig") }
            }

            val finishedAtMs = System.currentTimeMillis()
            dedupPrefs.edit { putLong(KEY_LAST_SUCCESS_MS, finishedAtMs) }
            Result.success(
                workDataOf(
                    "timestamp_ms" to finishedAtMs,
                    "active_models" to aiStatus.activeModelCount,
                    "expiring_certs" to alertCerts.size
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w("AiHealthAndSslWorker", "doWork", e)
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        } finally {
            // Nobody is looking at the app: an idle session would keep waking the radio with keepalives
            val ssh = com.opsdeck.app.model.AppContainer.get(applicationContext).ssh
            if (!ssh.isAppInForeground) ssh.sessions.disconnectIdleBackgroundSessions("worker_done")
        }
    }

    private fun postNotification(
        context: Context,
        title: String,
        message: String,
        notificationId: Int,
        opens: MainActivity.ServerPage = MainActivity.ServerPage.ALERTS
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val channelId = "ai_ssl_health_alerts"
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "AI Gateway & SSL Expiry Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "System notifications for AI Gateway latency and SSL certificate expiration warnings"
            }
            notificationManager.createNotificationChannel(channel)
        }

        val openIntent = PendingIntent.getActivity(
            context,
            notificationId,
            MainActivity.pageIntent(context, opens).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return try {
            val notification = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .build()

            notificationManager.notify(notificationId, notification)
            true
        } catch (e: SecurityException) {
            SafeLog.w("AiHealthAndSslWorker", "postNotification", e)
            false
        }
    }

    companion object {
        internal const val KEY_LAST_SUCCESS_MS = "last_ai_ssl_success_ms"
        private const val SSL_NOTIFICATION_ID = 8802
    }
}
