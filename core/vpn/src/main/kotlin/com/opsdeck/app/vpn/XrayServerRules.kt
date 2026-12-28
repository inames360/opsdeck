package com.opsdeck.app.vpn

import com.google.gson.JsonParser
import com.opsdeck.app.model.Base64Compat

/**
 * The checks Xray-core 26.12 makes on a server when it loads the configuration. A server that fails one of them can
 * never start, so the app says why before it stops the running connection.
 */
internal object XrayServerRules {
    private val UUID_GROUPS = intArrayOf(8, 4, 4, 4, 12)
    private val XHTTP_MODES = setOf("", "auto", "packet-up", "stream-up", "stream-one")
    private val PRIVATE_DOMAINS = listOf(
        "lan", "localdomain", "example", "invalid", "localhost", "test", "local", "home.arpa", "internal"
    )
    private val DOTLESS_NAME = Regex("^[a-z]([a-z0-9-]{0,61}[a-z0-9])?$")
    private val SPIDER_PATH = Regex("^/(?!/).*$")
    private val BAD_ESCAPE = Regex("%(?![0-9a-fA-F]{2})")
    private val TCP_MASKS = setOf("filter", "header-custom", "proxy-protocol", "fragment", "sudoku", "xmc")
    private val UDP_MASKS = setOf(
        "filter", "header-custom", "mkcp-legacy", "noise", "salamander", "sudoku", "xdns", "xicmp", "realm", "udphop", "turn"
    )
    private const val MLDSA65_KEY_BYTES = 1952
    private const val VLESS_SERVER_KEY_BYTES = 1184

    /** Why Xray refuses [cfg], or null. */
    fun refusalReason(cfg: ParsedVlessConfig): String? {
        val proto = cfg.protocol.trim().lowercase()
        if (proto == "shadowsocks") return shadowsocksReason(cfg)
        val security = cfg.security.trim().lowercase().ifEmpty { "none" }
        if (proto != "trojan" && !isAcceptedId(cfg.uuid.trim())) return "The user ID (UUID) is damaged or incomplete"
        if (security == "reality") realityReason(cfg)?.let { return it }
        val encryption = cfg.encryption.trim().ifBlank { "none" }
        if (proto == "vless" && encryption != "none" && !isVlessEncryption(encryption)) {
            return "Unsupported VLESS encryption '${encryption.take(24)}'"
        }
        if (cfg.network.trim().lowercase() in setOf("xhttp", "splithttp") && cfg.xhttpMode.trim().lowercase() !in XHTTP_MODES) {
            return "Unsupported XHTTP mode '${cfg.xhttpMode}'"
        }
        if (cfg.network.trim().lowercase() in setOf("xhttp", "splithttp") && cfg.xhttpExtraJson.isNotBlank()) {
            val extra = XrayOutboundBuilder.xhttpExtra(cfg)
            if (extra == null || !XrayXhttpRules.isAccepted(extra, cfg.xhttpMode.trim().lowercase().ifEmpty { "auto" })) return "The XHTTP settings (extra) of the link are damaged or not supported by Xray"
        }
        if (hasUnknownMask(cfg.finalMaskJson)) return "The disguise settings (fm) of the link are damaged or not supported by Xray"
        val isPlain = security == "none" && (proto == "trojan" || (proto == "vless" && encryption == "none"))
        if (isPlain && !isPrivateAddress(cfg.address)) {
            return "Xray no longer connects without TLS or REALITY to a server on the internet. Turn on TLS on the server and in this profile"
        }
        return null
    }

    /** Xray does not check the result of reading the address, so a bad one ends the process instead of being refused. */
    fun isSafeSpiderPath(path: String): Boolean =
        SPIDER_PATH.matches(path) && path.none { it.isISOControl() } && BAD_ESCAPE.find(path) == null

    private fun hasUnknownMask(json: String): Boolean {
        if (json.isBlank()) return false
        // Text that is no object is left out of the configuration
        val root = runCatching { JsonParser.parseString(json.trim()) }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        return listOf("tcp" to TCP_MASKS, "udp" to UDP_MASKS).any { (key, known) ->
            val masks = root.get(key)?.takeUnless { it.isJsonNull } ?: return@any false
            !masks.isJsonArray || masks.asJsonArray.any { mask ->
                val type = mask.takeIf { it.isJsonObject }?.asJsonObject?.get("type")
                type == null || !type.isJsonPrimitive || type.asString.lowercase() !in known
            }
        }
    }

