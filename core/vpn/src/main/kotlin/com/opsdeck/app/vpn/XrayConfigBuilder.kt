package com.opsdeck.app.vpn

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

data class ParsedVlessConfig(
    val uuid: String,
    val address: String,
    val port: Int,
    val network: String,
    val security: String,
    val sni: String,
    val fingerprint: String,
    val publicKey: String,
    val shortId: String,
    val flow: String,
    val path: String,
    val hostHeader: String,
    val serviceName: String,
    val remark: String,
    /** Normalized protocol: "vless", "vmess", "trojan", or "shadowsocks". */
    val protocol: String = "vless",
    /** Cipher/encryption method (used for Shadowsocks / VMess security). */
    val method: String = "",
    /** VLESS encryption parameter (default "none"). */
    val encryption: String = "none",
    /** TCP/RAW header type ("none" or "http"). */
    val headerType: String = "none",
    /** REALITY spiderX path. */
    val spiderX: String = "",
    /** REALITY post-quantum ML-DSA-65 verify key (`pqv`). */
    val mldsa65Verify: String = "",
    /** Optional Xray FinalMask JSON object (`fm`). */
    val finalMaskJson: String = "",
    /** Optional comma-separated ALPN list (e.g. "h2,http/1.1"). */
    val alpn: String = "",
    /** Optional XHTTP mode ("auto", "packet-up", "stream-up", "stream-one"). */
    val xhttpMode: String = "",
    /** Optional gRPC mode ("gun" or "multi"). */
    val grpcMode: String = "gun",
    /** Optional gRPC :authority header override. */
    val authority: String = "",
    /** `allowInsecure` from the share link. Kept for round trips only: Xray no longer supports skipping verification. */
    val allowInsecure: Boolean = false,
    /** Comma-separated SHA-256 pins of the server certificate (`pcs`); accepts a self-signed certificate. */
    val pinnedCertSha256: String = "",
    /** Comma-separated names to verify the certificate against instead of the SNI (`vcn`). */
    val verifyCertName: String = "",
    /** Shadowsocks SIP003 plugin (`plugin=`). Kept so the user is told: Xray has no plugin support. */
    val plugin: String = "",
    /** More XHTTP settings as a JSON object (`extra`), needed by servers with their own padding or download path. */
    val xhttpExtraJson: String = "",
    /** Encrypted Client Hello: the keys in Base64, or the DNS server to ask for them (`ech`). */
    val echConfigList: String = ""
)

object XrayConfigBuilder {

    /** Asked through a route server to see whether it still works. */
    const val DEFAULT_ROUTE_PROBE_URL = "https://cp.cloudflare.com/generate_204"

    private val compactGson = com.opsdeck.app.model.JsonCodecs.compact
    private const val EMPTY_ARRAY = "[]"
    const val GEOSITE_ADS_RULE = "geosite:category-ads-all"

    /** Resolvers handed to Android through the TUN when AdBlock DNS is on. Xray answers them itself (sinkhole first). */
    val ADBLOCK_DNS_SERVERS: List<String> = listOf("76.76.2.2", "76.76.10.2")

    /** Resolvers handed to Android through the TUN otherwise. */
    val PLAIN_DNS_SERVERS: List<String> = listOf("1.1.1.1", "8.8.8.8")

    /** Another provider, asked over TCP: it also answers when a server drops UDP. */
    private const val FALLBACK_DNS_SERVER = "tcp://1.1.1.1"
    private const val AD_DNS_TIMEOUT_MS = 2_000

    /**
     * The ad-blocking resolvers, then one of another provider. Both ad-blocking ones belong to one company, so without
     * the last one no site opened while that company could not be reached. Android gives up after 5 seconds, so the
     * first two may take 2 seconds each. The ad lists of the phone apply before any resolver is asked.
     */
    internal fun adBlockResolvers(): List<JsonElement> = ADBLOCK_DNS_SERVERS.map { address ->
        JsonObject().apply {
            addProperty("address", address)
            addProperty("timeoutMs", AD_DNS_TIMEOUT_MS)
        }
    } + JsonPrimitive(FALLBACK_DNS_SERVER)

