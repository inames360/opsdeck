package com.opsdeck.app.vpn

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The core counts bytes only per outbound, so every kind of traffic has outbounds of its own. */
class KindOutboundsTest {
    private fun link(name: String) = "trojan://not-a-password@$name.example.net:443?security=tls&type=tcp"
    private val main = RouteServer(link("main"), isMain = true)
    private val other = RouteServer(link("other"))

    private fun build(
        routes: List<TrafficRouteRule>,
        standby: List<RouteServer> = emptyList(),
        restDirect: Boolean = false,
        sharesLan: Boolean = false,
        user: String = "app"
    ): JsonObject = JsonParser.parseString(
        XrayConfigBuilder.build(
            XrayConfigRequest(
                server = main, standby = standby, tunnel = TunnelInput(localUser = user, localPassword = "pw", allowLanProxy = sharesLan),
                routing = RoutingInput(hasGeoData = true, trafficRoutes = routes, restDirect = restDirect)
            )
        )
    ).asJsonObject

    private fun JsonObject.outbounds() = getAsJsonArray("outbounds").map { it.asJsonObject }.associateBy { it.get("tag").asString }
    private fun JsonObject.rules() = getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
    private fun JsonObject.balancers() = getAsJsonObject("routing").getAsJsonArray("balancers").map { it.asJsonObject }
    private fun JsonObject.withoutTag() = deepCopy().apply { remove("tag") }

    private val usual = listOf(
        TrafficRouteRule(TrafficKind.AI, RouteExit.Servers(listOf(main, other))),
        TrafficRouteRule(TrafficKind.HONG_KONG, RouteExit.Servers(listOf(other), mayGoDirect = true)),
        TrafficRouteRule(TrafficKind.CHINA, RouteExit.Direct)
    )

    @Test
    fun `two kinds on one server, and all other traffic on it, are counted apart`() {
        val config = build(usual)
        val outbounds = config.outbounds()
        val own = listOf("route-ai.proxy", "route-ai.${other.tag}", "route-hk.${other.tag}", "route-hk.direct", "route-cn.direct")
        assertEquals(own, outbounds.keys.filter { it.startsWith("route-") })
        assertEquals(outbounds.getValue("proxy").withoutTag(), outbounds.getValue("route-ai.proxy").withoutTag())
        assertEquals(outbounds.getValue("direct").withoutTag(), outbounds.getValue("route-cn.direct").withoutTag())
        assertTrue(config.rules().any { it.get("outboundTag")?.asString == "route-cn.direct" })
    }

    @Test
    fun `everything that a rule or a switch names is there, and a switch starts on one outbound only`() {
        val withoutControl = build(usual, user = "")
        listOf(build(usual), build(usual, restDirect = true), build(usual, sharesLan = true), withoutControl).forEach { config ->
            val tags = config.outbounds().keys
            val targets = config.rules().mapNotNull { it.get("outboundTag")?.asString } + config.balancers().mapNotNull { it.get("fallbackTag")?.asString }
            assertEquals(emptyList<String>(), targets.filter { it !in tags && it != "api" })
            config.balancers().forEach { switch ->
                val begins = switch.getAsJsonArray("selector").single().asString
                // The core takes every outbound whose name begins like this
                assertEquals(begins, listOf(begins), tags.filter { it.startsWith(begins) })
            }
        }
    }

    @Test
    fun `a server is tested once, whoever uses it`() {
        val tests = build(usual).rules().filter { rule -> rule.getAsJsonArray("user")?.any { it.asString.startsWith("route-") } == true }
            .associate { it.getAsJsonArray("user").single().asString to it.get("outboundTag").asString }
        assertEquals(
            mapOf("route-control" to "api", "route-proxy" to "proxy", other.tag to "route-ai.${other.tag}", "route-direct" to "direct"), tests
        )
    }

    @Test
    fun `a kind that needs the main server while the rest goes direct has it for itself`() {
        val config = build(listOf(TrafficRouteRule(TrafficKind.AI, RouteExit.MainServer)), restDirect = true)
        assertEquals(config.outbounds().getValue("proxy").withoutTag(), config.outbounds().getValue("route-ai.proxy").withoutTag())
        assertTrue(config.rules().any { it.get("outboundTag")?.asString == "route-ai.proxy" })
    }

    @Test
    fun `direct traffic of other devices stays away from the home network, whatever its kind`() {
        val fromLan = build(usual, restDirect = true, sharesLan = true).rules()
            .filter { rule -> rule.getAsJsonArray("inboundTag")?.any { it.asString.startsWith("lan-") } == true }
        assertTrue(fromLan.any { it.get("outboundTag")?.asString == TrafficRouteTags.LAN_DIRECT && it.has("domain") })
        val china = build(usual, sharesLan = true).rules().filter { rule -> rule.getAsJsonArray("domain")?.any { it.asString == "geosite:cn" } == true }
        assertEquals(listOf(TrafficRouteTags.LAN_DIRECT, "route-cn.direct"), china.map { it.get("outboundTag").asString })
    }

    @Test
    fun `servers that can take over from the main one are shared by all`() {
        val outbounds = build(usual, standby = listOf(RouteServer(link("third")), other)).outbounds().keys
        assertEquals(emptyList<String>(), outbounds.filter { '.' in it })
        assertTrue(other.tag in outbounds)
    }

    @Test
    fun `a name in the core is taken apart again`() {
        TrafficKind.entries.forEach { kind ->
            listOf("proxy", "direct", other.tag).forEach { assertEquals(kind to it, TrafficRouteTags.split(TrafficRouteTags.ofKind(kind, it))) }
        }
        listOf("proxy", "direct", "direct-lan", "block", other.tag, "route-main").forEach { assertEquals(null to it, TrafficRouteTags.split(it)) }
    }
}
