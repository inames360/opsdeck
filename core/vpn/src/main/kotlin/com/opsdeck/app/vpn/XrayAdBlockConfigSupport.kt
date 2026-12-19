package com.opsdeck.app.vpn

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * Pure Kotlin AdBlock domain, allowlist, and GeoIP/LAN CIDR helpers extracted from [XrayConfigBuilder]
 * so the main config builder stays comfortably below the 900-line quality gate.
 */
internal object XrayAdBlockConfigSupport {

    const val DNS_SINKHOLE_MAX_DOMAINS = 2_500
    const val DOH_CANARY_DOMAIN = "use-application-dns.net"

    val STRICT_DOH_BYPASS_DOMAINS: List<String> = listOf(
        "dns.google",
        "cloudflare-dns.com",
        "mozilla.cloudflare-dns.com",
        "dns.quad9.net",
        "doh.opendns.com",
        "dns.nextdns.io",
        "doh.pub",
        "dns.alidns.com"
    )

    private val VALID_ADBLOCK_DOMAIN_REGEX =
        Regex("""^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$""")

    fun collectDnsSinkholeDomains(
        customBlockedDomains: List<String>,
        baseDomains: List<String>,
        filterListDomains: List<String>,
        allowedSet: Set<String>,
        maxDomains: Int = DNS_SINKHOLE_MAX_DOMAINS
    ): Set<String> {
        val cap = maxDomains.coerceAtLeast(0)
        if (cap == 0) return emptySet()
        return LinkedHashSet<String>(minOf(cap, 2_560)).apply {
            fun take(src: List<String>) {
                for (i in src.indices) {
                    if (size >= cap) return
                    val clean = sanitizeAdBlockDomain(src[i]) ?: continue
                    if (allowedSet.isNotEmpty() && isDomainAllowed(clean, allowedSet)) continue
                    add(clean)
                }
            }
            take(customBlockedDomains)
            take(baseDomains)
            take(filterListDomains)
        }
    }