    /** The DNS servers the app's TUN builder gives Android; the same IPs the config builders recognise. */
    fun tunDnsServers(adBlockOn: Boolean, useAdBlockDns: Boolean): List<String> =
        if (adBlockOn && useAdBlockDns) ADBLOCK_DNS_SERVERS else PLAIN_DNS_SERVERS

    /**
     * Idle timeout for TUN connections. Push channels (Google FCM on port 5228, chat apps) keep one TCP connection
     * open and send a heartbeat only every few minutes (FCM: up to about 28 minutes on mobile data). Xray closes a
     * connection after `connIdle` seconds without traffic (default 300), which cut those channels and delayed
     * notifications until Android reconnected. 30 minutes outlasts the longest FCM heartbeat; an idle socket costs
     * no battery, while reconnecting does.
     */
    const val TUN_CONN_IDLE_SECONDS = 1800

    private fun finalizeConfigJson(root: JsonObject, streamedDomainsArray: String?): String {
        val baseJson = compactGson.toJson(root)
        if (streamedDomainsArray == null) return baseJson
        val token = "\"${XrayConfigSections.ADBLOCK_DOMAINS_SENTINEL}\""
        val idx = baseJson.indexOf(token)
        if (idx < 0) return baseJson
        return StringBuilder(baseJson.length - token.length + streamedDomainsArray.length)
            .append(baseJson, 0, idx)
            .append(streamedDomainsArray)
            .append(baseJson, idx + token.length, baseJson.length)
            .toString()
    }

    /**
     * Normalizes and validates an AdBlock domain before writing `domain:<host>` into Xray JSON.
     * Rejects URLs, whitespace, Xray rule prefixes (`full:`, `regexp:`, `geosite:`), and malformed labels
     * that would otherwise fail Xray-core config validation at tunnel startup.
     */
    fun sanitizeAdBlockDomain(raw: String): String? =
        XrayAdBlockConfigSupport.sanitizeAdBlockDomain(raw)

    val DEFAULT_ADBLOCK_DOMAINS: List<String> get() = XrayAdBlockConfigSupport.DEFAULT_ADBLOCK_DOMAINS

    /** Countries verified present in the bundled `geoip.dat` (`geoip:<lower>`). */
    val SUPPORTED_GEOIP_BYPASS_COUNTRIES: List<Pair<String, String>> get() = XrayAdBlockConfigSupport.SUPPORTED_GEOIP_BYPASS_COUNTRIES

    fun normalizeGeoIpBypassCountries(codes: List<String>): List<String> =
        XrayAdBlockConfigSupport.normalizeGeoIpBypassCountries(codes)

    /**
     * Multi-protocol proxy URI parser supporting `vless://`, `vmess://`, `trojan://`, and `ss://`
     * (Shadowsocks SIP002 & legacy base64). Delegated to [ProxyUriCodec].
     */
    fun parseProxyUri(rawUri: String): ParsedVlessConfig? = ProxyUriCodec.parseProxyUri(rawUri)

    fun parseVlessUri(rawUri: String): ParsedVlessConfig? = ProxyUriCodec.parseProxyUri(rawUri)

