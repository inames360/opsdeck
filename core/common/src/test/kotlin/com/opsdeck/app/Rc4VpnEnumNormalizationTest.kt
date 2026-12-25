package com.opsdeck.app

import com.google.gson.JsonParser
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.SectionMigrations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.0-rc.4 C4: VPN settings enums are normalized case-insensitively; unknown values warn. */
class Rc4VpnEnumNormalizationTest {

    @Test
    fun lowerCaseAndDashedEnumNamesBecomeEnumNames() {
        val data = JsonParser.parseString(
            """{"settings":{"tunnelMode":"proxy_only","defaultRoutingMode":"Bypass-LAN-and-Private",
               "perAppMode":"bypass_selected","switchRule":"smart sticky"}}"""
        ).asJsonObject
        val out = SectionMigrations.migrate(ConfigSection.VPN.key, 1, data)
        val s = out.data.getAsJsonObject("settings")
        assertEquals("PROXY_ONLY", s.get("tunnelMode").asString)
        assertEquals("BYPASS_LAN_AND_PRIVATE", s.get("defaultRoutingMode").asString)
        assertEquals("BYPASS_SELECTED", s.get("perAppMode").asString)
        assertEquals("SMART_STICKY", s.get("switchRule").asString)
        assertTrue(out.warnings.isEmpty())
    }

    @Test
    fun unknownEnumValueWarnsInsteadOfSilentlyDefaulting() {
        val data = JsonParser.parseString("""{"settings":{"tunnelMode":"tunnel_everything","switchRule":"fastest"}}""").asJsonObject
        val out = SectionMigrations.migrate(ConfigSection.VPN.key, 1, data)
        assertEquals(2, out.warnings.size)
        assertTrue(out.warnings[0], out.warnings.any { it.contains("tunnelMode") && it.contains("TUN_VPN") })
        assertTrue(out.warnings.any { it.contains("switchRule") && it.contains("fastest") })
    }

    @Test
    fun `the old LAN routing name still means split LAN`() {
        val warnings = mutableListOf<String>()
        val section = JsonParser.parseString(
            """{"profiles":[{"id":"a","routingModeOverride":"BYPASS_LAN"},{"id":"b","routingModeOverride":"NEW_MODE"}]}"""
        ).asJsonObject
        val profiles = SectionMigrations.normalizeSectionData("vpn", section, warnings).getAsJsonArray("profiles")
        assertEquals("BYPASS_LAN_AND_PRIVATE", profiles[0].asJsonObject.get("routingModeOverride").asString)
        assertEquals(1, warnings.size)
    }
}
