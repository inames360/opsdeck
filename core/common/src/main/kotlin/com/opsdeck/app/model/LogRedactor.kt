package com.opsdeck.app.model

import com.opsdeck.app.vpn.LinkSettings

/**
 * Scrubs sensitive credentials (PEM private keys, proxy URI UUIDs/passwords, query token/key params,
 * Bearer/Basic auth headers, OCIDs, provider tokens, JWTs, and JSON/KV secret fields)
 * before emitting logs, exporting diagnostic bundles, or sending text to an external AI model.
 */
object LogRedactor {
    private val PEM_BLOCK_REGEX = Regex(
        "-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"
    )
    private val PROXY_URI_CRED_REGEX = Regex(
        "(?i)\\b(vless|trojan|ss|socks5|socks4|https?)://([^@\\s]+)@"
    )
    private val VMESS_URI_REGEX = Regex(
        "(?i)\\bvmess://[A-Za-z0-9+/=_-]{8,}"
    )
    private val LEGACY_SS_URI_REGEX = Regex(
        "(?i)\\bss://[A-Za-z0-9+/=_-]{16,}"
    )
    private val URL_QUERY_SECRET_REGEX = Regex(
        "(?i)([?&](?:token|key|api_?key|access_token|secret|password|passwd|passphrase|auth|${LinkSettings.SECRET_NAMES.joinToString("|")})=)" +
            // Nothing to hide in "encryption=none". JSON in a link has quotes of its own.
            "(?!none(?:[&#\\s\"']|$))(\\{[^&#\\s]*|[^&#\\s\"']+)"
    )
    private val TAILSCALE_KEY_REGEX = Regex(
        "(?i)\\btskey-(?:api|client|auth|key)-[A-Za-z0-9_-]{6,}"
    )
    private val CLOUDFLARE_TOKEN_REGEX = Regex(
        "\\bcfut_[A-Za-z0-9]{20,}"
    )
    private val GITHUB_TOKEN_REGEX = Regex(
        "\\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}"
    )
    private val AWS_KEY_REGEX = Regex(
        "\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b"
    )
    private val PROVIDER_API_KEY_REGEX = Regex(
        "\\bsk-(?:ant-|proj-)?[A-Za-z0-9_-]{20,}"
    )
    private val JWT_REGEX = Regex(
        "\\beyJ[A-Za-z0-9_-]{8,}\\.eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}"
    )
    private val OCID_REGEX = Regex(
        "\\bocid1\\.[a-z]+\\.oc1\\.[a-z0-9-]*\\.(?!aaaaaaaaexample)[a-z0-9]{16,}"
    )
    private val AUTH_HEADER_REGEX = Regex(
        "(?i)((?:Proxy-)?Authorization\\s*:\\s*(?:Bearer|Basic)\\s+)([^\\s,;\"']+)"
    )
    private val API_KEY_HEADER_REGEX = Regex(
        "(?i)(X-(?:Auth|API)-Key\\s*:\\s*)([^\\s,;\"']+)"
    )
    private val JSON_SECRET_REGEX = Regex(
        "(?i)(\"(?:password|passwd|passphrase|key_?passphrase|secret|token|api_?key|access_token|private_?key|client_?secret|oauth_?client_?secret|cloudflare_?api_?token)\"\\s*:\\s*\")([^\"]+)(\")"
    )
    private val KV_SECRET_REGEX = Regex(
        "(?i)(\\b(?:password|passwd|passphrase|key_?passphrase|secret|token|api_?key|access_token|oauth_?client_?secret)\\s*[=:]\\s*)([^\\s,;\"']+)"
    )

    private val IPV4_REGEX = Regex("""(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\d.])""")

    /** Groups of letters and digits between colons. The caller decides which of them are an address. */
    private val COLON_GROUPS_REGEX = Regex("""(?:[0-9A-Za-z]{0,20}:){2,20}[0-9A-Za-z]{0,20}""")

    /**
     * Masks IPv4 addresses down to their first octet (`198.x.x.x`) and IPv6 addresses down to their first group
     * (`2001::x`), so app logs and diagnostic exports never carry a server, LAN or tailnet address. Loopback, `0.0.0.0`
     * and `::` stay readable because they identify nothing.
     */
    fun maskIpAddresses(input: String): String {
        if (input.isEmpty()) return input
        return maskIpv6Addresses(maskIpv4Addresses(input))
    }

    private fun maskIpv6Addresses(input: String): String = COLON_GROUPS_REGEX.replace(input) { m ->
        // "2001:db8::1: refused" ends with a colon of the sentence, and "to:2001:db8::1" starts with a label
        val end = if (m.value.endsWith(":") && !m.value.endsWith("::")) ":" else ""
        val text = m.value.removeSuffix(end)
        val address = listOf(text, text.substringAfter(':')).firstOrNull(::isIpv6Address)
        if (address == null || address == "::" || address == "::1") {
            m.value
        } else {
            text.removeSuffix(address) + address.substringBefore(':') + "::x" + end
        }
    }

