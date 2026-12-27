package com.opsdeck.app.vpn

import android.content.Context
import android.os.Build
import com.opsdeck.app.model.AppVersion
import com.opsdeck.app.model.LogRedactor
import com.opsdeck.app.model.SafeLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Text file for finding out why the VPN stopped. Server addresses, passwords and the user's own site lists stay out. */
internal object VpnReport {
    private const val MAX_LOG_LINES = 120
    private val IPV6 = Regex("(?i)(?<![0-9a-z:])(?:[0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}(?![0-9a-z:])")

    fun fileName(nowMs: Long): String = "opsdeck-vpn-report-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(nowMs))}.txt"

    fun build(context: Context, settings: VpnSettings, limits: BackgroundLimits, nowMs: Long = System.currentTimeMillis()): String {
        val running = OpsDeckVpnService.state.value
        val body = buildString {
            appendLine("OpsDeck VPN report")
            appendLine("Made: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(nowMs))}")
            appendLine("App: ${AppVersion.getCurrentVersion(context)}")
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Background use blocked: ${limits.isBackgroundBlocked}")
            appendLine("Battery limits apply: ${limits.isBatteryLimited}")
            appendLine()
            appendLine("== Now ==")
            appendLine("State: ${running.state}, traffic: ${running.health}")
            appendLine("Server: ${running.activeProfileName}")
            appendLine("Message: ${running.statusMessage}")
            if (running.routesDown.isNotEmpty()) appendLine("Routes without connection: ${running.routesDown}")
            running.standIns.forEach { appendLine("Stand-in: ${it.kind} (${it.country}) goes through ${it.via}") }
            appendLine()
            appendLine("== Settings ==")
            appendLine("Servers: ${settings.profiles.size}, rule: ${settings.switchRule} ${settings.preferredCountryCode}".trimEnd())
            appendLine("Test every: ${settings.autoCheckIntervalMinutes} min (-1 = on disconnect, -2 = never)")
            appendLine("Mode: ${settings.tunnelMode}, ads only: ${settings.adBlockOnlyMode}, MTU: ${settings.tunMtu}")
            appendLine("Routing: ${settings.defaultRoutingMode}, apps: ${settings.perAppMode} (${settings.selectedAppPackages.size})")
            appendLine("Different routes: ${settings.trafficRoutesEnabled} ${settings.trafficRoutes.orEmpty().map { "${it.kind}=${it.target.ifEmpty { "-" }}" }}, rest direct: ${settings.sendsRestDirect}, only chosen countries: ${settings.onlyChosenCountries}, place: ${settings.activePlace}")
            appendLine("Ad blocking: ${settings.adBlockEnabled}, low power: ${settings.lowPowerBatteryMode}, start on boot: ${settings.autoConnectOnBoot}")
            appendLine()
            val events = VpnEventTimeline.events.value
            appendLine("== Events, newest first (${events.size}) ==")
            events.forEach { ev ->
                appendLine("${SafeLog.formatTimestamp(ev.timestampMs)} [${ev.kind.label}] ${ev.profileName} ${ev.detail}".replace(Regex(" +"), " ").trimEnd())
            }
            appendLine()
            appendLine("== App log, oldest first ==")
            SafeLog.recentEntries(MAX_LOG_LINES).forEach { appendLine(it.formattedLine()) }
        }
        return hideAddresses(body, settings)
    }

    /** The general masks only know usual host names, so the addresses of the saved servers are removed by name as well. */
    internal fun hideAddresses(text: String, settings: VpnSettings): String {
        val own = settings.profiles.flatMap { profile ->
            val parsed = XrayConfigBuilder.parseProxyUri(profile.vlessUri)
            listOfNotNull(parsed?.address, parsed?.sni, parsed?.hostHeader, profile.cdnAddressOverride, profile.nodeHostname)
        }.map { it.trim().trim('[', ']') }.filter { it.length > 3 }.distinct().sortedByDescending { it.length }
        val withoutOwn = own.fold(text) { out, address -> out.replace(address, "[server]", ignoreCase = true) }
        return LogRedactor.redactForLog(IPV6.replace(withoutOwn) { if (it.value.contains("::") || it.value.count { c -> c == ':' } >= 5) "[ipv6]" else it.value })
    }
}
