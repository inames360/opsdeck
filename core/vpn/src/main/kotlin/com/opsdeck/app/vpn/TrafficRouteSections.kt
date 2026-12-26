package com.opsdeck.app.vpn

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Kinds of traffic that can take another way out than the VPN server in use. */
enum class TrafficKind { AI, HONG_KONG, CHINA }

/** A server that carries one kind of traffic. [isMain]: the VPN server in use, which already has its outbound. */
data class RouteServer(
    val vlessUri: String,
    val cdnAddress: String = "",
    val cdnPort: Int = 0,
    val isMain: Boolean = false
)

sealed interface RouteExit {
    data object Direct : RouteExit

    /**
     * Only the servers of one country, best first; the second one stands in while the first cannot be reached.
     * With no usable server the traffic is refused, so it never leaves from another country.
     */
    data class Country(val code: String, val servers: List<RouteServer>) : RouteExit
}

/** Sends the apps with [appIds] (Android app IDs), the user's own [sites] and the known sites of [kind] to [exit]. */
data class TrafficRouteRule(
    val kind: TrafficKind,
    val exit: RouteExit,
    val appIds: List<Int> = emptyList(),
    val sites: List<String> = emptyList()
)

object TrafficRouteTags {
    /** Every outbound that carries routed traffic starts with this. */
    const val PREFIX = "route-"
}

/** The outbounds, balancers and server checks that the [rules] need. */
internal class TrafficRouteSections(val rules: List<TrafficRouteRule>) {
    private class ExitServer(val tag: String, val config: ParsedVlessConfig?)

    private val countries: Map<String, List<ExitServer>> = rules.map { it.exit }.filterIsInstance<RouteExit.Country>()
        .associateBy { it.code.trim().lowercase() }
        .mapValues { (code, exit) -> exit.servers.mapNotNull { usableConfig(it) }.take(MAX_SERVERS).mapIndexed { index, (server, config) ->
            if (server.isMain) ExitServer("proxy", null) else ExitServer("${TrafficRouteTags.PREFIX}$code-${index + 1}", config)
        } }

    private val withBackup = countries.filterValues { it.size > 1 }

    /** Names of the route servers, which have to be resolved outside the tunnel. */
    val serverAddresses: List<String> = countries.values.flatten().mapNotNull { it.config?.address }

    fun ruleFor(kind: TrafficKind): TrafficRouteRule? = rules.find { it.kind == kind }

    /** Points a routing rule at [exit]. */
    fun send(rule: JsonObject, exit: RouteExit): JsonObject = rule.apply {
        remove("outboundTag")
        when (exit) {
            RouteExit.Direct -> addProperty("outboundTag", "direct")
            is RouteExit.Country -> {
                val code = exit.code.trim().lowercase()
                if (code in withBackup) addProperty("balancerTag", "${TrafficRouteTags.PREFIX}$code")
                else addProperty("outboundTag", countries[code]?.firstOrNull()?.tag ?: "block")
            }
        }
    }

    fun addOutbounds(outbounds: JsonArray) = countries.values.flatten().forEach { server ->
        if (server.config != null) outbounds.add(XrayOutboundBuilder.buildProxyOutbound(server.config).apply { addProperty("tag", server.tag) })
    }

    /** Xray leaves the first server only while its own check says that it is down, so the address does not keep changing. */
    fun addBalancers(root: JsonObject, routing: JsonObject, probeUrl: String, lowPowerMode: Boolean) {
        if (withBackup.isEmpty()) return
        routing.add("balancers", JsonArray().apply {
            withBackup.forEach { (code, servers) ->
                add(JsonObject().apply {
                    addProperty("tag", "${TrafficRouteTags.PREFIX}$code")
                    add("selector", XrayConfigSections.strings(listOf(servers[0].tag)))
                    add("strategy", JsonObject().apply { addProperty("type", "roundRobin") })
                    addProperty("fallbackTag", servers[1].tag)
                })
            }
        })
        root.add("observatory", JsonObject().apply {
            add("subjectSelector", XrayConfigSections.strings(withBackup.values.map { it[0].tag }.distinct()))
            addProperty("probeURL", probeUrl)
            addProperty("probeInterval", if (lowPowerMode) "5m" else "2m")
            addProperty("enableConcurrency", true)
        })
    }

    companion object {
        private const val MAX_SERVERS = 2

        /** Hong Kong sites that neither end in .hk nor always answer from a Hong Kong address. */
        val HONG_KONG_SITES = listOf(
            "lihkg.com", "hkgolden.com", "hk01.com", "mytvsuper.com", "tvb.com", "viu.tv", "now.com", "nowe.com",
            "on.cc", "hket.com", "hkej.com", "mingpao.com", "stheadline.com", "openrice.com", "hktvmall.com",
            "hangseng.com", "hkbea.com", "28hse.com"
        )

        private fun usableConfig(server: RouteServer): Pair<RouteServer, ParsedVlessConfig>? {
            val parsed = XrayConfigBuilder.parseProxyUri(server.vlessUri) ?: return null
            val config = XrayConfigBuilder.applyCdnOverride(parsed, server.cdnAddress, server.cdnPort)
            return if (XrayConfigBuilder.validateProfileConfig(config) == null) server to config else null
        }
    }
}
