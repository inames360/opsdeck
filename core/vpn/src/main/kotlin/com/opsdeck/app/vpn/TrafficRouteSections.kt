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
    val isMain: Boolean = false,
    /** Name of its outbound; the same server has one outbound for all kinds of traffic. */
    val tag: String = if (isMain) TrafficRouteTags.MAIN else TrafficRouteTags.serverTag(vlessUri)
)

sealed interface RouteExit {
    data object Direct : RouteExit

    /** The VPN server in use, for traffic that needs it while everything else goes direct. */
    data object MainServer : RouteExit

    /**
     * The servers in the order to try them. Traffic starts on the first one, and the app moves it to another one, or
     * direct where [mayGoDirect] says so, in the running core. With no usable server it goes direct or is refused.
     */
    data class Servers(val servers: List<RouteServer>, val mayGoDirect: Boolean = false) : RouteExit
}

/** Sends the apps with [appIds] (Android app IDs), the user's own [sites] and the known sites of [kind] to [exit]. */
data class TrafficRouteRule(
    val kind: TrafficKind,
    val exit: RouteExit,
    val appIds: List<Int> = emptyList(),
    val sites: List<String> = emptyList()
)

object TrafficRouteTags {
    /** Every outbound that carries routed traffic starts with this, except the one of the main server. */
    const val PREFIX = "route-"
    const val MAIN = "proxy"
    const val DIRECT = "direct"

    /** Direct traffic of other devices that share this VPN. */
    const val LAN_DIRECT = "direct-lan"

    /** Login of the local HTTP proxy that reaches the core's own control interface. */
    const val CONTROL_LOGIN = "${PREFIX}control"
    internal const val CONTROL = "api"

    fun serverTag(id: String): String = "${PREFIX}s-${id.hashCode().toUInt().toString(16).padStart(8, '0')}"

    /** The switch between the servers of [kind]. */
    fun balancerTag(kind: TrafficKind): String = PREFIX + when (kind) {
        TrafficKind.AI -> "ai"
        TrafficKind.HONG_KONG -> "hk"
        TrafficKind.CHINA -> "cn"
    }

    /** Login of the local HTTP proxy whose traffic takes the outbound [tag]; the app tests each server with it. */
    fun loginFor(tag: String): String = if (tag.startsWith(PREFIX)) tag else PREFIX + tag
}

/**
 * The outbounds, switches and test logins that the [rules] need. [isControlled]: the app can reach the running core. If
 * not, the core itself falls back to the second server.
 */