    /**
     * Generates a local-only AdBlock Xray-core JSON configuration with ZERO remote VPN/proxy server:
     * all allowed traffic goes straight out `direct` (freedom) over the device's local ISP/Wi-Fi/5G,
     * while ad/tracker domains are sinkholed via DNS `0.0.0.0` + the `block` outbound.
     */
    fun buildAdBlockOnlyConfigJson(
        useAdBlockDns: Boolean = true,
        customBlockedDomains: List<String> = emptyList(),
        filterListDomains: List<String> = emptyList(),
        includeGeositeAds: Boolean = false,
        includeDefaultDomains: Boolean = true,
        lowPowerMode: Boolean = true,
        tunMtu: Int = 1400,
        customAllowedDomains: List<String> = emptyList(),
        sinkholeGeositeAds: Boolean = includeGeositeAds,
        /** Which geosite rule DNS uses; the app passes its own file without the allowed domains. */
        geositeSinkholeRule: String = GEOSITE_ADS_RULE,
        strictAdBlockDnsGuard: Boolean = false,
        blockedRegexPatterns: List<String> = emptyList(),
        allowLanProxy: Boolean = false,
        lanSocksPort: Int = XrayAdBlockConfigSupport.DEFAULT_LAN_SOCKS_PORT,
        lanHttpPort: Int = XrayAdBlockConfigSupport.DEFAULT_LAN_HTTP_PORT,
        blockedSitesLogPath: String? = null
    ): String {
        val root = JsonObject()
        root.add("log", XrayAdBlockConfigSupport.buildLogSettings(lowPowerMode, blockedSitesLogPath))
        XrayConfigSections.addStatsAndPolicy(root, lowPowerMode)

        val allowedSet = XrayAdBlockConfigSupport.normalizeAllowedSet(customAllowedDomains)
        val baseDomains = if (includeDefaultDomains) DEFAULT_ADBLOCK_DOMAINS else emptyList()
        val resolvers = tunDnsServers(adBlockOn = true, useAdBlockDns = useAdBlockDns)
        val hosts = JsonObject()
        XrayConfigSections.addDnsSinkhole(
            hosts, allowedSet, geositeSinkholeRule.takeIf { sinkholeGeositeAds }, customBlockedDomains, baseDomains, filterListDomains, blockedRegexPatterns
        )
        root.add("dns", XrayConfigSections.dnsSection(hosts, JsonArray().apply {
            if (useAdBlockDns && allowedSet.isNotEmpty()) add(XrayAdBlockConfigSupport.buildAllowlistDnsServer(allowedSet))
            if (useAdBlockDns) adBlockResolvers().forEach { add(it) } else resolvers.forEach { add(it) }
        }))

        root.add("inbounds", JsonArray().apply {
            add(XrayConfigSections.tunInbound(tunMtu, keepLanAddresses = true))
            if (allowLanProxy) XrayAdBlockConfigSupport.buildLanProxyInbounds(lanSocksPort, lanHttpPort).forEach { add(it) }
        })

        // Direct (freedom) is first -> default outbound for ALL non-ad traffic (no remote VPN proxy).
        root.add("outbounds", JsonArray().apply {
            add(XrayAdBlockConfigSupport.buildDirectOutbound(guardsThisPhone = allowLanProxy))
            add(XrayAdBlockConfigSupport.buildBlockOutbound())
            add(XrayConfigSections.dnsOutbound())
            if (allowLanProxy) add(XrayAdBlockConfigSupport.buildLanDirectOutbound())
        })

        val blockedDomains = XrayAdBlockConfigSupport.serializeBlockedDomainsArrayJson(
            includeGeositeAds = includeGeositeAds,
            baseDomains = baseDomains,
            filterListDomains = filterListDomains,
            customBlockedDomains = customBlockedDomains,
            allowedDomains = allowedSet,
            blockedRegexPatterns = blockedRegexPatterns
        ).takeIf { it != EMPTY_ARRAY }
        val rules = JsonArray().apply {
            add(XrayConfigSections.tunDnsRule())
            // Before the ad rules: lists against private DNS also name the resolvers of this app
            add(XrayConfigSections.rule("direct", inboundTag = "dns-internal"))
            if (allowLanProxy) {
                XrayAdBlockConfigSupport.buildLanLoopbackGuardRules(XrayAdBlockConfigSupport.LAN_INBOUNDS).forEach { add(it) }
            }
            val ownBlocks = XrayAdBlockConfigSupport.ownBlocksBelowAllowed(customBlockedDomains, allowedSet)
            if (ownBlocks.isNotEmpty()) add(XrayAdBlockConfigSupport.buildAllowlistRoutingRule(ownBlocks, outboundTag = "block"))
            if (allowedSet.isNotEmpty()) add(XrayAdBlockConfigSupport.buildAllowlistRoutingRule(allowedSet, outboundTag = "direct"))
            if (blockedDomains != null) add(XrayConfigSections.blockedDomainsRule())
            add(XrayConfigSections.adBlockDotFallbackRule(resolvers))
            add(XrayConfigSections.lanDirectRule())
            if (strictAdBlockDnsGuard) XrayAdBlockConfigSupport.buildStrictDnsGuardRules().forEach { add(it) }
            add(XrayConfigSections.blockQuicRule())
            // The rest goes direct by default, which for other devices is a way of their own
            if (allowLanProxy) add(XrayConfigSections.rule(TrafficRouteTags.LAN_DIRECT, network = "tcp,udp").apply { add("inboundTag", XrayConfigSections.strings(XrayAdBlockConfigSupport.LAN_INBOUNDS)) })
            XrayConfigSections.numberRefusals(this)
        }.let { if (allowLanProxy) XrayAdBlockConfigSupport.sendLanDirectApart(it, XrayAdBlockConfigSupport.LAN_INBOUNDS) else it }
        root.add("routing", JsonObject().apply {
            // With LAN sharing, resolve hostnames that match no rule so the loopback SSRF guard also catches
            // domains (e.g. localhost, *.localtest.me) that resolve to 127.0.0.1.
            addProperty("domainStrategy", if (allowLanProxy) "IPIfNonMatch" else "AsIs")
            add("rules", rules)
        })
        return finalizeConfigJson(root, blockedDomains)
    }

