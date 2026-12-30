package com.opsdeck.app

import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.buildAdBlockOnlyConfigJson
import com.google.gson.JsonParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cycle 3/10 (1.0.0-pre.56) regression tests for AdBlock rule parsing, captive-portal HTML rejection,
 * allowlist subdomain subtraction, punycode/trailing-dot normalization, and DNS sinkhole priority.
 */
class Pre56AdBlockHardeningTest {

    @Test
    fun parseFilterListDomains_handlesAllowlistSubdomainsPunycodeAndTrailingDots() {
        val raw = """
            ! Comment
            # Hosts comment
            ||ads.example.com^
            ||sub.trusted.example.org^
            ||trusted.example.org^
            @@||trusted.example.org^
            0.0.0.0 tracker.xn--p1ai.
            127.0.0.1 localhost broadcasthost banner.example.net.
            ||bad*.example.com^
        """.trimIndent()

        val domains = AdBlockListManager.parseFilterListDomains(raw)
        assertTrue("Expected ads.example.com blocked", "ads.example.com" in domains)
        assertTrue("Expected punycode TLD tracker.xn--p1ai normalized & blocked", "tracker.xn--p1ai" in domains)
        assertTrue("Expected trailing-dot banner.example.net normalized & blocked", "banner.example.net" in domains)
        assertFalse("Expected exact allowlisted domain removed", "trusted.example.org" in domains)
        assertFalse("Expected subdomain of @@||trusted.example.org^ removed", "sub.trusted.example.org" in domains)
        assertFalse("Expected localhost ignored", "localhost" in domains)
        assertFalse("Expected wildcard label rejected", domains.any { it.contains("*") })
    }

    @Test
    fun looksLikeHtmlErrorPage_detectsCaptivePortalAndHtmlErrorResponses() {
        assertTrue(AdBlockListManager.looksLikeHtmlErrorPage("<!DOCTYPE html><html><body>Captive Portal Login</body></html>"))
        assertTrue(AdBlockListManager.looksLikeHtmlErrorPage("   <html><head><title>502 Bad Gateway</title></head></html>"))
        assertTrue(AdBlockListManager.looksLikeHtmlErrorPage("<?xml version=\"1.0\"?><Error><Code>AccessDenied</Code></Error>"))
        assertFalse(AdBlockListManager.looksLikeHtmlErrorPage("[Adblock Plus 2.0]\n! Title: EasyList\n||ads.example.com^"))
        assertFalse(AdBlockListManager.looksLikeHtmlErrorPage("0.0.0.0 ads.example.com\n"))
    }

    @Test
    fun xrayConfigBuilder_prioritizesCustomAndDefaultDomainsInDnsSinkholeOverBulkLists() {
        val bulkFilter = (1..600).map { "bulk-ad-$it.example.com" }
        val custom = listOf("my-custom-ad.example.org")
        val json = XrayConfigBuilder.buildAdBlockOnlyConfigJson(
            useAdBlockDns = true,
            customBlockedDomains = custom,
            filterListDomains = bulkFilter,
            includeDefaultDomains = true
        )
        val hosts = JsonParser.parseString(json)
            .asJsonObject.getAsJsonObject("dns")
            .getAsJsonObject("hosts")
        assertTrue(
            "Custom blocked domain must always receive <1ms DNS 0.0.0.0 sinkholing even with >500 bulk domains",
            hosts.has("domain:my-custom-ad.example.org")
        )
        assertTrue(
            "Default curated ad domain must receive DNS sinkholing ahead of bulk overflow",
            hosts.has("domain:doubleclick.net")
        )
    }
}
