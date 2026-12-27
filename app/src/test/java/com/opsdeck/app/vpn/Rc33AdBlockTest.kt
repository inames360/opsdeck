package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 1.0.0-rc.33: findings of the ad blocking audit. */
@RunWith(RobolectricTestRunner::class)
class Rc33AdBlockTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val uri = "vless://11111111-2222-3333-4444-555555555555@192.0.2.10:443?security=tls&sni=node.example.net&type=tcp#T"
    private val allowed = listOf("example.com", "deep.ads.example.org", "example.org")
    private val blocked = listOf("ads.example.com", "ads.example.org", "example.net")

    @Test
    fun `a site blocked below an allowed one is blocked`() {
        listOf(
            XrayConfigBuilder.buildXrayConfigJson(vlessUri = uri, customBlockedDomains = blocked, customAllowedDomains = allowed),
            XrayConfigBuilder.buildAdBlockOnlyConfigJson(customBlockedDomains = blocked, customAllowedDomains = allowed)
        ).forEach { json ->
            val root = JsonParser.parseString(json).asJsonObject
            val hosts = root.getAsJsonObject("dns").getAsJsonObject("hosts")
            assertEquals("0.0.0.0", hosts.get("domain:ads.example.com").asString)
            assertFalse(hosts.has("domain:example.com"))
            assertFalse("a site below it is allowed", hosts.has("domain:ads.example.org"))
            val first = root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }.filter { it.has("domain") }
            assertEquals("block", first[0].get("outboundTag").asString)
            assertEquals(listOf("domain:ads.example.com"), first[0].getAsJsonArray("domain").map { it.asString })
            assertTrue(first[1].getAsJsonArray("domain").any { it.asString == "domain:example.com" })
        }
    }

    @Test
    fun `checking a site agrees with the tunnel`() {
        fun verdict(site: String, settings: VpnSettings) = AdBlockDomainInspector.inspect(ctx, site, settings).verdict
        val own = VpnSettings(customAllowedDomains = listOf("example.com"), customBlockedDomains = listOf("ads.example.com"), geositeAdsEnabled = false)
        assertEquals(AdBlockDomainVerdict.BLOCKED_CUSTOM, verdict("x.ads.example.com", own))
        assertEquals(AdBlockDomainVerdict.ALLOWED_BY_USER, verdict("www.example.com", own))
        val push = VpnSettings(keepPushServices = true, customBlockedDomains = listOf("stats.jpush.cn"), geositeAdsEnabled = false)
        assertEquals(AdBlockDomainVerdict.BLOCKED_CUSTOM, verdict("stats.jpush.cn", push))
        assertEquals(AdBlockDomainVerdict.ALLOWED_BY_USER, verdict("s.jpush.cn", push))
    }

    @Test
    fun `SMS login codes are kept unless the user blocks them`() {
        assertTrue(AdBlockListSafety.SMS_CODE_DOMAIN in VpnSettings().effectiveAllowedDomains)
        assertFalse(AdBlockListSafety.SMS_CODE_DOMAIN in VpnSettings(customBlockedDomains = listOf("mob.com")).effectiveAllowedDomains)
    }
}
