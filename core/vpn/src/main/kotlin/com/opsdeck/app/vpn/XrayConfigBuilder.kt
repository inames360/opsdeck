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
     * Builds a canonical share URI (`vless://`, `vmess://`, `trojan://`, or `ss://`) from
     * structured [ParsedVlessConfig] fields. Delegated to [ProxyUriCodec].
     */
    fun buildProxyUri(cfg: ParsedVlessConfig): String = ProxyUriCodec.buildProxyUri(cfg)

    /**
     * The complete Xray-core JSON for `StartLoop(configJson, tunFd)` of `2dust/AndroidLibXrayLite`, for the VPN and for
     * Ads only. What differs between the two is in their [RoutePlan]. Throws IllegalArgumentException for a server that
     * Xray would refuse.
     */
    fun build(request: XrayConfigRequest): String {
        val adBlock = request.adBlock
        val tunnel = request.tunnel
        val server = request.server?.let { usableConfig(it) }
        val routes = if (server == null) TrafficRouteSections(emptyList()) else TrafficRouteSections(
            request.routing.trafficRoutes, isControlled = tunnel.localUser.isNotEmpty(), restDirect = request.routing.restDirect
        )
        val plan: RoutePlan = if (server == null) AdsOnlyRoutePlan(adBlock, tunnel.allowLanProxy)
        else VpnRoutePlan(XrayOutboundBuilder.serverAddresses(server), adBlock, tunnel, request.routing, routes)
        val baseDomains = if (adBlock.includeDefaultDomains) DEFAULT_ADBLOCK_DOMAINS else emptyList()

        val root = JsonObject()
        root.add("log", XrayAdBlockConfigSupport.buildLogSettings(request.lowPowerMode, request.blockedSitesLogPath))
        XrayConfigSections.addStatsAndPolicy(root, request.lowPowerMode)

        val hosts = JsonObject()
        plan.addResolverHosts(hosts)
        if (adBlock.enabled) {
            XrayConfigSections.addDnsSinkhole(
                hosts, plan.allowedSet, adBlock.geositeSinkholeRule, adBlock.customBlockedDomains, baseDomains, adBlock.filterListDomains,
                adBlock.blockedRegexPatterns, ownNames = plan.ownNames
            )
        }
        root.add("dns", XrayConfigSections.dnsSection(hosts, plan.dnsServers()))
        root.add("inbounds", inbounds(request, routes, plan))
        // Traffic that no rule names takes the first one
        root.add("outbounds", JsonArray().apply {
            if (server != null) add(buildProxyOutbound(server))
            add(XrayAdBlockConfigSupport.buildDirectOutbound(guardsThisPhone = tunnel.allowLanProxy))
            add(XrayAdBlockConfigSupport.buildBlockOutbound())
            if (tunnel.tunInbound) add(XrayConfigSections.dnsOutbound())
            routes.addOutbounds(this)
            plan.addOutbounds(this)
        })

        val blockedDomains = if (!adBlock.enabled) null else XrayAdBlockConfigSupport.serializeBlockedDomainsArrayJson(
            includeGeositeAds = adBlock.includeGeositeAds,
            baseDomains = baseDomains,
            filterListDomains = adBlock.filterListDomains,
            customBlockedDomains = adBlock.customBlockedDomains,
            allowedDomains = plan.allowedSet,
            blockedRegexPatterns = adBlock.blockedRegexPatterns
        ).takeIf { it != EMPTY_ARRAY }
        root.add("routing", JsonObject().apply {
            addProperty("domainStrategy", plan.domainStrategy)
            add("rules", plan.routingRules(hasBlockedDomains = blockedDomains != null))
            routes.addBalancers(root, this, request.routing.routeProbeUrl, request.lowPowerMode)
        })
        return finalizeConfigJson(root, blockedDomains)
    }

    private fun usableConfig(server: RouteServer): ParsedVlessConfig {
        val parsed = parseProxyUri(server.vlessUri)
            ?: throw IllegalArgumentException("Unsupported or invalid proxy URI (supported: vless://, vmess://, trojan://, ss://)")
        val config = applyCdnOverride(parsed, server.cdnAddress, server.cdnPort)
        validateProfileConfig(config)?.let { reason -> throw IllegalArgumentException(reason) }
        return config
    }

    private fun inbounds(request: XrayConfigRequest, routes: TrafficRouteSections, plan: RoutePlan): JsonArray = JsonArray().apply {
        val tunnel = request.tunnel
        if (tunnel.tunInbound) add(XrayConfigSections.tunInbound(tunnel.tunMtu, keepLanAddresses = plan.sendsLanDirect))
        if (request.server != null) {
            val listen = if (tunnel.allowLanProxy && !tunnel.tunInbound) "0.0.0.0" else "127.0.0.1"
            if (!tunnel.tunInbound || !request.lowPowerMode) {
                add(XrayConfigSections.socksInbound(tunnel.localSocksPort, listen, tunnel.localUser, tunnel.localPassword))
            }
            // Always there, so that the app itself (GCP, Tailscale, Cloudflare, block lists) can reach the internet
            // through the server from behind the firewall of China
            add(XrayConfigSections.httpInbound(tunnel.localHttpPort, listen, listOf(tunnel.localUser, tunnel.sshUser) + routes.checkLogins, tunnel.localPassword))
        }
        if (tunnel.allowLanProxy && tunnel.tunInbound) {
            XrayAdBlockConfigSupport.buildLanProxyInbounds(tunnel.lanSocksPort, tunnel.lanHttpPort).forEach { add(it) }
        }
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
