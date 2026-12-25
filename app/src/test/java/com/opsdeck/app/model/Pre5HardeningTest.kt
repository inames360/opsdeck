package com.opsdeck.app.model

import com.opsdeck.app.domain.ComposeStackInfo
import com.opsdeck.app.domain.DockerComposeCommandBuilder
import com.opsdeck.app.vpn.CloudflareEdgeTester
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnServiceRuntimeSupport
import com.opsdeck.app.vpn.VpnSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class Pre5HardeningTest {

    private val vlessA = "vless://11111111-1111-1111-1111-111111111111@198.51.100.10:443?encryption=none&security=reality&sni=example.com&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&sid=01#NodeA"
    private val vlessB = "vless://22222222-2222-2222-2222-222222222222@198.51.100.20:443?encryption=none&security=reality&sni=example.com&pbk=DDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDD&sid=02#NodeB"

    @Test
    fun `resolveInitialProfile handles Block Ad Only, untested selection, fastest cached, and strict lock`() {
        val profileSlow = VpnProfile(id = "a", name = "DE Node", vlessUri = vlessA, lastRealDelayMs = 180L)
        val profileFast = VpnProfile(id = "b", name = "GB Node", vlessUri = vlessB, lastRealDelayMs = 42L)
        val profileUntested = VpnProfile(
            id = "c",
            name = "Untested Node",
            vlessUri = vlessA,
            lastRealDelayMs = VpnServerSwitchEngine.DELAY_UNTESTED
        )

        // 1. Block Ad Only always resolves to sentinel profile without overwriting activeProfileId
        val adBlockRes = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings = VpnSettings(profiles = listOf(profileSlow, profileFast), activeProfileId = "a"),
            requestedProfileId = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY,
            isAdBlockOnly = true,
            honorSwitchRule = true,
            switchReason = ""
        )
        assertEquals(OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, adBlockRes.profile?.id)
        assertNull(adBlockRes.persistActiveProfileId)

        // 2. Untested valid selection is preserved under MANUAL_FAILOVER
        val untestedRes = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings = VpnSettings(
                profiles = listOf(profileFast, profileUntested),
                activeProfileId = "c",
                switchRule = VpnServerSwitchRule.MANUAL_FAILOVER
            ),
            requestedProfileId = "c",
            isAdBlockOnly = false,
            honorSwitchRule = true,
            switchReason = ""
        )
        assertEquals("c", untestedRes.profile?.id)

        // 3. AUTO_BEST_MS picks cached fastest profile and requests persisting activeProfileId
        val fastestRes = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings = VpnSettings(
                profiles = listOf(profileSlow, profileFast),
                activeProfileId = "a",
                switchRule = VpnServerSwitchRule.AUTO_BEST_MS
            ),
            requestedProfileId = "a",
            isAdBlockOnly = false,
            honorSwitchRule = true,
            switchReason = ""
        )
        assertEquals("b", fastestRes.profile?.id)
        assertEquals("b", fastestRes.persistActiveProfileId)
        assertEquals(42L, fastestRes.initialMeasuredDelay)

        // 4. MANUAL_STRICT honors requested profile even if slower
        val strictRes = VpnServiceRuntimeSupport.resolveInitialProfile(
            settings = VpnSettings(
                profiles = listOf(profileSlow, profileFast),
                activeProfileId = "a",
                switchRule = VpnServerSwitchRule.MANUAL_STRICT
            ),
            requestedProfileId = "a",
            isAdBlockOnly = false,
            honorSwitchRule = true,
            switchReason = ""
        )
        assertEquals("a", strictRes.profile?.id)
        assertNull(strictRes.persistActiveProfileId)
    }

    @Test
    fun `DockerComposeCommandBuilder quotes every file in multi-file stacks and handles blank configFiles`() {
        assertEquals("", DockerComposeCommandBuilder.buildFileFlags("   , , "))
        assertEquals(
            "-f '/srv/app/compose.yml' -f '/srv/app/override with space.yml' -f '/srv/app/o'\\''ne.yml' ",
            DockerComposeCommandBuilder.buildFileFlags(
                "/srv/app/compose.yml, /srv/app/override with space.yml , , /srv/app/o'ne.yml"
            )
        )

        val multi = ComposeStackInfo(
            name = "web",
            status = "running(2)",
            configFiles = "/srv/web/base.yml,/srv/web/prod.yml"
        )
        val restartCmd = DockerComposeCommandBuilder.buildRestartCommand(multi)
        assertTrue(restartCmd.contains("docker compose -f '/srv/web/base.yml' -f '/srv/web/prod.yml' -p 'web' restart"))
        val logsCmd = DockerComposeCommandBuilder.buildLogsCommand(multi, tailLines = 80)
        assertTrue(logsCmd.contains("docker compose -f '/srv/web/base.yml' -f '/srv/web/prod.yml' -p 'web' logs -f --tail 80"))
    }

    @Test
    fun `CloudflareEdgeTester sampleCandidateIps clamps count and produces unique valid IPv4s`() {
        val low = CloudflareEdgeTester.sampleCandidateIps(count = 1, rng = Random(42))
        assertEquals(4, low.size)
        assertEquals(low.size, low.toSet().size)
        assertTrue(low.all { IpAddressValidator.isValidIpv4(it) })

        val high = CloudflareEdgeTester.sampleCandidateIps(count = 100, rng = Random(42))
        assertEquals(32, high.size)
        assertEquals(high.size, high.toSet().size)
        assertTrue(high.all { IpAddressValidator.isValidIpv4(it) })
    }
}
