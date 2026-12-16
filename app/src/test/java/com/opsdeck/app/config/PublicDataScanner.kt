package com.opsdeck.app.config

import java.net.InetAddress

/**
 * Finds personal data / secrets that must never ship in the public build or the public repository.
 * Generic rules only (this file is public): non-allowlisted public IPv4 literals, real-looking OCIDs, private keys
 * with key material, provider tokens, JWTs. Exact personal values (domain, hostnames, IPs) come from an external
 * deny-list: env `OPSDECK_DENYLIST` (CI secret, one token per line) or `app/src/private/denylist.txt` locally.
 */
object PublicDataScanner {

    data class Finding(val source: String, val rule: String, val excerpt: String) {
        override fun toString() = "$source: $rule ($excerpt)"
    }

    private val IPV4 = Regex("""(?<![\d.\w])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\d.])""")
    /** UUID used as a proxy credential (vless/vmess/trojan/ss user part). Tests must use obvious placeholders. */
    private val PROXY_UUID = Regex("""(?i)\b(?:vless|vmess|trojan|ss)://([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})@""")

    /** Placeholder UUIDs: all-zero prefix, one repeated character per group, or the 1111-2222-3333-4444-5555 pattern. */
    fun isPlaceholderUuid(uuid: String): Boolean {
        val u = uuid.lowercase()
        if (u.startsWith("00000000-0000-") || u == "11111111-2222-3333-4444-555555555555") return true
        return u.split("-").all { group -> group.toSet().size == 1 }
    }

    private val OCID = Regex("""ocid1\.[a-z]+\.oc1\.[a-z0-9-]*\.([a-z0-9]{20,})""")
    private val KEY_BLOCK = Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----(?:\\n|\s|"|\+)*[A-Za-z0-9+/=]{40,}""")
    private val TOKENS = listOf(
        "Cloudflare API token" to Regex("""\bcfut_[A-Za-z0-9]{30,}"""),
        "Tailscale key" to Regex("""\btskey-(?:api|auth|client)-[A-Za-z0-9]{8,}-[A-Za-z0-9]{16,}"""),
        "GCP service-account key" to Regex(""""private_key_id"\s*:\s*"[0-9a-f]{40}""""),
        "JWT token" to Regex("""\beyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}"""),
        "GitHub token" to Regex("""\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}"""),
        "AWS access key" to Regex("""\b(?:AKIA|ASIA)[0-9A-Z]{16}\b"""),
        "Provider API key" to Regex("""\bsk-(?:ant-|proj-)?[A-Za-z0-9_-]{24,}""")
    )

    /** CIDR allow-list: private, loopback, documentation, CGNAT 100.64/10 (exact personal tailnet IPs are deny-listed), public DNS + Cloudflare anycast. */
    private val ALLOWED_CIDRS: List<Pair<Long, Int>> = listOf(
        "0.0.0.0/8", "10.0.0.0/8", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12", "192.168.0.0/16",
        "192.0.2.0/24", "198.51.100.0/24", "203.0.113.0/24", "198.18.0.0/15", "224.0.0.0/3",
        "100.64.0.0/10",
        // obvious placeholders / boundary values used by tests
        "100.1.1.1/32", "100.63.255.255/32", "100.128.0.1/32", "172.32.0.1/32",
        "1.1.1.1/32", "1.0.0.1/32", "8.8.8.8/32", "8.8.4.4/32", "9.9.9.9/32", "149.112.112.112/32",
        "223.5.5.5/32", "223.6.6.6/32", "76.76.2.2/32", "76.76.10.2/32", "208.67.222.222/32",
        "119.29.29.29/32", "114.114.114.114/32", "180.76.76.76/32",
        "173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22", "141.101.64.0/18", "108.162.192.0/18",
        "190.93.240.0/20", "188.114.96.0/20", "197.234.240.0/22", "198.41.128.0/17", "162.158.0.0/15", "104.16.0.0/13",
        "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22"
    ).map { cidr ->
        val (ip, bits) = cidr.split("/")
        ipToLong(ip) to bits.toInt()
    }

    private fun ipToLong(ip: String): Long = ip.split(".").fold(0L) { acc, p -> (acc shl 8) or p.toLong() }

    fun isAllowedIp(ip: String): Boolean {
        val v = ipToLong(ip)
        return ALLOWED_CIDRS.any { (net, bits) ->
            val mask = if (bits == 0) 0L else (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
            (v and mask) == (net and mask)
        }
    }

    fun denyList(projectRoot: java.io.File?): List<String> {
        val env = System.getenv("OPSDECK_DENYLIST").orEmpty().lines()
        val local = projectRoot?.resolve("app/src/private/denylist.txt")?.takeIf { it.exists() }?.readLines().orEmpty()
        return (env + local).map { it.trim() }.filter { it.length >= 4 && !it.startsWith("#") }.distinct()
    }

    fun findings(text: String, source: String, deny: List<String> = emptyList(), checkIps: Boolean = true): List<Finding> {
        val out = mutableListOf<Finding>()
        if (checkIps) IPV4.findAll(text).forEach { m ->
            val parts = m.groupValues.drop(1).map { it.toInt() }
            if (parts.all { it in 0..255 } && !isAllowedIp(m.value)) out += Finding(source, "public IPv4 literal", m.value.take(3) + "…")
        }
        OCID.findAll(text).forEach { m ->
            if (!m.groupValues[1].startsWith("aaaaaaaaexample") && !m.groupValues[1].matches(Regex("(?:x|a|0)+"))) {
                out += Finding(source, "real-looking OCID", m.value.take(18) + "…")
            }
        }
        PROXY_UUID.findAll(text).forEach { m ->
            if (!isPlaceholderUuid(m.groupValues[1])) out += Finding(source, "real-looking proxy UUID", m.groupValues[1].take(4) + "…")
        }
        KEY_BLOCK.findAll(text).forEach { out += Finding(source, "private key material", "-----BEGIN …") }
        TOKENS.forEach { (rule, re) -> re.findAll(text).forEach { out += Finding(source, rule, it.value.take(6) + "…") } }
        deny.forEach { token -> if (text.contains(token, ignoreCase = true)) out += Finding(source, "deny-listed personal value", token.take(2) + "…") }
        return out
    }

    @Suppress("unused")
    private fun isIp(s: String) = runCatching { InetAddress.getByName(s) }.isSuccess
}