internal class TrafficRouteSections(
    val rules: List<TrafficRouteRule>,
    private val isControlled: Boolean = true,
    /** All other traffic goes direct, so the app tests that way too. */
    private val restDirect: Boolean = false
) {
    private class ExitServer(val tag: String, val config: ParsedVlessConfig?)

    private val serversOf: Map<TrafficKind, List<ExitServer>> = rules.mapNotNull { rule ->
        (rule.exit as? RouteExit.Servers)?.let { exit ->
            rule.kind to exit.servers.mapNotNull { usableConfig(it) }.distinctBy { it.first.tag }
                .map { (server, config) -> ExitServer(server.tag, config.takeUnless { server.isMain }) }
        }
    }.toMap()

    private val allServers: List<ExitServer> = serversOf.values.flatten().distinctBy { it.tag }

    /** Kinds of traffic that can move to another way out while the core runs. */
    private val switched: List<TrafficRouteRule> = rules.filter { rule ->
        val servers = serversOf[rule.kind].orEmpty()
        servers.size > 1 || (servers.size == 1 && isControlled && (rule.exit as RouteExit.Servers).mayGoDirect)
    }

    /** Names of the route servers, which have to be resolved outside the tunnel. */
    val serverAddresses: List<String> = allServers.flatMap { server -> server.config?.let(XrayOutboundBuilder::serverAddresses).orEmpty() }

    private val hasControl = isControlled && switched.isNotEmpty()

    /** Outbounds the app tests one by one. Direct is one of them where it is in use or stands in, to see that the phone is online. */
    private val checkedTags: List<String> = when {
        !isControlled -> emptyList()
        restDirect || switched.any { (it.exit as RouteExit.Servers).mayGoDirect } -> allServers.map { it.tag } + TrafficRouteTags.DIRECT
        else -> allServers.map { it.tag }
    }

    val checkLogins: List<String> =
        checkedTags.map { TrafficRouteTags.loginFor(it) } + listOf(TrafficRouteTags.CONTROL_LOGIN).filter { hasControl }

    /** They come first, so nothing else can catch the app's tests. */
    fun checkRules(): List<JsonObject> = buildList {
        if (hasControl) add(XrayConfigSections.rule(TrafficRouteTags.CONTROL, inboundTag = "http-in", user = TrafficRouteTags.CONTROL_LOGIN))
        checkedTags.forEach { add(XrayConfigSections.rule(it, inboundTag = "http-in", user = TrafficRouteTags.loginFor(it))) }
    }

    fun ruleFor(kind: TrafficKind): TrafficRouteRule? = rules.find { it.kind == kind }

    /** Points a routing rule at the way out of [route]. */
    fun send(rule: JsonObject, route: TrafficRouteRule): JsonObject = rule.apply {
        remove("outboundTag")
        when (val exit = route.exit) {
            RouteExit.Direct -> addProperty("outboundTag", TrafficRouteTags.DIRECT)
            RouteExit.MainServer -> addProperty("outboundTag", TrafficRouteTags.MAIN)
            is RouteExit.Servers -> {
                if (route in switched) addProperty("balancerTag", TrafficRouteTags.balancerTag(route.kind))
                else {
                    val tag = serversOf[route.kind]?.firstOrNull()?.tag ?: TrafficRouteTags.DIRECT.takeIf { exit.mayGoDirect }
                    addProperty("outboundTag", tag ?: "block")
                    if (tag == null) addProperty("ruleTag", XrayConfigSections.REFUSED)
                }
            }
        }
    }

    fun addOutbounds(outbounds: JsonArray) = allServers.forEach { server ->
        if (server.config != null) outbounds.add(XrayOutboundBuilder.buildProxyOutbound(server.config).apply { addProperty("tag", server.tag) })
    }

    /** A switch stays on its first server until the app sets another one, so the address does not keep changing. */
    fun addBalancers(root: JsonObject, routing: JsonObject, probeUrl: String, lowPowerMode: Boolean) {
        if (switched.isEmpty()) return
        routing.add("balancers", JsonArray().apply {
            switched.forEach { route ->
                val servers = serversOf.getValue(route.kind)
                add(JsonObject().apply {
                    addProperty("tag", TrafficRouteTags.balancerTag(route.kind))
                    add("selector", XrayConfigSections.strings(listOf(servers[0].tag)))
                    if (!isControlled) {
                        add("strategy", JsonObject().apply { addProperty("type", "roundRobin") })
                        addProperty("fallbackTag", servers[1].tag)
                    }
                })
            }
        })
        if (isControlled) {
            root.add("api", JsonObject().apply {
                addProperty("tag", TrafficRouteTags.CONTROL)
                add("services", XrayConfigSections.strings(listOf("RoutingService")))
            })
        } else {
            root.add("observatory", JsonObject().apply {
                add("subjectSelector", XrayConfigSections.strings(switched.map { serversOf.getValue(it.kind)[0].tag }.distinct()))
                addProperty("probeURL", probeUrl)
                addProperty("probeInterval", if (lowPowerMode) "5m" else "2m")
                addProperty("enableConcurrency", true)
            })
        }
    }

    companion object {
        private fun usableConfig(server: RouteServer): Pair<RouteServer, ParsedVlessConfig>? {
            val parsed = XrayConfigBuilder.parseProxyUri(server.vlessUri) ?: return null
            val config = XrayConfigBuilder.applyCdnOverride(parsed, server.cdnAddress, server.cdnPort)
            return if (XrayConfigBuilder.validateProfileConfig(config) == null) server to config else null
        }
    }
}