    /**
     * Builds a canonical share URI (`vless://`, `vmess://`, `trojan://`, or `ss://`) from
     * structured [ParsedVlessConfig] fields. Delegated to [ProxyUriCodec].
     */
    fun buildProxyUri(cfg: ParsedVlessConfig): String = ProxyUriCodec.buildProxyUri(cfg)

    /**
     * Generates a complete Xray-core JSON configuration string compatible with `2dust/AndroidLibXrayLite`
     * `StartLoop(configJson, tunFd)` (`xray.tun.fd`) for VLESS, VMess, Trojan, and Shadowsocks.
     */
    fun buildXrayConfigJson(
        vlessUri: String,
        routingMode: VpnRoutingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
        adBlockEnabled: Boolean = true,
        useAdBlockDns: Boolean = true,
        customBlockedDomains: List<String> = emptyList(),
        filterListDomains: List<String> = emptyList(),
        includeGeositeAds: Boolean = false,
        includeDefaultDomains: Boolean = true,
        lowPowerMode: Boolean = true,
        enableTunInbound: Boolean = true,
        hasGeoData: Boolean = includeGeositeAds,
        tunMtu: Int = 1500,
        cdnAddressOverride: String = "",
        cdnPortOverride: Int = 0,
        localHttpProxyPort: Int = 10809,
        localHttpProxyUser: String = "",
        localHttpProxyPassword: String = "",
        /** Login the app uses for its SSH connections; they take the VPN server even where a country goes direct. */
        localSshProxyUser: String = "",
        localSocksProxyPort: Int = 10808,
        hasGeoIpData: Boolean = hasGeoData,
        bypassGeoIpCountries: List<String> = emptyList(),
        customAllowedDomains: List<String> = emptyList(),
        sinkholeGeositeAds: Boolean = includeGeositeAds,
        /** Which geosite rule DNS uses; the app passes its own file without the allowed domains. */
        geositeSinkholeRule: String = GEOSITE_ADS_RULE,
        strictAdBlockDnsGuard: Boolean = false,
        blockedRegexPatterns: List<String> = emptyList(),
        allowLanProxy: Boolean = false,
        lanSocksPort: Int = XrayAdBlockConfigSupport.DEFAULT_LAN_SOCKS_PORT,
        lanHttpPort: Int = XrayAdBlockConfigSupport.DEFAULT_LAN_HTTP_PORT,
        /** Allowed domains that belong to China: they keep the direct route and AliDNS while CN bypass is on. */
        cnAllowedDomains: Set<String> = emptySet(),
        aiAllowedDomains: Set<String> = emptySet(),
        /** Traffic that takes another way out than this server. */
        trafficRoutes: List<TrafficRouteRule> = emptyList(),
        /** Traffic without a route of its own goes direct instead of to this server. */
        restDirect: Boolean = false,
        routeProbeUrl: String = DEFAULT_ROUTE_PROBE_URL,
        blockedSitesLogPath: String? = null
    ): String {
        val rawParsed = parseProxyUri(vlessUri)
            ?: throw IllegalArgumentException("Unsupported or invalid proxy URI (supported: vless://, vmess://, trojan://, ss://)")
        val parsed = applyCdnOverride(rawParsed, cdnAddressOverride, cdnPortOverride)
        validateProfileConfig(parsed)?.let { reason ->
            throw IllegalArgumentException(reason)
        }

        val routes = TrafficRouteSections(trafficRoutes, isControlled = localHttpProxyUser.isNotEmpty(), restDirect = restDirect)
        val plan = VpnRoutePlan(
            serverAddresses = XrayOutboundBuilder.serverAddresses(parsed),
            routingMode = routingMode,
            bypassGeoIpCountries = bypassGeoIpCountries,
            hasGeoData = hasGeoData,
            hasGeoIpData = hasGeoIpData,
            adBlockEnabled = adBlockEnabled,
            useAdBlockDns = useAdBlockDns,
            strictAdBlockDnsGuard = strictAdBlockDnsGuard,
            tunInbound = enableTunInbound,
            allowLanProxy = allowLanProxy,
            customAllowedDomains = customAllowedDomains,
            cnAllowedDomains = cnAllowedDomains,
            sshProxyUser = localSshProxyUser,
            routes = routes,
            aiAllowedDomains = aiAllowedDomains,
            customBlockedDomains = customBlockedDomains,
            restDirect = restDirect
        )
        val baseDomains = if (includeDefaultDomains) DEFAULT_ADBLOCK_DOMAINS else emptyList()

        val root = JsonObject()
        root.add("log", XrayAdBlockConfigSupport.buildLogSettings(lowPowerMode, blockedSitesLogPath))
        XrayConfigSections.addStatsAndPolicy(root, lowPowerMode)

        val hosts = JsonObject()
        plan.addResolverHosts(hosts)
        if (adBlockEnabled) {
            XrayConfigSections.addDnsSinkhole(
                hosts, plan.allowedSet, geositeSinkholeRule.takeIf { sinkholeGeositeAds }, customBlockedDomains, baseDomains, filterListDomains, blockedRegexPatterns,
                ownNames = plan.ownNames
            )
        }
        root.add("dns", XrayConfigSections.dnsSection(hosts, plan.dnsServers()))

        val proxyListen = if (allowLanProxy && !enableTunInbound) "0.0.0.0" else "127.0.0.1"
        root.add("inbounds", JsonArray().apply {
            if (enableTunInbound) add(XrayConfigSections.tunInbound(tunMtu, keepLanAddresses = plan.sendsLanDirect))
            if (!enableTunInbound || !lowPowerMode) {
                add(XrayConfigSections.socksInbound(localSocksProxyPort, proxyListen, localHttpProxyUser, localHttpProxyPassword))
            }
            // Always keep lightweight loopback HTTP proxy listening so in-app API calls
            // (GCP Re-IP, Tailscale ACL, Cloudflare DNS, GitHub AdBlock lists) can tunnel through Xray behind China GFW
            add(XrayConfigSections.httpInbound(localHttpProxyPort, proxyListen, listOf(localHttpProxyUser, localSshProxyUser) + routes.checkLogins, localHttpProxyPassword))
            if (allowLanProxy && enableTunInbound) {
                XrayAdBlockConfigSupport.buildLanProxyInbounds(lanSocksPort, lanHttpPort).forEach { add(it) }
            }
        })

        root.add("outbounds", JsonArray().apply {
            add(buildProxyOutbound(parsed))
            add(XrayAdBlockConfigSupport.buildDirectOutbound(guardsThisPhone = allowLanProxy))
            add(XrayAdBlockConfigSupport.buildBlockOutbound())
            if (enableTunInbound) add(XrayConfigSections.dnsOutbound())
            routes.addOutbounds(this)
            plan.addOutbounds(this)
        })

        val blockedDomains = if (!adBlockEnabled) null else XrayAdBlockConfigSupport.serializeBlockedDomainsArrayJson(
            includeGeositeAds = includeGeositeAds,
            baseDomains = baseDomains,
            filterListDomains = filterListDomains,
            customBlockedDomains = customBlockedDomains,
            allowedDomains = plan.allowedSet,
            blockedRegexPatterns = blockedRegexPatterns
        ).takeIf { it != EMPTY_ARRAY }
        root.add("routing", JsonObject().apply {
            addProperty("domainStrategy", plan.domainStrategy)
            add("rules", plan.routingRules(hasBlockedDomains = blockedDomains != null))
            routes.addBalancers(root, this, routeProbeUrl, lowPowerMode)
        })

        return finalizeConfigJson(root, blockedDomains)
    }

