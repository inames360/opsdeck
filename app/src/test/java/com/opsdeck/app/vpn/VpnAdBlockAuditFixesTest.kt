package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for VPN + AdBlock audit fixes:
 * - Remote-only freshness evaluation (bundled lists never mask failed remote downloads)
 * - Cross-list `@@` exception merging and user allowlist filtering
 * - Global domain cap detection
 * - Orphan custom list cache pruning
 * - Atomic AdBlockRefreshWorker settings write & consent-first Block Ad Only persistence
 */
@RunWith(RobolectricTestRunner::class)
class VpnAdBlockAuditFixesTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        AdBlockListManager.downloadOverride = null
        AdBlockListManager.invalidateDomainCache()
    }

    @Test
    fun manualUpdateOutcomeDoesNotMarkFreshWhenAllRemoteListsFail() {
        val statuses = listOf(
            AdBlockListStatus(AdBlockListManager.LIST_GLOBAL_AD_FREE, "Global Ad-Free", 64, success = true),
            AdBlockListStatus(AdBlockListManager.LIST_CN_AD_FREE, "CN Ad-Free", 104, success = true),
            AdBlockListStatus(AdBlockListManager.LIST_EASYLIST, "EasyList", 0, success = false, error = "Offline")
        )
        val outcome = AdBlockListManager.evaluateManualUpdateOutcome(statuses)
        assertTrue(outcome.hasRemoteLists)
        assertEquals(0, outcome.okCount)
        assertEquals(1, outcome.totalCount)
        assertFalse("Bundled list success must not mark failed remote download fresh", outcome.shouldMarkFresh)

        val partialOk = statuses.dropLast(1) + AdBlockListStatus(AdBlockListManager.LIST_EASYLIST, "EasyList", 1200, success = true)
        val okOutcome = AdBlockListManager.evaluateManualUpdateOutcome(partialOk)
        assertEquals(1, okOutcome.okCount)
        assertEquals(1, okOutcome.totalCount)
        assertTrue(okOutcome.shouldMarkFresh)
    }

    @Test
    fun crossListExceptionsUserAllowlistCapDetectionAndCachePruningWorkEndToEnd() = runBlocking {
        val urlA = "https://lists.example.net/audit-a.txt"
        val urlB = "https://lists.example.net/audit-b.txt"
        val urlOld = "https://lists.example.net/audit-removed.txt"
        AdBlockListManager.downloadOverride = { url ->
            when (url) {
                urlA -> """
                    ||ad1.example.com^
                    ||ad2.example.com^
                    ||shared-ok.example.org^
                    ||user-ok.example.net^
                """.trimIndent()
                urlB -> """
                    ||ad3.example.com^
                    ||ad4.example.com^
                    @@||shared-ok.example.org^
                """.trimIndent()
                urlOld -> "||legacy.example.com^\n"
                else -> error("unexpected $url")
            }
        }

        // Seed an old custom list cache, then update urlA + urlB and prune urlOld.
        AdBlockListManager.updateEnabledLists(ctx, emptyList(), listOf(urlOld))
        val cacheDir = File(ctx.filesDir, "adblock_cache")
        val oldFile = File(cacheDir, "${AdBlockListManager.customListId(urlOld)}.domains")
        assertTrue("Old custom list cache should exist before pruning", oldFile.exists())

        AdBlockListManager.updateEnabledLists(ctx, emptyList(), listOf(urlA, urlB))
        assertTrue("An update must not delete a list it does not know: it may have been added meanwhile", oldFile.exists())
        AdBlockListManager.pruneUnusedCustomCaches(ctx, listOf(urlA, urlB))
        assertFalse("Removed custom list cache must be pruned", oldFile.exists())

        val full = AdBlockListManager.loadCachedDomainsWithStatus(
            context = ctx,
            enabledListIds = emptyList(),
            customUrls = listOf(urlA, urlB),
            maxTotalDomains = 100,
            customAllowedDomains = listOf("user-ok.example.net")
        )
        assertFalse("Uncapped load should report capReached=false", full.capReached)
        assertTrue("ad1.example.com" in full.domains)
        assertTrue("ad4.example.com" in full.domains)
        assertFalse("@@||shared-ok.example.org^ in list B must unblock list A", "shared-ok.example.org" in full.domains)
        assertFalse("User allowlist must unblock user-ok.example.net", "user-ok.example.net" in full.domains)

        val capped = AdBlockListManager.loadCachedDomainsWithStatus(
            context = ctx,
            enabledListIds = emptyList(),
            customUrls = listOf(urlA, urlB),
            maxTotalDomains = 3,
            customAllowedDomains = emptyList()
        )
        assertTrue("Capped load must report capReached=true", capped.capReached)
        assertTrue(capped.domains.size <= 3)
    }

    @Test
    fun sourceGuardsVerifyAtomicWorkerWriteAndConsentFirstBlockAdOnly() {
        val root = File(System.getProperty("opsdeck.projectDir") ?: return)
        val worker = File(root, "app/src/main/java/com/opsdeck/app/work/AdBlockRefreshWorker.kt").readText()
        assertTrue("Worker must use atomic updateVpnSettings", worker.contains("prefs.updateVpnSettings"))
        assertFalse("Worker must not use non-atomic saveVpnSettings", worker.contains("prefs.saveVpnSettings"))

        val sheet = File(root, "app/src/main/java/com/opsdeck/app/ui/components/VpnTunnelSheet.kt").readText()
        val reqStart = sheet.indexOf("fun requestBlockAdOnly(")
        val reqBody = sheet.substring(reqStart, sheet.indexOf("fun applyPendingChanges(", reqStart))
        val prepareIdx = reqBody.indexOf("VpnService.prepare(context)")
        val persistTrueIdx = reqBody.indexOf("adBlockOnlyMode = true")
        assertTrue("VpnService.prepare must run before persisting adBlockOnlyMode = true", prepareIdx in 0 until persistTrueIdx)
    }

    @Test
    fun remoteListLoadPriorityPrefersAWAvenueAheadOfEasyListUnderTightCap() = runBlocking {
        val easyListUrl = AdBlockListManager.BUILTIN_LISTS.first { it.id == AdBlockListManager.LIST_EASYLIST }.url
        val awavenueUrl = AdBlockListManager.BUILTIN_LISTS.first { it.id == AdBlockListManager.LIST_AWAVENUE_ADS }.url
        AdBlockListManager.downloadOverride = { url ->
            when (url) {
                easyListUrl -> "||easy-1.example.com^\n||easy-2.example.com^\n"
                awavenueUrl -> "||aw-1.example.cn^\n||aw-2.example.cn^\n"
                else -> error("unexpected $url")
            }
        }
        AdBlockListManager.updateEnabledLists(
            context = ctx,
            enabledListIds = listOf(AdBlockListManager.LIST_EASYLIST, AdBlockListManager.LIST_AWAVENUE_ADS),
            excludeGeositeAds = false
        )

        val loaded = AdBlockListManager.loadCachedDomainsWithStatus(
            context = ctx,
            enabledListIds = listOf(AdBlockListManager.LIST_EASYLIST, AdBlockListManager.LIST_AWAVENUE_ADS),
            maxTotalDomains = 2
        )
        assertTrue("Cap should be reported when EasyList is truncated", loaded.capReached)
        assertEquals(listOf("aw-1.example.cn", "aw-2.example.cn"), loaded.domains)
    }

    @Test
    fun excludeGeositeFalsePreservesCacheAndFlagsDedupedCachesWhenGeositeIsDisabled() = runBlocking {
        val url = "https://lists.example.net/geosite-flag.txt"
        val id = AdBlockListManager.customListId(url)
        AdBlockListManager.downloadOverride = { "||keep-me.example.org^\n" }

        AdBlockListManager.updateEnabledLists(ctx, emptyList(), listOf(url), excludeGeositeAds = false)
        val cacheText = AdBlockListManager.cacheFileForListId(ctx, id).readText()
        assertTrue("Cache must record # geosite_deduped=0", cacheText.contains("# geosite_deduped=0"))
        assertFalse(AdBlockListManager.hasOutdatedCacheFormat(ctx, emptyList(), listOf(url), geositeAdsEnabled = false))

        // Simulate a cache written while geosite dedupe was enabled
        AdBlockListManager.updateEnabledLists(ctx, emptyList(), listOf(url), excludeGeositeAds = true)
        val dedupedText = AdBlockListManager.cacheFileForListId(ctx, id).readText()
        assertTrue("Cache must record # geosite_deduped=1", dedupedText.contains("# geosite_deduped=1"))
        assertTrue(
            "Geosite-deduped cache must be flagged outdated when geositeAdsEnabled=false",
            AdBlockListManager.hasOutdatedCacheFormat(ctx, emptyList(), listOf(url), geositeAdsEnabled = false)
        )
        assertFalse(AdBlockListManager.hasOutdatedCacheFormat(ctx, emptyList(), listOf(url), geositeAdsEnabled = true))
    }

    @Test
    fun remoteAllowlistDoesNotSuppressBundledCnListWhileUserAllowlistDoes() = runBlocking {
        val url = "https://lists.example.net/remote-allow.txt"
        AdBlockListManager.downloadOverride = {
            "||remote-only.example.net^\n@@||mobads.baidu.com^\n"
        }
        AdBlockListManager.updateEnabledLists(ctx, emptyList(), listOf(url), excludeGeositeAds = false)

        val withRemoteAllow = AdBlockListManager.loadCachedDomainsWithStatus(
            context = ctx,
            enabledListIds = listOf(AdBlockListManager.LIST_CN_AD_FREE),
            customUrls = listOf(url)
        )
        assertTrue("Remote @@ exception must not silence bundled CN Apps Ad-Free", "mobads.baidu.com" in withRemoteAllow.domains)
        assertTrue("remote-only.example.net" in withRemoteAllow.domains)

        val withUserAllow = AdBlockListManager.loadCachedDomainsWithStatus(
            context = ctx,
            enabledListIds = listOf(AdBlockListManager.LIST_CN_AD_FREE),
            customUrls = listOf(url),
            customAllowedDomains = listOf("mobads.baidu.com")
        )
        assertFalse("User allowlist must override bundled CN Apps Ad-Free", "mobads.baidu.com" in withUserAllow.domains)
    }

    @Test
    fun domainInspectorFlagsRotatedDouyinShardsAndRespectsUserAllowlist() {
        val settings = VpnSettings(
            enabledAdBlockListIds = listOf(AdBlockListManager.LIST_CN_AD_FREE),
            geositeAdsEnabled = false
        )
        val douyinPic = AdBlockDomainInspector.inspect(ctx, "p26-ad-sign.douyinpic.com", settings)
        assertEquals(AdBlockDomainVerdict.BLOCKED_FILTER, douyinPic.verdict)
        assertTrue("CN Apps Ad-Free" in douyinPic.matchedSources)

        val zijieShard = AdBlockDomainInspector.inspect(ctx, "ads9-normal-c-hl.zijieapi.com", settings)
        assertEquals(AdBlockDomainVerdict.BLOCKED_FILTER, zijieShard.verdict)
        assertTrue("CN Apps Ad-Free" in zijieShard.matchedSources)

        val allowlisted = settings.copy(customAllowedDomains = listOf("p26-ad-sign.douyinpic.com"))
        val allowedRes = AdBlockDomainInspector.inspect(ctx, "p26-ad-sign.douyinpic.com", allowlisted)
        assertEquals(AdBlockDomainVerdict.ALLOWED_BY_USER, allowedRes.verdict)
    }
}
