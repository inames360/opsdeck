package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdBlockDataTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        context.filesDir.listFiles()?.filter { it.name.startsWith("geosite") }?.forEach { it.delete() }
        File(context.filesDir, "adblock_cache").deleteRecursively()
    }

    private fun OutputStream.varint(value: Int) {
        var rest = value
        while (rest >= 0x80) {
            write((rest and 0x7F) or 0x80)
            rest = rest ushr 7
        }
        write(rest)
    }

    private fun OutputStream.field(number: Int, bytes: ByteArray) {
        write((number shl 3) or 2)
        varint(bytes.size)
        write(bytes)
    }

    private fun writeGeosite(roots: List<String>, fulls: List<String>) {
        val site = ByteArrayOutputStream()
        site.field(1, "CATEGORY-ADS-ALL".toByteArray())
        (roots.map { 2 to it } + fulls.map { 3 to it }).forEach { (type, domain) ->
            val entry = ByteArrayOutputStream()
            entry.write(0x08)
            entry.write(type)
            entry.field(2, domain.toByteArray())
            site.field(2, entry.toByteArray())
        }
        File(context.filesDir, "geosite.dat").outputStream().use { it.field(1, site.toByteArray()) }
    }

    private fun trimmed(): GeositeAdsSet =
        File(context.filesDir, "geosite_ads_trimmed.dat").inputStream().buffered().use { GeositeAdsReader.parseCategoryAdsAll(it, "ADS") }

    @Test
    fun `an allowed site leaves the DNS list and everything else stays blocked`() {
        val many = (1..500).map { "ads$it.example.org" }
        writeGeosite(many + listOf("mail.example.net", "parent.example.com"), listOf("full.example.net"))
        val allowed = setOf("mail.example.net", "good.parent.example.com", "full.example.net")

        val runtime = GeositeAdsReader.prepareAdsRuntime(context, allowed)

        assertEquals(503, runtime.count)
        assertEquals("ext:geosite_ads_trimmed.dat:ads", runtime.sinkholeRule)
        assertEquals(many.toSet(), trimmed().rootDomains)
        assertTrue(trimmed().fullDomains.isEmpty())
        // The second start reuses the file
        assertEquals(runtime, GeositeAdsReader.prepareAdsRuntime(context, allowed))
        // Another allowlist rebuilds it
        GeositeAdsReader.prepareAdsRuntime(context, setOf("ads7.example.org"))
        assertEquals(502, trimmed().size)
    }

    @Test
    fun `without an overlap the original category is used`() {
        writeGeosite(listOf("ads.example.org"), emptyList())
        val plain = GeositeAdsReader.AdsRuntime(1, "geosite:category-ads-all")
        assertEquals(plain, GeositeAdsReader.prepareAdsRuntime(context, emptySet()))
        assertEquals(plain, GeositeAdsReader.prepareAdsRuntime(context, setOf("shop.example.net")))
        assertEquals(plain, GeositeAdsReader.prepareAdsRuntime(context, setOf("shop.example.net")))
    }

    @Test
    fun `a missing or broken geosite file blocks nothing instead of failing the start`() {
        assertEquals(GeositeAdsReader.AdsRuntime(0, null), GeositeAdsReader.prepareAdsRuntime(context, emptySet()))
        File(context.filesDir, "geosite.dat").writeText("not a geosite file")
        assertNull(GeositeAdsReader.prepareAdsRuntime(context, setOf("a.example.net")).sinkholeRule)
    }

    @Test
    fun `the tunnel start keeps DNS blocking when something is allowed`() {
        writeGeosite(listOf("ads.example.org", "allowed.example.net"), emptyList())
        val inputs = VpnServiceRuntimeSupport.resolveAdBlockRuntimeInputs(
            context, VpnSettings(adBlockEnabled = true, customAllowedDomains = listOf("allowed.example.net")), adBlockOn = true
        )
        assertEquals("ext:geosite_ads_trimmed.dat:ads", inputs.geositeSinkholeRule)
    }

    @Test
    fun `links in e-mails work unless the user blocks them`() {
        assertTrue("awstrack.me" in VpnSettings().effectiveAllowedDomains)
        val inspected = AdBlockDomainInspector.inspect(context, "abc.r.awstrack.me", VpnSettings())
        assertEquals(AdBlockDomainVerdict.NOT_BLOCKED, inspected.verdict)

        val blocked = VpnSettings(customBlockedDomains = listOf("r.awstrack.me"))
        assertFalse("awstrack.me" in blocked.effectiveAllowedDomains)
        assertTrue("pstmrk.it" in blocked.effectiveAllowedDomains)
    }

    @Test
    fun `keep push services covers Umeng and the JPush relay`() {
        val on = VpnSettings(keepPushServices = true).effectiveAllowedDomains
        assertTrue(on.containsAll(listOf("umengacs.m.taobao.com", "umengjmacs.m.taobao.com", "easytomessage.com", "jiguang.cn")))
        assertFalse("m.taobao.com" in on)
    }

    @Test
    fun `the recorder sees sites on several lists and those the resolver refuses`() {
        fun seen(line: String) = BlockedSiteRecorder.blockedDomain(line)
        assertEquals("a.example.net", seen("app/dns: returning 2 IP(s) for domain a.example.net -> [0.0.0.0 0.0.0.0]"))
        assertEquals("b.example.net", seen("app/dns: UDP:192.0.2.1:53 got answer: b.example.net. TypeA -> [0.0.0.0] 12ms"))
        assertNull(seen("app/dns: UDP:192.0.2.1:53 got answer: c.example.net. TypeA -> [192.0.2.7] 12ms"))
        assertNull(seen("app/dns: returning 2 IP(s) for domain d.example.net -> [0.0.0.0 192.0.2.7]"))
    }

    @Test
    fun `subdomains of a listed site do not use up the cap`() {
        val parsed = AdBlockListManager.parseFilterListWithStats("||www.a.example.com^\n||a.example.com^\n||b.example.com^\n", maxDomains = 2)
        assertEquals(listOf("a.example.com", "b.example.com"), parsed.domains)
        // An exception for the parent removes both; the subdomain must not disappear because of a removed parent
        val excepted = AdBlockListManager.parseFilterListWithStats("||x.c.example.com^\n||c.example.com^\n@@||x.c.example.com^\n")
        assertEquals(listOf("c.example.com"), excepted.domains)
    }

    @Test
    fun `GitHub lists have a mirror and others do not`() {
        assertEquals(
            "https://cdn.jsdelivr.net/gh/StevenBlack/hosts@master/hosts",
            AdBlockListManager.mirrorUrl("https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts")
        )
        assertNull(AdBlockListManager.mirrorUrl("https://easylist.to/easylist/easylist.txt"))
    }
}
