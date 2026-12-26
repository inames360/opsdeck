package com.opsdeck.app.vpn

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * Decides which names and addresses go through the proxy, go direct or are blocked, and which resolver answers them.
 * DNS and routing are kept together because they must agree: a resolver that is reached directly sees every name it
 * is asked for, outside the tunnel.
 */
internal class VpnRoutePlan(
    serverAddress: String,
    private val routingMode: VpnRoutingMode,
    bypassGeoIpCountries: List<String>,
    private val hasGeoData: Boolean,
    private val hasGeoIpData: Boolean,
    private val adBlockEnabled: Boolean,
    private val useAdBlockDns: Boolean,
    private val strictAdBlockDnsGuard: Boolean,
    private val tunInbound: Boolean,
    private val allowLanProxy: Boolean,
    customAllowedDomains: List<String>,
    cnAllowedDomains: Set<String>,
    private val sshProxyUser: String = ""
) {
    private val bypassCountries: List<String> = if (routingMode == VpnRoutingMode.GLOBAL_NO_ROUTING) {
        emptyList()
    } else {
        XrayConfigBuilder.normalizeGeoIpBypassCountries(routingMode.builtInGeoIpCountries + bypassGeoIpCountries)
    }
    private val bypassCn = "CN" in bypassCountries
    private val bypassHk = "HK" in bypassCountries

    /** The VPN server's own name, when it is not an IP address. It has to be resolved outside the tunnel. */
    private val serverName: String? = serverAddress.trim().lowercase().takeIf { host ->
        host.isNotEmpty() && !host.contains(":") && !host.matches(Regex("""^\d+\.\d+\.\d+\.\d+$"""))
    }

    val allowedSet: Set<String> =
        if (adBlockEnabled) XrayAdBlockConfigSupport.normalizeAllowedSet(customAllowedDomains) else emptySet()

    // Allowing a domain must only undo the ad block, not pull a bypassed China / HK domain into the proxy.
    private val cnDirectAllowed: Set<String> =
        if (bypassCn && hasGeoData) allowedSet.filterTo(LinkedHashSet()) { it in cnAllowedDomains } else emptySet()
    private val directAllowed: Set<String> =
        if (bypassHk) cnDirectAllowed + allowedSet.filter { it.endsWith(".hk") } else cnDirectAllowed

    /** Fixed addresses of the resolvers that are named in [dnsServers]. */
    fun addResolverHosts(hosts: JsonObject) {
        if (!bypassCn) return
        hosts.add("dns.google", XrayConfigSections.strings(listOf("8.8.8.8", "8.8.4.4")))
        hosts.add("dns.alidns.com", XrayConfigSections.strings(ALIDNS_IPS))
        hosts.add("cloudflare-dns.com", XrayConfigSections.strings(listOf("104.16.249.249", "104.16.248.249")))
    }

    fun dnsServers(): JsonArray = JsonArray().apply {
        // Reached directly and unencrypted, so limited to the names needed before the tunnel works
        val bootstrapNames = buildList {
            if (bypassCn) {
                add("full:dns.alidns.com")
                add("full:cloudflare-dns.com")
            }
            if (serverName != null) add("full:$serverName")
        }
        if (bootstrapNames.isNotEmpty()) add(XrayConfigSections.limitedDnsServer(ALIDNS_IPS.first(), bootstrapNames))
        if (serverName != null) add(XrayConfigSections.limitedDnsServer(BOOTSTRAP_FALLBACK_IP, listOf("full:$serverName")))

        // China domains are answered by the geosite:cn AliDNS server instead.
        val allowDnsDomains = allowedSet - cnDirectAllowed
        if (adBlockEnabled && useAdBlockDns && allowDnsDomains.isNotEmpty()) {
            add(XrayAdBlockConfigSupport.buildAllowlistDnsServer(allowDnsDomains))
        }
        if (bypassCn && hasGeoData) {
            add(XrayConfigSections.limitedDnsServer("https://dns.alidns.com/dns-query", listOf("geosite:private", "geosite:cn")))
        }
        // Everything else, through the proxy
        when {
            adBlockEnabled && useAdBlockDns -> XrayConfigBuilder.ADBLOCK_DNS_SERVERS
            bypassCn -> listOf("https://cloudflare-dns.com/dns-query", "1.1.1.1")
            else -> XrayConfigBuilder.PLAIN_DNS_SERVERS
        }.forEach { add(it) }
    }

    /** Rules in the order Xray tries them. [hasBlockedDomains]: the ad domain list is not empty. */
    fun routingRules(hasBlockedDomains: Boolean): JsonArray = JsonArray().apply {
        if (tunInbound) add(XrayConfigSections.tunDnsRule())
        if (allowLanProxy) {
            val lanInbounds = if (tunInbound) listOf("lan-socks-in", "lan-http-in") else listOf("socks-in", "http-in")
            XrayAdBlockConfigSupport.buildLanLoopbackGuardRules(lanInbounds).forEach { add(it) }
        }
        if (adBlockEnabled) addAdBlockRules(this, hasBlockedDomains)
        addResolverRules(this)
        if (routingMode.bypassesLan) add(XrayConfigSections.lanDirectRule())
        if (adBlockEnabled && tunInbound && strictAdBlockDnsGuard) {
            XrayAdBlockConfigSupport.buildStrictDnsGuardRules().forEach { add(it) }
        }
        if (tunInbound) add(XrayConfigSections.blockQuicRule())
        if (bypassCountries.isNotEmpty()) addCountryRules(this)
    }

    private fun addAdBlockRules(rules: JsonArray, hasBlockedDomains: Boolean) {
        val proxyAllowed = allowedSet - directAllowed
        if (directAllowed.isNotEmpty()) rules.add(XrayAdBlockConfigSupport.buildAllowlistRoutingRule(directAllowed, outboundTag = "direct"))
        if (proxyAllowed.isNotEmpty()) rules.add(XrayAdBlockConfigSupport.buildAllowlistRoutingRule(proxyAllowed, outboundTag = "proxy"))
        if (hasBlockedDomains) rules.add(XrayConfigSections.blockedDomainsRule())
        // Block DoT to whichever resolvers the TUN hands Android, so Automatic Private DNS cannot skip the sinkhole.
        if (tunInbound) {
            rules.add(XrayConfigSections.adBlockDotFallbackRule(XrayConfigBuilder.tunDnsServers(adBlockOn = true, useAdBlockDns = useAdBlockDns)))
        }
    }

    /** GFW anti-poisoning: only the bootstrap resolvers and AliDNS are reached directly, all other DNS uses the proxy. */
    private fun addResolverRules(rules: JsonArray) {
        if (bypassCn || serverName != null) {
            val directIps = if (serverName != null) ALIDNS_IPS + BOOTSTRAP_FALLBACK_IP else ALIDNS_IPS
            rules.add(XrayConfigSections.rule("direct", inboundTag = DNS_TAG, ips = directIps))
            rules.add(XrayConfigSections.rule("direct", inboundTag = DNS_TAG, domains = listOf("full:dns.alidns.com")))
        }
        rules.add(XrayConfigSections.rule("proxy", inboundTag = DNS_TAG))
    }

    private fun addCountryRules(rules: JsonArray) {
        // A firewall that blocks SSH blocks it to Hong Kong too; only servers inside China are better reached directly.
        if (sshProxyUser.isNotEmpty()) {
            if (bypassCn && hasGeoIpData) rules.add(XrayConfigSections.rule("direct", ips = listOf("geoip:cn"), user = sshProxyUser))
            rules.add(XrayConfigSections.rule("proxy", user = sshProxyUser))
        }
        // Keep Google & frontier AI services on proxy before GeoIP direct rules so HK/regional CDN edge IPs never bypass.
        if (hasGeoData) rules.add(XrayConfigSections.rule("proxy", domains = listOf("geosite:google", "geosite:category-ai-!cn")))
        if (hasGeoIpData) {
            rules.add(XrayConfigSections.rule("direct", ips = listOf("geoip:private") + bypassCountries.map { "geoip:${it.lowercase()}" }))
        }
        val directDomains = buildList {
            if (hasGeoData) add("geosite:private")
            if (hasGeoData && bypassCn) add("geosite:cn")
            if (bypassHk) add("domain:hk")
        }
        if (directDomains.isNotEmpty()) rules.add(XrayConfigSections.rule("direct", domains = directDomains))
    }

    /**
     * geoip:* rules only match resolved IPs; IPIfNonMatch resolves domains that miss the geosite rules so regional
     * CDN/edge sites without a geosite entry still go direct.
     */
    val domainStrategy: String =
        if (bypassCountries.isNotEmpty() || (allowLanProxy && routingMode.bypassesLan)) "IPIfNonMatch" else "AsIs"

    private companion object {
        const val DNS_TAG = "dns-internal"
        const val BOOTSTRAP_FALLBACK_IP = "1.0.0.1"
        val ALIDNS_IPS = listOf("223.5.5.5", "223.6.6.6")
    }
}
