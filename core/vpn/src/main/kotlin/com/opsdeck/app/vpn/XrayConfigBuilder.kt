package com.opsdeck.app.vpn

import com.google.gson.JsonArray
import com.google.gson.JsonObject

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
    val verifyCertName: String = ""
)

object XrayConfigBuilder {

    private val compactGson = com.opsdeck.app.model.JsonCodecs.compact
    private const val ADBLOCK_DOMAINS_SENTINEL = "__SB_ADBLOCK_DOMAINS_ARRAY__"

    /** Resolvers handed to Android through the TUN when AdBlock DNS is on. Xray answers them itself (sinkhole first). */
    val ADBLOCK_DNS_SERVERS: List<String> = listOf("76.76.2.2", "76.76.10.2")

    /** Resolvers handed to Android through the TUN otherwise. */
    val PLAIN_DNS_SERVERS: List<String> = listOf("1.1.1.1", "8.8.8.8")

    /** The DNS servers the app's TUN builder gives Android; the same IPs the config builders recognise. */
    fun tunDnsServers(adBlockOn: Boolean, useAdBlockDns: Boolean): List<String> =
        if (adBlockOn && useAdBlockDns) ADBLOCK_DNS_SERVERS else PLAIN_DNS_SERVERS

    /**
     * Android's default Private DNS mode ("Automatic") upgrades to DNS-over-TLS on port 853 when the VPN's DNS
     * server supports it, and both the ad-blocking and the plain resolvers do. That query is encrypted end to end, so Xray's DNS
     * sinkhole and the filter lists never see it. Blocking 853 to these resolvers only makes Android fall back to
     * plain port-53 DNS, which the TUN hands to Xray. Strict Private DNS (a hostname the user typed) is untouched.
     */
    private fun adBlockDotFallbackRule(servers: List<String>): JsonObject = JsonObject().apply {
        addProperty("type", "field")
        add("ip", JsonArray().apply { servers.forEach { add(it) } })
        addProperty("port", "853")
        addProperty("outboundTag", "block")
    }

    /**
     * Idle timeout for TUN connections. Push channels (Google FCM on port 5228, chat apps) keep one TCP connection
     * open and send a heartbeat only every few minutes (FCM: up to about 28 minutes on mobile data). Xray closes a
     * connection after `connIdle` seconds without traffic (default 300), which cut those channels and delayed
     * notifications until Android reconnected. 30 minutes outlasts the longest FCM heartbeat; an idle socket costs
     * no battery, while reconnecting does.
     */
    const val TUN_CONN_IDLE_SECONDS = 1800

    /** Policy for inbound user level 8 (TUN): push-safe idle timeout; low power adds half-close timeouts and a 512 KB buffer. */
    private fun tunLevelPolicy(lowPowerMode: Boolean): JsonObject = JsonObject().apply {
        add("8", JsonObject().apply {
            addProperty("connIdle", TUN_CONN_IDLE_SECONDS)
            addProperty("handshake", 10)
            if (lowPowerMode) {
                addProperty("uplinkOnly", 2)
                addProperty("downlinkOnly", 5)
                addProperty("bufferSize", 512)
            }
        })
    }

    private fun normalizeAllowedSet(raw: List<String>): Set<String> =
        XrayAdBlockConfigSupport.normalizeAllowedSet(raw)

    internal fun isDomainAllowed(domain: String, allowedSet: Set<String>): Boolean =
        XrayAdBlockConfigSupport.isDomainAllowed(domain, allowedSet)

    private fun buildAllowlistDnsServer(allowedSet: Set<String>): JsonObject =
        XrayAdBlockConfigSupport.buildAllowlistDnsServer(allowedSet)

    private fun buildAllowlistRoutingRule(allowedSet: Set<String>, outboundTag: String): JsonObject =
        XrayAdBlockConfigSupport.buildAllowlistRoutingRule(allowedSet, outboundTag)

    private fun serializeBlockedDomainsArrayJson(
        includeGeositeAds: Boolean,
        baseDomains: List<String>,
        filterListDomains: List<String>,
        customBlockedDomains: List<String>,
        allowedDomains: Set<String> = emptySet(),
        blockedRegexPatterns: List<String> = emptyList()
    ): String = XrayAdBlockConfigSupport.serializeBlockedDomainsArrayJson(
        includeGeositeAds = includeGeositeAds,
        baseDomains = baseDomains,
        filterListDomains = filterListDomains,
        customBlockedDomains = customBlockedDomains,
        allowedDomains = allowedDomains,
        blockedRegexPatterns = blockedRegexPatterns
    )

