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
 * `trojan://`, and `ss://` Shadowsocks SIP002/legacy). It knows how each kind of link is built; the parameters of the
 * links are in [LinkSettings]. Parameters that are not there are left out.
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
        return when (ProxyProtocol.ofLink(trimmed)) {
            ProxyProtocol.VLESS -> parseWithQuery(ProxyProtocol.VLESS, trimmed)
            ProxyProtocol.VMESS -> parseVmess(trimmed)
            ProxyProtocol.TROJAN -> parseWithQuery(ProxyProtocol.TROJAN, trimmed)
            ProxyProtocol.SHADOWSOCKS -> parseShadowsocksInternal(trimmed)
            null -> null
        }?.let { it.copy(address = asciiHost(it.address), sni = asciiHost(it.sni), hostHeader = asciiHost(it.hostHeader)) }
    }

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun buildProxyUri(cfg: ParsedVlessConfig): String {
        val protocol = cfg.proxyProtocol
        val host = cfg.address.trim().removePrefix("[").removeSuffix("]")
        val port = cfg.port.coerceIn(1, 65535)
        val settings = LinkSettings.write(cfg)
        if (protocol == ProxyProtocol.VMESS) return vmessLink(cfg, host, port, settings)

        val server = "${if (host.contains(":")) "[$host]" else host}:$port"
        val query = settings.joinToString("&") { (setting, value) -> "${setting.nameIn(protocol)}=${urlEnc(value)}" }
        val remark = cfg.remark.trim().takeIf { it.isNotEmpty() }?.let { "#${urlEnc(it)}" }.orEmpty()
        return if (protocol == ProxyProtocol.SHADOWSOCKS) {
            // What Xray refuses is in the query too, or the server would look usable after an edit and never answer
            val user = "${cfg.method.trim().ifEmpty { protocol.defaultCipher }}:${cfg.uuid.trim()}".toByteArray(Charsets.UTF_8)
            "ss://${Base64Compat.encodeUrlSafeNoPadding(user)}@$server${if (query.isEmpty()) "" else "/?$query"}$remark"
        } else {
            "${protocol.scheme}://${urlEnc(cfg.uuid.trim())}@$server?$query$remark"
        }
    }

    private fun vmessLink(cfg: ParsedVlessConfig, host: String, port: Int, settings: List<Pair<LinkSetting, String>>): String {
        val json = JsonObject().apply {
            addProperty("v", "2")
            addProperty("ps", cfg.remark.trim().ifEmpty { "$host:$port" })
            addProperty("add", host)
            addProperty("port", port.toString())
            addProperty("id", cfg.uuid.trim())
            addProperty("aid", "0")
            settings.forEach { (setting, value) ->
                val name = setting.nameIn(ProxyProtocol.VMESS)
                if (setting.isFlag) addProperty(name, true) else addProperty(name, value)
            }
        }
        return "vmess://" + Base64Compat.encodeToString(json.toString().toByteArray(Charsets.UTF_8))
    }

    /** A server of which nothing but the address and the login is known yet. */
    private fun server(protocol: ProxyProtocol, login: String, address: String, port: Int, remark: String, method: String = "") = ParsedVlessConfig(
        uuid = login, address = address, port = port, network = "raw", security = protocol.defaultSecurity, sni = "", fingerprint = "",
        publicKey = "", shortId = "", flow = "", path = "", hostHeader = "", serviceName = "",
        remark = remark.ifEmpty { "$address:$port" }, protocol = protocol.id, method = method
    )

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

    /** VLESS and Trojan: `scheme://login@host:port?settings#remark`. */
    private fun parseWithQuery(protocol: ProxyProtocol, trimmed: String): ParsedVlessConfig? = try {
        val (uri, remark) = parseShareUriLenient(trimmed)
        val login = userInfoOf(uri)
        val (address, port) = endpointOf(uri) ?: return null
        if (login.isEmpty() || address.isEmpty()) null else {
            val params = parseQueryParams(uri.rawQuery)
            LinkSettings.read(server(protocol, login, address, port, remark)) { _, name -> params[name.lowercase()].orEmpty() }
        }
    } catch (e: Exception) {
        CoreLog.d("ProxyUriCodec", "${protocol.label}: ${e.javaClass.simpleName}")
        null
    }

    private fun parseVmess(trimmed: String): ParsedVlessConfig? = try {
        val payload = trimmed.substringAfter("://").substringBefore("#").trim()
        val obj = JsonParser.parseString(decodeBase64Flexible(payload)).asJsonObject
        fun str(key: String): String =
            obj.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
        val address = str("add").removePrefix("[").removeSuffix("]")
        val rawPort = str("port")
        val port = if (rawPort.isEmpty()) 443 else rawPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val uuid = str("id")
        if (address.isEmpty() || uuid.isEmpty()) null else {
            LinkSettings.read(server(ProxyProtocol.VMESS, uuid, address, port, remark = str("ps"))) { setting, name ->
                obj.get(name)?.takeIf { setting.mayBeObject && it.isJsonObject }?.toString() ?: str(name)
            }
        }
    } catch (e: Exception) {
        CoreLog.d("ProxyUriCodec", "VMess: ${e.javaClass.simpleName}")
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
            if (method.isEmpty() || password.isEmpty() || address.isEmpty()) null
            // A transport is kept, so that a server behind WebSocket or TLS is refused with a reason instead of never answering
            else LinkSettings.read(server(ProxyProtocol.SHADOWSOCKS, password, address, port, remark, method)) { _, name -> query(name) }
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