    /** The user's blocks that win over an allowed site above them. */
    fun ownBlocksBelowAllowed(blocked: List<String>, allowed: Set<String>): Set<String> = XrayAdBlockConfigSupport.ownBlocksBelowAllowed(blocked, allowed)

    /** True when "Stop apps from going around it" refuses [domain]: a resolver that would hide names from the ad block. */
    fun isRefusedByDnsGuard(domain: String): Boolean =
        (XrayAdBlockConfigSupport.STRICT_DOH_BYPASS_DOMAINS + XrayAdBlockConfigSupport.STRICT_HTTPDNS_BYPASS_DOMAINS)
            .any { domain == it || domain.endsWith(".$it") }

    private fun isIpLiteral(host: String): Boolean = XrayOutboundBuilder.isIpLiteral(host)

    private fun resolveHostToIpForProbe(host: String): String = XrayOutboundBuilder.resolveHostToIpForProbe(host)

    fun applyCdnOverride(
        parsed: ParsedVlessConfig,
        cdnAddressOverride: String,
        cdnPortOverride: Int
    ): ParsedVlessConfig = XrayOutboundBuilder.applyCdnOverride(parsed, cdnAddressOverride, cdnPortOverride)

    /** Resolves `(ipv4OrHost, port)` for fast TCP offline pre-check before spinning up Xray probe core. */
    fun resolveProbeEndpoint(
        vlessUri: String,
        cdnAddressOverride: String = "",
        cdnPortOverride: Int = 0
    ): Pair<String, Int>? {
        val parsed = parseProxyUri(vlessUri)?.let { applyCdnOverride(it, cdnAddressOverride, cdnPortOverride) } ?: return null
        val ip = resolveHostToIpForProbe(parsed.address)
        return ip to parsed.port
    }

