package com.opsdeck.app.vpn

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * Pure Kotlin AdBlock domain, allowlist, and GeoIP/LAN CIDR helpers extracted from [XrayConfigBuilder]
 * so the main config builder stays comfortably below the 900-line quality gate.
 */
internal object XrayAdBlockConfigSupport {

    /**
     * Covers the whole default list set (about 13,000 domains after geosite dedupe) at no measurable core memory
     * cost; 60,000 entries cost about 20 MB. Domains past the cap are still blocked by the routing rule.
     */
    const val DNS_SINKHOLE_MAX_DOMAINS = 20_000
    const val DOH_CANARY_DOMAIN = "use-application-dns.net"
    const val DEFAULT_LAN_SOCKS_PORT = 10808
    const val DEFAULT_LAN_HTTP_PORT = 10809

    fun buildLanProxyInbounds(socksPort: Int, httpPort: Int): List<JsonObject> = listOf(
        JsonObject().apply {
            addProperty("tag", "lan-socks-in")
            addProperty("port", socksPort.coerceIn(1024, 65535))
            addProperty("listen", "0.0.0.0")
            addProperty("protocol", "socks")
            add("settings", JsonObject().apply {
                addProperty("auth", "noauth")
                addProperty("udp", true)
            })
            add("sniffing", JsonObject().apply {
                addProperty("enabled", true)
                add("destOverride", JsonArray().apply { add("http"); add("tls"); add("quic") })
            })
        },
        JsonObject().apply {
            addProperty("tag", "lan-http-in")
            addProperty("port", httpPort.coerceIn(1024, 65535))
            addProperty("listen", "0.0.0.0")
            addProperty("protocol", "http")
            add("sniffing", JsonObject().apply {
                addProperty("enabled", true)
                add("destOverride", JsonArray().apply { add("http"); add("tls"); add("quic") })
            })
        }
    )

    /**
     * Sends traffic straight to the internet, over IPv4 only. [guardsThisPhone]: other devices use this proxy, and a
     * name that a rule sends direct is looked up only here, too late for [buildLanLoopbackGuardRules] to see its address.
     */
    fun buildDirectOutbound(guardsThisPhone: Boolean = false, tag: String = TrafficRouteTags.DIRECT): JsonObject =
        directOutbound(tag, if (guardsThisPhone) THIS_PHONE_RANGES else emptyList())

    /** The direct way for other devices. A name can lead to a private address, which is only known when it is dialed. */
    fun buildLanDirectOutbound(): JsonObject = directOutbound(TrafficRouteTags.LAN_DIRECT, CLOSED_TO_LAN)