    /**
     * `tun-in`-scoped strict DNS bypass guard: blocks external DoT (:853) and well-known app/browser DoH
     * endpoints on :443 so apps cannot skip Xray's sinkhole, without affecting Xray's own `dns-internal`.
     */
    fun buildStrictDnsGuardRules(): List<JsonObject> = listOf(
        JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("tun-in") })
            addProperty("port", "853")
            addProperty("outboundTag", "block")
        },
        JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("tun-in") })
            addProperty("port", "443")
            add("domain", JsonArray().apply {
                STRICT_DOH_BYPASS_DOMAINS.forEach { add("domain:$it") }
            })
            addProperty("outboundTag", "block")
        }
    )

    fun sanitizeAdBlockDomain(raw: String): String? {
        val clean = raw.trim().lowercase().removePrefix("domain:").trim()
        if (clean.isEmpty() || clean.length > 253) return null
        if (!VALID_ADBLOCK_DOMAIN_REGEX.matches(clean)) return null
        return clean
    }

    fun normalizeAllowedSet(raw: List<String>): Set<String> {
        if (raw.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>(raw.size)
        for (i in raw.indices) {
            sanitizeAdBlockDomain(raw[i])?.let { out.add(it) }
        }
        return out
    }

    fun isDomainAllowed(domain: String, allowedSet: Set<String>): Boolean {
        if (allowedSet.isEmpty()) return false
        if (domain in allowedSet) return true
        var dot = domain.indexOf('.')
        while (dot > 0 && dot + 1 < domain.length) {
            if (domain.substring(dot + 1) in allowedSet) return true
            dot = domain.indexOf('.', dot + 1)
        }
        return false
    }

    fun buildAllowlistDnsServer(allowedSet: Set<String>): JsonObject = JsonObject().apply {
        addProperty("address", "1.1.1.1")
        add("domains", JsonArray().apply {
            allowedSet.forEach { add("domain:$it") }
        })
        addProperty("skipFallback", false)
    }

    fun buildAllowlistRoutingRule(allowedSet: Set<String>, outboundTag: String): JsonObject = JsonObject().apply {
        addProperty("type", "field")
        add("domain", JsonArray().apply {
            allowedSet.forEach { add("domain:$it") }
        })
        addProperty("outboundTag", outboundTag)
    }

    fun serializeBlockedDomainsArrayJson(
        includeGeositeAds: Boolean,
        baseDomains: List<String>,
        filterListDomains: List<String>,
        customBlockedDomains: List<String>,
        allowedDomains: Set<String> = emptySet()
    ): String {
        val estimated = filterListDomains.size + customBlockedDomains.size + baseDomains.size
        val seen = HashSet<String>(minOf(estimated + 16, 65_536))
        val sb = StringBuilder(minOf(estimated * 28 + 64, 4 * 1024 * 1024))
        sb.append('[')
        var first = true
        if (includeGeositeAds) {
            sb.append("\"geosite:category-ads-all\"")
            first = false
        }
        fun emitList(source: List<String>) {
            for (i in source.indices) {
                val clean = sanitizeAdBlockDomain(source[i]) ?: continue
                if (allowedDomains.isNotEmpty() && isDomainAllowed(clean, allowedDomains)) continue
                if (seen.add(clean)) {
                    if (!first) sb.append(',')
                    sb.append("\"domain:").append(clean).append('"')
                    first = false
                }
            }
        }
        emitList(baseDomains)
        emitList(filterListDomains)
        emitList(customBlockedDomains)
        sb.append(']')
        seen.clear()
        return sb.toString()
    }

    val DEFAULT_ADBLOCK_DOMAINS: List<String> = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "app-measurement.com",
        "google-analytics.com",
        "ads.facebook.com",
        "an.facebook.com",
        "pixel.facebook.com",
        "analytics.tiktok.com",
        "ads-sg.tiktok.com",
        "ads.twitter.com",
        "amazon-adsystem.com",
        "taboola.com",
        "outbrain.com",
        "criteo.com",
        "criteo.net",
        "applovin.com",
        "applvn.com",
        "unityads.unity3d.com",
        "vungle.com",
        "chartboost.com",
        "ironsrc.com",
        "supersonicads.com",
        "adjust.com",
        "appsflyer.com",
        "branch.io",
        "mixpanel.com",
        "amplitude.com",
        "scorecardresearch.com",
        "adnxs.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "moatads.com",
        "doubleverify.com",
        "adsrvr.org",
        "demdex.net",
        "omtrdc.net",
        "hotjar.com",
        "fullstory.com",
        "bugsnag.com",
        "crashlytics.com",
        "ads.yahoo.com",
        "advertising.com",
        "admob.com",
        "flurry.com"
    )

    val PRIVATE_AND_TAILSCALE_CIDRS: List<String> = listOf(
        "127.0.0.0/8",
        "10.0.0.0/8",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "100.64.0.0/10",
        "169.254.0.0/16",
        "::1/128",
        "fc00::/7",
        "fe80::/10"
    )

    val SUPPORTED_GEOIP_BYPASS_COUNTRIES: List<Pair<String, String>> = listOf(
        "HK" to "Hong Kong",
        "CN" to "China",
        "TW" to "Taiwan",
        "MO" to "Macau",
        "SG" to "Singapore",
        "JP" to "Japan",
        "KR" to "South Korea",
        "US" to "United States",
        "GB" to "United Kingdom",
        "DE" to "Germany",
        "AU" to "Australia",
        "CA" to "Canada"
    )

    private val SUPPORTED_GEOIP_BYPASS_SET: Set<String> =
        SUPPORTED_GEOIP_BYPASS_COUNTRIES.map { it.first }.toSet()

    fun normalizeGeoIpBypassCountries(codes: List<String>): List<String> =
        codes.asSequence()
            .map { it.trim().uppercase() }
            .filter { it in SUPPORTED_GEOIP_BYPASS_SET }
            .distinct()
            .toList()
}
