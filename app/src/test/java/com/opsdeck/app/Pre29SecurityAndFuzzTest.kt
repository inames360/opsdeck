package com.opsdeck.app

import com.opsdeck.app.model.QrMatrixEncoder
import com.opsdeck.app.vpn.ProxyUriCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM security & fuzzing tests for [ProxyUriCodec] and [QrMatrixEncoder] (1.0.0-pre.29).
 * Uses only RFC 5737 / RFC 3849 documentation IPs and synthetic domains.
 */
class Pre29SecurityAndFuzzTest {

    @Test
    fun proxyUriCodec_handlesAdversarialMalformedInputsGracefully() {
        val adversarial = listOf(
            "",
            "   ",
            "http://203.0.113.10:80",
            "vless://",
            "vless://@203.0.113.10:443",
            "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:0",
            "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:70000",
            "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:-5",
            "vless://uuid@host:notaport?security=tls",
            "vmess://!!!not-base64!!!",
            "vmess://e30=", // {} missing address/port
            "ss://!!!bad!!!@203.0.113.10:8388",
            "trojan://",
            "vless://uuid@203.0.113.10:443\r\nX-Injected: evil"
        )
        adversarial.forEach { raw ->
            // Must never throw an uncaught exception
            val parsed = ProxyUriCodec.parseProxyUri(raw)
            if (parsed != null) {
                assertTrue("Port must be valid when parsed: $raw", parsed.port in 1..65535)
                assertTrue("Address must not be blank when parsed: $raw", parsed.address.isNotBlank())
            }
        }
    }

    @Test
    fun proxyUriCodec_parsesIpv6BracketsAndAtSignInCredentials() {
        val ipv6Uri = "vless://11111111-2222-3333-4444-555555555555@[2001:db8::1]:443?security=tls&sni=edge.example.com&type=ws#v6-edge"
        val parsedV6 = ProxyUriCodec.parseProxyUri(ipv6Uri)
        assertNotNull("IPv6 bracketed VLESS URI should parse", parsedV6)
        assertEquals("2001:db8::1", parsedV6?.address?.trim('[', ']'))
        assertEquals(443, parsedV6?.port)

        val trojanAt = "trojan://pass%40word@203.0.113.15:443?security=tls&sni=edge.example.com#tr-edge"
        val parsedTrojan = ProxyUriCodec.parseProxyUri(trojanAt)
        assertNotNull("Trojan URI with encoded @ in password should parse", parsedTrojan)
        assertEquals("203.0.113.15", parsedTrojan?.address)
        assertEquals(443, parsedTrojan?.port)
    }

    @Test
    fun qrMatrixEncoder_handlesEmptyValidAndOversizedPayloadsSafely() {
        assertNull(QrMatrixEncoder.encode(""))
        val valid = QrMatrixEncoder.encode("vless://11111111-2222-3333-4444-555555555555@203.0.113.10:443?security=tls#demo")
        assertNotNull(valid)
        assertTrue((valid?.size ?: 0) >= 21)

        // Oversized payload beyond QR version-40 capacity must return null rather than throwing
        val huge = "A".repeat(10_000)
        assertNull(QrMatrixEncoder.encode(huge))
    }
}
