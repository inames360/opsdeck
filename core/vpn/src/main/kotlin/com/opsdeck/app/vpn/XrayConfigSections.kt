package com.opsdeck.app.vpn

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Building blocks of an Xray config shared by the VPN tunnel and Ads only, so both modes stay in step. */
internal object XrayConfigSections {

    /** Replaced by the streamed ad domain list when the JSON is written, which avoids a second copy in memory. */
    const val ADBLOCK_DOMAINS_SENTINEL = "__SB_ADBLOCK_DOMAINS_ARRAY__"

    fun strings(values: Iterable<String>): JsonArray = JsonArray().apply { values.forEach { add(it) } }

    /** One routing rule. Xray needs every given condition to match; rules are tried in order. */
    fun rule(
        outboundTag: String,
        inboundTag: String? = null,
        ips: List<String> = emptyList(),
        domains: List<String> = emptyList(),
        port: String? = null,
        network: String? = null,
        user: String? = null,
        appIds: List<Int> = emptyList()
    ): JsonObject = JsonObject().apply {
        addProperty("type", "field")
        if (inboundTag != null) add("inboundTag", strings(listOf(inboundTag)))
        if (ips.isNotEmpty()) add("ip", strings(ips))
        if (domains.isNotEmpty()) add("domain", strings(domains))
        if (port != null) addProperty("port", port)
        if (network != null) addProperty("network", network)
        if (user != null) add("user", strings(listOf(user)))
        if (appIds.isNotEmpty()) add("process", strings(appIds.map { it.toString() }))
        addProperty("outboundTag", outboundTag)
    }

    /** Sends traffic through the rules once more, where it comes from [inbound]. */
    fun loopback(tag: String, inbound: String): JsonObject = JsonObject().apply {
        addProperty("tag", tag)
        addProperty("protocol", "loopback")
        add("settings", JsonObject().apply { addProperty("inboundTag", inbound) })
    }

    /** Marks rules that refuse traffic for another reason than ads. The core names them in its log. */
    const val REFUSED = "refused"

    /** The core accepts every rule tag only once. */
    fun numberRefusals(rules: JsonArray) = rules.map { it.asJsonObject }.filter { it.has("ruleTag") }
        .forEachIndexed { i, rule -> rule.addProperty("ruleTag", "$REFUSED-$i") }

    fun blockedDomainsRule(): JsonObject = JsonObject().apply {
        addProperty("type", "field")
        addProperty("domain", ADBLOCK_DOMAINS_SENTINEL)
        addProperty("outboundTag", "block")
    }

    /** Port 53 from the TUN goes to Xray's own DNS. */
    fun tunDnsRule(): JsonObject = rule("dns-out", inboundTag = "tun-in", port = "53")

    /**
     * Android's default Private DNS mode ("Automatic") upgrades to DNS-over-TLS on port 853 when the VPN's DNS
     * server supports it, and both the ad-blocking and the plain resolvers do. That query is encrypted end to end, so Xray's DNS
     * sinkhole and the filter lists never see it. Blocking 853 to these resolvers only makes Android fall back to
     * plain port-53 DNS, which the TUN hands to Xray. Strict Private DNS (a hostname the user typed) is untouched.
     */
    fun adBlockDotFallbackRule(servers: List<String>): JsonObject = rule("block", ips = servers, port = "853")

    /**
     * QUIC (UDP 443) falls back to TCP: ad domains are read reliably there (multi-packet QUIC hellos can hide them),
     * and HTTP/3 downloads do not stall over VLESS-REALITY / Cloudflare XHTTP.
     */
    fun blockQuicRule(): JsonObject = rule("block", port = "443", network = "udp")

    /** LAN, Tailscale CGNAT and IPv6 ULA/link-local. Must precede the DNS guard and QUIC block so local services keep working. */
    fun lanDirectRule(): JsonObject = rule("direct", ips = XrayAdBlockConfigSupport.PRIVATE_AND_TAILSCALE_CIDRS)

    /** Outbound counters only, so Proxy vs Direct metrics never double-count tun0. */
    fun addStatsAndPolicy(root: JsonObject, lowPowerMode: Boolean) {
        root.add("stats", JsonObject())
        root.add("policy", JsonObject().apply {
            add("system", JsonObject().apply {
                addProperty("statsOutboundUplink", true)
                addProperty("statsOutboundDownlink", true)
            })
            // User level 8 is the TUN inbound. Low power adds half-close timeouts and a 512 KB buffer so large
            // downloads never throttle or abort.
            add("levels", JsonObject().apply {
                add("8", JsonObject().apply {
                    addProperty("connIdle", XrayConfigBuilder.TUN_CONN_IDLE_SECONDS)
                    addProperty("handshake", 10)
                    if (lowPowerMode) {
                        addProperty("uplinkOnly", 2)
                        addProperty("downlinkOnly", 5)
                        addProperty("bufferSize", 512)
                    }
                })
            })
        })
    }

