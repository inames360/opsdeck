package com.opsdeck.app.model

import androidx.compose.runtime.Immutable
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Calendar
import java.util.TimeZone

/** One VPN network as Android's ConnectivityManager reports it (addresses without prefix, routes as `addr/len`). */
data class VpnLinkSnapshot(
    val addresses: List<String>,
    val routes: List<String>,
    val domains: String?
)

enum class TailscaleConnState(val label: String) {
    NOT_INSTALLED("Not installed"),
    STOPPED("Disconnected"),
    CONNECTED("Connected"),
    OTHER_VPN_ACTIVE("Paused by another VPN")
}

/**
 * What OpsDeck can see of the Tailscale app from outside it. Read-only: OpsDeck never starts, stops or replaces
 * Tailscale, and Android runs one VPN at a time, so Tailscale and OpsDeck's own VPN cannot be up together.
 */
@Immutable
data class TailscaleLocalStatus(
    val installed: Boolean = false,
    val state: TailscaleConnState = TailscaleConnState.NOT_INSTALLED,
    val ipv4: String = "",
    val ipv6: String = "",
    /** MagicDNS suffix such as `tail1234.ts.net`, read from the VPN's DNS search domains; blank when MagicDNS is off. */
    val tailnetDnsName: String = "",
    /** Inferred from the VPN's routes: true when public Internet addresses are routed into Tailscale. */
    val exitNodeInUse: Boolean = false,
    /** True when OpsDeck's own VPN is the active VPN. */
    val opsDeckVpnActive: Boolean = false
)

/** Device counts from the Tailscale API (`GET /tailnet/{tailnet}/devices`); needs an API token or OAuth `devices:core:read`. */
@Immutable
data class TailscalePeerSummary(
    val online: Int,
    val total: Int,
    val tailnetDnsName: String
)

object TailscaleStatusParser {
    const val TAILSCALE_PACKAGE = "com.tailscale.ipn"

    /** A device counts as online when the API says it is connected, or it was seen within this window. */
    const val ONLINE_WINDOW_MS = 5 * 60_000L

    private val PROBE_PUBLIC_IPV4 = listOf("1.1.1.1", "8.8.8.8")
    private val ISO_UTC = Regex("""^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.\d+)?Z$""")

    /** Tailscale node addresses live in CGNAT `100.64.0.0/10`. */
    fun isTailscaleIpv4(address: String): Boolean {
        val octets = parseIpv4(address) ?: return false
        return octets[0] == 100 && octets[1] in 64..127
    }

    /** Tailscale node addresses live in `fd7a:115c:a1e0::/48`. */
    fun isTailscaleIpv6(address: String): Boolean {
        val clean = address.substringBefore('%').trim()
        if (!clean.contains(':') || clean.any { !(it.isLetterOrDigit() || it == ':' || it == '.') }) return false
        val bytes = runCatching { InetAddress.getByName(clean) }.getOrNull()
            ?.takeIf { it is Inet6Address }?.address ?: return false
        val prefix = byteArrayOf(0xfd.toByte(), 0x7a, 0x11, 0x5c, 0xa1.toByte(), 0xe0.toByte())
        return prefix.indices.all { bytes[it] == prefix[it] }
    }

    /** Picks the MagicDNS suffix (`*.ts.net`) from a space-separated search-domain list. */
    fun tailnetFromDomains(domains: String?): String =
        domains.orEmpty()
            .split(' ', ',')
            .map { it.trim().trimEnd('.').lowercase() }
            .firstOrNull { it.endsWith(".ts.net") }
            .orEmpty()

    /** True when any IPv4 route sends a public address into the VPN, which on Tailscale means an exit node is in use. */
    fun routesCoverPublicInternet(routes: List<String>): Boolean =
        routes.any { route -> PROBE_PUBLIC_IPV4.any { ipv4RouteContains(route, it) } }

