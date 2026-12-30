package com.opsdeck.app.vpn

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** What differs between the VPN and Ads only: which names and addresses go where, and which resolver answers them. */
internal interface RoutePlan {
    val allowedSet: Set<String>

    /** Names without which nothing works: an ad list that has one must not make its address 0.0.0.0. */
    val ownNames: Set<String>

    /** LAN devices are reached without the server. */
    val sendsLanDirect: Boolean
    val domainStrategy: String

    /** Fixed addresses of the resolvers that are named in [dnsServers]. */
    fun addResolverHosts(hosts: JsonObject)
    fun dnsServers(): JsonArray

    /** The outbounds of the plan itself, after those that every configuration has. */
    fun addOutbounds(outbounds: JsonArray)

    /** Rules in the order Xray tries them. [hasBlockedDomains]: the ad domain list is not empty. */
    fun routingRules(hasBlockedDomains: Boolean): JsonArray
}

/** Ads only: no server, so all that is not blocked goes direct, which is the first outbound. */
internal class AdsOnlyRoutePlan(private val adBlock: AdBlockInput, private val allowLanProxy: Boolean) : RoutePlan {
    override val allowedSet: Set<String> = XrayAdBlockConfigSupport.normalizeAllowedSet(adBlock.customAllowedDomains)
    override val ownNames: Set<String> get() = XrayAdBlockConfigSupport.OWN_RESOLVER_NAMES
    override val sendsLanDirect: Boolean get() = true

    // With LAN sharing, hostnames that match no rule are resolved so the loopback SSRF guard also catches
    // domains (e.g. localhost, *.localtest.me) that resolve to 127.0.0.1.
    override val domainStrategy: String get() = if (allowLanProxy) "IPIfNonMatch" else "AsIs"

    override fun addResolverHosts(hosts: JsonObject) = Unit

    override fun dnsServers(): JsonArray = JsonArray().apply {
        if (adBlock.useAdBlockDns && allowedSet.isNotEmpty()) add(XrayAdBlockConfigSupport.buildAllowlistDnsServer(allowedSet))
        if (adBlock.useAdBlockDns) XrayConfigBuilder.adBlockResolvers().forEach { add(it) }
        else XrayConfigBuilder.PLAIN_DNS_SERVERS.forEach { add(it) }
    }

    override fun addOutbounds(outbounds: JsonArray) {
        if (allowLanProxy) outbounds.add(XrayAdBlockConfigSupport.buildLanDirectOutbound())
    }

    override fun routingRules(hasBlockedDomains: Boolean): JsonArray {
        val lanInbounds = XrayAdBlockConfigSupport.LAN_INBOUNDS
        val rules = JsonArray().apply {
            add(XrayConfigSections.tunDnsRule())
            // Before the ad rules: lists against private DNS also name the resolvers of this app
            add(XrayConfigSections.rule("direct", inboundTag = "dns-internal"))
            if (allowLanProxy) XrayAdBlockConfigSupport.buildLanLoopbackGuardRules(lanInbounds).forEach { add(it) }
            val ownBlocks = XrayAdBlockConfigSupport.ownBlocksBelowAllowed(adBlock.customBlockedDomains, allowedSet)
            if (ownBlocks.isNotEmpty()) add(XrayAdBlockConfigSupport.buildAllowlistRoutingRule(ownBlocks, outboundTag = "block"))
            if (allowedSet.isNotEmpty()) add(XrayAdBlockConfigSupport.buildAllowlistRoutingRule(allowedSet, outboundTag = "direct"))
            if (hasBlockedDomains) add(XrayConfigSections.blockedDomainsRule())
            add(XrayConfigSections.adBlockDotFallbackRule(XrayConfigBuilder.tunDnsServers(adBlockOn = true, useAdBlockDns = adBlock.useAdBlockDns)))
            add(XrayConfigSections.lanDirectRule())
            if (adBlock.strictDnsGuard) XrayAdBlockConfigSupport.buildStrictDnsGuardRules().forEach { add(it) }
            add(XrayConfigSections.blockQuicRule())
            // The rest goes direct by default, which for other devices is a way of their own
            if (allowLanProxy) add(XrayConfigSections.rule(TrafficRouteTags.LAN_DIRECT, network = "tcp,udp").apply { add("inboundTag", XrayConfigSections.strings(lanInbounds)) })
        }
        XrayConfigSections.numberRefusals(rules)
        return if (allowLanProxy) XrayAdBlockConfigSupport.sendLanDirectApart(rules, lanInbounds) else rules
    }
}
