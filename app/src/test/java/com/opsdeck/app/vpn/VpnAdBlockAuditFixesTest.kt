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

        // Seed an old custom list cache, then update with only urlA + urlB so urlOld gets pruned.
        AdBlockListManager.updateEnabledLists(ctx, emptyList(), listOf(urlOld))
        val cacheDir = File(ctx.filesDir, "adblock_cache")
        val oldFile = File(cacheDir, "${AdBlockListManager.customListId(urlOld)}.domains")
        assertTrue("Old custom list cache should exist before pruning", oldFile.exists())

        AdBlockListManager.updateEnabledLists(ctx, emptyList(), listOf(urlA, urlB))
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
        val reqBody = sheet.substring(reqStart, sheet.indexOf("LaunchedEffect(activeSubTab)", reqStart))
        val prepareIdx = reqBody.indexOf("VpnService.prepare(context)")
        val persistTrueIdx = reqBody.indexOf("adBlockOnlyMode = true")
        assertTrue("VpnService.prepare must run before persisting adBlockOnlyMode = true", prepareIdx in 0 until persistTrueIdx)
    }
}