    private fun isIpv6Address(text: String): Boolean {
        val groups = text.split(':')
        if (text != "::" && groups.all { it.isEmpty() }) return false
        if (groups.any { it.length > 4 || !it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } }) return false
        return if (text.contains("::")) groups.count { it.isNotEmpty() } <= 7 else groups.size == 8
    }

    private fun maskIpv4Addresses(input: String): String {
        return IPV4_REGEX.replace(input) { m ->
            val octets = m.groupValues.drop(1).map { it.toIntOrNull() ?: 999 }
            when {
                octets.any { it > 255 } -> m.value
                octets[0] == 127 || octets.all { it == 0 } -> m.value
                else -> "${octets[0]}.x.x.x"
            }
        }
    }

    /** Endings that are also file types or names in code (.sh, .py, .so, .md, .id, .to, .run, .name) are left out. */
    private const val HOST_TLDS =
        "com|net|org|io|dev|app|cloud|me|co|xyz|info|biz|top|site|online|tech|host|server|link|club|vip|" +
            "us|uk|de|fr|nl|jp|kr|hk|sg|tw|cn|ru|in|eu|ca|au|ch|se|lan|local|internal|home|arpa|" +
            "cc|tv|ai|gg|la|fm|ly|im|pw|tk|ml|ga|cf|gq|su|asia|pro|one|fun|icu|website|shop|mobi|edu|gov|" +
            "it|es|be|at|dk|fi|no|pl|pt|cz|ro|gr|tr|ua|il|ir|ae|br|mx|ar|za|nz|ie|my|th|vn|ph|kz"
    private val HOSTNAME_REGEX = Regex(
        "(?i)(?<![\\w.-])((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+)($HOST_TLDS)(?![\\w-]|\\.[\\w-])"
    )

    /** Documentation domains and public infrastructure that identify nobody's server. */
    private val PUBLIC_HOST_SUFFIXES = listOf(
        "example.com", "example.net", "example.org", "githubusercontent.com", "github.com",
        "cloudflare-dns.com", "dns.google", "android.com", "googleapis.com"
    )

    private val MASKED_HOST_REGEX = Regex("^h[0-9a-f]{4}\\.[a-z]+$")

    /** Package and class names such as `com.opsdeck.app` read like host names but name no server. */
    private val REVERSE_DNS_ROOTS = setOf("com", "org", "net", "io", "android", "androidx", "java", "javax", "kotlin", "kotlinx")

    /**
     * Masks fully qualified host names (`node-a.example-corp.io` becomes `h1f2e.io`), so logs and diagnostic
     * exports never name a server, tailnet or LAN host. The short tag is a 16-bit hash: lines about the same host
     * still match up, but it cannot be turned back into the name. Documentation domains stay readable.
     */
    fun maskHostnames(input: String): String {
        if (input.isEmpty()) return input
        return HOSTNAME_REGEX.replace(input) { m ->
            val host = m.value.lowercase()
            val keep = PUBLIC_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") } ||
                MASKED_HOST_REGEX.matches(host) || host.substringBefore('.') in REVERSE_DNS_ROOTS
            if (keep) {
                m.value
            } else {
                "h" + (host.hashCode() and 0xffff).toString(16).padStart(4, '0') + "." + m.groupValues[2].lowercase()
            }
        }
    }

    /** [redact] plus [maskIpAddresses] and [maskHostnames]: what logcat, the error log and diagnostic exports use. */
    fun redactForLog(input: String): String = maskHostnames(maskIpAddresses(redact(input)))

    fun redact(input: String): String {
        if (input.isEmpty()) return input
        var out = PEM_BLOCK_REGEX.replace(input, "[REDACTED_PRIVATE_KEY]")
        out = PROXY_URI_CRED_REGEX.replace(out) { m -> "${m.groupValues[1]}://[REDACTED]@" }
        out = VMESS_URI_REGEX.replace(out, "vmess://[REDACTED]")
        out = LEGACY_SS_URI_REGEX.replace(out, "ss://[REDACTED]")
        out = URL_QUERY_SECRET_REGEX.replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
        out = TAILSCALE_KEY_REGEX.replace(out, "[REDACTED_TSKEY]")
        out = CLOUDFLARE_TOKEN_REGEX.replace(out, "[REDACTED_CF_TOKEN]")
        out = GITHUB_TOKEN_REGEX.replace(out, "[REDACTED_GH_TOKEN]")
        out = AWS_KEY_REGEX.replace(out, "[REDACTED_AWS_KEY]")
        out = PROVIDER_API_KEY_REGEX.replace(out, "[REDACTED_API_KEY]")
        out = JWT_REGEX.replace(out, "[REDACTED_JWT]")
        out = OCID_REGEX.replace(out, "[REDACTED_OCID]")
        out = AUTH_HEADER_REGEX.replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
        out = API_KEY_HEADER_REGEX.replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
        out = JSON_SECRET_REGEX.replace(out) { m -> "${m.groupValues[1]}[REDACTED]${m.groupValues[3]}" }
        out = KV_SECRET_REGEX.replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
        return out
    }
}
