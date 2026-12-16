package com.opsdeck.app.vpn

import com.opsdeck.app.model.CoreLog
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Pure Xray-core outbound, stream-settings, validation, CDN override, and probe-host resolution helpers
 * extracted from [XrayConfigBuilder] to keep config assembly modular with zero runtime overhead.
 */
object XrayOutboundBuilder {

    private val SUPPORTED_NETWORKS = setOf("raw", "tcp", "ws", "grpc", "h2", "http", "httpupgrade", "xhttp", "splithttp")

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
     * Resolves a proxy server hostname to an IPv4 address using Android's native resolver.
     * Required because `AndroidLibXrayLite.MeasureOutboundDelay` strips `xray.app.dns.Config`,
     * leaving Go's pure-Go DNS resolver without `/etc/resolv.conf` on Android.
     */
    fun resolveHostToIpForProbe(host: String): String {
        val clean = host.trim()
        if (clean.isEmpty() || isIpLiteral(clean)) return clean
        return try {
            val all = InetAddress.getAllByName(clean)
            val ipv4 = all.firstOrNull { it is Inet4Address }?.hostAddress
            ipv4 ?: all.firstOrNull()?.hostAddress ?: clean
        } catch (e: Throwable) {
            CoreLog.d("XrayOutboundBuilder", "resolveHostToIpForProbe: ${e.javaClass.simpleName}")
            clean
        }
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
