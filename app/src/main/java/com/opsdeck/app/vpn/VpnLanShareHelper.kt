package com.opsdeck.app.vpn

import androidx.compose.runtime.Immutable
import java.net.Inet4Address
import java.net.NetworkInterface

enum class LanInterfaceKind(val label: String) {
    HOTSPOT("Hotspot"),
    USB_TETHER("USB Tether"),
    ETHERNET("Ethernet"),
    WIFI_LAN("Wi-Fi / LAN")
}

@Immutable
data class LanShareAddress(
    val ip: String,
    val interfaceName: String,
    val kind: LanInterfaceKind
)

internal data class RawInterfaceAddress(
    val interfaceName: String,
    val ip: String,
    val isUp: Boolean = true,
    val isLoopback: Boolean = false
)

/**
 * Discovers local RFC1918 IPv4 addresses suitable for sharing the local SOCKS5/HTTP proxy
 * over a Wi-Fi hotspot, USB tether, Ethernet, or LAN connection.
 */
object VpnLanShareHelper {

    private val EXCLUDED_EXACT = setOf("lo")
    private val EXCLUDED_PREFIXES = listOf(
        "tun", "xray", "utun", "wg", "tailscale",
        "rmnet", "v4-rmnet", "ccmni", "pdp", "wwan", "clat", "dummy"
    )
    private val HOTSPOT_IFACE_PREFIXES = listOf("ap", "swlan", "softap", "p2p")
    private val HOTSPOT_WLAN_REGEX = Regex("""^wlan[1-3](?:[._-].*)?$""")
    private val HOTSPOT_IP_PREFIXES = listOf("192.168.43.", "192.168.137.", "172.20.10.")
    private val USB_TETHER_PREFIXES = listOf("rndis", "usb", "ncm", "bt-pan")
    private val ETHERNET_PREFIXES = listOf("eth", "en")

    fun discoverShareableAddresses(): List<LanShareAddress> {
        val raw = runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            buildList {
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    val isUp = runCatching { iface.isUp }.getOrDefault(false)
                    val isLoopback = runCatching { iface.isLoopback }.getOrDefault(true)
                    val name = iface.name.orEmpty()
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address) {
                            add(
                                RawInterfaceAddress(
                                    interfaceName = name,
                                    ip = addr.hostAddress.orEmpty(),
                                    isUp = isUp,
                                    isLoopback = isLoopback
                                )
                            )
                        }
                    }
                }
            }
        }.getOrDefault(emptyList())
        return classifyAndSortAddresses(raw)
    }

    internal fun classifyAndSortAddresses(raw: List<RawInterfaceAddress>): List<LanShareAddress> {
        val candidates = ArrayList<LanShareAddress>(raw.size)
        for (entry in raw) {
            if (!entry.isUp || entry.isLoopback) continue
            val iface = entry.interfaceName.trim().lowercase()
            if (iface.isEmpty() || isExcludedInterface(iface)) continue
            val ip = entry.ip.trim()
            if (!isRfc1918Ipv4(ip)) continue
            candidates.add(
                LanShareAddress(
                    ip = ip,
                    interfaceName = entry.interfaceName.trim(),
                    kind = classifyInterface(iface, ip)
                )
            )
        }
        return candidates
            .sortedWith(compareBy({ it.kind.ordinal }, { it.interfaceName.lowercase() }, { it.ip }))
            .distinctBy { it.ip }
    }

    private fun isExcludedInterface(ifaceLower: String): Boolean =
        ifaceLower in EXCLUDED_EXACT || EXCLUDED_PREFIXES.any { ifaceLower.startsWith(it) }

    private fun classifyInterface(ifaceLower: String, ip: String): LanInterfaceKind = when {
        HOTSPOT_IFACE_PREFIXES.any { ifaceLower.startsWith(it) } ||
            HOTSPOT_WLAN_REGEX.matches(ifaceLower) ||
            HOTSPOT_IP_PREFIXES.any { ip.startsWith(it) } -> LanInterfaceKind.HOTSPOT
        USB_TETHER_PREFIXES.any { ifaceLower.startsWith(it) } -> LanInterfaceKind.USB_TETHER
        ETHERNET_PREFIXES.any { ifaceLower.startsWith(it) } -> LanInterfaceKind.ETHERNET
        else -> LanInterfaceKind.WIFI_LAN
    }

    internal fun isRfc1918Ipv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0..3) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return false
            val v = part.toInt()
            if (v !in 0..255) return false
            octets[i] = v
        }
        val a = octets[0]
        val b = octets[1]
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }
}
