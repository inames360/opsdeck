package com.opsdeck.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockListManagerTest {

    @Test
    fun `default enabled lists include Global Ad-Free, CN Ad-Free, and EasyList with AWAvenue optional`() {
        assertEquals(
            listOf(
                AdBlockListManager.LIST_GLOBAL_AD_FREE,
                AdBlockListManager.LIST_CN_AD_FREE,
                AdBlockListManager.LIST_EASYLIST
            ),
            AdBlockListManager.DEFAULT_ENABLED_LIST_IDS
        )
        val global = AdBlockListManager.BUILTIN_LISTS.find { it.id == AdBlockListManager.LIST_GLOBAL_AD_FREE }
        val cn = AdBlockListManager.BUILTIN_LISTS.find { it.id == AdBlockListManager.LIST_CN_AD_FREE }
        val easylist = AdBlockListManager.BUILTIN_LISTS.find { it.id == AdBlockListManager.LIST_EASYLIST }
        val awavenue = AdBlockListManager.BUILTIN_LISTS.find { it.id == AdBlockListManager.LIST_AWAVENUE_ADS }
        val china = AdBlockListManager.BUILTIN_LISTS.find { it.id == AdBlockListManager.LIST_EASYLIST_CHINA }

        assertTrue(global != null && global.defaultEnabled && global.bundledDomains.size >= 50)
        assertTrue(cn != null && cn.defaultEnabled && cn.bundledDomains.size >= 90)
        assertTrue(easylist != null && easylist.url == "https://easylist.to/easylist/easylist.txt" && easylist.defaultEnabled)
        assertTrue(awavenue != null && awavenue.url.contains("AWAvenue-Ads-Rule") && !awavenue.defaultEnabled)
        assertTrue(china != null && china.url.contains("easylistchina") && !china.defaultEnabled)
        assertTrue(AdBlockListManager.BUILTIN_LISTS.size >= 9)
    }

    @Test
    fun `Global and CN ad-free lists are independent and never over-block shared content or login roots`() {
        val globalDomains = AdBlockListManager.BUILTIN_GLOBAL_AD_DOMAINS
        val cnDomains = AdBlockListManager.BUILTIN_CN_AD_DOMAINS

        // Global coverage
                assertTrue(globalDomains.contains("api.popin.cc"))
        assertTrue(globalDomains.contains("api.dable.io"))
        assertTrue(globalDomains.contains("cdn.innity.net"))
        assertTrue(globalDomains.contains("doubleclick.net"))

        // CN Apps coverage (ByteDance + Tencent + Baidu + Alibaba + Kuaishou + Sigmob)
        assertTrue(cnDomains.contains("ads5-normal-hl.zijieapi.com"))
        assertTrue(cnDomains.contains("p3-ad-sign.byteimg.com"))
        assertTrue(cnDomains.contains("mobads.baidu.com"))
        assertTrue(cnDomains.contains("pangolin-sdk-toutiao.com"))
        assertTrue(cnDomains.contains("mi.gdt.qq.com"))
        assertTrue(cnDomains.contains("mobads.baidu.com"))
        assertTrue(cnDomains.contains("adashx.m.taobao.com"))
        assertTrue(cnDomains.contains("open.e.kuaishou.com"))
        assertTrue(cnDomains.contains("adservice.sigmob.cn"))

        // Must never block shared video, cover image, MTOP, or login/risk roots
        val protectedRoots = listOf(
            "byteimg.com",
            "is.snssdk.com",
            "acs.m.taobao.com"
        )
        for (safe in protectedRoots) {
            assertFalse("CN list must not block $safe", cnDomains.contains(safe))
            assertFalse("Global list must not block $safe", globalDomains.contains(safe))
        }
    }

    @Test
    fun `parses EasyList ABP rules, Hosts rules, and wildcard domains while skipping exceptions and cosmetic filters`() {
        val sample = """
            [Adblock Plus 2.0]
            ! Title: EasyList + EasyList China sample
            ||doubleclick.net^
            ||ads.example.cn^${'$'}third-party
            @@||allowed.example.com^
            ||safe.example.com/banner.js
            example.com##.ad-banner
            0.0.0.0 tracker.sample.org # inline comment
            127.0.0.1 localhost
            *.telemetry.mobile.io
            metrics.vendor.net
        """.trimIndent()

        val parsed = AdBlockListManager.parseFilterListDomains(sample)
        assertTrue(parsed.contains("doubleclick.net"))
        assertTrue(parsed.contains("ads.example.cn"))
        assertTrue(parsed.contains("tracker.sample.org"))
        assertTrue(parsed.contains("telemetry.mobile.io"))
        assertTrue(parsed.contains("metrics.vendor.net"))

        assertFalse("Allowlist exception must be skipped", parsed.contains("allowed.example.com"))
        assertFalse("Path-specific ABP rule must not block entire domain", parsed.contains("safe.example.com"))
        assertFalse("Cosmetic filter must not block entire domain", parsed.contains("example.com"))
        assertFalse("localhost must be ignored", parsed.contains("localhost"))
    }
}
