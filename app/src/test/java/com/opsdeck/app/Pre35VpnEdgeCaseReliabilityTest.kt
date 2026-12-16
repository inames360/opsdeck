package com.opsdeck.app

import com.opsdeck.app.vpn.GeositeAdsReader
import com.opsdeck.app.vpn.ProxyUriCodec
import com.opsdeck.app.vpn.XrayOutboundBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * Pure-JVM regression tests for Cycle 3 (1.0.0-pre.35) VPN & AdBlock edge-case reliability fixes:
 * - [GeositeAdsReader.parseCategoryAdsAll] safely handles corrupted huge varints & invalid wire types without OOM or infinite loop.
 * - [ProxyUriCodec] rejects portless/unbracketed IPv6 Shadowsocks URIs and accepts valid bracketed IPv6 `[2001:db8::1]:8388`.
 * - [XrayOutboundBuilder.applyCdnOverride] strips IPv6 brackets from CDN Clean-IP overrides while preserving SNI/Host.
 */
class Pre35VpnEdgeCaseReliabilityTest {

    @Test
    fun geositeAdsReader_corruptedHugeLengthAndInvalidWireType_doNotOomOrHang() {
        // Field 1, wireType 2 (tag = 0x0A), followed by huge varint length (0xFF 0xFF 0xFF 0xFF 0x07 = 2GB)
        val hugeLenBytes = byteArrayOf(
            0x0A,
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x07
        )
        val res1 = GeositeAdsReader.parseCategoryAdsAll(ByteArrayInputStream(hugeLenBytes))
        assertTrue("Corrupted huge-length stream must safely return empty set", res1.isEmpty)

        // Unknown wire type 6 (tag = (2 << 3) | 6 = 0x16) repeated — must abort instead of looping forever
        val badWireBytes = byteArrayOf(0x16, 0x16, 0x16, 0x16)
        val res2 = GeositeAdsReader.parseCategoryAdsAll(ByteArrayInputStream(badWireBytes))
        assertTrue("Invalid wire type stream must safely return empty set", res2.isEmpty)
    }

    @Test
    fun proxyUriCodec_shadowsocksIpv6HostPortValidation() {
        // Portless bracketed IPv6 must NOT be misparsed as port 1
        assertNull(ProxyUriCodec.parseProxyUri("ss://YWVzLTI1Ni1nY206c2VjcmV0@[2001:db8::1]#bad-v6"))
        // Unbracketed IPv6 without explicit brackets must be rejected
        assertNull(ProxyUriCodec.parseProxyUri("ss://YWVzLTI1Ni1nY206c2VjcmV0@2001:db8::1:8388#bad-v6"))
        // Valid bracketed IPv6 with port parses cleanly
        val ok = ProxyUriCodec.parseProxyUri("ss://YWVzLTI1Ni1nY206c2VjcmV0@[2001:db8::1]:8388#ok-v6")
        assertNotNull(ok)
        assertEquals("2001:db8::1", ok?.address)
        assertEquals(8388, ok?.port)
    }

    @Test
    fun xrayOutboundBuilder_applyCdnOverride_stripsIpv6BracketsAndPreservesSni() {
        val base = ProxyUriCodec.parseProxyUri(
            "vless://11111111-2222-3333-4444-555555555555@edge.example.com:443?security=tls&type=ws#edge"
        )!!
        val overridden = XrayOutboundBuilder.applyCdnOverride(
            parsed = base,
            cdnAddressOverride = " [2001:db8::42] ",
            cdnPortOverride = 2053
        )
        assertEquals("2001:db8::42", overridden.address)
        assertEquals(2053, overridden.port)
        assertEquals("edge.example.com", overridden.sni)
        assertEquals("edge.example.com", overridden.hostHeader)
    }
}
