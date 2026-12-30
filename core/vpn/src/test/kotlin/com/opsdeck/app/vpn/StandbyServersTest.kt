package com.opsdeck.app.vpn

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The configuration with servers that can take over from the main one while the core runs. */
class StandbyServersTest {

    private val main = RouteServer("trojan://not-a-password@198.51.100.20:443?security=tls&sni=t.example.net&type=tcp#T", isMain = true)
    private val second = RouteServer("trojan://not-a-password@second.example.net:443?security=tls&sni=second.example.net&type=tcp#S")
    private val third = RouteServer("trojan://not-a-password@198.51.100.30:443?security=tls&sni=u.example.net&type=tcp#U")
    private val controlled = TunnelInput(localUser = "app", localPassword = "not-a-password", sshUser = "app-ssh")

    private fun request(routing: RoutingInput = RoutingInput(), tunnel: TunnelInput = controlled, standby: List<RouteServer> = listOf(second, third)) =
        XrayConfigRequest(main, AdBlockInput(enabled = false), tunnel, routing, standby)

    private fun build(request: XrayConfigRequest): JsonObject = JsonParser.parseString(XrayConfigBuilder.build(request)).asJsonObject

    private fun JsonObject.tags(): List<String> = getAsJsonArray("outbounds").map { it.asJsonObject.get("tag").asString }

    private fun JsonObject.rules(): List<JsonObject> = getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }

    private fun JsonObject.text(name: String): String? = get(name)?.asString

    private fun JsonObject.has(name: String, value: String): Boolean = getAsJsonArray(name)?.any { it.asString == value } == true

    /** Rules that still name the first server although it may no longer be the main one. */
    private fun JsonObject.fixedToFirst() = rules().filter { it.text("outboundTag") == TrafficRouteTags.MAIN }

    @Test
    fun `without a second server nothing changes`() {
        val routings = listOf(
            RoutingInput(), RoutingInput(VpnRoutingMode.BYPASS_LAN_CN_HK, hasGeoData = true),
            RoutingInput(restDirect = true, trafficRoutes = listOf(TrafficRouteRule(TrafficKind.AI, RouteExit.MainServer)))
        )
        routings.forEach { routing ->
            val before = XrayConfigBuilder.build(XrayConfigRequest(main, AdBlockInput(enabled = false), controlled, routing))
            assertEquals(before, XrayConfigBuilder.build(request(routing, standby = emptyList())))
            assertEquals("the main server is not its own backup", before, XrayConfigBuilder.build(request(routing, standby = listOf(main))))
            assertEquals("Xray would refuse it", before, XrayConfigBuilder.build(request(routing, standby = listOf(RouteServer("https://example.org")))))
        }
    }

    @Test
    fun `a core that the app cannot reach gets no other servers`() {
        val open = TunnelInput()
        assertEquals(
            XrayConfigBuilder.build(request(tunnel = open, standby = emptyList())), XrayConfigBuilder.build(request(tunnel = open))
        )
    }

    @Test
    fun `everything that used the server goes to the switch and only its own test stays`() {
        val routings = listOf(
            RoutingInput(), RoutingInput(VpnRoutingMode.BYPASS_LAN_CN_HK, hasGeoData = true),
            RoutingInput(restDirect = true, trafficRoutes = listOf(TrafficRouteRule(TrafficKind.AI, RouteExit.MainServer)))
        )
        routings.forEach { routing ->
            val config = build(request(routing))
            assertEquals(listOf("unnamed-again", "proxy"), config.tags().take(2))
            assertTrue(config.tags().containsAll(listOf(second.tag, third.tag)))
            assertEquals(listOf(true), config.fixedToFirst().map { it.has("user", "route-proxy") })
            val first = config.rules().first()
            assertTrue(first.has("inboundTag", "unnamed-in"))
            assertEquals(TrafficRouteTags.MAIN_SWITCH, first.text("balancerTag"))
            val balancer = config.getAsJsonObject("routing").getAsJsonArray("balancers").first().asJsonObject
            assertEquals(TrafficRouteTags.MAIN_SWITCH, balancer.text("tag"))
            assertTrue("it starts on the chosen server", balancer.has("selector", "proxy"))
            assertEquals(listOf("RoutingService"), config.getAsJsonObject("api").getAsJsonArray("services").map { it.asString })
        }
    }

    @Test
    fun `names are still looked up for the rules of countries`() {
        val plain = build(request()).rules().last()
        assertEquals("tcp,udp", plain.text("network"))
        val byCountry = build(request(RoutingInput(VpnRoutingMode.BYPASS_LAN_CN_HK, hasGeoData = true))).rules().last()
        assertFalse(byCountry.has("network"))
        assertTrue(byCountry.has("ip", "0.0.0.0/0"))
        listOf(plain, byCountry).forEach { assertEquals(TrafficRouteTags.MAIN_SWITCH, it.text("balancerTag")) }
    }

    @Test
    fun `where the rest goes direct it stays so`() {
        val routing = RoutingInput(restDirect = true, trafficRoutes = listOf(TrafficRouteRule(TrafficKind.AI, RouteExit.MainServer)))
        assertEquals("direct", build(request(routing)).rules().last().text("outboundTag"))
    }

    @Test
    fun `DNS and SSH through the server follow it`() {
        val rules = build(request(RoutingInput(VpnRoutingMode.BYPASS_LAN_CN_HK, hasGeoData = true))).rules()
        val dns = rules.last { it.has("inboundTag", "dns-internal") }
        val ssh = rules.last { it.has("user", "app-ssh") }
        listOf(dns, ssh).forEach { assertEquals(TrafficRouteTags.MAIN_SWITCH, it.text("balancerTag")) }
    }

    @Test
    fun `the names of all servers are resolved outside the tunnel`() {
        val servers = build(request()).getAsJsonObject("dns").getAsJsonArray("servers").filter { it.isJsonObject }.map { it.asJsonObject }
        assertTrue(servers.any { it.has("domains", "full:second.example.net") })
    }

    @Test
    fun `a server that a route uses too has one outbound`() {
        val route = TrafficRouteRule(TrafficKind.AI, RouteExit.Servers(listOf(second, third)))
        val tags = build(request(RoutingInput(trafficRoutes = listOf(route)))).tags()
        assertEquals(tags.distinct(), tags)
    }

    @Test
    fun `a route with only the main server can leave it later`() {
        val route = TrafficRouteRule(TrafficKind.HONG_KONG, RouteExit.Servers(listOf(main)))
        fun switches(standby: List<RouteServer>) = build(request(RoutingInput(trafficRoutes = listOf(route)), standby = standby))
            .getAsJsonObject("routing").getAsJsonArray("balancers")?.map { it.asJsonObject.text("tag") }.orEmpty()
        assertEquals(emptyList<String>(), switches(emptyList()))
        assertEquals(listOf("route-main", "route-hk"), switches(listOf(second)))
    }
}
