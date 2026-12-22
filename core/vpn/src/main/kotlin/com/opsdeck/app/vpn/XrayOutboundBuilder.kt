package com.opsdeck.app.vpn

import com.opsdeck.app.model.CoreLog
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure Xray-core outbound, stream-settings, validation, CDN override, and probe-host resolution helpers
 * extracted from [XrayConfigBuilder] to keep config assembly modular with zero runtime overhead.
 */
object XrayOutboundBuilder {

    private val SUPPORTED_NETWORKS = setOf("raw", "tcp", "ws", "grpc", "h2", "http", "httpupgrade", "xhttp", "splithttp")
    private val PROBE_DNS_TX_ID = AtomicInteger(1)
    private val PROBE_DNS_SERVERS = listOf("223.5.5.5", "1.0.0.1")
    private val dnsExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "xray-probe-dns").apply { isDaemon = true }
    }

    fun validateProfileConfig(cfg: ParsedVlessConfig): String? {
        if (cfg.address.isBlank()) return "Proxy server address is missing"
        if (cfg.port !in 1..65535) return "Proxy server port (${cfg.port}) must be between 1 and 65535"
        if (cfg.uuid.isBlank()) return "Proxy credential (UUID or password) is missing"
        val proto = cfg.protocol.trim().lowercase()
        val net = cfg.network.trim().lowercase()
        if (proto != "shadowsocks" && net.isNotEmpty() && net !in SUPPORTED_NETWORKS) {
            return "Unsupported transport network '${cfg.network}'"
        }
        val sec = cfg.security.trim().lowercase()
        if ((proto == "vless" || proto == "trojan") && sec == "reality" && cfg.publicKey.isBlank()) {
            return "REALITY profile is missing a public key (pbk)"
        }
        if (proto == "shadowsocks" && cfg.method.isBlank()) {
            return "Shadowsocks profile is missing an encryption cipher"
        }
        return null
    }

    private fun normalizePath(rawPath: String, defaultPath: String = "/"): String {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return defaultPath
        return if (trimmed.startsWith("/")) trimmed else "/$trimmed"
    }

    fun isIpLiteral(host: String): Boolean {
        val h = host.trim()
        if (h.contains(":")) return true // IPv6 literal
        val parts = h.split('.')
        return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
    }

    /**
     * Resolves a proxy server hostname to an IPv4 address with a bounded timeout and anti-poisoning
     * UDP DNS fallback (`223.5.5.5` -> `1.0.0.1`), stripping any IPv6 `%zone` suffix.
     */
    fun resolveHostToIpForProbe(host: String, timeoutMs: Long = 2_500L): String {
        val clean = host.trim().removePrefix("[").removeSuffix("]").substringBefore('%').trim()
        if (clean.isEmpty() || isIpLiteral(clean)) return clean
        val future = runCatching {
            dnsExecutor.submit<String?> {
                val all = InetAddress.getAllByName(clean)
                val ipv4 = all.firstOrNull { it is Inet4Address }?.hostAddress
                (ipv4 ?: all.firstOrNull()?.hostAddress)?.substringBefore('%')
            }
        }.getOrNull()
        val systemIp = if (future != null) {
            try {
                future.get(timeoutMs.coerceIn(500L, 10_000L), TimeUnit.MILLISECONDS)
            } catch (e: Throwable) {
                future.cancel(true)
                CoreLog.d("XrayOutboundBuilder", "resolveHostToIpForProbe: ${e.javaClass.simpleName}")
                null
            }
        } else {
            null
        }
        if (systemIp != null && !isSinkholeIpv4(systemIp)) return systemIp
        for (serverIp in PROBE_DNS_SERVERS) {
            val fallbackIp = queryUdpDnsARecord(clean, serverIp, 1_500)
            if (fallbackIp != null && !isSinkholeIpv4(fallbackIp)) return fallbackIp
        }
        return systemIp ?: clean
    }

    private fun isSinkholeIpv4(ip: String): Boolean = ip == "0.0.0.0" || ip.startsWith("127.")

    private fun queryUdpDnsARecord(domain: String, serverIp: String, timeoutMs: Int): String? = runCatching {
        val labels = domain.trimEnd('.').split('.')
        if (labels.isEmpty() || labels.any { it.isEmpty() || it.length > 63 }) return null
        val txId = PROBE_DNS_TX_ID.incrementAndGet() and 0xFFFF
        val baos = ByteArrayOutputStream(128)
        DataOutputStream(baos).apply {
            writeShort(txId); writeShort(0x0100); writeShort(1); writeShort(0); writeShort(0); writeShort(0)
            for (label in labels) {
                val bytes = label.toByteArray(Charsets.US_ASCII)
                writeByte(bytes.size); write(bytes)
            }
            writeByte(0); writeShort(1); writeShort(1)
        }
        val query = baos.toByteArray()
        val buf = ByteArray(512)
        DatagramSocket().use { sock ->
            sock.soTimeout = timeoutMs
            sock.send(DatagramPacket(query, query.size, InetAddress.getByName(serverIp), 53))
            val resp = DatagramPacket(buf, buf.size)
            sock.receive(resp)
            parseFirstARecord(buf, resp.length, txId)
        }
    }.getOrNull()

    private fun parseFirstARecord(buf: ByteArray, len: Int, expectedTxId: Int): String? {
        if (len < 12) return null
        fun u16(off: Int): Int = ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)
        if (u16(0) != expectedTxId) return null
        val qdCount = u16(4)
        val anCount = u16(6)
        if (anCount <= 0) return null
        fun skipName(start: Int): Int {
            var pos = start
            var steps = 0
            while (pos < len && steps++ < 64) {
                val b = buf[pos].toInt() and 0xFF
                if (b == 0) return pos + 1
                if ((b and 0xC0) == 0xC0) return if (pos + 2 <= len) pos + 2 else -1
                if (pos + 1 + b > len) return -1
                pos += 1 + b
            }
            return -1
        }
        var offset = 12
        repeat(qdCount) {
            offset = skipName(offset)
            if (offset < 0 || offset + 4 > len) return null
            offset += 4
        }
        repeat(anCount) {
            offset = skipName(offset)
            if (offset < 0 || offset + 10 > len) return null
            val type = u16(offset)
            val cls = u16(offset + 2)
            val rdLen = u16(offset + 8)
            val rdStart = offset + 10
            if (rdStart + rdLen > len) return null
            if (type == 1 && cls == 1 && rdLen == 4) {
                return "${buf[rdStart].toInt() and 0xFF}.${buf[rdStart + 1].toInt() and 0xFF}." +
                    "${buf[rdStart + 2].toInt() and 0xFF}.${buf[rdStart + 3].toInt() and 0xFF}"
            }
            offset = rdStart + rdLen
        }
        return null
    }

    /** Rejects non-HTTP(S) schemes, localhost, `.local`, and private/CGNAT/loopback IPs that bypass proxy checks. */
    fun isValidProbeTestUrl(raw: String): Boolean {
        val clean = raw.trim()
        if (clean.isEmpty() || clean.any { it.isISOControl() || it.isWhitespace() }) return false
        val uri = runCatching { URI(clean) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val rawHost = uri.host?.trim().orEmpty()
        if (rawHost.isEmpty() || '%' in rawHost) return false
        val host = rawHost.removePrefix("[").removeSuffix("]").lowercase().trimEnd('.')
        if (host.isEmpty() || host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return false
        if (!host.contains('.') && !host.contains(':')) return false
        if (host.contains(':')) return !isPrivateOrLoopbackIpv6(host)
        val parts = host.split('.')
        if (parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.all { it in '0'..'9' } }) {
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            return !isPrivateOrLoopbackIpv4(octets[0], octets[1])
        }
        return true
    }

    private fun isPrivateOrLoopbackIpv4(a: Int, b: Int): Boolean =
        a == 0 || a == 10 || a == 127 || a >= 224 ||
            (a == 100 && b in 64..127) ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168)

    private fun isPrivateOrLoopbackIpv6(host: String): Boolean {
        val bytes = parseIpv6Bytes(host) ?: return true
        val allZeroExceptLast = (0..14).all { bytes[it].toInt() == 0 }
        if (allZeroExceptLast && (bytes[15].toInt() == 0 || bytes[15].toInt() == 1)) return true
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        if (b0 in 0xFC..0xFD) return true
        if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true
        val isMappedV4 = (0..9).all { bytes[it].toInt() == 0 } &&
            (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
        if (isMappedV4) {
            return isPrivateOrLoopbackIpv4(bytes[12].toInt() and 0xFF, bytes[13].toInt() and 0xFF)
        }
        return false
    }

    private fun parseIpv6Bytes(raw: String): ByteArray? {
        var s = raw
        val v4Tail = if ('.' in s) {
            val lastColon = s.lastIndexOf(':')
            if (lastColon < 0) return null
            val parts = s.substring(lastColon + 1).split('.')
            if (parts.size != 4) return null
            val oct = parts.map { it.toIntOrNull()?.takeIf { v -> v in 0..255 } ?: return null }
            s = s.substring(0, lastColon + 1) +
                "%02x%02x:%02x%02x".format(oct[0], oct[1], oct[2], oct[3])
            true
        } else false
        val halves = s.split("::")
        if (halves.size > 2) return null
        fun parseGroups(part: String): List<Int>? =
            if (part.isEmpty()) emptyList()
            else part.split(':').map { it.toIntOrNull(16)?.takeIf { v -> v in 0..0xFFFF } ?: return null }
        val head = parseGroups(halves[0]) ?: return null
        val tail = if (halves.size == 2) parseGroups(halves[1]) ?: return null else emptyList()
        val missing = 8 - head.size - tail.size
        if (halves.size == 1 && missing != 0) return null
        if (halves.size == 2 && missing < 1 && !(v4Tail && missing == 0)) return null
        val groups = head + List(missing.coerceAtLeast(0)) { 0 } + tail
        if (groups.size != 8) return null
        val out = ByteArray(16)
        for (i in 0..7) {
            out[i * 2] = ((groups[i] ushr 8) and 0xFF).toByte()
            out[i * 2 + 1] = (groups[i] and 0xFF).toByte()
        }
        return out
    }

    /**
     * Applies an optional Cloudflare CDN Clean-IP & port override while locking `sni` and `hostHeader`
     * to the original domain so TLS + XHTTP/WS route cleanly through Cloudflare.
     */
    fun applyCdnOverride(
        parsed: ParsedVlessConfig,
        cdnAddressOverride: String,
        cdnPortOverride: Int
    ): ParsedVlessConfig {
        val cleanAddr = cdnAddressOverride.trim().removePrefix("[").removeSuffix("]").trim()
        val hasAddr = cleanAddr.isNotEmpty()
        val hasPort = cdnPortOverride in 1..65535
        if (!hasAddr && !hasPort) return parsed
        val origHost = parsed.address.trim()
        return parsed.copy(
            address = if (hasAddr) cleanAddr else origHost,
            port = if (hasPort) cdnPortOverride else parsed.port,
            sni = parsed.sni.ifEmpty { origHost },
            hostHeader = parsed.hostHeader.ifEmpty { origHost }
        )
    }

    fun buildStreamSettings(cfg: ParsedVlessConfig): JsonObject = JsonObject().apply {
        val rawNet = cfg.network.trim().lowercase().ifEmpty { "raw" }
        val normalizedNetwork = when (rawNet) {
            "splithttp" -> "xhttp"
            "http" -> "h2"
            else -> rawNet
        }
        val cleanHostHeader = cfg.hostHeader.trim()
        val cleanSni = cfg.sni.trim()
        val sec = cfg.security.trim().lowercase().ifEmpty { "none" }
        addProperty("network", normalizedNetwork)
        addProperty("security", sec)

        when (sec) {
            "reality" -> {
                add("realitySettings", JsonObject().apply {
                    addProperty("serverName", cleanSni.ifEmpty { cfg.address.trim() })
                    addProperty("fingerprint", cfg.fingerprint.trim().ifEmpty { "chrome" })
                    if (cfg.publicKey.isNotBlank()) addProperty("publicKey", cfg.publicKey.trim())
                    addProperty("shortId", cfg.shortId.trim())
                    addProperty("spiderX", cfg.spiderX.trim())
                    if (cfg.mldsa65Verify.isNotBlank()) {
                        addProperty("mldsa65Verify", cfg.mldsa65Verify.trim())
                    }
                })
            }
            "tls" -> {
                add("tlsSettings", JsonObject().apply {
                    addProperty("serverName", cleanSni.ifEmpty { cleanHostHeader.ifEmpty { cfg.address.trim() } })
                    addProperty("fingerprint", cfg.fingerprint.trim().ifEmpty { "chrome" })
                    val alpnList = cfg.alpn.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    if (alpnList.isNotEmpty()) {
                        add("alpn", JsonArray().apply { alpnList.forEach { add(it) } })
                    }
                    addProperty("allowInsecure", cfg.allowInsecure)
                })
            }
        }

        when (normalizedNetwork) {
            "xhttp" -> {
                add("xhttpSettings", JsonObject().apply {
                    addProperty("path", normalizePath(cfg.path, "/xhttp"))
                    if (cleanHostHeader.isNotEmpty()) addProperty("host", cleanHostHeader)
                    addProperty("mode", cfg.xhttpMode.trim().ifEmpty { "auto" })
                })
            }
            "ws" -> {
                add("wsSettings", JsonObject().apply {
                    addProperty("path", normalizePath(cfg.path, "/"))
                    if (cleanHostHeader.isNotEmpty()) {
                        add("headers", JsonObject().apply {
                            addProperty("Host", cleanHostHeader)
                        })
                    }
                })
            }
            "grpc" -> {
                add("grpcSettings", JsonObject().apply {
                    addProperty("serviceName", cfg.serviceName.trim())
                    if (cfg.grpcMode.equals("multi", ignoreCase = true)) {
                        addProperty("multiMode", true)
                    }
                    val authority = cfg.authority.trim().ifEmpty { cleanHostHeader }
                    if (authority.isNotEmpty()) {
                        addProperty("authority", authority)
                    }
                })
            }
            "h2" -> {
                add("httpSettings", JsonObject().apply {
                    addProperty("path", normalizePath(cfg.path, "/"))
                    val hosts = cleanHostHeader.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    if (hosts.isNotEmpty()) {
                        add("host", JsonArray().apply { hosts.forEach { add(it) } })
                    }
                })
            }
            "httpupgrade" -> {
                add("httpupgradeSettings", JsonObject().apply {
                    addProperty("path", normalizePath(cfg.path, "/"))
                    if (cleanHostHeader.isNotEmpty()) addProperty("host", cleanHostHeader)
                })
            }
            "raw", "tcp" -> {
                if (cfg.headerType.equals("http", ignoreCase = true)) {
                    add("rawSettings", JsonObject().apply {
                        add("header", JsonObject().apply {
                            addProperty("type", "http")
                            add("request", JsonObject().apply {
                                add("path", JsonArray().apply { add(normalizePath(cfg.path, "/")) })
                                if (cleanHostHeader.isNotEmpty()) {
                                    add("headers", JsonObject().apply {
                                        add("Host", JsonArray().apply { add(cleanHostHeader) })
                                    })
                                }
                            })
                        })
                    })
                }
            }
        }

        if (cfg.finalMaskJson.isNotBlank()) {
            runCatching {
                val elem = JsonParser.parseString(cfg.finalMaskJson.trim())
                if (elem.isJsonObject) add("finalmask", elem.asJsonObject)
            }
        }
    }

    fun buildProxyOutbound(cfg: ParsedVlessConfig): JsonObject = when (cfg.protocol.trim().lowercase()) {
        "vmess" -> {
            val user = JsonObject().apply {
                addProperty("id", cfg.uuid.trim())
                addProperty("security", cfg.method.trim().ifEmpty { "auto" })
            }
            val vnext = JsonObject().apply {
                addProperty("address", cfg.address.trim())
                addProperty("port", cfg.port)
                add("users", JsonArray().apply { add(user) })
            }
            JsonObject().apply {
                addProperty("tag", "proxy")
                addProperty("protocol", "vmess")
                add("settings", JsonObject().apply { add("vnext", JsonArray().apply { add(vnext) }) })
                add("streamSettings", buildStreamSettings(cfg))
            }
        }
        "trojan" -> {
            val server = JsonObject().apply {
                addProperty("address", cfg.address.trim())
                addProperty("port", cfg.port)
                addProperty("password", cfg.uuid.trim())
            }
            JsonObject().apply {
                addProperty("tag", "proxy")
                addProperty("protocol", "trojan")
                add("settings", JsonObject().apply { add("servers", JsonArray().apply { add(server) }) })
                add("streamSettings", buildStreamSettings(cfg))
            }
        }
        "shadowsocks" -> {
            val server = JsonObject().apply {
                addProperty("address", cfg.address.trim())
                addProperty("port", cfg.port)
                addProperty("method", cfg.method.trim().lowercase().ifEmpty { "aes-256-gcm" })
                addProperty("password", cfg.uuid)
            }
            JsonObject().apply {
                addProperty("tag", "proxy")
                addProperty("protocol", "shadowsocks")
                add("settings", JsonObject().apply { add("servers", JsonArray().apply { add(server) }) })
            }
        }
        else -> {
            val net = cfg.network.trim().lowercase()
            val sec = cfg.security.trim().lowercase()
            val isVisionFlow = cfg.flow.startsWith("xtls-rprx-vision", ignoreCase = true)
            val supportsVision = (net == "raw" || net == "tcp") && (sec == "tls" || sec == "reality")
            val user = JsonObject().apply {
                addProperty("id", cfg.uuid.trim())
                addProperty("encryption", cfg.encryption.trim().ifBlank { "none" })
                if (cfg.flow.isNotBlank() && (!isVisionFlow || supportsVision)) {
                    addProperty("flow", cfg.flow.trim())
                }
            }
            val vnext = JsonObject().apply {
                addProperty("address", cfg.address.trim())
                addProperty("port", cfg.port)
                add("users", JsonArray().apply { add(user) })
            }
            JsonObject().apply {
                addProperty("tag", "proxy")
                addProperty("protocol", "vless")
                add("settings", JsonObject().apply { add("vnext", JsonArray().apply { add(vnext) }) })
                add("streamSettings", buildStreamSettings(cfg))
                add("mux", JsonObject().apply {
                    addProperty("enabled", false)
                    addProperty("concurrency", -1)
                })
            }
        }
    }
}