    internal fun ipv4RouteContains(route: String, address: String): Boolean {
        val dest = parseIpv4(route.substringBefore('/')) ?: return false
        val len = route.substringAfter('/', "32").toIntOrNull()?.takeIf { it in 0..32 } ?: return false
        val target = parseIpv4(address) ?: return false
        if (len == 0) return true
        val mask = (-1L shl (32 - len)) and 0xFFFFFFFFL
        return (toLong(dest) and mask) == (toLong(target) and mask)
    }

    fun evaluate(installed: Boolean, vpnLinks: List<VpnLinkSnapshot>, opsDeckVpnActive: Boolean): TailscaleLocalStatus {
        val link = vpnLinks.firstOrNull { l -> l.addresses.any { isTailscaleIpv4(it) || isTailscaleIpv6(it) } }
        if (link != null) {
            return TailscaleLocalStatus(
                // Seeing a Tailscale address proves the app is there even if package visibility hides it.
                installed = true,
                state = TailscaleConnState.CONNECTED,
                ipv4 = link.addresses.firstOrNull { isTailscaleIpv4(it) }.orEmpty(),
                ipv6 = link.addresses.firstOrNull { isTailscaleIpv6(it) }?.substringBefore('%').orEmpty(),
                tailnetDnsName = tailnetFromDomains(link.domains),
                exitNodeInUse = routesCoverPublicInternet(link.routes),
                opsDeckVpnActive = false
            )
        }
        val state = when {
            !installed -> TailscaleConnState.NOT_INSTALLED
            opsDeckVpnActive || vpnLinks.isNotEmpty() -> TailscaleConnState.OTHER_VPN_ACTIVE
            else -> TailscaleConnState.STOPPED
        }
        return TailscaleLocalStatus(installed = installed, state = state, opsDeckVpnActive = opsDeckVpnActive)
    }

    /** Counts devices from a `GET /api/v2/tailnet/{tailnet}/devices` body. Malformed bodies count as zero devices. */
    fun summarizeDevices(json: String, nowMs: Long): TailscalePeerSummary {
        val root = runCatching { JsonParser.parseString(json) }.getOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject
        val devices = root?.get("devices")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }
            .orEmpty()
        val online = devices.count { d ->
            val connected = d.get("connectedToControl").asBooleanOrNull()
            connected ?: run {
                val seen = parseIsoUtcMs(d.get("lastSeen").asStringOrNull().orEmpty())
                seen != null && nowMs - seen in 0..ONLINE_WINDOW_MS
            }
        }
        val tailnet = devices.asSequence()
            .map { it.get("name").asStringOrNull().orEmpty().trimEnd('.').lowercase() }
            .firstOrNull { it.endsWith(".ts.net") && it.contains('.') }
            ?.substringAfter('.')
            .orEmpty()
        return TailscalePeerSummary(online = online, total = devices.size, tailnetDnsName = tailnet)
    }

    /** Parses `2026-01-02T03:04:05Z` (optionally with fractional seconds) to epoch ms, or null. */
    fun parseIsoUtcMs(value: String): Long? {
        val m = ISO_UTC.matchEntire(value.trim()) ?: return null
        val (y, mo, d, h, mi, s) = m.destructured
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).run {
            clear()
            set(y.toInt(), mo.toInt() - 1, d.toInt(), h.toInt(), mi.toInt(), s.toInt())
            timeInMillis
        }
    }

    private fun JsonElement?.asBooleanOrNull(): Boolean? =
        this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    private fun JsonElement?.asStringOrNull(): String? =
        this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun parseIpv4(address: String): IntArray? {
        val parts = address.trim().split('.')
        if (parts.size != 4) return null
        val octets = parts.map { p -> p.toIntOrNull()?.takeIf { it in 0..255 && p.isNotEmpty() } ?: return null }
        return octets.toIntArray()
    }

    private fun toLong(octets: IntArray): Long =
        octets.fold(0L) { acc, o -> (acc shl 8) or o.toLong() }
}
