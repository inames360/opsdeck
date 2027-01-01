package com.opsdeck.app.vpn

import com.google.gson.JsonArray
import com.google.gson.JsonObject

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

    /** The switch between the servers that can be the main one. */
    const val MAIN_SWITCH = "${PREFIX}main"

    /** Login of the local HTTP proxy that reaches the core's own control interface. */
    const val CONTROL_LOGIN = "${PREFIX}control"
    internal const val CONTROL = "api"

    fun serverTag(id: String): String = "${PREFIX}s-${id.hashCode().toUInt().toString(16).padStart(8, '0')}"

    /** The switch between the servers of [kind]. */
    fun balancerTag(kind: TrafficKind): String = PREFIX + kind.tag

    /**
     * The outbound [tag] as [kind] uses it. The core counts bytes only per outbound, so each kind has outbounds of its own,
     * also where two kinds share a server. The kind comes first, because a switch picks outbounds by how their names begin.
     */
    fun ofKind(kind: TrafficKind, tag: String): String = "${balancerTag(kind)}.$tag"

    /** The kind that an outbound of the core belongs to, null for all other traffic, and its name without that. */
    fun split(coreTag: String): Pair<TrafficKind?, String> {
        val kind = TrafficKind.entries.find { coreTag.startsWith("${balancerTag(it)}.") } ?: return null to coreTag
        return kind to coreTag.substringAfter('.')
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
    private val restDirect: Boolean = false,
    /** Servers that can take over from the main one, see [XrayConfigRequest.standby]. */
    standby: List<RouteServer> = emptyList(),
    private val mainServer: ParsedVlessConfig? = null
) {
    private class ExitServer(val tag: String, val config: ParsedVlessConfig, val isMain: Boolean)

    private val serversOf: Map<TrafficKind, List<ExitServer>> = rules.mapNotNull { rule ->
        (rule.exit as? RouteExit.Servers)?.let { exit ->
            rule.kind to exit.servers.mapNotNull { usableConfig(it) }.distinctBy { it.first.tag }
                .map { (server, config) -> ExitServer(server.tag, config, server.isMain) }
        }
    }.toMap()

    private val standbyServers: List<ExitServer> = if (!isControlled) emptyList() else standby.filterNot { it.isMain }
        .mapNotNull { usableConfig(it) }.map { (server, config) -> ExitServer(server.tag, config, isMain = false) }.distinctBy { it.tag }

    /** The app can send the traffic of the main server to another one. */
    private val canMoveMain = standbyServers.isNotEmpty()

    private val allServers: List<ExitServer> = (serversOf.values.flatten() + standbyServers).distinctBy { it.tag }

    /** Kinds of traffic that can move to another way out while the core runs. */
    private val switched: List<TrafficRouteRule> = rules.filter { rule ->
        val servers = serversOf[rule.kind].orEmpty()
        // With only the main server, a route must be able to leave it when another one becomes the main server
        servers.size > 1 || (servers.size == 1 && isControlled && ((rule.exit as RouteExit.Servers).mayGoDirect || canMoveMain))
    }

    /** Names of the route servers, which have to be resolved outside the tunnel. */
    val serverAddresses: List<String> = allServers.filterNot { it.isMain }.flatMap { XrayOutboundBuilder.serverAddresses(it.config) }

    private val hasControl = isControlled && (switched.isNotEmpty() || canMoveMain)

    /** Outbounds the app tests one by one. Direct is one of them where it is in use or stands in, to see that the phone is online. */
    private val checkedTags: List<String> = when {
        !isControlled -> emptyList()
        restDirect || switched.any { (it.exit as RouteExit.Servers).mayGoDirect } -> serverTags() + TrafficRouteTags.DIRECT
        else -> serverTags()
    }

    private fun serverTags(): List<String> =
        (allServers.map { it.tag } + listOf(TrafficRouteTags.MAIN).filter { canMoveMain }).distinct()

    val checkLogins: List<String> =
        checkedTags.map { TrafficRouteTags.loginFor(it) } + listOf(TrafficRouteTags.CONTROL_LOGIN).filter { hasControl }

    /**
     * The name of an outbound in the core. While the main server can change, a route may lead to any server that is
     * loaded, so then they share one set of outbounds.
     */
    private fun coreTag(kind: TrafficKind, tag: String): String = if (canMoveMain) tag else TrafficRouteTags.ofKind(kind, tag)

    /** Every outbound of a server is the same, so one test is enough for all kinds that use it. */
    private fun testedOutbound(tag: String): String =
        if (tag == TrafficRouteTags.MAIN || tag == TrafficRouteTags.DIRECT) tag
        else serversOf.entries.firstOrNull { (_, servers) -> servers.any { it.tag == tag } }?.let { coreTag(it.key, tag) } ?: tag

    /** They come first, so nothing else can catch the app's tests. */
    fun checkRules(): List<JsonObject> = buildList {
        if (hasControl) add(XrayConfigSections.rule(TrafficRouteTags.CONTROL, inboundTag = "http-in", user = TrafficRouteTags.CONTROL_LOGIN))
        checkedTags.forEach { add(XrayConfigSections.rule(testedOutbound(it), inboundTag = "http-in", user = TrafficRouteTags.loginFor(it))) }
    }

    fun ruleFor(kind: TrafficKind): TrafficRouteRule? = rules.find { it.kind == kind }

    /** Points a routing rule at the way out of [route]. */
    fun send(rule: JsonObject, route: TrafficRouteRule): JsonObject = rule.apply {
        remove("outboundTag")
        when (val exit = route.exit) {
            RouteExit.Direct -> addProperty("outboundTag", coreTag(route.kind, TrafficRouteTags.DIRECT))
            RouteExit.MainServer -> addProperty("outboundTag", coreTag(route.kind, TrafficRouteTags.MAIN))
            is RouteExit.Servers -> {
                if (route in switched) addProperty("balancerTag", TrafficRouteTags.balancerTag(route.kind))
                else {
                    val tag = serversOf[route.kind]?.firstOrNull()?.tag ?: TrafficRouteTags.DIRECT.takeIf { exit.mayGoDirect }
                    addProperty("outboundTag", tag?.let { coreTag(route.kind, it) } ?: "block")
                    if (tag == null) addProperty("ruleTag", XrayConfigSections.REFUSED)
                }
            }
        }
    }

    /**
     * Sends everything that [rules] give to the main server to its switch, and also what no rule names. For that the
     * first outbound only leads back to the first rule: the core's own test of the server comes from no inbound, and a
     * name that cannot be looked up matches no address.
     */
    fun followMain(rules: JsonArray, looksUpNames: Boolean): JsonArray {
        if (!canMoveMain) return rules
        fun toSwitch(rule: JsonObject) = rule.apply {
            remove("outboundTag")
            addProperty("balancerTag", TrafficRouteTags.MAIN_SWITCH)
        }
        val ownTest = TrafficRouteTags.loginFor(TrafficRouteTags.MAIN)
        return JsonArray().apply {
            add(toSwitch(XrayConfigSections.rule("", inboundTag = UNNAMED_INBOUND)))
            rules.map { it.asJsonObject }.forEach { rule ->
                val isOwnTest = rule.getAsJsonArray("user")?.any { it.asString == ownTest } == true
                add(if (rule.get("outboundTag")?.asString == TrafficRouteTags.MAIN && !isOwnTest) toSwitch(rule) else rule)
            }
            // Where names are looked up for the rules of countries, only an address may match, or nobody would look
            if (!restDirect) add(toSwitch(
                if (looksUpNames) XrayConfigSections.rule("", ips = listOf("0.0.0.0/0", "::/0")) else XrayConfigSections.rule("", network = "tcp,udp")
            ))
        }
    }

    /** Traffic that no rule names takes the first outbound. */
    fun addFirstOutbound(outbounds: JsonArray) {
        if (canMoveMain) outbounds.add(XrayConfigSections.loopback(UNNAMED, UNNAMED_INBOUND))
    }

    fun addOutbounds(outbounds: JsonArray, direct: (tag: String) -> JsonObject) {
        fun add(config: ParsedVlessConfig, tag: String) = outbounds.add(XrayOutboundBuilder.buildProxyOutbound(config).apply { addProperty("tag", tag) })
        if (canMoveMain) return allServers.filterNot { it.isMain }.forEach { add(it.config, it.tag) }
        rules.forEach { route ->
            val exit = route.exit
            serversOf[route.kind].orEmpty().forEach { add(it.config, coreTag(route.kind, it.tag)) }
            if (exit == RouteExit.MainServer && mainServer != null) add(mainServer, coreTag(route.kind, TrafficRouteTags.MAIN))
            if (exit == RouteExit.Direct || (exit as? RouteExit.Servers)?.mayGoDirect == true) {
                outbounds.add(direct(coreTag(route.kind, TrafficRouteTags.DIRECT)))
            }
        }
    }

    /** A switch stays on its first server until the app sets another one, so the address does not keep changing. */
    fun addBalancers(root: JsonObject, routing: JsonObject, probeUrl: String, lowPowerMode: Boolean) {
        if (switched.isEmpty() && !canMoveMain) return
        routing.add("balancers", JsonArray().apply {
            if (canMoveMain) add(JsonObject().apply {
                addProperty("tag", TrafficRouteTags.MAIN_SWITCH)
                add("selector", XrayConfigSections.strings(listOf(TrafficRouteTags.MAIN)))
            })
            switched.forEach { route ->
                val servers = serversOf.getValue(route.kind)
                add(JsonObject().apply {
                    addProperty("tag", TrafficRouteTags.balancerTag(route.kind))
                    add("selector", XrayConfigSections.strings(listOf(coreTag(route.kind, servers[0].tag))))
                    if (!isControlled) {
                        add("strategy", JsonObject().apply { addProperty("type", "roundRobin") })
                        addProperty("fallbackTag", coreTag(route.kind, servers[1].tag))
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
                add("subjectSelector", XrayConfigSections.strings(switched.map { coreTag(it.kind, serversOf.getValue(it.kind)[0].tag) }.distinct()))
                addProperty("probeURL", probeUrl)
                addProperty("probeInterval", if (lowPowerMode) "5m" else "2m")
                addProperty("enableConcurrency", true)
            })
        }
    }

    companion object {
        private const val UNNAMED = "unnamed-again"
        private const val UNNAMED_INBOUND = "unnamed-in"

        fun usableConfig(server: RouteServer): Pair<RouteServer, ParsedVlessConfig>? {
            val parsed = XrayConfigBuilder.parseProxyUri(server.vlessUri) ?: return null
            val config = XrayConfigBuilder.applyCdnOverride(parsed, server.cdnAddress, server.cdnPort)
            return if (XrayConfigBuilder.validateProfileConfig(config) == null) server to config else null
        }
    }
}