    /** Adds the ad domains that DNS answers with 0.0.0.0. */
    fun addDnsSinkhole(
        hosts: JsonObject,
        allowedSet: Set<String>,
        geositeSinkholeRule: String?,
        customBlockedDomains: List<String>,
        baseDomains: List<String>,
        filterListDomains: List<String>,
        blockedRegexPatterns: List<String>,
        /** Names of the resolvers and servers of this app. */
        ownNames: Set<String> = XrayAdBlockConfigSupport.OWN_RESOLVER_NAMES
    ) {
        // Firefox/browser DoH canary: tells supporting browsers to use system/VPN DNS instead of bypassing AdBlock.
        if (!XrayAdBlockConfigSupport.isDomainAllowed(XrayAdBlockConfigSupport.DOH_CANARY_DOMAIN, allowedSet)) {
            hosts.addProperty("full:${XrayAdBlockConfigSupport.DOH_CANARY_DOMAIN}", "0.0.0.0")
        }
        // geosite ads at the DNS layer too, so blocking does not rely only on sniffing the TLS/HTTP domain
        if (geositeSinkholeRule != null) hosts.addProperty(geositeSinkholeRule, "0.0.0.0")
        XrayAdBlockConfigSupport.collectDnsSinkholeDomains(
            customBlockedDomains = customBlockedDomains,
            baseDomains = baseDomains,
            filterListDomains = filterListDomains,
            allowedSet = allowedSet,
            ownNames = ownNames
        ).forEach { hosts.addProperty("domain:$it", "0.0.0.0") }
        XrayAdBlockConfigSupport.collectDnsSinkholeRegexPatterns(
            blockedRegexPatterns = blockedRegexPatterns,
            allowedSet = allowedSet
        ).forEach { hosts.addProperty("regexp:$it", "0.0.0.0") }
    }

    fun dnsSection(hosts: JsonObject, servers: JsonArray): JsonObject = JsonObject().apply {
        if (hosts.size() > 0) add("hosts", hosts)
        add("servers", servers)
        addProperty("queryStrategy", "UseIPv4")
        addProperty("tag", "dns-internal")
    }

    /** Asked only about [domains], never as a fallback for other names. */
    fun limitedDnsServer(address: String, domains: List<String>): JsonObject = JsonObject().apply {
        addProperty("address", address)
        add("domains", strings(domains))
        addProperty("skipFallback", true)
    }

    private fun sniffing(): JsonObject = JsonObject().apply {
        addProperty("enabled", true)
        add("destOverride", strings(listOf("http", "tls", "quic")))
    }

    /**
     * [keepLanAddresses]: a LAN device keeps the address the app asked for. Xray would replace it by the name in the
     * request, no longer see that it is in the LAN, and send it to the VPN server.
     */
    fun tunInbound(mtu: Int, keepLanAddresses: Boolean = false): JsonObject = JsonObject().apply {
        addProperty("tag", "tun-in")
        addProperty("port", 0)
        addProperty("protocol", "tun")
        add("settings", JsonObject().apply {
            addProperty("name", "xray0")
            addProperty("mtu", mtu.coerceIn(1280, 1500))
            addProperty("userLevel", 8)
        })
        add("sniffing", sniffing().apply {
            addProperty("routeOnly", false)
            if (keepLanAddresses) add("ipsExcluded", strings(XrayAdBlockConfigSupport.PRIVATE_AND_TAILSCALE_CIDRS))
        })
    }

    fun socksInbound(port: Int, listen: String, user: String, password: String): JsonObject =
        proxyInbound("socks-in", port, listen, "socks", JsonObject().apply {
            val accounts = accounts(listOf(user), password)
            addProperty("auth", if (accounts != null) "password" else "noauth")
            if (accounts != null) add("accounts", accounts)
            addProperty("udp", true)
        })

    fun httpInbound(port: Int, listen: String, users: List<String>, password: String): JsonObject =
        proxyInbound("http-in", port, listen, "http", accounts(users, password)?.let { accounts ->
            JsonObject().apply { add("accounts", accounts) }
        })

    private fun proxyInbound(tag: String, port: Int, listen: String, protocol: String, settings: JsonObject?): JsonObject =
        JsonObject().apply {
            addProperty("tag", tag)
            addProperty("port", port.coerceIn(1024, 65535))
            addProperty("listen", listen)
            addProperty("protocol", protocol)
            if (settings != null) add("settings", settings)
            add("sniffing", sniffing())
        }

    private fun accounts(users: List<String>, password: String): JsonArray? {
        val names = users.filter { it.isNotBlank() }
        if (names.isEmpty() || password.isBlank()) return null
        return JsonArray().apply {
            names.forEach { name ->
                add(JsonObject().apply {
                    addProperty("user", name)
                    addProperty("pass", password)
                })
            }
        }
    }

    fun dnsOutbound(): JsonObject = JsonObject().apply {
        addProperty("tag", "dns-out")
        addProperty("protocol", "dns")
    }
}
