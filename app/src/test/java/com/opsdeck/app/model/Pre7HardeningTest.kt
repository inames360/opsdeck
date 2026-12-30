package com.opsdeck.app.model

import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.GeositeAdsReader
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnTunBuilder
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.buildAdBlockOnlyConfigJson
import com.opsdeck.app.vpn.buildXrayConfigJson
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class Pre7HardeningTest {

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while ((v and 0x7F.inv()) != 0) {
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        out.write(v and 0x7F)
    }

    private fun writeLengthDelimited(out: ByteArrayOutputStream, fieldNum: Int, payload: ByteArray) {
        writeVarint(out, (fieldNum shl 3) or 2)
        writeVarint(out, payload.size)
        out.write(payload)
    }

    private fun encodeDomain(type: Int, value: String): ByteArray {
        val out = ByteArrayOutputStream()
        if (type != 0) {
            writeVarint(out, (1 shl 3) or 0)
            writeVarint(out, type)
        }
        writeLengthDelimited(out, 2, value.toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    private fun encodeGeoSite(countryCode: String, domains: List<Pair<Int, String>>): ByteArray {
        val out = ByteArrayOutputStream()
        writeLengthDelimited(out, 1, countryCode.toByteArray(Charsets.UTF_8))
        domains.forEach { (type, value) ->
            writeLengthDelimited(out, 2, encodeDomain(type, value))
        }
        return out.toByteArray()
    }

    private fun buildSampleGeositeDat(): ByteArray {
        val out = ByteArrayOutputStream()
        writeLengthDelimited(
            out,
            1,
            encodeGeoSite("CN", listOf(2 to "baidu.com", 3 to "cn.only.example"))
        )
        writeLengthDelimited(
            out,
            1,
            encodeGeoSite(
                "CATEGORY-ADS-ALL",
                listOf(
                    2 to "doubleclick.net",
                    2 to "googlesyndication.com",
                    3 to "exact.ad.example",
                    0 to "plain-keyword",
                    1 to "^ads\\..*$"
                )
            )
        )
        writeLengthDelimited(
            out,
            1,
            encodeGeoSite("GOOGLE", listOf(2 to "google.com"))
        )
        return out.toByteArray()
    }

    @Test
    fun `GeositeAdsReader parses CATEGORY-ADS-ALL from protobuf and matches exact and parent domains`() {
        val raw = buildSampleGeositeDat()
        val adsSet = GeositeAdsReader.parseCategoryAdsAll(ByteArrayInputStream(raw))

        assertEquals(setOf("doubleclick.net", "googlesyndication.com"), adsSet.rootDomains)
        assertEquals(setOf("exact.ad.example"), adsSet.fullDomains)

        // Exact & subdomain matches for Domain (type=2)
        assertTrue(adsSet.matches("doubleclick.net"))
        assertTrue(adsSet.matches("googleads.g.doubleclick.net"))
        assertTrue(adsSet.matches("pagead2.googlesyndication.com"))

        // Exact match only for Full (type=3)
        assertTrue(adsSet.matches("exact.ad.example"))
        assertFalse(adsSet.matches("sub.exact.ad.example"))

        // Unrelated and other country codes must not match
        assertFalse(adsSet.matches("baidu.com"))
        assertFalse(adsSet.matches("google.com"))
        assertFalse(adsSet.matches("unique-easylist-tracker.org"))
    }

    @Test
    fun `AdBlockListManager deduplicates EasyList rules already matched by geosite category-ads-all`() {
        val adsSet = GeositeAdsReader.parseCategoryAdsAll(ByteArrayInputStream(buildSampleGeositeDat()))
        val rawList = """
            ! Sample EasyList rules
            ||doubleclick.net^
            ||googleads.g.doubleclick.net^
            ||pagead2.googlesyndication.com^
            ||exact.ad.example^
            ||sub.exact.ad.example^
            ||unique-ad-network.example^
        """.trimIndent()

        val withoutDedupe = AdBlockListManager.parseFilterListWithStats(rawList, maxDomains = 100)
        val withDedupe = AdBlockListManager.parseFilterListWithStats(rawList, maxDomains = 100, excludeMatchedBy = adsSet)

        // googleads.g.doubleclick.net and sub.exact.ad.example are covered by their parents in the list itself
        assertEquals(4, withoutDedupe.domains.size)
        // exact.ad.example is only a full: rule in geosite, so ||exact.ad.example^ must be kept to preserve subdomain blocking
        assertEquals(listOf("exact.ad.example", "unique-ad-network.example"), withDedupe.domains)
    }

    @Test
    fun `XrayConfigBuilder streamed AdBlock routing array produces valid deduplicated JSON`() {
        val uri = "vless://11111111-1111-1111-1111-111111111111@198.51.100.10:443?encryption=none&security=reality&sni=example.com&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&sid=01#Test"
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_CN,
            adBlockEnabled = true,
            filterListDomains = listOf("ads.one.test", "ads.two.test", "ads.one.test"),
            customBlockedDomains = listOf("custom.ad.test", "full:bad.prefix.test"),
            includeGeositeAds = true,
            includeDefaultDomains = false
        )
        val root = JsonParser.parseString(json).asJsonObject
        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        val blockRule = rules.map { it.asJsonObject }.first {
            it.get("outboundTag")?.asString == "block" && it.has("domain")
        }
        val domains = blockRule.getAsJsonArray("domain").map { it.asString }
        assertEquals(
            listOf("geosite:category-ads-all", "domain:ads.one.test", "domain:ads.two.test", "domain:custom.ad.test"),
            domains
        )

        val adBlockOnlyJson = XrayConfigBuilder.buildAdBlockOnlyConfigJson(
            filterListDomains = listOf("ads.only.test"),
            includeGeositeAds = true,
            includeDefaultDomains = false
        )
        val abRoot = JsonParser.parseString(adBlockOnlyJson).asJsonObject
        val abRules = abRoot.getAsJsonObject("routing").getAsJsonArray("rules")
        val abBlock = abRules.map { it.asJsonObject }.first { it.get("outboundTag")?.asString == "block" }
        assertEquals(
            listOf("geosite:category-ads-all", "domain:ads.only.test"),
            abBlock.getAsJsonArray("domain").map { it.asString }
        )
    }

    @Test
    fun `VpnTunBuilder excludes IPv6 ULA and link-local alongside RFC1918 and filters self package`() {
        assertTrue(VpnTunBuilder.LOCAL_BYPASS_CIDRS.contains("fc00::" to 7))
        assertTrue(VpnTunBuilder.LOCAL_BYPASS_CIDRS.contains("fe80::" to 10))
        assertEquals(
            listOf("com.example.browser", "com.example.chat"),
            VpnTunBuilder.resolveAllowedPackages(
                listOf(" com.example.browser ", "com.opsdeck.app", "", "com.example.chat", "com.example.browser"),
                "com.opsdeck.app"
            )
        )
    }
}
