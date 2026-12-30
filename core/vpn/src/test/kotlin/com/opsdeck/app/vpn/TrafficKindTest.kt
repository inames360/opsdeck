package com.opsdeck.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every kind of traffic is one entry with all that the rules need. */
class TrafficKindTest {

    @Test
    fun `every kind has a tag of its own, a label and something to recognize it by`() {
        TrafficKind.entries.forEach { kind ->
            assertTrue(kind.name, kind.tag.matches(Regex("[a-z]{2,}")) && kind.label.isNotBlank())
            assertTrue(kind.name, kind.sites.isNotEmpty() || kind.geosite != null)
            assertEquals("${kind.name}: a country it refuses cannot suit it", emptySet<String>(), kind.countries.toSet() intersect kind.refusedCountries)
        }
        assertEquals(TrafficKind.entries.size, TrafficKind.entries.map { it.tag }.toSet().size)
        assertEquals(TrafficKind.entries.size, TrafficKind.entries.map { it.label }.toSet().size)
    }

    @Test
    fun `the saved names stay the same`() {
        assertEquals(listOf("AI", "HONG_KONG", "CHINA"), TrafficKind.entries.take(3).map { it.name })
        assertEquals(listOf("route-ai", "route-hk", "route-cn"), TrafficKind.entries.take(3).map { TrafficRouteTags.balancerTag(it) })
    }

    @Test
    fun `a route of any kind sends the known sites of that kind its way`() {
        val servers = listOf("a", "b").map { RouteServer("trojan://not-a-password@$it.example.net:443?security=tls&type=tcp") }
        TrafficKind.entries.forEach { kind ->
            val text = XrayConfigBuilder.build(
                XrayConfigRequest(
                    server = RouteServer("trojan://not-a-password@198.51.100.20:443?security=tls&type=tcp", isMain = true),
                    tunnel = TunnelInput(localUser = "app", localPassword = "pw"),
                    routing = RoutingInput(hasGeoData = true, trafficRoutes = listOf(TrafficRouteRule(kind, RouteExit.Servers(servers))))
                )
            )
            val rules = com.google.gson.JsonParser.parseString(text).asJsonObject.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
            val own = rules.filter { it.get("balancerTag")?.asString == TrafficRouteTags.balancerTag(kind) }
            val site = kind.geosite?.let { "geosite:$it" } ?: "domain:${kind.sites.first()}"
            assertTrue(kind.name, own.any { rule -> rule.getAsJsonArray("domain")?.any { it.asString == site } == true })
            assertEquals(kind.name, kind.geoip != null, own.any { it.has("ip") })
        }
    }
}
