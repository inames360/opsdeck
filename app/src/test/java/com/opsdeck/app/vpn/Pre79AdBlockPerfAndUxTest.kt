package com.opsdeck.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Pre79AdBlockPerfAndUxTest {

    @Test
    fun singlePassParsingTracksRawEligibleAndStrideSamplesLargeLists() {
        val raw = """
            ! Comment
            ||ads1.example.net^
            ||ads2.example.net^
            0.0.0.0 ads3.example.net ads4.example.net
            @@||ads2.example.net^
        """.trimIndent()

        val excludeAll = GeositeAdsSet(
            rootDomains = setOf("ads1.example.net", "ads2.example.net", "ads3.example.net", "ads4.example.net"),
            fullDomains = emptySet()
        )
        val filtered = AdBlockListManager.parseFilterListWithStats(raw, maxDomains = 50, excludeMatchedBy = excludeAll)
        assertTrue(filtered.domains.isEmpty())
        assertEquals(0, filtered.totalEligibleCount)
        assertEquals(4, filtered.rawEligibleCount)

        val large = (1..100).joinToString("\n") { "||host$it.example.net^" }
        val sampled = AdBlockListManager.parseFilterListWithStats(large, maxDomains = 25)
        assertEquals(25, sampled.domains.size)
        assertEquals(100, sampled.totalEligibleCount)
        assertEquals(100, sampled.rawEligibleCount)
        assertEquals("host1.example.net", sampled.domains.first())
    }

    @Test
    fun customDomainNormalizationValidatesAndStripsUrlsCleanly() {
        assertEquals("ads.example.com", AdBlockListManager.normalizeCustomDomain("  HTTPS://Ads.Example.COM:8443/banner.js?v=1  "))
        assertEquals("tracker.example.net", AdBlockListManager.normalizeCustomDomain("domain:tracker.example.net."))

        assertNull(AdBlockListManager.normalizeCustomDomain("*.example.com"))
        assertNull(AdBlockListManager.normalizeCustomDomain("bad\ndomain.com"))
        assertNull(AdBlockListManager.normalizeCustomDomain("198.51.100.1"))
        assertNull(AdBlockListManager.normalizeCustomDomain("localhost"))
        assertNull(AdBlockListManager.normalizeCustomDomain("notadomain"))
        assertNull(AdBlockListManager.normalizeCustomDomain("   "))
    }

    @Test
    fun builtinCoverageAndRemoteListUrlValidationWork() {
        assertTrue(AdBlockListManager.isCustomDomainCoveredByBuiltin("doubleclick.net"))
        assertTrue(AdBlockListManager.isCustomDomainCoveredByBuiltin("sub.doubleclick.net"))
        assertFalse(AdBlockListManager.isCustomDomainCoveredByBuiltin("custom-ad.example.net"))

        assertTrue(AdBlockListManager.isValidRemoteListUrl("https://example.net/list.txt"))
        assertTrue(AdBlockListManager.isValidRemoteListUrl("HTTP://example.net/list.txt"))
        assertFalse(AdBlockListManager.isValidRemoteListUrl("https://example.net/bad list.txt"))
        assertFalse(AdBlockListManager.isValidRemoteListUrl("ftp://example.net/list.txt"))
    }
}
