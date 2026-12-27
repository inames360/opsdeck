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
    fun `packages of other publishers with a similar name are not listed`() {
        val wrong = listOf(
            "com.harborcity.app", "com.digitalmare.oceanpark", "pure.fitness",
            "com.synthesia.synthesia", "com.luma.ai.dream.machine", "captions.ai.videoeditor"
        )
        assertEquals(emptyList<String>(), wrong.filter { it in HongKongCatalog.APPS || PerAppPresets.matches(PerAppPresets.AI_APPS, it) })
    }
}
