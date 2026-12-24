package com.opsdeck.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockListManagerTest {

    @Test
    fun `default enabled lists include Global Ad-Free, CN Ad-Free, AWAvenue, and EasyList with anti-AD optional`() {
        assertEquals(
            listOf(
                AdBlockListManager.LIST_GLOBAL_AD_FREE,
                AdBlockListManager.LIST_CN_AD_FREE,
                AdBlockListManager.LIST_AWAVENUE_ADS,
                AdBlockListManager.LIST_EASYLIST
            ),
            AdBlockListManager.DEFAULT_ENABLED_LIST_IDS
        )
        val global = AdBlockListManager.BUILTIN_LISTS.find { it.id == AdBlockListManager.LIST_GLOBAL_AD_FREE }
        val cn = AdBlockListManager.BUILTIN_LISTS.find { it.id == AdBlockListManager.LIST_CN_AD_FREE }
        val easylist = AdBlockListManager.BUILTIN_LISTS.find { it.id == AdBlockListManager.LIST_EASYLIST }
        val awavenue = AdBlockListManager.BUILTIN_LISTS.find { it.id == AdBlockListManager.LIST_AWAVENUE_ADS }
        val china = AdBlockListManager.BUILTIN_LISTS.find { it.id == AdBlockListManager.LIST_EASYLIST_CHINA }
        val antiAd = AdBlockListManager.BUILTIN_LISTS.find { it.id == AdBlockListManager.LIST_ANTI_AD }

        assertTrue(global != null && global.defaultEnabled && global.bundledDomains.size >= 50)
        assertTrue(cn != null && cn.defaultEnabled && cn.bundledDomains.size >= 200)
        assertTrue(easylist != null && easylist.url == "https://easylist.to/easylist/easylist.txt" && easylist.defaultEnabled)
        assertTrue(awavenue != null && awavenue.url.contains("AWAvenue-Ads-Rule") && awavenue.defaultEnabled)
        assertTrue(china != null && china.url.contains("easylistchina") && !china.defaultEnabled)
        assertTrue(antiAd != null && antiAd.url == "https://anti-ad.net/adguard.txt" && !antiAd.defaultEnabled)
        assertTrue(AdBlockListManager.BUILTIN_LISTS.size >= 10)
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

        // CN Apps coverage (Douyin/ByteDance + Xiaohongshu + Kuaishou + JD/Meituan/PDD + Tencent + Baidu + Alibaba + Xiaomi + Sigmob)
        assertTrue(cnDomains.contains("ads5-normal-hl.zijieapi.com"))
        assertTrue(cnDomains.contains("ads3-normal-c-hl.zijieapi.com"))
        assertTrue(cnDomains.contains("p3-ad-sign.byteimg.com"))
        assertTrue(cnDomains.contains("p3-ad-sign.douyinpic.com"))
        assertTrue(cnDomains.contains("log0-misc-hl.amemv.com"))
        assertTrue(cnDomains.contains("analytics.oceanengine.com"))
        assertTrue(cnDomains.contains("pangolin-sdk-toutiao.com"))
        assertTrue(cnDomains.contains("ads-img-al.xhscdn.com"))
        assertTrue(cnDomains.contains("adkwai.com"))
        assertTrue(cnDomains.contains("ali-ad.a.yximgs.com"))
        assertTrue(cnDomains.contains("addata.jd.com"))
        assertTrue(cnDomains.contains("impdsp.meituan.com"))
        assertTrue(cnDomains.contains("t-dsp.pinduoduo.com"))
        assertTrue(cnDomains.contains("api.ad.xiaomi.com"))
        assertTrue(cnDomains.contains("mobads.baidu.com"))
        assertTrue(cnDomains.contains("mi.gdt.qq.com"))
        assertTrue(cnDomains.contains("adashx.m.taobao.com"))
        assertTrue(cnDomains.contains("open.e.kuaishou.com"))
        assertTrue(cnDomains.contains("adservice.sigmob.cn"))
        assertTrue(cnDomains.contains("ad.jiguang.cn"))
        assertTrue(cnDomains.contains("stats.jpush.cn"))

        assertTrue(cnDomains.contains("pangolin.snssdk.com"))
        assertTrue(cnDomains.contains("ssp.qq.com"))
        assertTrue(cnDomains.contains("sax.sina.cn"))
        assertTrue(globalDomains.contains("popin.cc"))
        assertEquals("CN list must not contain duplicates", cnDomains.size, cnDomains.toSet().size)
        assertEquals("Global list must not contain duplicates", globalDomains.size, globalDomains.toSet().size)
        (cnDomains + globalDomains).forEach { assertEquals(it, XrayConfigBuilder.sanitizeAdBlockDomain(it)) }

        // Must never block shared video, cover image, MTOP, or login/risk/push/share roots
        val protectedRoots = listOf(
            "byteimg.com",
            "douyinpic.com",
            "amemv.com",
            "is.snssdk.com",
            "i.snssdk.com",
            "security-lq.snssdk.com",
            "sf3-ttcdn-tos.pstatp.com",
            "acs.m.taobao.com",
            "xhscdn.com",
            "yximgs.com",
            "p3-tt.byteimg.com",
            "open.snssdk.com",
            "baichuan-sdk.taobao.com",
            "jpush.cn",
            "jpush.io",
            "jiguang.cn",
            "getui.cn",
            "api.share.mob.com",
            "biz.weibo.com",
            "umeng.com",
            "tongji.baidu.com",
            "analytics.google.com"
        )
        for (safe in protectedRoots) {
            assertFalse("CN list must not block $safe", cnDomains.contains(safe))
            assertFalse("Global list must not block $safe", globalDomains.contains(safe))
        }
    }

    @Test
    fun `CN regex patterns match rotated ad shards and reject core content hosts`() {
        val shouldMatch = listOf(
            "ads9-normal-c-hl.zijieapi.com",
            "p26-ad-sign.douyinpic.com",
            "p11-ad-sign.byteimg.com",
            "log7-misc-alinc2.amemv.com",
            "v9-ad.video.yximgs.com",
            "ads-i8.xhscdn.com",
            "api-access.pangolin-sdk-toutiao9.com"
        )
        for (host in shouldMatch) {
            assertTrue("Expected CN regex to match $host", AdBlockBuiltinDomains.matchesCnRegex(host))
        }

        val shouldNotMatch = listOf(
            "api3-normal-c-hl.zijieapi.com",
            "p3-tt.byteimg.com",
            "p3-pc.douyinpic.com",
            "sns-img-bd.xhscdn.com",
            "tx2.a.yximgs.com",
            "www.toutiao.com"
        )
        for (host in shouldNotMatch) {
            assertFalse("Expected CN regex NOT to match $host", AdBlockBuiltinDomains.matchesCnRegex(host))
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