    private fun realityReason(cfg: ParsedVlessConfig): String? {
        val key = cfg.publicKey.trim()
        if (key.isNotEmpty() && base64Size(key) != 32) return "The REALITY public key (pbk) is damaged or incomplete"
        val shortId = cfg.shortId.trim()
        if (shortId.length > 16 || shortId.length % 2 != 0 || !shortId.all(::isHex)) {
            return "The REALITY short ID (sid) must be an even number of hex digits, at most 16"
        }
        val pqv = cfg.mldsa65Verify.trim()
        if (pqv.isNotEmpty() && urlBase64Size(pqv) != MLDSA65_KEY_BYTES) return "The REALITY post-quantum key (pqv) is damaged or incomplete"
        return null
    }

    private fun shadowsocksReason(cfg: ParsedVlessConfig): String? {
        val network = cfg.network.trim().lowercase()
        val security = cfg.security.trim().lowercase()
        if (network !in setOf("", "raw", "tcp") || security !in setOf("", "none")) {
            return "Shadowsocks over ${listOf(network, security).filter { it !in setOf("", "none", "raw", "tcp") }.joinToString(" + ")} is not supported"
        }
        val method = cfg.method.trim().lowercase()
        if (!method.startsWith("2022-")) return null
        val keyBytes = if (method.endsWith("aes-128-gcm")) 16 else 32
        val keys = cfg.uuid.trim().split(':')
        if ("chacha20" in method && keys.size > 1) return "This Shadowsocks 2022 cipher takes only one key"
        return if (keys.all { base64Size(it) == keyBytes }) null
        else "The Shadowsocks 2022 key must be $keyBytes bytes in Base64"
    }

    /** Xray also takes any text of up to 30 characters as an ID. */
    private fun isAcceptedId(id: String): Boolean {
        val length = id.toByteArray().size
        if (length in 1..30) return true
        if (length !in 32..36) return false
        var rest = id
        UUID_GROUPS.forEach { size ->
            rest = rest.removePrefix("-")
            if (rest.length < size || !rest.take(size).all(::isHex)) return false
            rest = rest.drop(size)
        }
        return true
    }

    private fun isVlessEncryption(raw: String): Boolean {
        val parts = raw.split('.')
        if (parts.size < 4 || parts[0] != "mlkem768x25519plus") return false
        if (parts[1] !in setOf("native", "xorpub", "random") || parts[2] !in setOf("0rtt", "1rtt")) return false
        // Short parts are padding settings; the keys follow
        val keys = parts.drop(3).dropWhile { it.length < 20 }
        return keys.isNotEmpty() && keys.all { urlBase64Size(it) in setOf(32, VLESS_SERVER_KEY_BYTES) }
    }

    private fun isPrivateAddress(raw: String): Boolean {
        val host = raw.trim().removePrefix("[").removeSuffix("]").lowercase()
        if (':' in host) {
            return host == "::1" || host.startsWith("fc") || host.startsWith("fd") || Regex("^fe[89ab]").containsMatchIn(host)
        }
        if (XrayOutboundBuilder.isIpLiteral(host)) {
            val (a, b) = host.split('.').map { it.toInt() }
            return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
        }
        val name = host.removeSuffix(".")
        return DOTLESS_NAME.matches(name) || PRIVATE_DOMAINS.any { name == it || name.endsWith(".$it") }
    }

    internal fun isHex(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    /** Xray wants Shadowsocks 2022 keys in standard Base64 with padding; links often leave the padding out. */
    fun shadowsocks2022Keys(raw: String): String = raw.trim().split(':').joinToString(":") { key ->
        val plain = key.trimEnd('=').replace('-', '+').replace('_', '/')
        plain + "=".repeat((4 - plain.length % 4) % 4)
    }

    /** Like [base64Size], for values Xray reads only as URL-safe Base64 without padding. */
    internal fun urlBase64Size(text: String): Int = if (text.any { it in "+/=" }) -1 else base64Size(text)

    /** Decoded size of standard or URL-safe Base64, with or without padding; -1 when it is not Base64. */
    private fun base64Size(text: String): Int =
        runCatching { Base64Compat.decode(text).size }.getOrDefault(-1)
}