    private fun directOutbound(tag: String, blocked: List<String>): JsonObject = JsonObject().apply {
        addProperty("tag", tag)
        addProperty("protocol", "freedom")
        if (blocked.isNotEmpty()) add("settings", JsonObject().apply {
            add("firewall", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("action", "block")
                    add("ip", XrayConfigSections.strings(blocked))
                    addProperty("delay", 0)
                })
            })
        })
        add("streamSettings", JsonObject().apply {
            add("sockopt", XrayOutboundBuilder.connectionSockopt().apply {
                addProperty("domainStrategy", "UseIPv4")
                // As without a VPN: the app itself decides whether an idle connection is worth a packet
                addProperty("tcpKeepAliveIdle", -1)
            })
        })
    }

    /** Refuses everything sent to it. Replaces the `blackhole` outbound, which Xray is going to remove. */
    fun buildBlockOutbound(): JsonObject = JsonObject().apply {
        addProperty("tag", "block")
        addProperty("protocol", "freedom")
        add("settings", JsonObject().apply {
            add("firewall", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("action", "block")
                    // Close at once. Without this Xray holds every blocked connection open for 30 to 90 seconds.
                    addProperty("delay", 0)
                    addProperty("logLevel", "none")
                })
            })
        })
    }

    /** Core log. With [recordPath], info lines (which name blocked domains) go there. */
    fun buildLogSettings(lowPowerMode: Boolean, recordPath: String?): JsonObject = JsonObject().apply {
        addProperty("loglevel", if (recordPath != null) "info" else if (lowPowerMode) "error" else "warning")
        if (recordPath != null) addProperty("error", recordPath)
        // Otherwise the core prints every connection with its destination to the system log
        addProperty("access", "none")
    }

    /**
     * Blocks both local/VPS `localhost` names and all loopback / unspecified / IPv4-mapped loopback
     * IP ranges so unauthenticated LAN/hotspot clients can never reach phone-local or VPS-local services.
     */
    fun buildLanLoopbackGuardRules(inboundTags: List<String>): List<JsonObject> = listOf(
        JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { inboundTags.forEach { add(it) } })
            add("domain", JsonArray().apply {
                add("localhost")
                add("domain:localhost")
                add("full:ip6-localhost")
                add("full:ip6-loopback")
                // 127.1, 2130706433 and 0x7f000001 are names to Xray, but the phone's resolver reads them as 127.0.0.1
                add(NUMERIC_NAME_RULE)
            })
            addProperty("outboundTag", "block")
        },
        JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { inboundTags.forEach { add(it) } })
            add("ip", XrayConfigSections.strings(CLOSED_TO_LAN))
            addProperty("outboundTag", "block")
        }
    )

    /**
     * What goes direct leaves through [buildLanDirectOutbound] when it comes from [lanInbounds]. The rules keep their
     * order. Rules for a login are for the app itself.
     */
    fun sendLanDirectApart(rules: JsonArray, lanInbounds: List<String>): JsonArray = JsonArray().apply {
        rules.map { it.asJsonObject }.forEach { rule ->
            val exit = rule.get("outboundTag")?.asString?.let { TrafficRouteTags.split(it).second }
            if (exit == TrafficRouteTags.DIRECT && !rule.has("user")) {
                val from = rule.getAsJsonArray("inboundTag")?.map { it.asString }?.filter { it in lanInbounds } ?: lanInbounds
                if (from.isNotEmpty()) add(rule.deepCopy().apply {
                    add("inboundTag", XrayConfigSections.strings(from))
                    addProperty("outboundTag", TrafficRouteTags.LAN_DIRECT)
                })
            }
            add(rule)
        }
    }

    /**
     * 0.0.0.0/8 and ::/128 also hit local services on Linux. IPv4-mapped forms (::ffff:127.0.0.1) match the IPv4
     * ranges; Xray refuses to start when such a range is listed itself.
     */
    private val THIS_PHONE_RANGES = listOf("127.0.0.0/8", "0.0.0.0/8", "::1/128", "::/128")

    /** Only there while the VPN is shared. */
    val LAN_INBOUNDS = listOf("lan-socks-in", "lan-http-in")

    /** Other devices may use the internet of this phone, not the networks it is in, such as Tailscale or the Wi-Fi at home. */
    private val CLOSED_TO_LAN: List<String> get() = (THIS_PHONE_RANGES + PRIVATE_AND_TAILSCALE_CIDRS).distinct()

    /** Names whose last part is a number. No real site has one. */
    private const val NUMERIC_NAME_RULE = "regexp:(^|\\.)([0-9]+|0[xX][0-9a-fA-F]*)\\.?$"

    val STRICT_DOH_BYPASS_DOMAINS: List<String> = listOf(
        "dns.google",
        "cloudflare-dns.com",
        "mozilla.cloudflare-dns.com",
        "dns.quad9.net",
        "doh.opendns.com",
        "dns.nextdns.io",
        "doh.pub",
        "dns.alidns.com",
        "dns.pub",
        "sm2.doh.pub",
        "dot.pub",
        "doh.360.cn",
        "dns.cloudflare.com",
        "one.one.one.one",
        "dns.adguard-dns.com",
        "dns.adguard.com",
        "doh.dns.sb",
        "dns.twnic.tw"
    )

    val STRICT_DOH_BYPASS_IPS: List<String> = listOf(
        "8.8.8.8",
        "8.8.4.4",
        "1.1.1.1",
        "1.0.0.1",
        "9.9.9.9",
        "149.112.112.112",
        "223.5.5.5",
        "223.6.6.6",
        "119.29.29.29"
    )

    // Excludes WeChat (dns.weixin.qq.com*) and Alibaba core (httpdns.alicdn.com, httpdns-*.aliyuncs.com) to avoid breakage.
    val STRICT_HTTPDNS_BYPASS_DOMAINS: List<String> = listOf(
        "httpdns.volcengineapi.com",
        "httpdns.bilivideo.com",
        "kuaishou.httpdns.pro",
        "httpdns.pro",
        "httpdns.zhihu.com",
        "httpdns.baidu.com",
        "httpsdns.baidu.com",
        "httpdns.baidubce.com",
        "httpdns.bcelive.com",
        "httpdns.meituan.com",
        "httpdnsvip.meituan.com",
        "httpdnsmultiapivip.meituan.com",
        "dns.weibo.cn",
        "dns.jd.com",
        "dns.iqiyi.com",
        "doh.iqiyi.com",
        "dns.qiyipic.iqiyi.com",
        "httpdns.music.163.com",
        "httpdns.n.netease.com",
        "httpdns-sdk.n.netease.com",
        "httpdns.ocloud.oppomobile.com",
        "httpdns.ocloud.heytapmobi.com",
        "httpdns.platform.dbankcloud.cn",
        "httpdns.browser.miui.com"
    )

    private val VALID_ADBLOCK_DOMAIN_REGEX =
        Regex("""^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$""")

    /** Resolvers this app itself asks by name. */
    val OWN_RESOLVER_NAMES: Set<String> = setOf("dns.alidns.com", "dns.google", "cloudflare-dns.com")

    /**
     * Strict parents of every allowed domain. `dns.hosts` has no exceptions and `domain:x` also answers for every
     * subdomain, so sinkholing one of these would still break the allowed subdomain.
     */
    private fun parentsOfAllowed(allowedSet: Set<String>): Set<String> {
        if (allowedSet.isEmpty()) return emptySet()
        val out = HashSet<String>()
        for (allowed in allowedSet) {
            var dot = allowed.indexOf('.')
            while (dot > 0 && dot + 1 < allowed.length) {
                out.add(allowed.substring(dot + 1))
                dot = allowed.indexOf('.', dot + 1)
            }
        }
        return out
    }

    /**
     * Sites the user blocks below a site the user allows: the more exact entry wins, so these are blocked before the
     * allow rules are read. One that itself has an allowed site below it is left out, or that site would stop working.
     */
    fun ownBlocksBelowAllowed(customBlockedDomains: List<String>, allowedSet: Set<String>): Set<String> {
        if (allowedSet.isEmpty()) return emptySet()
        val allowedParents = parentsOfAllowed(allowedSet)
        return customBlockedDomains.mapNotNull { sanitizeAdBlockDomain(it) }
            .filterTo(LinkedHashSet()) { it !in allowedSet && it !in allowedParents && isDomainAllowed(it, allowedSet) }
    }

    /**
     * Domains answered with `0.0.0.0`. Leaves out allowed domains and any blocked parent of an allowed domain; that
     * parent stays blocked by the routing rule, which runs after the explicit allow rule. The same goes for a rule that
     * covers one of [ownNames]: the app looks those up here too.
     */
    fun collectDnsSinkholeDomains(
        customBlockedDomains: List<String>,
        baseDomains: List<String>,
        filterListDomains: List<String>,
        allowedSet: Set<String>,
        maxDomains: Int = DNS_SINKHOLE_MAX_DOMAINS,
        ownNames: Set<String> = OWN_RESOLVER_NAMES
    ): Set<String> {
        val cap = maxDomains.coerceAtLeast(0)
        if (cap == 0) return emptySet()
        val allowedParents = parentsOfAllowed(allowedSet)
        val needed = ownNames + parentsOfAllowed(ownNames)
        return LinkedHashSet<String>(minOf(cap, 2_560)).apply {
            fun take(src: List<String>) {
                for (i in src.indices) {
                    if (size >= cap) return
                    val clean = sanitizeAdBlockDomain(src[i]) ?: continue
                    if (allowedSet.isNotEmpty() && isDomainAllowed(clean, allowedSet)) continue
                    if (clean in allowedParents || clean in needed) continue
                    add(clean)
                }
            }
            addAll((ownBlocksBelowAllowed(customBlockedDomains, allowedSet) - needed).take(cap))
            take(customBlockedDomains)
            take(baseDomains)
            take(filterListDomains)
        }
    }

    /**
     * `tun-in`-scoped strict DNS bypass guard: blocks external DoT (:853), well-known app/browser DoH
     * endpoints and direct-IP DoH on :443, and non-breaking CN app HTTPDNS endpoints on :80,:443 so apps
     * cannot skip Xray's sinkhole, without affecting Xray's own `dns-internal`.
     */
    fun buildStrictDnsGuardRules(): List<JsonObject> = listOf(
        JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("tun-in") })
            addProperty("port", "853")
            addProperty("outboundTag", "block")
            addProperty("ruleTag", XrayConfigSections.REFUSED)
        },
        JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("tun-in") })
            addProperty("port", "443")
            add("domain", JsonArray().apply {
                STRICT_DOH_BYPASS_DOMAINS.forEach { add("domain:$it") }
            })
            addProperty("outboundTag", "block")
            addProperty("ruleTag", XrayConfigSections.REFUSED)
        },
        JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("tun-in") })
            addProperty("port", "443")
            add("ip", JsonArray().apply {
                STRICT_DOH_BYPASS_IPS.forEach { add(it) }
            })
            addProperty("outboundTag", "block")
            addProperty("ruleTag", XrayConfigSections.REFUSED)
        },
        JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("tun-in") })
            addProperty("port", "80,443")
            add("domain", JsonArray().apply {
                STRICT_HTTPDNS_BYPASS_DOMAINS.forEach { add("domain:$it") }
            })
            addProperty("outboundTag", "block")
            addProperty("ruleTag", XrayConfigSections.REFUSED)
        }
    )

    fun sanitizeAdBlockRegex(raw: String): String? {
        val clean = raw.trim().removePrefix("regexp:").trim()
        if (clean.isEmpty() || clean.length > 256) return null
        if (clean.any { it.isISOControl() || it.isWhitespace() || it == '"' }) return null
        return if (runCatching { Regex(clean) }.isSuccess) clean else null
    }

    fun isRegexOverlappingAllowlist(pattern: String, allowedSet: Set<String>): Boolean {
        if (allowedSet.isEmpty()) return false
        val regex = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull() ?: return true
        val unescaped = pattern.replace("\\.", ".").lowercase()
        for (allowed in allowedSet) {
            if (regex.containsMatchIn(allowed)) return true
            val rootTokenRe = Regex("""(?:^|[.(|:\]])(?:[a-z0-9-]+\.)?${Regex.escape(allowed)}(?=[)|$])""")
            if (rootTokenRe.containsMatchIn(unescaped)) return true
        }
        return false
    }

    fun collectDnsSinkholeRegexPatterns(
        blockedRegexPatterns: List<String>,
        allowedSet: Set<String>
    ): List<String> {
        if (blockedRegexPatterns.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>(blockedRegexPatterns.size)
        for (i in blockedRegexPatterns.indices) {
            val clean = sanitizeAdBlockRegex(blockedRegexPatterns[i]) ?: continue
            if (isRegexOverlappingAllowlist(clean, allowedSet)) continue
            out.add(clean)
        }
        return out.toList()
    }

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
        // Listed before the ad-blocking resolver: as a fallback it would answer every other name too, unfiltered
        addProperty("skipFallback", true)
        // The other resolvers must still get their turn before Android gives up
        addProperty("timeoutMs", 2_000)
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
        allowedDomains: Set<String> = emptySet(),
        blockedRegexPatterns: List<String> = emptyList()
    ): String {
        val estimated = filterListDomains.size + customBlockedDomains.size + baseDomains.size + blockedRegexPatterns.size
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
        if (blockedRegexPatterns.isNotEmpty()) {
            val seenRegex = HashSet<String>(blockedRegexPatterns.size)
            for (i in blockedRegexPatterns.indices) {
                val clean = sanitizeAdBlockRegex(blockedRegexPatterns[i]) ?: continue
                if (seenRegex.add(clean)) {
                    if (!first) sb.append(',')
                    sb.append(com.opsdeck.app.model.JsonCodecs.compact.toJson("regexp:$clean"))
                    first = false
                }
            }
        }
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
