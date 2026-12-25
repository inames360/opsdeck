package com.opsdeck.app.vpn

import com.opsdeck.app.config.SectionMappers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSwitchSkipHkCnTest {
    private val down = VpnServerSwitchEngine.DELAY_UNREACHABLE

    private fun server(id: String, country: String, delay: Long = -1L) = VpnProfile(
        id = id, name = id, countryCode = country, lastRealDelayMs = delay, lastDelayCheckedAtMs = 1_000L,
        vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?security=tls&type=ws"
    )

    private val servers = listOf(server("jp", "JP"), server("hk", "HK"), server("cn", "CN"), server("us", "US"))

    private fun decide(
        rule: VpnServerSwitchRule, current: String, delays: Map<String, Long>, skip: Boolean = true, country: String = "", live: Boolean = true
    ) = VpnServerSwitchEngine.evaluateSwitchRule(
        VpnSettings(
            profiles = servers, activeProfileId = current, switchRule = rule, autoSwitchSkipHkCn = skip, preferredCountryCode = country
        ),
        current, delays, liveTunnelActive = live
    )

    private val jpDown = mapOf("jp" to down, "hk" to 20L, "cn" to 30L, "us" to 180L)

    @Test
    fun `failover goes to the fastest server outside Hong Kong and China only when the switch is on`() {
        listOf(VpnServerSwitchRule.MANUAL_FAILOVER, VpnServerSwitchRule.SMART_STICKY, VpnServerSwitchRule.AUTO_BEST_MS).forEach { rule ->
            assertEquals("$rule", "us", decide(rule, "jp", jpDown).targetProfile?.id)
            assertEquals("$rule off", "hk", decide(rule, "jp", jpDown, skip = false).targetProfile?.id)
        }
        val fallback = VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL
        assertEquals("us", decide(fallback, "jp", jpDown, country = "JP").targetProfile?.id)
        assertFalse(VpnSettings().autoSwitchSkipHkCn)
    }

    @Test
    fun `stays put and says why when only skipped servers are left`() {
        val decision = decide(VpnServerSwitchRule.MANUAL_FAILOVER, "jp", jpDown + ("us" to down))
        assertFalse(decision.shouldSwitch)
        assertEquals("jp", decision.targetProfile?.id)
        assertTrue(decision.reason, decision.reason.contains("Hong Kong and China servers skipped"))
    }

    @Test
    fun `a Hong Kong server chosen by hand is kept while it works`() {
        val healthy = mapOf("jp" to 90L, "hk" to 20L, "us" to 180L)
        listOf(VpnServerSwitchRule.MANUAL_FAILOVER, VpnServerSwitchRule.SMART_STICKY, VpnServerSwitchRule.MANUAL_STRICT).forEach { rule ->
            val decision = decide(rule, "hk", healthy)
            assertFalse("$rule", decision.shouldSwitch)
            assertEquals("$rule", "hk", decision.targetProfile?.id)
        }
        // "Fastest server" chooses by itself, so it leaves Hong Kong even inside the anti-flap margin
        assertEquals("jp", decide(VpnServerSwitchRule.AUTO_BEST_MS, "hk", healthy + ("jp" to 15L)).targetProfile?.id)
        assertEquals("jp", decide(VpnServerSwitchRule.AUTO_BEST_MS, "hk", healthy).targetProfile?.id)
    }

    @Test
    fun `a preferred country set to Hong Kong wins over the switch`() {
        listOf(VpnServerSwitchRule.COUNTRY_BEST, VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL).forEach { rule ->
            assertEquals("$rule", "hk", decide(rule, "jp", jpDown, country = "HK").targetProfile?.id)
        }
        // ...but the global fallback still avoids China
        val hkDown = mapOf("jp" to down, "hk" to down, "cn" to 30L, "us" to 180L)
        assertEquals("us", decide(VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL, "jp", hkDown, country = "HK").targetProfile?.id)
    }

    @Test
    fun `connecting does not auto-select a skipped server`() {
        fun start(settings: VpnSettings) = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings, settings.activeProfileId, isAdBlockOnly = false, honorSwitchRule = true, switchReason = "", nowMs = 2_000L
        ).profile?.id
        val cached = VpnSettings(
            profiles = listOf(server("hk", "HK", 20L), server("us", "US", 180L)), activeProfileId = "us",
            switchRule = VpnServerSwitchRule.AUTO_BEST_MS
        )
        assertEquals("hk", start(cached))
        assertEquals("us", start(cached.copy(autoSwitchSkipHkCn = true)))
        val unsynced = VpnSettings(
            profiles = listOf(VpnProfile(id = "new", name = "new", vlessUri = ""), server("hk", "HK"), server("us", "US")),
            activeProfileId = "new", autoSwitchSkipHkCn = true
        )
        assertEquals("us", start(unsynced))
    }

    @Test
    fun `flag emoji counts as a country and untagged servers are reported`() {
        val on = VpnSettings(autoSwitchSkipHkCn = true)
        val flagged = server("a", "").copy(name = "\uD83C\uDDED\uD83C\uDDF0 Fast")
        val untagged = server("b", "").copy(name = "hk-looking name")
        assertTrue(VpnServerSwitchEngine.isSkippedByAutoSwitch(on, flagged))
        assertFalse(VpnServerSwitchEngine.isSkippedByAutoSwitch(on, untagged))
        assertEquals(listOf("b"), VpnServerSwitchEngine.untaggedProfiles(listOf(flagged, untagged, servers[0])).map { it.id })
    }

    @Test
    fun `the switch survives export and import`() {
        val (data, secret) = SectionMappers.vpnToSection(VpnSettings(autoSwitchSkipHkCn = true))
        assertTrue(SectionMappers.sectionToVpn(data, secret, VpnSettings()).settings.autoSwitchSkipHkCn)
    }
}
