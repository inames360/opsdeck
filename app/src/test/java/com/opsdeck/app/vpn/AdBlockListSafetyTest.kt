package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Remote-list safety guards, the push-service exemption, China allowlist lookup and `@@` verdicts. */
@RunWith(RobolectricTestRunner::class)
class AdBlockListSafetyTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val url = "https://lists.example.net/safety.txt"
    private val cacheFile get() = AdBlockListManager.cacheFileForListId(ctx, AdBlockListManager.customListId(url))

    @After
    fun tearDown() {
        AdBlockListManager.downloadOverride = null
        AdBlockListManager.invalidateDomainCache()
        File(ctx.filesDir, "geosite.dat").delete()
    }

    private fun download(body: String) = runBlocking {
        AdBlockListManager.downloadOverride = { body }
        AdBlockListManager.updateEnabledLists(ctx, emptyList(), listOf(url), excludeGeositeAds = false).results.single()
    }

    private fun load() = AdBlockListManager.loadCachedDomainsWithStatus(ctx, emptyList(), listOf(url)).domains

    private fun rules(count: Int) = (1..count).joinToString("\n") { "||ad-$it.example.org^" }

    @Test
    fun remoteListsCannotBlockShortLinksOrCountrySuffixes() {
        assertEquals(
            listOf("ads.t.co", "ads.example.com.cn", "at.co"),
            AdBlockListManager.parseFilterListDomains("127.0.0.1 t.co\n||ads.t.co^\n||com.cn^\n||co.uk^\n||ads.example.com.cn^\n||at.co^")
        )
        // Caches written before this guard existed
        cacheFile.parentFile?.mkdirs()
        cacheFile.writeText("# format_v=2\n# geosite_deduped=0\nt.co\ncom.cn\nads.example.org\n")
        assertEquals(listOf("ads.example.org"), load())
        val settings = VpnSettings(enabledAdBlockListIds = emptyList(), customAdBlockListUrls = listOf(url), geositeAdsEnabled = false)
        assertEquals(AdBlockDomainVerdict.NOT_BLOCKED, AdBlockDomainInspector.inspect(ctx, "t.co", settings).verdict)
    }

    @Test
    fun suddenlyShrunkenListKeepsPreviousCacheUntilItIsOld() {
        assertTrue(download(rules(1_200)).success)
        val broken = download(rules(5))
        assertFalse(broken.success)
        assertTrue(broken.error.contains("shrank"))
        assertEquals(1_200, load().size)

        assertTrue("A normal reduction is accepted", download(rules(600)).success)
        assertTrue(download(rules(1_200)).success)
        cacheFile.setLastModified(System.currentTimeMillis() - 15L * 24 * 3600_000L)
        assertTrue("An old cache must not veto forever", download(rules(5)).success)
        assertEquals(5, load().size)
    }

    @Test
    fun inspectorReportsBlockedParentAboveListException() {
        download("||tracker.example.org^\n@@||ok.tracker.example.org^\n||gone.example.net^\n@@||gone.example.net^")
        val settings = VpnSettings(enabledAdBlockListIds = emptyList(), customAdBlockListUrls = listOf(url), geositeAdsEnabled = false)
        assertTrue("tracker.example.org" in load())
        assertEquals(AdBlockDomainVerdict.BLOCKED_FILTER, AdBlockDomainInspector.inspect(ctx, "ok.tracker.example.org", settings).verdict)
        assertEquals(AdBlockDomainVerdict.NOT_BLOCKED, AdBlockDomainInspector.inspect(ctx, "gone.example.net", settings).verdict)
    }

    @Test
    fun keepPushServicesIsOptInAndExemptsPushHosts() {
        val off = VpnSettings(customBlockedDomains = listOf("jpush.cn"), geositeAdsEnabled = false)
        assertFalse(off.keepPushServices)
        assertEquals(AdBlockListSafety.KEPT_DOMAINS, off.effectiveAllowedDomains)
        assertEquals(AdBlockDomainVerdict.BLOCKED_CUSTOM, AdBlockDomainInspector.inspect(ctx, "s.jpush.cn", off).verdict)

        assertEquals("a site the user blocks stays blocked", AdBlockDomainVerdict.BLOCKED_CUSTOM, AdBlockDomainInspector.inspect(ctx, "s.jpush.cn", off.copy(keepPushServices = true)).verdict)

        val on = off.copy(keepPushServices = true, customAllowedDomains = listOf("branch.io"), customBlockedDomains = emptyList())
        assertTrue(on.effectiveAllowedDomains.containsAll(listOf("branch.io", "jpush.cn", "getui.cn")))
        assertEquals(listOf("branch.io"), on.customAllowedDomains)
        assertEquals(AdBlockDomainVerdict.ALLOWED_BY_USER, AdBlockDomainInspector.inspect(ctx, "s.jpush.cn", on).verdict)
    }

    @Test
    fun findCnDomainsMatchesChinaButLeavesGoogleOnProxy() {
        fun field(n: Int, b: ByteArray) = ByteArrayOutputStream().apply {
            write((n shl 3) or 2)
            var v = b.size
            while (v > 127) { write((v and 127) or 128); v = v ushr 7 }
            write(v)
            write(b)
        }.toByteArray()
        fun site(code: String, vararg domains: String) = field(
            1,
            field(1, code.toByteArray()) + domains.map { field(2, byteArrayOf(8, 2) + field(2, it.toByteArray())) }.reduce { a, b -> a + b }
        )
        File(ctx.filesDir, "geosite.dat").writeBytes(site("CN", "cn", "example.net") + site("GOOGLE", "google.cn"))
        assertEquals(
            setOf("log.example.cn", "a.example.net"),
            GeositeAdsReader.findDomainsOf(TrafficKind.CHINA, ctx, setOf("log.example.cn", "a.example.net", "www.google.cn", "branch.io"))
        )
        assertTrue(GeositeAdsReader.findDomainsOf(TrafficKind.CHINA, ctx, emptySet()).isEmpty())
    }
}