    fun buildProbeConfigJson(
        vlessUri: String,
        resolvedAddressOverride: String? = null,
        cdnAddressOverride: String = "",
        cdnPortOverride: Int = 0
    ): String? {
        val parsed = parseProxyUri(vlessUri)?.let { applyCdnOverride(it, cdnAddressOverride, cdnPortOverride) } ?: return null
        val originalHost = parsed.address.trim()
        val dialAddress = resolvedAddressOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: resolveHostToIpForProbe(originalHost)
        val probeParsed = if (dialAddress != originalHost) {
            parsed.copy(
                address = dialAddress,
                sni = XrayOutboundBuilder.effectiveSni(parsed),
                hostHeader = parsed.hostHeader.ifEmpty { originalHost }
            )
        } else {
            parsed
        }
        val root = JsonObject()
        root.add("log", XrayAdBlockConfigSupport.buildLogSettings(lowPowerMode = true, recordPath = null))
        root.add("inbounds", JsonArray())
        root.add("outbounds", JsonArray().apply {
            add(buildProxyOutbound(probeParsed))
        })
        return compactGson.toJson(root)
    }

    private fun buildStreamSettings(cfg: ParsedVlessConfig): JsonObject =
        XrayOutboundBuilder.buildStreamSettings(cfg)

    fun validateProfileConfig(cfg: ParsedVlessConfig): String? =
        XrayOutboundBuilder.validateProfileConfig(cfg)

    fun isValidProbeTestUrl(raw: String): Boolean =
        XrayOutboundBuilder.isValidProbeTestUrl(raw)

    private fun buildProxyOutbound(cfg: ParsedVlessConfig): JsonObject =
        XrayOutboundBuilder.buildProxyOutbound(cfg)
}