    private fun finalizeConfigJson(root: JsonObject, streamedDomainsArray: String?): String {
        val baseJson = compactGson.toJson(root)
        if (streamedDomainsArray == null) return baseJson
        val token = "\"$ADBLOCK_DOMAINS_SENTINEL\""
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

    private val PRIVATE_AND_TAILSCALE_CIDRS: List<String> get() = XrayAdBlockConfigSupport.PRIVATE_AND_TAILSCALE_CIDRS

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
     * while ad/tracker domains are sinkholed via DNS `0.0.0.0` + `blackhole` outbound.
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
        strictAdBlockDnsGuard: Boolean = false,
        blockedRegexPatterns: List<String> = emptyList(),
        allowLanProxy: Boolean = false,
        lanSocksPort: Int = XrayAdBlockConfigSupport.DEFAULT_LAN_SOCKS_PORT,
        lanHttpPort: Int = XrayAdBlockConfigSupport.DEFAULT_LAN_HTTP_PORT,
        blockedSitesLogPath: String? = null
    ): String {
        val root = JsonObject()
        root.add("log", XrayAdBlockConfigSupport.buildLogSettings(lowPowerMode, blockedSitesLogPath))
        root.add("stats", JsonObject())
        root.add("policy", JsonObject().apply {
            add("system", JsonObject().apply {
                addProperty("statsOutboundUplink", true)
                addProperty("statsOutboundDownlink", true)
            })
            // Same policy as the VPN modes; the TUN inbound already runs at user level 8.
            add("levels", tunLevelPolicy(lowPowerMode))
        })

        val allowedSet = normalizeAllowedSet(customAllowedDomains)
        val baseDomains = if (includeDefaultDomains) DEFAULT_ADBLOCK_DOMAINS else emptyList()
        val dnsSinkholeDomains = XrayAdBlockConfigSupport.collectDnsSinkholeDomains(
            customBlockedDomains = customBlockedDomains,
            baseDomains = baseDomains,
            filterListDomains = filterListDomains,
            allowedSet = allowedSet
        )
        val dnsSinkholeRegexes = XrayAdBlockConfigSupport.collectDnsSinkholeRegexPatterns(
            blockedRegexPatterns = blockedRegexPatterns,
            allowedSet = allowedSet
        )

        root.add("dns", JsonObject().apply {
            val hostsObj = JsonObject().apply {
                // Firefox/browser DoH canary: tells supporting browsers to use system/VPN DNS instead of bypassing AdBlock.
                if (!isDomainAllowed(XrayAdBlockConfigSupport.DOH_CANARY_DOMAIN, allowedSet)) {
                    addProperty("full:${XrayAdBlockConfigSupport.DOH_CANARY_DOMAIN}", "0.0.0.0")
                }
                // geosite ads at the DNS layer too, so blocking does not rely only on sniffing the TLS/HTTP domain
                if (sinkholeGeositeAds) addProperty("geosite:category-ads-all", "0.0.0.0")
                dnsSinkholeDomains.forEach { domain ->
                    addProperty("domain:$domain", "0.0.0.0")
                }
                dnsSinkholeRegexes.forEach { pattern ->
                    addProperty("regexp:$pattern", "0.0.0.0")
                }
            }
            if (hostsObj.size() > 0) add("hosts", hostsObj)
            add("servers", JsonArray().apply {
                if (useAdBlockDns && allowedSet.isNotEmpty()) {
                    add(buildAllowlistDnsServer(allowedSet))
                }
                tunDnsServers(adBlockOn = true, useAdBlockDns = useAdBlockDns).forEach { add(it) }
            })
            addProperty("queryStrategy", "UseIPv4")
            addProperty("tag", "dns-internal")
        })

        root.add("inbounds", JsonArray().apply {
            add(JsonObject().apply {
                addProperty("tag", "tun-in")
                addProperty("port", 0)
                addProperty("protocol", "tun")
                add("settings", JsonObject().apply {
                    addProperty("name", "xray0")
                    addProperty("mtu", tunMtu.coerceIn(1280, 1500))
                    addProperty("userLevel", 8)
                })
                add("sniffing", JsonObject().apply {
                    addProperty("enabled", true)
                    add("destOverride", JsonArray().apply {
                        add("http")
                        add("tls")
                        add("quic")
                    })
                    addProperty("routeOnly", false)
                })
            })
            if (allowLanProxy) {
                XrayAdBlockConfigSupport.buildLanProxyInbounds(lanSocksPort, lanHttpPort).forEach { add(it) }
            }
        })

        // Direct (freedom) is first -> default outbound for ALL non-ad traffic (no remote VPN proxy).
        root.add("outbounds", JsonArray().apply {
            add(JsonObject().apply {
                addProperty("tag", "direct")
                addProperty("protocol", "freedom")
                add("settings", JsonObject().apply {
                    addProperty("domainStrategy", "UseIPv4")
                })
            })
            add(JsonObject().apply {
                addProperty("tag", "block")
                addProperty("protocol", "blackhole")
                add("settings", JsonObject().apply {
                    add("response", JsonObject().apply {
                        addProperty("type", "none")
                    })
                })
            })
            add(JsonObject().apply {
                addProperty("tag", "dns-out")
                addProperty("protocol", "dns")
            })
        })

        val rules = JsonArray()
        rules.add(JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("tun-in") })
            addProperty("port", "53")
            addProperty("outboundTag", "dns-out")
        })
        if (allowLanProxy) {
            XrayAdBlockConfigSupport.buildLanLoopbackGuardRules(listOf("lan-socks-in", "lan-http-in")).forEach { rules.add(it) }
        }
        if (allowedSet.isNotEmpty()) {
            rules.add(buildAllowlistRoutingRule(allowedSet, outboundTag = "direct"))
        }
        val streamedDomains = serializeBlockedDomainsArrayJson(
            includeGeositeAds = includeGeositeAds,
            baseDomains = baseDomains,
            filterListDomains = filterListDomains,
            customBlockedDomains = customBlockedDomains,
            allowedDomains = allowedSet,
            blockedRegexPatterns = blockedRegexPatterns
        )
        val hasBlockedEntries = streamedDomains.length > 2
        if (hasBlockedEntries) {
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("domain", ADBLOCK_DOMAINS_SENTINEL)
                addProperty("outboundTag", "block")
            })
        }
        if (useAdBlockDns) rules.add(adBlockDotFallbackRule(ADBLOCK_DNS_SERVERS)) else rules.add(adBlockDotFallbackRule(PLAIN_DNS_SERVERS))
        // Keep LAN/Tailscale direct before strict DNS guard & UDP 443 block so Android <= 12 (no TUN excludeRoute) never drops local services.
        rules.add(JsonObject().apply {
            addProperty("type", "field")
            add("ip", JsonArray().apply {
                PRIVATE_AND_TAILSCALE_CIDRS.forEach { cidr -> add(cidr) }
            })
            addProperty("outboundTag", "direct")
        })
        if (strictAdBlockDnsGuard) {
            XrayAdBlockConfigSupport.buildStrictDnsGuardRules().forEach { rules.add(it) }
        }
        // QUIC (UDP 443) falls back to TCP, where the ad domain is read reliably (multi-packet QUIC hellos can hide it).
        rules.add(JsonObject().apply {
            addProperty("type", "field")
            addProperty("port", "443")
            addProperty("network", "udp")
            addProperty("outboundTag", "block")
        })
        root.add("routing", JsonObject().apply {
            // With LAN sharing, resolve hostnames that match no rule so the loopback SSRF guard also catches
            // domains (e.g. localhost, *.localtest.me) that resolve to 127.0.0.1.
            addProperty("domainStrategy", if (allowLanProxy) "IPIfNonMatch" else "AsIs")
            add("rules", rules)
        })
        return finalizeConfigJson(root, if (hasBlockedEntries) streamedDomains else null)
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
        localSocksProxyPort: Int = 10808,
        hasGeoIpData: Boolean = hasGeoData,
        bypassGeoIpCountries: List<String> = emptyList(),
        customAllowedDomains: List<String> = emptyList(),
        sinkholeGeositeAds: Boolean = includeGeositeAds,
        strictAdBlockDnsGuard: Boolean = false,
        blockedRegexPatterns: List<String> = emptyList(),
        allowLanProxy: Boolean = false,
        lanSocksPort: Int = XrayAdBlockConfigSupport.DEFAULT_LAN_SOCKS_PORT,
        lanHttpPort: Int = XrayAdBlockConfigSupport.DEFAULT_LAN_HTTP_PORT,
        /** Allowed domains that belong to China: they keep the direct route and AliDNS while CN bypass is on. */
        cnAllowedDomains: Set<String> = emptySet(),
        blockedSitesLogPath: String? = null
    ): String {
        val rawParsed = parseProxyUri(vlessUri)
            ?: throw IllegalArgumentException("Unsupported or invalid proxy URI (supported: vless://, vmess://, trojan://, ss://)")
        val parsed = applyCdnOverride(rawParsed, cdnAddressOverride, cdnPortOverride)
        validateProfileConfig(parsed)?.let { reason ->
            throw IllegalArgumentException(reason)
        }

        val effectiveGeoIpCountries = if (routingMode == VpnRoutingMode.GLOBAL_NO_ROUTING) {
            emptyList()
        } else {
            normalizeGeoIpBypassCountries(routingMode.builtInGeoIpCountries + bypassGeoIpCountries)
        }
        val hasCnGeoBypass = "CN" in effectiveGeoIpCountries
        val hasHkGeoBypass = "HK" in effectiveGeoIpCountries
        val hasAnyGeoBypass = effectiveGeoIpCountries.isNotEmpty()

        val root = JsonObject()

        root.add("log", XrayAdBlockConfigSupport.buildLogSettings(lowPowerMode, blockedSitesLogPath))

        // Enable lightweight outbound counters so Proxy vs Direct metrics never double-count tun0
        root.add("stats", JsonObject())
        root.add("policy", JsonObject().apply {
            add("system", JsonObject().apply {
                addProperty("statsOutboundUplink", true)
                addProperty("statsOutboundDownlink", true)
            })
            // Push-safe idle timeout in every mode; low power adds the 512 KB buffer and half-close timeouts
            // (uplinkOnly=2, downlinkOnly=5) so large downloads never throttle or abort.
            add("levels", tunLevelPolicy(lowPowerMode))
        })

        val proxyBootstrapDomain = parsed.address.trim().lowercase().takeIf { host ->
            host.isNotEmpty() && !host.contains(":") && !host.matches(Regex("""^\d+\.\d+\.\d+\.\d+$"""))
        }
        val allowedSet = if (adBlockEnabled) normalizeAllowedSet(customAllowedDomains) else emptySet()
        // Allowing a domain must only undo the ad block, not pull a bypassed China / HK domain into the proxy.
        val cnDirectAllowed = if (hasCnGeoBypass && hasGeoData) allowedSet.filterTo(LinkedHashSet()) { it in cnAllowedDomains } else emptySet()
        val directAllowed = if (hasHkGeoBypass) cnDirectAllowed + allowedSet.filter { it.endsWith(".hk") } else cnDirectAllowed
        val proxyAllowed = allowedSet - directAllowed
        // China domains are answered by the geosite:cn AliDNS server instead.
        val allowDnsDomains = allowedSet - cnDirectAllowed
        val dnsSinkholeDomains = if (adBlockEnabled) {
            XrayAdBlockConfigSupport.collectDnsSinkholeDomains(
                customBlockedDomains = customBlockedDomains,
                baseDomains = if (includeDefaultDomains) DEFAULT_ADBLOCK_DOMAINS else emptyList(),
                filterListDomains = filterListDomains,
                allowedSet = allowedSet
            )
        } else {
            emptySet()
        }
        val dnsSinkholeRegexes = if (adBlockEnabled) {
            XrayAdBlockConfigSupport.collectDnsSinkholeRegexPatterns(
                blockedRegexPatterns = blockedRegexPatterns,
                allowedSet = allowedSet
            )
        } else {
            emptyList()
        }

        root.add("dns", JsonObject().apply {
            val hostsObj = JsonObject().apply {
                if (hasCnGeoBypass) {
                    add("dns.google", JsonArray().apply { add("8.8.8.8"); add("8.8.4.4") })
                    add("dns.alidns.com", JsonArray().apply { add("223.5.5.5"); add("223.6.6.6") })
                    add("cloudflare-dns.com", JsonArray().apply { add("104.16.249.249"); add("104.16.248.249") })
                }
                if (adBlockEnabled && !isDomainAllowed(XrayAdBlockConfigSupport.DOH_CANARY_DOMAIN, allowedSet)) {
                    addProperty("full:${XrayAdBlockConfigSupport.DOH_CANARY_DOMAIN}", "0.0.0.0")
                }
                if (adBlockEnabled && sinkholeGeositeAds) addProperty("geosite:category-ads-all", "0.0.0.0")
                dnsSinkholeDomains.forEach { domain ->
                    addProperty("domain:$domain", "0.0.0.0")
                }
                dnsSinkholeRegexes.forEach { pattern ->
                    addProperty("regexp:$pattern", "0.0.0.0")
                }
            }
            if (hostsObj.size() > 0) {
                add("hosts", hostsObj)
            }
            if (hasCnGeoBypass) {
                add("servers", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("address", "223.5.5.5")
                        add("domains", JsonArray().apply {
                            add("full:dns.alidns.com")
                            add("full:cloudflare-dns.com")
                            if (proxyBootstrapDomain != null) add("full:$proxyBootstrapDomain")
                        })
                        addProperty("skipFallback", proxyBootstrapDomain == null)
                    })
                    if (proxyBootstrapDomain != null) {
                        add(JsonObject().apply {
                            addProperty("address", "1.0.0.1")
                            add("domains", JsonArray().apply { add("full:$proxyBootstrapDomain") })
                            addProperty("skipFallback", true)
                        })
                    }
                    if (adBlockEnabled && useAdBlockDns && allowDnsDomains.isNotEmpty()) {
                        add(buildAllowlistDnsServer(allowDnsDomains))
                    }
                    if (hasGeoData) {
                        add(JsonObject().apply {
                            addProperty("address", "https://dns.alidns.com/dns-query")
                            add("domains", JsonArray().apply {
                                add("geosite:private")
                                add("geosite:cn")
                            })
                            addProperty("skipFallback", true)
                        })
                    }
                    if (adBlockEnabled && useAdBlockDns) {
                        add("76.76.2.2")
                        add("76.76.10.2")
                    } else {
                        add("https://cloudflare-dns.com/dns-query")
                        add("1.1.1.1")
                    }
                })
            } else {
                val servers = JsonArray()
                if (proxyBootstrapDomain != null) {
                    servers.add(JsonObject().apply {
                        addProperty("address", "223.5.5.5")
                        add("domains", JsonArray().apply { add("full:$proxyBootstrapDomain") })
                        addProperty("skipFallback", false)
                    })
                    servers.add(JsonObject().apply {
                        addProperty("address", "1.0.0.1")
                        add("domains", JsonArray().apply { add("full:$proxyBootstrapDomain") })
                        addProperty("skipFallback", true)
                    })
                }
                if (adBlockEnabled && useAdBlockDns && allowedSet.isNotEmpty()) {
                    servers.add(buildAllowlistDnsServer(allowedSet))
                }
                if (adBlockEnabled && useAdBlockDns) {
                    servers.add("76.76.2.2")
                    servers.add("76.76.10.2")
                } else {
                    servers.add("1.1.1.1")
                    servers.add("8.8.8.8")
                }
                add("servers", servers)
            }
            addProperty("queryStrategy", "UseIPv4")
            addProperty("tag", "dns-internal")
        })

        val inbounds = JsonArray()
        if (enableTunInbound) {
            inbounds.add(JsonObject().apply {
                addProperty("tag", "tun-in")
                addProperty("port", 0)
                addProperty("protocol", "tun")
                add("settings", JsonObject().apply {
                    addProperty("name", "xray0")
                    addProperty("mtu", tunMtu.coerceIn(1280, 1500))
                    addProperty("userLevel", 8)
                })
                add("sniffing", JsonObject().apply {
                    addProperty("enabled", true)
                    add("destOverride", JsonArray().apply {
                        add("http")
                        add("tls")
                        add("quic")
                    })
                    addProperty("routeOnly", false)
                })
            })
        }
        if (!enableTunInbound || !lowPowerMode) {
            inbounds.add(JsonObject().apply {
                addProperty("tag", "socks-in")
                addProperty("port", localSocksProxyPort.coerceIn(1024, 65535))
                addProperty("listen", if (allowLanProxy && !enableTunInbound) "0.0.0.0" else "127.0.0.1")
                addProperty("protocol", "socks")
                add("settings", JsonObject().apply {
                    if (localHttpProxyUser.isNotBlank() && localHttpProxyPassword.isNotBlank()) {
                        addProperty("auth", "password")
                        add("accounts", JsonArray().apply {
                            add(JsonObject().apply {
                                addProperty("user", localHttpProxyUser)
                                addProperty("pass", localHttpProxyPassword)
                            })
                        })
                    } else {
                        addProperty("auth", "noauth")
                    }
                    addProperty("udp", true)
                })
                add("sniffing", JsonObject().apply {
                    addProperty("enabled", true)
                    add("destOverride", JsonArray().apply {
                        add("http")
                        add("tls")
                        add("quic")
                    })
                })
            })
        }
        // Always keep lightweight loopback HTTP proxy listening so in-app API calls
        // (GCP Re-IP, Tailscale ACL, Cloudflare DNS, GitHub AdBlock lists) can tunnel through Xray behind China GFW
        val safeHttpPort = localHttpProxyPort.coerceIn(1024, 65535)
        inbounds.add(JsonObject().apply {
            addProperty("tag", "http-in")
            addProperty("port", safeHttpPort)
            addProperty("listen", if (allowLanProxy && !enableTunInbound) "0.0.0.0" else "127.0.0.1")
            addProperty("protocol", "http")
            if (localHttpProxyUser.isNotBlank() && localHttpProxyPassword.isNotBlank()) {
                add("settings", JsonObject().apply {
                    add("accounts", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("user", localHttpProxyUser)
                            addProperty("pass", localHttpProxyPassword)
                        })
                    })
                })
            }
            add("sniffing", JsonObject().apply {
                addProperty("enabled", true)
                add("destOverride", JsonArray().apply {
                    add("http")
                    add("tls")
                    add("quic")
                })
            })
        })
        if (allowLanProxy && enableTunInbound) {
            XrayAdBlockConfigSupport.buildLanProxyInbounds(lanSocksPort, lanHttpPort).forEach { inbounds.add(it) }
        }
        root.add("inbounds", inbounds)

        val outbounds = JsonArray()
        outbounds.add(buildProxyOutbound(parsed))
        outbounds.add(JsonObject().apply {
            addProperty("tag", "direct")
            addProperty("protocol", "freedom")
            add("settings", JsonObject().apply {
                addProperty("domainStrategy", "UseIPv4")
            })
        })
        outbounds.add(JsonObject().apply {
            addProperty("tag", "block")
            addProperty("protocol", "blackhole")
            add("settings", JsonObject().apply {
                add("response", JsonObject().apply {
                    addProperty("type", "none")
                })
            })
        })
        if (enableTunInbound) {
            outbounds.add(JsonObject().apply {
                addProperty("tag", "dns-out")
                addProperty("protocol", "dns")
            })
        }
        root.add("outbounds", outbounds)

        val rules = JsonArray()
        if (enableTunInbound) {
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add("tun-in") })
                addProperty("port", "53")
                addProperty("outboundTag", "dns-out")
            })
            if (allowLanProxy) {
                XrayAdBlockConfigSupport.buildLanLoopbackGuardRules(listOf("lan-socks-in", "lan-http-in")).forEach { rules.add(it) }
            }
        } else if (allowLanProxy) {
            XrayAdBlockConfigSupport.buildLanLoopbackGuardRules(listOf("socks-in", "http-in")).forEach { rules.add(it) }
        }

        var streamedAdBlockDomains: String? = null
        if (adBlockEnabled) {
            if (directAllowed.isNotEmpty()) {
                rules.add(buildAllowlistRoutingRule(directAllowed, outboundTag = "direct"))
            }
            if (proxyAllowed.isNotEmpty()) {
                rules.add(buildAllowlistRoutingRule(proxyAllowed, outboundTag = "proxy"))
            }
            val baseDomains = if (includeDefaultDomains) DEFAULT_ADBLOCK_DOMAINS else emptyList()
            val serialized = serializeBlockedDomainsArrayJson(
                includeGeositeAds = includeGeositeAds,
                baseDomains = baseDomains,
                filterListDomains = filterListDomains,
                customBlockedDomains = customBlockedDomains,
                allowedDomains = allowedSet,
                blockedRegexPatterns = blockedRegexPatterns
            )
            if (serialized.length > 2) {
                streamedAdBlockDomains = serialized
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("domain", ADBLOCK_DOMAINS_SENTINEL)
                    addProperty("outboundTag", "block")
                })
            }
            // Block DoT to whichever resolvers the TUN hands Android, so Automatic Private DNS cannot skip the sinkhole.
            if (enableTunInbound) rules.add(adBlockDotFallbackRule(tunDnsServers(adBlockOn = true, useAdBlockDns = useAdBlockDns)))
        }

        // GFW anti-poisoning: route China AliDNS direct (for CN-bypass or domain-backed VPN bootstrap) and force all foreign DNS through proxy
        if (hasCnGeoBypass || proxyBootstrapDomain != null) {
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add("dns-internal") })
                add("ip", JsonArray().apply {
                    add("223.5.5.5")
                    add("223.6.6.6")
                    if (proxyBootstrapDomain != null) add("1.0.0.1")
                })
                addProperty("outboundTag", "direct")
            })
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add("dns-internal") })
                add("domain", JsonArray().apply { add("full:dns.alidns.com") })
                addProperty("outboundTag", "direct")
            })
        }
        rules.add(JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("dns-internal") })
            addProperty("outboundTag", "proxy")
        })

        // LAN, Tailscale CGNAT (100.64.0.0/10), and IPv6 ULA/link-local bypass MUST precede the
        // external QUIC (UDP 443) block rule so local/Tailnet HTTPS/HTTP3 services go direct cleanly.
        if (routingMode.bypassesLan) {
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("ip", JsonArray().apply {
                    PRIVATE_AND_TAILSCALE_CIDRS.forEach { cidr -> add(cidr) }
                })
                addProperty("outboundTag", "direct")
            })
        }
        if (adBlockEnabled && enableTunInbound && strictAdBlockDnsGuard) {
            XrayAdBlockConfigSupport.buildStrictDnsGuardRules().forEach { rules.add(it) }
        }
        // Block external QUIC (UDP 443) across ALL routing modes (including Global) so HTTP/3 downloads
        // fall back cleanly to fast TCP instead of stalling over VLESS-REALITY / Cloudflare XHTTP.
        if (enableTunInbound) {
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("port", "443")
                addProperty("network", "udp")
                addProperty("outboundTag", "block")
            })
        }
        if (hasAnyGeoBypass) {
            // Keep Google & frontier AI services on proxy before GeoIP direct rules so HK/regional CDN edge IPs never bypass.
            if (hasGeoData) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("domain", JsonArray().apply {
                        add("geosite:google")
                        add("geosite:category-ai-!cn")
                    })
                    addProperty("outboundTag", "proxy")
                })
            }
            if (hasGeoIpData) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("ip", JsonArray().apply {
                        add("geoip:private")
                        effectiveGeoIpCountries.forEach { code -> add("geoip:${code.lowercase()}") }
                    })
                    addProperty("outboundTag", "direct")
                })
            }
            val directDomains = buildList {
                if (hasGeoData) add("geosite:private")
                if (hasGeoData && hasCnGeoBypass) add("geosite:cn")
                if (hasHkGeoBypass) add("domain:hk")
            }
            if (directDomains.isNotEmpty()) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("domain", JsonArray().apply { directDomains.forEach { add(it) } })
                    addProperty("outboundTag", "direct")
                })
            }
        }

        if (rules.size() > 0) {
            root.add("routing", JsonObject().apply {
                // geoip:* rules only match resolved IPs; IPIfNonMatch resolves domains that miss the
                // geosite rules so regional CDN/edge sites without a geosite entry still go direct.
                addProperty(
                    "domainStrategy",
                    if (hasAnyGeoBypass || (allowLanProxy && routingMode.bypassesLan)) "IPIfNonMatch" else "AsIs"
                )
                add("rules", rules)
            })
        }

        return finalizeConfigJson(root, streamedAdBlockDomains)
    }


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
                sni = parsed.sni.ifEmpty { originalHost },
                hostHeader = parsed.hostHeader.ifEmpty { originalHost }
            )
        } else {
            parsed
        }
        val root = JsonObject()
        root.add("log", JsonObject().apply { addProperty("loglevel", "error") })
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
