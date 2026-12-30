package com.opsdeck.app.vpn

import com.opsdeck.app.model.CoreLog
import com.opsdeck.app.model.Base64Compat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.IDN
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Codec for parsing and serializing multi-protocol proxy URIs (`vless://`, `vmess://`,
 * `trojan://`, and `ss://` Shadowsocks SIP002/legacy).
 *
 * Delegated to by [XrayConfigBuilder.parseProxyUri], [XrayConfigBuilder.parseVlessUri],
 * and [XrayConfigBuilder.buildProxyUri].
 */
object ProxyUriCodec {

    private const val REMEMBERED_LINKS = 512

    /** The pages and the switch rules ask for the same links again and again. The last ones used stay in memory. */
    private val parsed = object : LinkedHashMap<String, ParsedVlessConfig>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ParsedVlessConfig>?): Boolean = size > REMEMBERED_LINKS
    }

    fun parseProxyUri(rawUri: String): ParsedVlessConfig? {
        synchronized(parsed) { parsed[rawUri] }?.let { return it }
        return parse(rawUri)?.also { synchronized(parsed) { parsed[rawUri] = it } }
    }

    private fun parse(rawUri: String): ParsedVlessConfig? {
        val trimmed = rawUri.trim()
        return when {
            trimmed.startsWith("vless://", ignoreCase = true) -> parseVlessInternal(trimmed)
            trimmed.startsWith("vmess://", ignoreCase = true) -> parseVmessInternal(trimmed)
            trimmed.startsWith("trojan://", ignoreCase = true) -> parseTrojanInternal(trimmed)
            trimmed.startsWith("ss://", ignoreCase = true) -> parseShadowsocksInternal(trimmed)
            else -> null
        }?.let { it.copy(address = asciiHost(it.address), sni = asciiHost(it.sni), hostHeader = asciiHost(it.hostHeader)) }
    }

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun buildProxyUri(cfg: ParsedVlessConfig): String {
        val proto = cfg.protocol.trim().lowercase().ifEmpty { "vless" }
        val host = cfg.address.trim().removePrefix("[").removeSuffix("]")
        val hostFormatted = if (host.contains(":")) "[$host]" else host
        val port = cfg.port.coerceIn(1, 65535)
        val remarkEnc = cfg.remark.trim().takeIf { it.isNotEmpty() }?.let { "#${urlEnc(it)}" }.orEmpty()
        val netParam = if (cfg.network.equals("raw", ignoreCase = true)) "tcp" else cfg.network.trim().lowercase().ifEmpty { "tcp" }

        return when (proto) {
            "vmess" -> {
                val obj = JsonObject().apply {
                    addProperty("v", "2")
                    addProperty("ps", cfg.remark.trim().ifEmpty { "$host:$port" })
                    addProperty("add", host)
                    addProperty("port", port.toString())
                    addProperty("id", cfg.uuid.trim())
                    addProperty("aid", "0")
                    addProperty("scy", cfg.method.trim().ifEmpty { "auto" })
                    addProperty("net", netParam)
                    addProperty("type", cfg.headerType.trim().ifEmpty { "none" })
                    addProperty("host", cfg.hostHeader.trim())
                    addProperty("path", if (netParam == "grpc") cfg.serviceName.trim() else cfg.path.trim())
                    addProperty("tls", if (cfg.security.equals("none", ignoreCase = true)) "" else cfg.security.trim().lowercase())
                    addProperty("sni", cfg.sni.trim())
                    addProperty("fp", cfg.fingerprint.trim())
                    if (cfg.alpn.isNotBlank()) addProperty("alpn", cfg.alpn.trim())
                    if ((netParam == "xhttp" || netParam == "splithttp") && cfg.xhttpMode.isNotBlank()) addProperty("mode", cfg.xhttpMode.trim())
                    if ((netParam == "xhttp" || netParam == "splithttp") && cfg.xhttpExtraJson.isNotBlank()) addProperty("extra", cfg.xhttpExtraJson.trim())
                    if (cfg.security.equals("tls", ignoreCase = true) && cfg.echConfigList.isNotBlank()) addProperty("ech", cfg.echConfigList.trim())
                    if (netParam == "grpc" && cfg.grpcMode.equals("multi", ignoreCase = true)) addProperty("mode", "multi")
                    if (netParam == "grpc" && cfg.authority.isNotBlank()) addProperty("authority", cfg.authority.trim())
                    if (cfg.allowInsecure) addProperty("allowInsecure", true)
                    if (cfg.pinnedCertSha256.isNotBlank()) addProperty("pcs", cfg.pinnedCertSha256.trim())
                    if (cfg.verifyCertName.isNotBlank()) addProperty("vcn", cfg.verifyCertName.trim())
                    if (cfg.finalMaskJson.isNotBlank()) addProperty("fm", cfg.finalMaskJson.trim())
                }
                "vmess://" + Base64Compat.encodeToString(obj.toString().toByteArray(Charsets.UTF_8))
            }
            "shadowsocks" -> {
                val method = cfg.method.trim().ifEmpty { "aes-256-gcm" }
                val userInfo = Base64Compat.encodeUrlSafeNoPadding("$method:${cfg.uuid.trim()}".toByteArray(Charsets.UTF_8))
                // What Xray refuses is written too, or the server would look usable after an edit and never answer
                val q = mutableListOf<String>()
                if (cfg.plugin.isNotBlank()) q.add("plugin=${urlEnc(cfg.plugin.trim())}")
                if (netParam != "tcp") q.add("type=${urlEnc(netParam)}")
                val sec = cfg.security.trim().lowercase()
                if (sec.isNotEmpty() && sec != "none") q.add("security=${urlEnc(sec)}")
                val query = if (q.isEmpty()) "" else "/?${q.joinToString("&")}"
                "ss://$userInfo@$hostFormatted:$port$query$remarkEnc"
            }
            "trojan" -> {
                val q = mutableListOf<String>()
                q.add("type=${urlEnc(netParam)}")
                val sec = cfg.security.trim().lowercase().ifEmpty { "tls" }
                q.add("security=${urlEnc(sec)}")
                if (cfg.sni.isNotBlank()) q.add("sni=${urlEnc(cfg.sni.trim())}")
                if (cfg.fingerprint.isNotBlank()) q.add("fp=${urlEnc(cfg.fingerprint.trim())}")
                if (cfg.alpn.isNotBlank()) q.add("alpn=${urlEnc(cfg.alpn.trim())}")
                if (cfg.headerType.isNotBlank() && cfg.headerType != "none") q.add("headerType=${urlEnc(cfg.headerType.trim())}")
                if (cfg.hostHeader.isNotBlank()) q.add("host=${urlEnc(cfg.hostHeader.trim())}")
                if (netParam == "grpc" && cfg.serviceName.isNotBlank()) {
                    q.add("serviceName=${urlEnc(cfg.serviceName.trim())}")
                } else if (cfg.path.isNotBlank()) {
                    q.add("path=${urlEnc(cfg.path.trim())}")
                }
                if (sec == "reality") {
                    if (cfg.publicKey.isNotBlank()) q.add("pbk=${urlEnc(cfg.publicKey.trim())}")
                    if (cfg.shortId.isNotBlank()) q.add("sid=${urlEnc(cfg.shortId.trim())}")
                    if (cfg.spiderX.isNotBlank()) q.add("spx=${urlEnc(cfg.spiderX.trim())}")
                    if (cfg.mldsa65Verify.isNotBlank()) q.add("pqv=${urlEnc(cfg.mldsa65Verify.trim())}")
                }
                if ((netParam == "xhttp" || netParam == "splithttp") && cfg.xhttpMode.isNotBlank()) q.add("mode=${urlEnc(cfg.xhttpMode.trim())}")
                if ((netParam == "xhttp" || netParam == "splithttp") && cfg.xhttpExtraJson.isNotBlank()) q.add("extra=${urlEnc(cfg.xhttpExtraJson.trim())}")
                if (sec == "tls" && cfg.echConfigList.isNotBlank()) q.add("ech=${urlEnc(cfg.echConfigList.trim())}")
                if (netParam == "grpc" && cfg.grpcMode.equals("multi", ignoreCase = true)) q.add("mode=multi")
                if (netParam == "grpc" && cfg.authority.isNotBlank()) q.add("authority=${urlEnc(cfg.authority.trim())}")
                if (cfg.allowInsecure) q.add("allowInsecure=1")
                if (cfg.pinnedCertSha256.isNotBlank()) q.add("pcs=${urlEnc(cfg.pinnedCertSha256.trim())}")
                if (cfg.verifyCertName.isNotBlank()) q.add("vcn=${urlEnc(cfg.verifyCertName.trim())}")
                if (cfg.finalMaskJson.isNotBlank()) q.add("fm=${urlEnc(cfg.finalMaskJson.trim())}")
                "trojan://${urlEnc(cfg.uuid.trim())}@$hostFormatted:$port?${q.joinToString("&")}$remarkEnc"
            }
            else -> {
                val q = mutableListOf<String>()
                q.add("encryption=${urlEnc(cfg.encryption.trim().ifEmpty { "none" })}")
                if (cfg.flow.isNotBlank() && !cfg.flow.equals("none", ignoreCase = true)) {
                    q.add("flow=${urlEnc(cfg.flow.trim())}")
                }
                q.add("type=${urlEnc(netParam)}")
                val sec = cfg.security.trim().lowercase().ifEmpty { "none" }
                q.add("security=${urlEnc(sec)}")
                if (cfg.headerType.isNotBlank() && cfg.headerType != "none") q.add("headerType=${urlEnc(cfg.headerType.trim())}")
                if (cfg.hostHeader.isNotBlank()) q.add("host=${urlEnc(cfg.hostHeader.trim())}")
                if (netParam == "grpc" && cfg.serviceName.isNotBlank()) {
                    q.add("serviceName=${urlEnc(cfg.serviceName.trim())}")
                } else if (cfg.path.isNotBlank()) {
                    q.add("path=${urlEnc(cfg.path.trim())}")
                }
                if (sec == "tls" || sec == "reality") {
                    if (cfg.sni.isNotBlank()) q.add("sni=${urlEnc(cfg.sni.trim())}")
                    if (cfg.fingerprint.isNotBlank()) q.add("fp=${urlEnc(cfg.fingerprint.trim())}")
                    if (cfg.alpn.isNotBlank()) q.add("alpn=${urlEnc(cfg.alpn.trim())}")
                }
                if (sec == "reality") {
                    if (cfg.publicKey.isNotBlank()) q.add("pbk=${urlEnc(cfg.publicKey.trim())}")
                    if (cfg.shortId.isNotBlank()) q.add("sid=${urlEnc(cfg.shortId.trim())}")
                    if (cfg.spiderX.isNotBlank()) q.add("spx=${urlEnc(cfg.spiderX.trim())}")
                    if (cfg.mldsa65Verify.isNotBlank()) q.add("pqv=${urlEnc(cfg.mldsa65Verify.trim())}")
                }
                if ((netParam == "xhttp" || netParam == "splithttp") && cfg.xhttpMode.isNotBlank()) q.add("mode=${urlEnc(cfg.xhttpMode.trim())}")
                if ((netParam == "xhttp" || netParam == "splithttp") && cfg.xhttpExtraJson.isNotBlank()) q.add("extra=${urlEnc(cfg.xhttpExtraJson.trim())}")
                if (sec == "tls" && cfg.echConfigList.isNotBlank()) q.add("ech=${urlEnc(cfg.echConfigList.trim())}")
                if (netParam == "grpc" && cfg.grpcMode.equals("multi", ignoreCase = true)) q.add("mode=multi")
                if (netParam == "grpc" && cfg.authority.isNotBlank()) q.add("authority=${urlEnc(cfg.authority.trim())}")
                if (cfg.allowInsecure) q.add("allowInsecure=1")
                if (cfg.pinnedCertSha256.isNotBlank()) q.add("pcs=${urlEnc(cfg.pinnedCertSha256.trim())}")
                if (cfg.verifyCertName.isNotBlank()) q.add("vcn=${urlEnc(cfg.verifyCertName.trim())}")
                if (cfg.finalMaskJson.isNotBlank()) q.add("fm=${urlEnc(cfg.finalMaskJson.trim())}")
                "vless://${urlEnc(cfg.uuid.trim())}@$hostFormatted:$port?${q.joinToString("&")}$remarkEnc"
            }
        }
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        val params = mutableMapOf<String, String>()
        rawQuery?.split("&")?.forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val key = safeUrlDecode(pair.substring(0, idx)).lowercase()
                val value = safeUrlDecode(pair.substring(idx + 1))
                params[key] = value
            }
        }
        return params
    }

    private fun safeUrlDecode(s: String): String =
        try { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") } catch (e: Exception) { CoreLog.d("ProxyUriCodec", "L139: ${e.javaClass.simpleName}"); s }

    private val RAW_QUERY_ILLEGAL_CHARS = mapOf(
        ' ' to "%20", '"' to "%22", '{' to "%7B", '}' to "%7D", '|' to "%7C", '\\' to "%5C",
        '^' to "%5E", '`' to "%60", '<' to "%3C", '>' to "%3E", '[' to "%5B", ']' to "%5D"
    )

    private fun parseShareUriLenient(trimmed: String): Pair<URI, String> {
        val hashIdx = trimmed.indexOf('#')
        val base = if (hashIdx >= 0) trimmed.substring(0, hashIdx) else trimmed
        val remark = if (hashIdx >= 0) safeUrlDecode(trimmed.substring(hashIdx + 1)).trim() else ""
        val uri = try {
            URI(base)
        } catch (e: Exception) {
            val qIdx = base.indexOf('?')
            if (qIdx < 0) throw e
            val encodedQuery = buildString {
                base.substring(qIdx + 1).forEach { c -> append(RAW_QUERY_ILLEGAL_CHARS[c] ?: c.toString()) }
            }
            URI(base.substring(0, qIdx + 1) + encodedQuery)
        }
        return uri to remark
    }

    private fun decodeBase64Flexible(encoded: String): String =
        Base64Compat.decodeToString(encoded)

    private fun userInfoOf(uri: URI): String =
        (uri.rawUserInfo ?: uri.rawAuthority?.substringBeforeLast('@', "")).orEmpty().let(::safeUrlDecode).trim()

    /** Java names no host when it contains "_" or letters outside ASCII, both of which DNS can serve. */
    private fun endpointOf(uri: URI): Pair<String, Int>? {
        val host = uri.host ?: run {
            val hostPort = uri.rawAuthority?.substringAfterLast('@').orEmpty()
            val name = safeUrlDecode(hostPort.substringBefore(':')).trim()
            if (!HOST_NAME.matches(asciiHost(name))) return null
            val port = if (':' in hostPort) hostPort.substringAfter(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null else 443
            return name to port
        }
        val port = if (uri.port == -1) 443 else uri.port.takeIf { it in 1..65535 } ?: return null
        return host.trim().removePrefix("[").removeSuffix("]") to port
    }

    private val HOST_NAME = Regex("(?=.*[A-Za-z0-9])[A-Za-z0-9._-]+")

    /** The form that DNS and TLS use for a name in other letters. */
    private fun asciiHost(host: String): String =
        if (host.all { it.code < 128 }) host else runCatching { IDN.toASCII(host, IDN.ALLOW_UNASSIGNED) }
            .onFailure { CoreLog.d("ProxyUriCodec", "IDN: ${it.javaClass.simpleName}") }.getOrDefault(host)

    private fun parseVlessInternal(trimmed: String): ParsedVlessConfig? = try {
        val (uri, parsedRemark) = parseShareUriLenient(trimmed)
        val uuid = userInfoOf(uri)
        val (address, port) = endpointOf(uri) ?: return null
        if (uuid.isEmpty() || address.isEmpty()) null else {
            val params = parseQueryParams(uri.rawQuery)
            val remark = parsedRemark
            val rawNet = params["type"].orEmpty().lowercase().ifEmpty { "tcp" }
            val normalizedNet = if (rawNet == "tcp") "raw" else rawNet
            ParsedVlessConfig(
                uuid = uuid,
                address = address,
                port = port,
                network = normalizedNet,
                security = params["security"].orEmpty().lowercase().ifEmpty { "none" },
                sni = params["sni"].orEmpty(),
                fingerprint = params["fp"].orEmpty().ifEmpty { "chrome" },
                publicKey = params["pbk"].orEmpty(),
                shortId = params["sid"].orEmpty(),
                flow = params["flow"].orEmpty(),
                path = params["path"].orEmpty(),
                hostHeader = params["host"].orEmpty(),
                serviceName = params["servicename"].orEmpty(),
                remark = remark.ifEmpty { "$address:$port" },
                protocol = "vless",
                encryption = params["encryption"].orEmpty().ifEmpty { "none" },
                headerType = params["headertype"].orEmpty().lowercase().ifEmpty { "none" },
                spiderX = params["spx"].orEmpty(),
                mldsa65Verify = params["pqv"].orEmpty(),
                finalMaskJson = params["fm"].orEmpty(),
                alpn = params["alpn"].orEmpty(),
                xhttpMode = if (normalizedNet == "xhttp" || normalizedNet == "splithttp") params["mode"].orEmpty() else "",
                grpcMode = if (normalizedNet == "grpc") params["mode"].orEmpty().lowercase().ifEmpty { "gun" } else "gun",
                authority = params["authority"].orEmpty(),
                allowInsecure = params["allowinsecure"].orEmpty().let { it == "1" || it.equals("true", ignoreCase = true) },
                pinnedCertSha256 = params["pcs"].orEmpty(),
                verifyCertName = params["vcn"].orEmpty(),
                xhttpExtraJson = if (normalizedNet == "xhttp" || normalizedNet == "splithttp") params["extra"].orEmpty().trim() else "",
                echConfigList = params["ech"].orEmpty().trim()
            )
        }
    } catch (e: Exception) {
        CoreLog.d("ProxyUriCodec", "L201: ${e.javaClass.simpleName}")
        null
    }

    private fun parseVmessInternal(trimmed: String): ParsedVlessConfig? = try {
        val payload = trimmed.substringAfter("://").substringBefore("#").trim()
        val jsonStr = decodeBase64Flexible(payload)
        val obj = JsonParser.parseString(jsonStr).asJsonObject
        fun str(key: String): String =
            obj.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
        val address = str("add").removePrefix("[").removeSuffix("]")
        val rawPort = str("port")
        val port = if (rawPort.isEmpty()) 443 else rawPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val uuid = str("id")
        if (address.isEmpty() || uuid.isEmpty()) null else {
            val rawNet = str("net").lowercase().ifEmpty { "tcp" }
            val normalizedNet = if (rawNet == "tcp") "raw" else rawNet
            val isGrpc = normalizedNet == "grpc"
            val sec = str("tls").lowercase().ifEmpty { "none" }
            val remark = str("ps").ifEmpty { "$address:$port" }
            ParsedVlessConfig(
                uuid = uuid,
                address = address,
                port = port,
                network = normalizedNet,
                security = if (sec == "tls" || sec == "reality") sec else "none",
                sni = str("sni").ifEmpty { str("host") },
                fingerprint = str("fp").ifEmpty { "chrome" },
                publicKey = "",
                shortId = "",
                flow = "",
                path = if (isGrpc) "" else str("path"),
                hostHeader = str("host"),
                serviceName = if (isGrpc) str("serviceName").ifEmpty { str("path") } else "",
                remark = remark,
                protocol = "vmess",
                headerType = str("type").lowercase().ifEmpty { "none" },
                method = str("scy").ifEmpty { "auto" },
                finalMaskJson = str("fm"),
                alpn = str("alpn"),
                xhttpMode = if (normalizedNet == "xhttp" || normalizedNet == "splithttp") str("mode") else "",
                grpcMode = if (isGrpc) str("mode").lowercase().ifEmpty { "gun" } else "gun",
                authority = if (isGrpc) str("authority") else "",
                allowInsecure = obj.get("allowInsecure")?.takeIf { it.isJsonPrimitive }?.asString
                    ?.let { it == "1" || it.equals("true", ignoreCase = true) } ?: false,
                pinnedCertSha256 = str("pcs"),
                verifyCertName = str("vcn"),
                xhttpExtraJson = if (normalizedNet == "xhttp" || normalizedNet == "splithttp") {
                    obj.get("extra")?.takeIf { it.isJsonObject }?.toString() ?: str("extra")
                } else "",
                echConfigList = str("ech")
            )
        }
    } catch (e: Exception) {
        CoreLog.d("ProxyUriCodec", "L240: ${e.javaClass.simpleName}")
        null
    }

    private fun parseTrojanInternal(trimmed: String): ParsedVlessConfig? = try {
        val (uri, parsedRemark) = parseShareUriLenient(trimmed)
        val password = userInfoOf(uri)
        val (address, port) = endpointOf(uri) ?: return null
        if (password.isEmpty() || address.isEmpty()) null else {
            val params = parseQueryParams(uri.rawQuery)
            val remark = parsedRemark
            val rawNet = params["type"].orEmpty().lowercase().ifEmpty { "tcp" }
            val normalizedNet = if (rawNet == "tcp") "raw" else rawNet
            ParsedVlessConfig(
                uuid = password,
                address = address,
                port = port,
                network = normalizedNet,
                security = params["security"].orEmpty().lowercase().ifEmpty { "tls" },
                sni = params["sni"].orEmpty().ifEmpty { params["peer"].orEmpty() },
                fingerprint = params["fp"].orEmpty().ifEmpty { "chrome" },
                publicKey = params["pbk"].orEmpty(),
                shortId = params["sid"].orEmpty(),
                flow = "",
                path = params["path"].orEmpty(),
                hostHeader = params["host"].orEmpty(),
                serviceName = params["servicename"].orEmpty(),
                remark = remark.ifEmpty { "$address:$port" },
                protocol = "trojan",
                headerType = params["headertype"].orEmpty().lowercase().ifEmpty { "none" },
                spiderX = params["spx"].orEmpty(),
                mldsa65Verify = params["pqv"].orEmpty(),
                finalMaskJson = params["fm"].orEmpty(),
                alpn = params["alpn"].orEmpty(),
                xhttpMode = if (normalizedNet == "xhttp" || normalizedNet == "splithttp") params["mode"].orEmpty() else "",
                grpcMode = if (normalizedNet == "grpc") params["mode"].orEmpty().lowercase().ifEmpty { "gun" } else "gun",
                authority = params["authority"].orEmpty(),
                allowInsecure = params["allowinsecure"].orEmpty().let { it == "1" || it.equals("true", ignoreCase = true) },
                pinnedCertSha256 = params["pcs"].orEmpty(),
                verifyCertName = params["vcn"].orEmpty(),
                xhttpExtraJson = if (normalizedNet == "xhttp" || normalizedNet == "splithttp") params["extra"].orEmpty().trim() else "",
                echConfigList = params["ech"].orEmpty().trim()
            )
        }
    } catch (e: Exception) {
        CoreLog.d("ProxyUriCodec", "L279: ${e.javaClass.simpleName}")
        null
    }

    private fun parseShadowsocksInternal(trimmed: String): ParsedVlessConfig? {
        return try {
            val bodyAndFrag = trimmed.substringAfter("://")
            val rawFrag = if ('#' in bodyAndFrag) bodyAndFrag.substringAfter('#') else ""
            val remark = if (rawFrag.isNotEmpty()) safeUrlDecode(rawFrag).trim() else ""
            val body = bodyAndFrag.substringBefore('#').substringBefore('?').trim()

            val hasExplicitAt = '@' in body
            val decodedFull = if (!hasExplicitAt) decodeBase64Flexible(body) else body
            val rawUserPart = decodedFull.substringBeforeLast('@')
            val hostPort = decodedFull.substringAfterLast('@', "")
            if (hostPort.isEmpty()) return null

            val plainCreds = ':' in rawUserPart
            // Some apps percent-encode the Base64 text
            val userPart = if (plainCreds) rawUserPart else rawUserPart.replace("%3D", "=", ignoreCase = true)
                .replace("%2B", "+", ignoreCase = true).replace("%2F", "/", ignoreCase = true)
            val creds = if (plainCreds) userPart else decodeBase64Flexible(userPart)
            val method = creds.substringBefore(':').trim().lowercase()
            val rawPassword = creds.substringAfter(':', "").trim()
            val password = if (hasExplicitAt && plainCreds) safeUrlDecode(rawPassword) else rawPassword
            // SIP002 and Outline links have a slash before the query: host:port/?plugin=...
            val (address, port) = parseHostPortStrict(if (hasExplicitAt) hostPort.trimEnd('/') else hostPort) ?: return null
            fun query(name: String) = bodyAndFrag.substringBefore('#').substringAfter('?', "").split('&')
                .firstOrNull { it.startsWith("$name=") }?.let { safeUrlDecode(it.removePrefix("$name=")).trim() }.orEmpty()
            val plugin = query("plugin")
            if (method.isEmpty() || password.isEmpty() || address.isEmpty()) null else {
                ParsedVlessConfig(
                    uuid = password,
                    address = address,
                    port = port,
                    // Kept so that a server behind WebSocket or TLS is refused with a reason instead of never answering
                    network = query("type").lowercase().ifEmpty { "raw" },
                    security = query("security").lowercase().ifEmpty { "none" },
                    sni = "",
                    fingerprint = "",
                    publicKey = "",
                    shortId = "",
                    flow = "",
                    path = "",
                    hostHeader = "",
                    serviceName = "",
                    remark = remark.ifEmpty { "$address:$port" },
                    protocol = "shadowsocks",
                    method = method,
                    plugin = plugin
                )
            }
        } catch (e: Exception) {
            CoreLog.d("ProxyUriCodec", "L325: ${e.javaClass.simpleName}")
            null
        }
    }

    fun parseHostPortStrict(rawHostPort: String): Pair<String, Int>? {
        val trimmed = rawHostPort.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("[")) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx <= 1 || closeIdx + 2 > trimmed.length || trimmed[closeIdx + 1] != ':') return null
            val addr = trimmed.substring(1, closeIdx).trim()
            val port = trimmed.substring(closeIdx + 2).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            if (addr.isEmpty()) null else addr to port
        } else {
            val firstColon = trimmed.indexOf(':')
            val lastColon = trimmed.lastIndexOf(':')
            if (firstColon <= 0 || firstColon != lastColon) return null
            val addr = trimmed.substring(0, lastColon).trim()
            val port = trimmed.substring(lastColon + 1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            if (addr.isEmpty()) null else addr to port
        }
    }
}
