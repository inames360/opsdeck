package com.opsdeck.app.vpn

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/**
 * Decides which names and addresses go through the proxy, go direct or are blocked, and which resolver answers them.
 * DNS and routing are kept together because they must agree: a resolver that is reached directly sees every name it
 * is asked for, outside the tunnel.
 */
internal class VpnRoutePlan(
    serverAddresses: List<String>,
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
    private val sshProxyUser: String = "",
    private val routes: TrafficRouteSections = TrafficRouteSections(emptyList()),
    /** Allowed domains of AI services, needed only while those have a way out of their own. */
    private val aiAllowedDomains: Set<String> = emptySet(),
    customBlockedDomains: List<String> = emptyList(),
    /** Only traffic with a route of its own uses a server; everything else goes direct, DNS included. */
    private val restDirect: Boolean = false
) {
    /** Where traffic without a route of its own leaves. */
    private val rest = if (restDirect) "direct" else "proxy"
    private val bypassCountries: List<String> = if (routingMode == VpnRoutingMode.GLOBAL_NO_ROUTING) {
        emptyList()
    } else {
        XrayConfigBuilder.normalizeGeoIpBypassCountries(routingMode.builtInGeoIpCountries + bypassGeoIpCountries)
    }
    private val chinaRoute = routes.ruleFor(TrafficKind.CHINA)
    private val hongKongRoute = routes.ruleFor(TrafficKind.HONG_KONG)

    /** True when China goes direct, so its names are asked at a Chinese resolver too. */
    private val bypassCn = if (chinaRoute != null) chinaRoute.exit == RouteExit.Direct else "CN" in bypassCountries

    /** No server reaches the router, printer or NAS at home, so where China goes direct they do too. */
    val sendsLanDirect: Boolean = routingMode.bypassesLan || restDirect || chinaRoute?.exit == RouteExit.Direct
    private val bypassHk = "HK" in bypassCountries
    private val googleSites = if (hasGeoData) listOf("geosite:google") else emptyList()
    private val aiSites = (if (hasGeoData) listOf(AI_SITES) else emptyList()) + AiCatalog.SITES.map { "domain:$it" }

    /** The servers' own names, where they are not IP addresses. They have to be resolved outside the tunnel. */
    private val serverNames: List<String> = (serverAddresses + routes.serverAddresses).map { it.trim().lowercase() }.distinct().filter { host ->
        host.isNotEmpty() && !host.contains(":") && !host.matches(Regex("""^\d+\.\d+\.\d+\.\d+$"""))
    }

    val allowedSet: Set<String> =
        if (adBlockEnabled) XrayAdBlockConfigSupport.normalizeAllowedSet(customAllowedDomains) else emptySet()

    private val ownBlocks: Set<String> = XrayAdBlockConfigSupport.ownBlocksBelowAllowed(customBlockedDomains, allowedSet)

    // Allowing a domain must only undo the ad block, not pull a bypassed China / HK domain into the proxy.
    private val cnAllowed: Set<String> = if (hasGeoData) allowedSet.filterTo(LinkedHashSet()) { it in cnAllowedDomains } else emptySet()
    private val cnDirectAllowed: Set<String> = if (bypassCn) cnAllowed else emptySet()
    private val directAllowed: Set<String> =
        if (bypassHk) cnDirectAllowed + allowedSet.filter { it.endsWith(".hk") } else cnDirectAllowed

    /** Names without which nothing works: an ad list that has one must not make its address 0.0.0.0. */
    val ownNames: Set<String> get() = serverNames.toSet() + XrayAdBlockConfigSupport.OWN_RESOLVER_NAMES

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
            serverNames.forEach { add("full:$it") }
        }
        if (bootstrapNames.isNotEmpty()) add(XrayConfigSections.limitedDnsServer(ALIDNS_IPS.first(), bootstrapNames))
        if (serverNames.isNotEmpty()) add(XrayConfigSections.limitedDnsServer(BOOTSTRAP_FALLBACK_IP, serverNames.map { "full:$it" }))

        // China domains are answered by the geosite:cn AliDNS server instead.
        val allowDnsDomains = allowedSet - cnDirectAllowed
        if (adBlockEnabled && useAdBlockDns && allowDnsDomains.isNotEmpty()) {
            add(XrayAdBlockConfigSupport.buildAllowlistDnsServer(allowDnsDomains))
        }
        if (bypassCn) {
            // Names that leave through the proxy are asked there too, also where the list of Chinese sites has them
            val proxied = proxiedNamesInChinaList()
            if (hasGeoData && proxied.isNotEmpty()) {
                val resolver = if (adBlockEnabled && useAdBlockDns) XrayConfigBuilder.ADBLOCK_DNS_SERVERS.first() else "https://cloudflare-dns.com/dns-query"
                add(XrayConfigSections.limitedDnsServer(resolver, proxied).apply { addProperty("timeoutMs", PROXIED_NAME_TIMEOUT_MS) })
            }
            val chinaSites = (if (hasGeoData) listOf("geosite:private", "geosite:cn") else emptyList()) +
                chinaRoute?.takeIf { it.exit == RouteExit.Direct }?.sites.orEmpty().map { "domain:$it" }
            if (chinaSites.isNotEmpty()) add(XrayConfigSections.limitedDnsServer("https://dns.alidns.com/dns-query", chinaSites))
        }
        // Everything else, through the proxy
        when {
            adBlockEnabled && useAdBlockDns -> XrayConfigBuilder.adBlockResolvers()
            bypassCn -> listOf("https://cloudflare-dns.com/dns-query", "1.1.1.1").map(::JsonPrimitive)
            else -> XrayConfigBuilder.PLAIN_DNS_SERVERS.map(::JsonPrimitive)
        }.forEach { add(it) }
    }

    private fun proxiedNamesInChinaList(): List<String> = buildList {
        routes.rules.filter { it.exit != RouteExit.Direct }.forEach { route -> route.sites.forEach { add("domain:$it") } }
        addAll(googleSites)
        val aiUsesServer = routes.ruleFor(TrafficKind.AI)?.let { it.exit != RouteExit.Direct } ?: !restDirect
        if (aiUsesServer) addAll(aiSites)
        if (hongKongRoute?.let { it.exit != RouteExit.Direct } == true) {
            add("domain:hk")
            HongKongCatalog.SITES.forEach { add("domain:$it") }
        }
    }

    /** Rules in the order Xray tries them. [hasBlockedDomains]: the ad domain list is not empty. */
    fun routingRules(hasBlockedDomains: Boolean): JsonArray {
        val rules = orderedRules(hasBlockedDomains)
        if (lookedUpAllowed.isNotEmpty()) keepFiltersOffAllowed(rules)
        if (restDirect) keepCoreTestsOnServer(rules)
        XrayConfigSections.numberRefusals(rules)
        return if (allowLanProxy) XrayAdBlockConfigSupport.sendLanDirectApart(rules, guardedInbounds) else rules
    }

    /**
     * Xray's own test of the server comes from no inbound and takes the default way out, the server. A rule without an
     * inbound would catch it and send it direct, and a dead server would look fine.
     */
    private fun keepCoreTestsOnServer(rules: JsonArray) {
        rules.map { it.asJsonObject }.filter { !it.has("inboundTag") }.forEach { it.add("inboundTag", XrayConfigSections.strings(APP_INBOUNDS + ALLOWED_INBOUND + ALLOWED_LAN_INBOUND)) }
    }

    /**
     * Allowed sites that no list of a country names. Only their address tells whether they go direct, and sites below
     * them can have a route of their own (gemini.google.com below google.com). A rule for the name would decide before
     * anybody looks at that, so they go through the rules a second time, without the filters.
     */
    private val lookedUpAllowed: Set<String> by lazy {
        val restExit = if (restDirect) RouteExit.Direct else RouteExit.MainServer
        val hasOtherWays = routes.rules.any { it.exit != restExit } || (hasGeoIpData && bypassCountries.isNotEmpty())
        // Straight to its address, a site could lead a device in the LAN to this phone
        val needsLanGuard = allowLanProxy && restDirect
        if (hasOtherWays || needsLanGuard) allowedSet - directAllowed - allowedSet.filter { allowedRouteOf(it) != null }.toSet() else emptySet()
    }

    /** Inbounds that other devices can reach. Without the TUN those are the ones of the phone itself. */
    private val lanInbounds: List<String> =
        if (!allowLanProxy) emptyList() else if (tunInbound) LAN_INBOUNDS else OWN_INBOUNDS - "tun-in"

    /** With the second pass, where the address of an allowed site is known for the first time. */
    private val guardedInbounds: List<String> get() = if (lookedUpAllowed.isEmpty()) lanInbounds else lanInbounds + ALLOWED_LAN_INBOUND

    fun addOutbounds(outbounds: JsonArray) {
        if (allowLanProxy) outbounds.add(XrayAdBlockConfigSupport.buildLanDirectOutbound())
        if (lookedUpAllowed.isEmpty()) return
        fun loop(tag: String, inbound: String) = outbounds.add(JsonObject().apply {
            addProperty("tag", tag)
            addProperty("protocol", "loopback")
            add("settings", JsonObject().apply { addProperty("inboundTag", inbound) })
        })
        loop(ALLOWED_AGAIN, ALLOWED_INBOUND)
        if (allowLanProxy) loop(ALLOWED_LAN_AGAIN, ALLOWED_LAN_INBOUND)
    }

    /** What stands before the routes only refuses traffic, and an allowed site is past that. */
    private fun keepFiltersOffAllowed(rules: JsonArray) {
        rules.map { it.asJsonObject }.filter { !it.has("inboundTag") && it.get("outboundTag")?.asString == "block" && !it.has("ruleTag") }
            .forEach { it.add("inboundTag", XrayConfigSections.strings(APP_INBOUNDS)) }
    }

    private fun orderedRules(hasBlockedDomains: Boolean): JsonArray = JsonArray().apply {
        if (tunInbound) add(XrayConfigSections.tunDnsRule())
        routes.checkRules().forEach { add(it) }
        if (allowLanProxy) XrayAdBlockConfigSupport.buildLanLoopbackGuardRules(guardedInbounds).forEach { add(it) }
        // Before the ad rules: lists against private DNS also name the resolvers of this app
        addResolverRules(this)
        if (adBlockEnabled) {
            addAdBlockRules(this, hasBlockedDomains)
        } else if (tunInbound && domainStrategy == "IPIfNonMatch") {
            // Automatic Private DNS would skip Xray's DNS, and with it the Chinese resolver of Chinese names
            add(XrayConfigSections.adBlockDotFallbackRule(XrayConfigBuilder.tunDnsServers(adBlockOn = false, useAdBlockDns = useAdBlockDns)))
        }
        if (sendsLanDirect) add(XrayConfigSections.lanDirectRule())
        if (adBlockEnabled && tunInbound && strictAdBlockDnsGuard) {
            XrayAdBlockConfigSupport.buildStrictDnsGuardRules().forEach { add(it) }
        }
        if (tunInbound) add(XrayConfigSections.blockQuicRule())
        if (bypassCountries.isNotEmpty() || routes.rules.isNotEmpty() || restDirect) addSshRules(this)
        // The app measures the speed of the server with this site
        if (restDirect) add(XrayConfigSections.rule("proxy", inboundTag = "http-in", domains = listOf("full:$SPEED_TEST_SITE")))
        addTrafficRouteRules(this)
        when {
            // Matches addresses only, so a name is looked up first and the rules for Hong Kong and China addresses see it
            restDirect -> add(XrayConfigSections.rule(rest, ips = listOf("0.0.0.0/0", "::/0")))
            bypassCountries.isNotEmpty() -> addCountryRules(this)
        }
    }

    private fun addAdBlockRules(rules: JsonArray, hasBlockedDomains: Boolean) {
        if (ownBlocks.isNotEmpty()) rules.add(XrayAdBlockConfigSupport.buildAllowlistRoutingRule(ownBlocks, outboundTag = "block"))
        val routed = addAllowedRouteRules(rules)
        val directAllowed = this.directAllowed - routed
        val otherAllowed = allowedSet - routed - directAllowed
        if (directAllowed.isNotEmpty()) rules.add(XrayAdBlockConfigSupport.buildAllowlistRoutingRule(directAllowed, outboundTag = "direct"))
        if (lookedUpAllowed.isNotEmpty()) {
            fun allow(inbounds: List<String>, tag: String) = rules.add(
                XrayAdBlockConfigSupport.buildAllowlistRoutingRule(lookedUpAllowed, outboundTag = tag).apply { add("inboundTag", XrayConfigSections.strings(inbounds)) }
            )
            allow(OWN_INBOUNDS - lanInbounds.toSet(), ALLOWED_AGAIN)
            // Devices in the LAN keep an inbound of their own, for the rules that keep them away from this phone
            if (allowLanProxy) allow(lanInbounds, ALLOWED_LAN_AGAIN)
        } else if (otherAllowed.isNotEmpty()) {
            rules.add(XrayAdBlockConfigSupport.buildAllowlistRoutingRule(otherAllowed, outboundTag = rest))
        }
        if (hasBlockedDomains) rules.add(XrayConfigSections.blockedDomainsRule())
        // Block DoT to whichever resolvers the TUN hands Android, so Automatic Private DNS cannot skip the sinkhole.
        if (tunInbound) {
            rules.add(XrayConfigSections.adBlockDotFallbackRule(XrayConfigBuilder.tunDnsServers(adBlockOn = true, useAdBlockDns = useAdBlockDns)))
        }
    }

    /**
     * GFW anti-poisoning: only the bootstrap resolvers and AliDNS are reached directly, all other DNS uses the proxy.
     * Where most traffic goes direct, so does DNS: asked through a far server, sites would answer with a far address.
     */
    private fun addResolverRules(rules: JsonArray) {
        if (bypassCn || serverNames.isNotEmpty()) {
            val directIps = if (serverNames.isNotEmpty()) ALIDNS_IPS + BOOTSTRAP_FALLBACK_IP else ALIDNS_IPS
            rules.add(XrayConfigSections.rule("direct", inboundTag = DNS_TAG, ips = directIps))
            rules.add(XrayConfigSections.rule("direct", inboundTag = DNS_TAG, domains = listOf("full:dns.alidns.com")))
        }
        rules.add(XrayConfigSections.rule(rest, inboundTag = DNS_TAG))
    }

    /**
     * An allowed site skips the ad rules, but still leaves where its app or its kind does.
     * Returns the sites that have a way out of their own.
     */
    private fun addAllowedRouteRules(rules: JsonArray): Set<String> {
        if (routes.rules.isEmpty() || allowedSet.isEmpty()) return emptySet()
        val byRoute = allowedSet.groupBy { domain -> allowedRouteOf(domain) }
        fun addSites(route: TrafficRouteRule, sites: List<String>) {
            if (sites.isNotEmpty()) rules.add(routes.send(XrayConfigSections.rule("", domains = sites.map { "domain:$it" }), route))
        }
        fun addApps(apps: List<Pair<TrafficRouteRule, List<Int>>>) = apps.forEach { (route, appIds) ->
            rules.add(routes.send(XrayConfigSections.rule("", inboundTag = "tun-in", domains = allowedSet.map { "domain:$it" }, appIds = appIds), route))
        }
        // The same order as without the ad rules, see [addTrafficRouteRules]
        byRoute.forEach { (route, domains) -> if (route != null) addSites(route, domains.filter { isOwnSiteOf(route, it) }) }
        val (aiApps, otherApps) = appRules().partition { (route, _) -> route.kind == TrafficKind.AI }
        val (aiSites, otherSites) = byRoute.entries.partition { (route, _) -> route?.kind == TrafficKind.AI }
        addApps(aiApps)
        aiSites.forEach { (route, domains) -> if (route != null) addSites(route, domains.filterNot { isOwnSiteOf(route, it) }) }
        addApps(otherApps)
        otherSites.forEach { (route, domains) -> if (route != null) addSites(route, domains.filterNot { isOwnSiteOf(route, it) }) }
        return byRoute.filterKeys { it != null }.values.flatten().toSet()
    }

    private fun isOwnSiteOf(route: TrafficRouteRule, domain: String) = route.sites.any { domain == it || domain.endsWith(".$it") }

    private fun allowedRouteOf(domain: String): TrafficRouteRule? {
        fun List<String>.cover() = any { domain == it || domain.endsWith(".$it") }
        return routes.rules.find { it.sites.cover() } ?: when {
            domain in aiAllowedDomains || AiCatalog.SITES.cover() -> routes.ruleFor(TrafficKind.AI)
            domain.endsWith(".hk") || HongKongCatalog.SITES.cover() -> hongKongRoute
            domain in cnAllowed -> chinaRoute
            else -> null
        }
    }

    /** Android names the app of a connection only for traffic that comes through the TUN. */
    private fun appRules(): List<Pair<TrafficRouteRule, List<Int>>> =
        if (tunInbound) routes.rules.filter { it.appIds.isNotEmpty() }.map { it to it.appIds } else emptyList()

    /**
     * The user's own sites first, then the chosen apps, then what is known about each kind of site. AI sites also come
     * before the apps of Hong Kong and China: opened inside WeChat, they would go direct and refuse the user.
     */
    private fun addTrafficRouteRules(rules: JsonArray) {
        if (routes.rules.isEmpty()) return
        fun add(route: TrafficRouteRule, rule: JsonObject) = rules.add(routes.send(rule, route))
        routes.rules.filter { it.sites.isNotEmpty() }.forEach { route ->
            add(route, XrayConfigSections.rule("", domains = route.sites.map { "domain:$it" }))
        }
        val (aiApps, otherApps) = appRules().partition { (route, _) -> route.kind == TrafficKind.AI }
        fun addApps(apps: List<Pair<TrafficRouteRule, List<Int>>>) =
            apps.forEach { (route, appIds) -> add(route, XrayConfigSections.rule("", inboundTag = "tun-in", appIds = appIds)) }
        addApps(aiApps)
        routes.ruleFor(TrafficKind.AI)?.let { add(it, XrayConfigSections.rule("", domains = aiSites)) }
        addApps(otherApps)
        // Google and AI answer from Hong Kong addresses too, and must not follow the Hong Kong sites
        rules.add(XrayConfigSections.rule(rest, domains = googleSites + aiSites))
        hongKongRoute?.let { route ->
            add(route, XrayConfigSections.rule("", domains = (listOf("hk") + HongKongCatalog.SITES).map { "domain:$it" }))
            if (hasGeoIpData) add(route, XrayConfigSections.rule("", ips = listOf("geoip:hk")))
        }
        chinaRoute?.let { route ->
            if (hasGeoData) add(route, XrayConfigSections.rule("", domains = listOf("geosite:cn")))
            if (hasGeoIpData) add(route, XrayConfigSections.rule("", ips = listOf("geoip:cn")))
        }
    }

    /** A firewall that blocks SSH blocks it to Hong Kong too; only servers inside China are better reached directly. */
    private fun addSshRules(rules: JsonArray) {
        if (sshProxyUser.isEmpty()) return
        if (bypassCn && hasGeoIpData) rules.add(XrayConfigSections.rule("direct", ips = listOf("geoip:cn"), user = sshProxyUser))
        rules.add(XrayConfigSections.rule("proxy", user = sshProxyUser))
    }

    private fun addCountryRules(rules: JsonArray) {
        // Keep Google & frontier AI services on proxy before GeoIP direct rules so HK/regional CDN edge IPs never bypass.
        rules.add(XrayConfigSections.rule("proxy", domains = googleSites + aiSites))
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
     * CDN/edge sites without a geosite entry still go direct. With LAN sharing it also lets the loopback guard see where
     * a public name leads.
     */
    val domainStrategy: String =
        if (bypassCountries.isNotEmpty() || hongKongRoute != null || chinaRoute != null || allowLanProxy || restDirect) "IPIfNonMatch" else "AsIs"

    private companion object {
        const val DNS_TAG = "dns-internal"
        const val SPEED_TEST_SITE = "speed.cloudflare.com"
        const val ALLOWED_AGAIN = "allowed-again"
        const val ALLOWED_INBOUND = "allowed-in"
        const val ALLOWED_LAN_AGAIN = "allowed-lan-again"
        const val ALLOWED_LAN_INBOUND = "allowed-lan-in"
        val OWN_INBOUNDS = listOf("tun-in", "socks-in", "http-in")
        val LAN_INBOUNDS = XrayAdBlockConfigSupport.LAN_INBOUNDS
        val APP_INBOUNDS = OWN_INBOUNDS + LAN_INBOUNDS

        /** The resolvers for all names still follow, and together they must answer before Android gives up after 5 s. */
        const val PROXIED_NAME_TIMEOUT_MS = 800
        const val AI_SITES = "geosite:category-ai-!cn"
        const val BOOTSTRAP_FALLBACK_IP = "1.0.0.1"
        val ALIDNS_IPS = listOf("223.5.5.5", "223.6.6.6")
    }
}
