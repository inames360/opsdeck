package com.opsdeck.app

import com.opsdeck.app.vpn.AiCatalog
import com.opsdeck.app.vpn.HongKongCatalog
import com.opsdeck.app.vpn.PerAppPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteCatalogTest {
    private val chinese = PerAppPresets.BYPASS_CN_LOCAL.exactPackages

    @Test
    fun `an app belongs to one kind only`() {
        val hongKong = HongKongCatalog.APPS
        assertEquals(emptySet<String>(), AiCatalog.APPS.toSet() intersect hongKong.toSet())
        assertEquals(emptySet<String>(), AiCatalog.APPS.toSet() intersect chinese.toSet())
        assertEquals(emptySet<String>(), hongKong.toSet() intersect chinese.toSet())
        assertEquals(emptyList<String>(), (AiCatalog.APPS + chinese).filter { app -> HongKongCatalog.APP_PREFIXES.any { app.startsWith(it) } })
        assertEquals(emptyList<String>(), (hongKong + chinese).filter { PerAppPresets.matches(PerAppPresets.AI_APPS, it) })
    }

    @Test
    fun `every entry is well formed and listed once`() {
        val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        val site = Regex("([a-z0-9-]+\\.)+[a-z]{2,}")
        listOf(AiCatalog.APPS, HongKongCatalog.APPS).forEach { apps ->
            assertEquals(emptyList<String>(), apps.filterNot { it.matches(packageName) })
            assertEquals(apps.distinct(), apps)
        }
        listOf(AiCatalog.SITES, HongKongCatalog.SITES).forEach { sites ->
            assertEquals(emptyList<String>(), sites.filterNot { it.matches(site) })
            assertEquals(sites.distinct(), sites)
        }
        assertTrue(HongKongCatalog.SITES.none { it.endsWith(".hk") })
        assertEquals(emptySet<String>(), AiCatalog.SITES.toSet() intersect HongKongCatalog.SITES.toSet())
    }

    @Test
    fun `Hong Kong apps with names of other places are known`() {
        val apps = listOf(
            "com.hkjc.bet", "com.icbc.icbcasia", "com.citic.inmotion", "com.MobileTreeApp", "com.huasheng.stock.gg",
            "global.longbridge.app.android", "com.smartone.valuegb", "com.syfe", "com.eatigo", "com.ichiran.android", "ctrip.english", "hk.org.ha.hago", "hk.gov.ogcio.iamsmart"
        )
        assertEquals(emptyList<String>(), apps.filterNot { PerAppPresets.matches(PerAppPresets.HONG_KONG_APPS, it) })
    }

    @Test
    fun `the two ICBC apps go their own ways and Luckin Coffee is in no list`() {
        assertTrue("com.icbc" in chinese && "com.icbc" !in HongKongCatalog.APPS)
        assertTrue("com.icbc.icbcasia" in HongKongCatalog.APPS && "com.icbc.icbcasia" !in chinese)
        // It is used in Hong Kong and in the mainland, so the address decides
        assertTrue("com.lucky.luckyclient" !in HongKongCatalog.APPS + chinese)
    }

    @Test
    fun `rc11 regional splits and verified additions are in the right list`() {
        assertTrue("com.sf.activity" in chinese && "com.sf.hmto" in HongKongCatalog.APPS)
        assertTrue("com.starbucks.cn" in chinese && "com.starbucks.hk" in HongKongCatalog.APPS)
        assertTrue("com.mcdonalds.gma.cn" in chinese && "com.mcdonalds.mobileapp" in HongKongCatalog.APPS)
        assertTrue("hk.alipay.wallet" in HongKongCatalog.APPS)
        assertTrue("com.hsbc.payme" in HongKongCatalog.APPS)
        assertTrue("com.lalamove.hkg" in HongKongCatalog.APPS && "lalamove.com" in HongKongCatalog.SITES)
        assertTrue("cmb.pb" in chinese && "cn.gov.pbc.dcep" in chinese)
    }

    @Test
    fun `packages of other publishers with a similar name are not listed`() {
        val wrong = listOf(
            "com.harborcity.app", "com.digitalmare.oceanpark", "pure.fitness",
            "com.synthesia.synthesia", "com.luma.ai.dream.machine", "captions.ai.videoeditor"
        )
        assertEquals(emptyList<String>(), wrong.filter { it in HongKongCatalog.APPS || PerAppPresets.matches(PerAppPresets.AI_APPS, it) })
    }
}
