package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.opsdeck.app.config.SectionMappers
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.work.AdBlockRefreshWorker
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for 1.0.0-rc.10 VPN + AdBlock improvements:
 * - AdBlockDomainInspector verdicts (allowlist, custom, built-in, remote cache, cross-list @@, invalid)
 * - Compact rule-count formatting & accurate deduplicated Global Ad-Free count
 * - AdBlockRefreshWorker idle screen-off auto-reload gate
 * - Config backup SectionMappers round-trip of all new VpnSettings fields + legacy boolean defaults
 */
@RunWith(RobolectricTestRunner::class)
class Rc10VpnAdBlockImprovementsTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        AdBlockListManager.downloadOverride = null
        AdBlockListManager.invalidateDomainCache()
    }

    @Test
    fun formatCompactRuleCountAndGlobalEffectiveCountAreAccurate() {
        assertEquals("0", AdBlockDomainInspector.formatCompactRuleCount(0))
        assertEquals("950", AdBlockDomainInspector.formatCompactRuleCount(950))
        assertEquals("1k", AdBlockDomainInspector.formatCompactRuleCount(1_000))
        assertEquals("48.2k", AdBlockDomainInspector.formatCompactRuleCount(48_240))
        val expectedGlobal = (AdBlockListManager.BUILTIN_GLOBAL_AD_DOMAINS + XrayConfigBuilder.DEFAULT_ADBLOCK_DOMAINS)
            .distinct().size
        assertEquals(expectedGlobal, AdBlockListManager.GLOBAL_AD_FREE_EFFECTIVE_COUNT)
        assertTrue(expectedGlobal > AdBlockListManager.BUILTIN_GLOBAL_AD_DOMAINS.size)
    }

    @Test
    fun domainInspectorExplainsAllowlistCustomBuiltinRemoteAndCrossListExceptions() = runBlocking {
        val urlA = "https://lists.example.net/rc10-a.txt"
        val urlB = "https://lists.example.net/rc10-b.txt"
        AdBlockListManager.downloadOverride = { url ->
            when (url) {
                urlA -> "||remote-ad.example.org^\n||shared-unblock.example.net^\n"
                urlB -> "||other-remote-ad.example.org^\n@@||shared-unblock.example.net^\n"
                else -> error("unexpected $url")
            }
        }
        AdBlockListManager.updateEnabledLists(ctx, emptyList(), listOf(urlA, urlB))

        val settings = VpnSettings(
            enabledAdBlockListIds = listOf(AdBlockListManager.LIST_GLOBAL_AD_FREE, AdBlockListManager.LIST_CN_AD_FREE),
            customAdBlockListUrls = listOf(urlA, urlB),
            customBlockedDomains = listOf("my-block.example.com"),
            customAllowedDomains = listOf("doubleclick.net"),
            geositeAdsEnabled = false
        )

        assertEquals(AdBlockDomainVerdict.INVALID, AdBlockDomainInspector.inspect(ctx, "not a domain", settings).verdict)

        val allowed = AdBlockDomainInspector.inspect(ctx, "sub.doubleclick.net", settings)
        assertEquals(AdBlockDomainVerdict.ALLOWED_BY_USER, allowed.verdict)
        assertTrue("User Allowlist" in allowed.matchedSources)

        val customBlocked = AdBlockDomainInspector.inspect(ctx, "https://my-block.example.com/ad.js", settings)
        assertEquals(AdBlockDomainVerdict.BLOCKED_CUSTOM, customBlocked.verdict)
        assertTrue("Custom Blocklist" in customBlocked.matchedSources)

        val globalBlocked = AdBlockDomainInspector.inspect(ctx, "mixpanel.com", settings)
        assertEquals(AdBlockDomainVerdict.BLOCKED_FILTER, globalBlocked.verdict)
        assertTrue("Global Ad-Free" in globalBlocked.matchedSources)

        val cnBlocked = AdBlockDomainInspector.inspect(ctx, "mobads.baidu.com", settings)
        assertEquals(AdBlockDomainVerdict.BLOCKED_FILTER, cnBlocked.verdict)
        assertTrue("CN Apps Ad-Free" in cnBlocked.matchedSources)

        val remoteBlocked = AdBlockDomainInspector.inspect(ctx, "a.remote-ad.example.org", settings)
        assertEquals(AdBlockDomainVerdict.BLOCKED_FILTER, remoteBlocked.verdict)
        assertTrue(remoteBlocked.matchedSources.any { it.startsWith("Custom list") })

        val crossListUnblocked = AdBlockDomainInspector.inspect(ctx, "shared-unblock.example.net", settings)
        assertEquals(AdBlockDomainVerdict.NOT_BLOCKED, crossListUnblocked.verdict)
        assertTrue(crossListUnblocked.matchedSources.any { it.contains("@@") })

        val clean = AdBlockDomainInspector.inspect(ctx, "clean-site.example.org", settings)
        assertEquals(AdBlockDomainVerdict.NOT_BLOCKED, clean.verdict)
        assertEquals(listOf(AdBlockDomainInspector.AD_DNS_NOTE), clean.matchedSources)
        val plainDns = AdBlockDomainInspector.inspect(ctx, "clean-site.example.org", settings.copy(useAdBlockDns = false))
        assertTrue(plainDns.matchedSources.isEmpty())
    }

    @Test
    fun idleAutoApplyReloadGateRequiresAllSafetyConditions() {
        assertTrue(
            AdBlockRefreshWorker.shouldAutoApplyReload(
                autoApplyEnabled = true,
                isConnected = true,
                isAdBlockOn = true,
                isScreenInteractive = false,
                isProbeActive = false
            )
        )
        assertFalse(AdBlockRefreshWorker.shouldAutoApplyReload(false, true, true, false, false))
        assertFalse(AdBlockRefreshWorker.shouldAutoApplyReload(true, false, true, false, false))
        assertFalse(AdBlockRefreshWorker.shouldAutoApplyReload(true, true, false, false, false))
        assertFalse(AdBlockRefreshWorker.shouldAutoApplyReload(true, true, true, true, false))
        assertFalse(AdBlockRefreshWorker.shouldAutoApplyReload(true, true, true, false, true))
    }

    @Test
    fun configBackupRoundTripsNewFieldsAndDefaultsLegacyBooleansSafely() {
        val prefs = AppContainer.get(ctx).securityPreferences
        val original = VpnSettings(
            bypassGeoIpCountries = listOf("HK", "JP"),
            customAllowedDomains = listOf("appsflyer.com", "branch.io"),
            customPerAppPresets = listOf(
                CustomPerAppPreset(
                    id = "custom-ai",
                    name = "My AI",
                    mode = PerAppProxyMode.ONLY_SELECTED,
                    packages = listOf("com.anthropic.aibo")
                )
            ),
            adBlockOnlyAllApps = false,
            geositeAdsEnabled = false,
            strictAdBlockDnsGuard = true,
            adBlockAutoApplyRefresh = true
        )
        val (section, secret) = SectionMappers.vpnToSection(original)
        val restored = SectionMappers.sectionToVpn(
            data = section,
            secret = secret,
            existing = VpnSettings(),
            sanitize = prefs::sanitizeDecodedVpnSettings
        ).settings

        assertEquals(listOf("HK", "JP"), restored.bypassGeoIpCountries)
        assertEquals(listOf("appsflyer.com", "branch.io"), restored.customAllowedDomains)
        assertEquals(1, restored.customPerAppPresets.size)
        assertEquals("My AI", restored.customPerAppPresets.single().name)
        assertEquals(false, restored.adBlockOnlyAllApps)
        assertEquals(false, restored.effectiveAdBlockOnlyAllApps)
        assertEquals(false, restored.geositeAdsEnabled)
        assertEquals(false, restored.effectiveGeositeAdsEnabled)
        assertTrue(restored.strictAdBlockDnsGuard)
        assertTrue(restored.adBlockAutoApplyRefresh)

        // Default constructor uses true for round-trip parity; omitted legacy keys decode as true,
        // and explicit JSON null values decode as null and sanitize back to true.
        assertEquals(true, VpnSettings().adBlockOnlyAllApps)
        assertEquals(true, VpnSettings().geositeAdsEnabled)
        val omittedKeys = Gson().fromJson("""{"adBlockEnabled":true}""", VpnSettings::class.java)
        val sanitizedOmitted = prefs.sanitizeDecodedVpnSettings(omittedKeys)
        assertTrue(sanitizedOmitted.effectiveAdBlockOnlyAllApps)
        assertTrue(sanitizedOmitted.effectiveGeositeAdsEnabled)
        assertFalse(sanitizedOmitted.strictAdBlockDnsGuard)
        assertFalse(sanitizedOmitted.adBlockAutoApplyRefresh)

        val explicitNulls = Gson().fromJson(
            """{"adBlockEnabled":true,"adBlockOnlyAllApps":null,"geositeAdsEnabled":null}""",
            VpnSettings::class.java
        )
        assertEquals(null, explicitNulls.adBlockOnlyAllApps)
        assertEquals(null, explicitNulls.geositeAdsEnabled)
        val sanitizedNulls = prefs.sanitizeDecodedVpnSettings(explicitNulls)
        assertEquals(true, sanitizedNulls.adBlockOnlyAllApps)
        assertEquals(true, sanitizedNulls.geositeAdsEnabled)
    }
}
