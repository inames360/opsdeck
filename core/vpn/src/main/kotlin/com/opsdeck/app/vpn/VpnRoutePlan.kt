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
    private val adBlock: AdBlockInput,
    tunnel: TunnelInput,
    routing: RoutingInput,
    private val routes: TrafficRouteSections
) : RoutePlan {
    private val hasGeoData = routing.hasGeoData
    private val hasGeoIpData = routing.hasGeoIpData
    private val restDirect = routing.restDirect
    private val restSites = routing.restSites
    private val tunInbound = tunnel.tunInbound
    private val allowLanProxy = tunnel.allowLanProxy
    private val sshProxyUser = tunnel.sshUser

    /** Where traffic without a route of its own leaves. */
    private val rest = if (restDirect) "direct" else "proxy"
    private val bypassCountries: List<String> = if (routing.mode == VpnRoutingMode.GLOBAL_NO_ROUTING) {
        emptyList()
    } else {
        XrayConfigBuilder.normalizeGeoIpBypassCountries(routing.mode.builtInGeoIpCountries + routing.bypassGeoIpCountries)
    }

    // The only kind with resolvers and a home network of its own, also without a route
    private val chinaRoute = routes.ruleFor(TrafficKind.CHINA)

    /** True when China goes direct, so its names are asked at a Chinese resolver too. */
    private val bypassCn = if (chinaRoute != null) chinaRoute.exit == RouteExit.Direct else "CN" in bypassCountries

    /** No server reaches the router, printer or NAS at home, so where China goes direct they do too. */
    override val sendsLanDirect: Boolean = routing.mode.bypassesLan || restDirect || chinaRoute?.exit == RouteExit.Direct
    private val bypassHk = "HK" in bypassCountries
    private val googleSites = if (hasGeoData) listOf("geosite:google") else emptyList()

    /** Google and AI answer from addresses of Hong Kong and China too, and must not follow the rules for those. */
    private val sitesBeforeCountries = googleSites + TrafficKind.entries.filter { it.goesFirst }.flatMap { knownSites(it) }

    /** The servers' own names, where they are not IP addresses. They have to be resolved outside the tunnel. */
    private val serverNames: List<String> = (serverAddresses + routes.serverAddresses).map { it.trim().lowercase() }.distinct().filter { host ->
        host.isNotEmpty() && !host.contains(":") && !host.matches(Regex("""^\d+\.\d+\.\d+\.\d+$"""))
    }

    override val allowedSet: Set<String> =
        if (adBlock.enabled) XrayAdBlockConfigSupport.normalizeAllowedSet(adBlock.customAllowedDomains) else emptySet()

    private val ownBlocks: Set<String> = XrayAdBlockConfigSupport.ownBlocksBelowAllowed(adBlock.customBlockedDomains, allowedSet)

    /** The user's word on the way of [sites]. No [route]: with everything else. */
    private class OwnSites(val route: TrafficRouteRule?, val sites: List<String>) {
        /** Asked at a Chinese resolver. */
        val isChinaDirect: Boolean get() = route?.kind == TrafficKind.CHINA && route.exit == RouteExit.Direct
    }

    /** In the order of the rules: where one site is below another and goes another way, the exact one comes first. */
    private val ownSites: List<OwnSites> = run {
        val all = routes.rules.flatMap { route -> route.sites.map { it to route } } + restSites.map { it to null }
        val isNested = all.any { (site, route) -> all.any { (above, other) -> route !== other && site.endsWith(".$above") } }
        val levels = if (isNested) all.groupBy { (site, _) -> site.count { it == '.' } }.toSortedMap(reverseOrder()).values else listOf(all)
        levels.flatMap { level -> level.groupBy({ it.second }, { it.first }).map { (route, sites) -> OwnSites(route, sites) } }
    }

    private fun ownSitesOf(domain: String): OwnSites? =
        ownSites.find { own -> own.sites.any { domain == it || domain.endsWith(".$it") } }

    /** Allowed sites that the user sends with everything else. */
    private val restAllowed: Set<String> = allowedSet.filterTo(LinkedHashSet()) { domain -> ownSitesOf(domain).let { it != null && it.route == null } }

    // Allowing a domain must only undo the ad block, not pull a bypassed China / HK domain into the proxy.
    private val cnAllowed: Set<String> = if (!hasGeoData) emptySet() else (allowedSet intersect adBlock.allowedByKind[TrafficKind.CHINA].orEmpty())
        .filterTo(LinkedHashSet()) { domain -> ownSitesOf(domain).let { it == null || it.route?.kind == TrafficKind.CHINA } }
    private val cnDirectAllowed: Set<String> = if (bypassCn) cnAllowed else emptySet()
    private val directAllowed: Set<String> =
        if (bypassHk) cnDirectAllowed + allowedSet.filter { it.endsWith(".hk") } else cnDirectAllowed

    override val ownNames: Set<String> get() = serverNames.toSet() + XrayAdBlockConfigSupport.OWN_RESOLVER_NAMES

    override fun addResolverHosts(hosts: JsonObject) {
        if (!bypassCn) return
        hosts.add("dns.google", XrayConfigSections.strings(listOf("8.8.8.8", "8.8.4.4")))
        hosts.add("dns.alidns.com", XrayConfigSections.strings(ALIDNS_IPS))
        hosts.add("cloudflare-dns.com", XrayConfigSections.strings(listOf("104.16.249.249", "104.16.248.249")))
    }

    override fun dnsServers(): JsonArray = JsonArray().apply {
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
        if (adBlock.enabled && adBlock.useAdBlockDns && allowDnsDomains.isNotEmpty()) {
            add(XrayAdBlockConfigSupport.buildAllowlistDnsServer(allowDnsDomains))
        }
        if (bypassCn) {
            fun askOutside(names: List<String>) {
                val resolver = if (adBlock.enabled && adBlock.useAdBlockDns) XrayConfigBuilder.ADBLOCK_DNS_SERVERS.first() else "https://cloudflare-dns.com/dns-query"
                add(XrayConfigSections.limitedDnsServer(resolver, names).apply { addProperty("timeoutMs", PROXIED_NAME_TIMEOUT_MS) })
            }
            // Without an answer from AliDNS the next resolver is asked. That must not be the ad-blocking one: it may refuse
            // servers for pictures and videos in Chinese apps that the lists on the phone leave alone
            fun askInChina(names: List<String>) {
                add(XrayConfigSections.limitedDnsServer("https://dns.alidns.com/dns-query", names))
                if (adBlock.enabled && adBlock.useAdBlockDns) add(XrayConfigSections.limitedDnsServer("https://cloudflare-dns.com/dns-query", names))
            }
            // The user's own sites first, like in the rules: what they say counts more than any list
            ownSites.forEach { own ->
                val names = own.sites.map { "domain:$it" }
                if (own.isChinaDirect) askInChina(names) else askOutside(names)
            }
            if (hasGeoData) {
                // Names that leave through the proxy are asked there too, also where the list of Chinese sites has them
                askOutside(proxiedNamesInChinaList())
                askInChina(listOf("geosite:private", "geosite:cn"))
            }
        }
        // The same where Chinese apps use a server: their names are not asked at the ad-blocking DNS
        if (chinaRoute != null && !bypassCn && adBlock.enabled && adBlock.useAdBlockDns) {
            add(XrayConfigSections.limitedDnsServer(XrayConfigBuilder.FALLBACK_DNS_SERVER, knownSites(TrafficKind.CHINA) + chinaRoute.sites.map { "domain:$it" }))
        }
        // Everything else, through the proxy
        when {
            adBlock.enabled && adBlock.useAdBlockDns -> XrayConfigBuilder.adBlockResolvers()
            bypassCn -> listOf("https://cloudflare-dns.com/dns-query", "1.1.1.1").map(::JsonPrimitive)
            else -> XrayConfigBuilder.PLAIN_DNS_SERVERS.map(::JsonPrimitive)
        }.forEach { add(it) }
    }

    private fun proxiedNamesInChinaList(): List<String> = buildList {
        addAll(googleSites)
        TrafficKind.entries.forEach { kind ->
            val usesServer = routes.ruleFor(kind)?.let { it.exit != RouteExit.Direct } ?: (kind.goesFirst && !restDirect)
            if (usesServer) addAll(knownSites(kind))
        }
    }

    private fun knownSites(kind: TrafficKind): List<String> =
        listOfNotNull(kind.geosite?.takeIf { hasGeoData }?.let { "geosite:$it" }) + kind.sites.map { "domain:$it" }

    override fun routingRules(hasBlockedDomains: Boolean): JsonArray {
        val rules = orderedRules(hasBlockedDomains)
        if (lookedUpAllowed.isNotEmpty()) keepFiltersOffAllowed(rules)
        if (restDirect) keepCoreTestsOnServer(rules)
        XrayConfigSections.numberRefusals(rules)
        val complete = if (allowLanProxy) XrayAdBlockConfigSupport.sendLanDirectApart(rules, guardedInbounds) else rules
        return routes.followMain(complete, looksUpNames = domainStrategy == "IPIfNonMatch")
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

    override fun addOutbounds(outbounds: JsonArray) {
        if (allowLanProxy) outbounds.add(XrayAdBlockConfigSupport.buildLanDirectOutbound())
        if (lookedUpAllowed.isEmpty()) return
        outbounds.add(XrayConfigSections.loopback(ALLOWED_AGAIN, ALLOWED_INBOUND))
        if (allowLanProxy) outbounds.add(XrayConfigSections.loopback(ALLOWED_LAN_AGAIN, ALLOWED_LAN_INBOUND))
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
        if (adBlock.enabled) {
            addAdBlockRules(this, hasBlockedDomains)
        } else if (tunInbound && domainStrategy == "IPIfNonMatch") {
            // Automatic Private DNS would skip Xray's DNS, and with it the Chinese resolver of Chinese names
            add(XrayConfigSections.adBlockDotFallbackRule(XrayConfigBuilder.tunDnsServers(adBlockOn = false, useAdBlockDns = adBlock.useAdBlockDns)))
        }
        if (sendsLanDirect) add(XrayConfigSections.lanDirectRule())
        if (adBlock.enabled && tunInbound && adBlock.strictDnsGuard) {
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
            rules.add(XrayConfigSections.adBlockDotFallbackRule(XrayConfigBuilder.tunDnsServers(adBlockOn = true, useAdBlockDns = adBlock.useAdBlockDns)))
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
            val sites = allowedSet - restAllowed
            if (sites.isNotEmpty()) rules.add(routes.send(XrayConfigSections.rule("", inboundTag = "tun-in", domains = sites.map { "domain:$it" }, appIds = appIds), route))
        }
        // The same order as without the ad rules, see [addTrafficRouteRules]
        byRoute.forEach { (route, domains) -> if (route != null) addSites(route, domains.filter { isOwnSiteOf(route, it) }) }
        val (firstApps, otherApps) = appRules().partition { (route, _) -> route.kind.goesFirst }
        val (firstSites, otherSites) = byRoute.entries.partition { (route, _) -> route?.kind?.goesFirst == true }
        addApps(firstApps)
        firstSites.forEach { (route, domains) -> if (route != null) addSites(route, domains.filterNot { isOwnSiteOf(route, it) }) }
        addApps(otherApps)
        otherSites.forEach { (route, domains) -> if (route != null) addSites(route, domains.filterNot { isOwnSiteOf(route, it) }) }
        return byRoute.filterKeys { it != null }.values.flatten().toSet()
    }

    private fun isOwnSiteOf(route: TrafficRouteRule, domain: String) = route.sites.any { domain == it || domain.endsWith(".$it") }

    private fun allowedRouteOf(domain: String): TrafficRouteRule? {
        fun List<String>.cover() = any { domain == it || domain.endsWith(".$it") }
        ownSitesOf(domain)?.let { return it.route }
        return TrafficKind.entries
            .find { kind -> domain in (if (kind == TrafficKind.CHINA) cnAllowed else adBlock.allowedByKind[kind].orEmpty()) || kind.sites.cover() }
            ?.let { routes.ruleFor(it) }
    }

    /** Android names the app of a connection only for traffic that comes through the TUN. */
    private fun appRules(): List<Pair<TrafficRouteRule, List<Int>>> =
        if (tunInbound) routes.rules.filter { it.appIds.isNotEmpty() }.map { it to it.appIds } else emptyList()

    /**
     * The user's own sites first, then the chosen apps, then what is known about each kind of site. The sites of a kind
     * that goes first also come before the apps of the others: opened inside WeChat, AI would go direct and refuse the user.
     */
    private fun addTrafficRouteRules(rules: JsonArray) {
        ownSites.forEach { own ->
            val names = own.sites.map { "domain:$it" }
            rules.add(if (own.route == null) XrayConfigSections.rule(rest, domains = names) else routes.send(XrayConfigSections.rule("", domains = names), own.route))
        }
        if (routes.rules.isEmpty()) return
        fun add(route: TrafficRouteRule, rule: JsonObject) = rules.add(routes.send(rule, route))
        fun addApps(apps: List<Pair<TrafficRouteRule, List<Int>>>) =
            apps.forEach { (route, appIds) -> add(route, XrayConfigSections.rule("", inboundTag = "tun-in", appIds = appIds)) }
        fun addKnown(kind: TrafficKind) {
            val route = routes.ruleFor(kind) ?: return
            val sites = knownSites(kind)
            if (sites.isNotEmpty()) add(route, XrayConfigSections.rule("", domains = sites))
            if (hasGeoIpData && kind.geoip != null) add(route, XrayConfigSections.rule("", ips = listOf("geoip:${kind.geoip}")))
        }
        val (firstKinds, otherKinds) = TrafficKind.entries.partition { it.goesFirst }
        val (firstApps, otherApps) = appRules().partition { (route, _) -> route.kind.goesFirst }
        addApps(firstApps)
        firstKinds.forEach { addKnown(it) }
        addApps(otherApps)
        rules.add(XrayConfigSections.rule(rest, domains = sitesBeforeCountries))
        otherKinds.forEach { addKnown(it) }
    }

    /** A firewall that blocks SSH blocks it to Hong Kong too; only servers inside China are better reached directly. */
    private fun addSshRules(rules: JsonArray) {
        if (sshProxyUser.isEmpty()) return
        if (bypassCn && hasGeoIpData) rules.add(XrayConfigSections.rule("direct", ips = listOf("geoip:cn"), user = sshProxyUser))
        rules.add(XrayConfigSections.rule("proxy", user = sshProxyUser))
    }

    private fun addCountryRules(rules: JsonArray) {
        rules.add(XrayConfigSections.rule("proxy", domains = sitesBeforeCountries))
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
    override val domainStrategy: String =
        if (bypassCountries.isNotEmpty() || routes.rules.any { it.kind.geoip != null } || allowLanProxy || restDirect) "IPIfNonMatch" else "AsIs"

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
        const val BOOTSTRAP_FALLBACK_IP = "1.0.0.1"
        val ALIDNS_IPS = listOf("223.5.5.5", "223.6.6.6")
    }
}
