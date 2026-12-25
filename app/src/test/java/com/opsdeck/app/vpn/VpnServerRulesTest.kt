package com.opsdeck.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Links that the real Xray 26.12.22 refuses or takes; every expectation here was checked with `xray run -test`. */
@RunWith(RobolectricTestRunner::class)
class VpnServerRulesTest {
    private val u = "11111111-2222-4333-8444-555555555555"
    private val pbk = "Z84J2IelR9ch3k8VtlVhhs5ycBUlXA7wHBWcBrjqnAw"
    private val key16 = "BwcHBwcHBwcHBwcHBwcHBw=="
    private fun b64(s: String) = java.util.Base64.getEncoder().encodeToString(s.toByteArray())

    @Test
    fun `servers the core refuses are recognised before the running connection is stopped`() {
        val refused = mapOf(
            "VLESS without TLS, by name" to "vless://$u@cdn.example.net:80?encryption=none&security=none&type=ws&host=cdn.example.net",
            "VLESS without TLS, by IP" to "vless://$u@192.0.2.1:80?encryption=none&type=tcp",
            "Trojan without TLS" to "trojan://pw@192.0.2.1:80?security=none&type=ws",
            "damaged UUID" to "vless://11111111-2222-4333-8444-5555555@a.example.net:443?security=tls",
            "REALITY key" to "vless://$u@a.example.net:443?security=reality&pbk=abc&sni=a.example.net",
            "REALITY short id, odd" to "vless://$u@a.example.net:443?security=reality&pbk=$pbk&sid=abc&sni=a.example.net",
            "REALITY short id, too long" to "vless://$u@a.example.net:443?security=reality&pbk=$pbk&sid=0123456789abcdef01&sni=a.example.net",
            "VLESS encryption=auto" to "vless://$u@a.example.net:443?encryption=auto&security=tls",
            "XHTTP mode" to "vless://$u@a.example.net:443?security=tls&type=xhttp&mode=foo",
            "Shadowsocks 2022 key length" to "ss://${b64("2022-blake3-aes-256-gcm:$key16")}@a.example.net:8388"
        )
        val accepted = refused.filterValues { VpnServerSwitchEngine.unsupportedReason(VpnProfile(id = "x", name = "x", vlessUri = it)) == null }.keys
        assertEquals("accepted by the app, refused by the core", emptySet<String>(), accepted)
    }

    @Test
    fun `a Shadowsocks link with percent-encoded padding is read`() =
        assertNotNull(XrayConfigBuilder.parseProxyUri("ss://${b64("aes-256-gcm:pa").replace("=", "%3D")}@192.0.2.1:8388#x"))

    @Test
    fun `a Shadowsocks link with a transport is not connected without it`() {
        val p = XrayConfigBuilder.parseProxyUri("ss://${b64("aes-256-gcm:pass").trimEnd('=')}@192.0.2.1:8388?type=ws&security=tls&path=%2Fx#x")!!
        assertTrue("silently uses ${p.network}/${p.security}", p.network == "ws" || XrayConfigBuilder.validateProfileConfig(p) != null)
    }

    @Test
    fun `a byte order mark does not lose servers`() {
        val two = "vless://$u@a.example.net:443?security=tls\nvless://$u@b.example.net:443?security=tls"
        assertEquals(listOf(2, 2), listOf("\uFEFF$two", "\uFEFF" + b64(two)).map { VpnSubscriptionImporter.parseSubscriptionPayload(it).size })
    }

    @Test
    fun `servers the core takes are not refused`() {
        val taken = listOf(
            "vless://$u@router:80?encryption=none&security=none&type=ws",
            "vless://$u@nas.lan:80?encryption=none",
            "vless://$u@192.168.1.2:80?encryption=none",
            "vless://$u@[fd00::1]:80?encryption=none",
            "vless://${u.replace("-", "")}@a.example.net:443?security=tls",
            "vless://my-name@a.example.net:443?security=tls",
            "vless://$u@a.example.net:443?security=reality&pbk=$pbk&sid=&sni=a.example.net",
            "vless://$u@a.example.net:443?security=reality&pbk=$pbk&sid=0123456789abcdef&sni=a.example.net",
            "trojan://pw@a.example.net:443",
            "ss://${b64("2022-blake3-aes-128-gcm:$key16")}@a.example.net:8388",
            "ss://${b64("aes-256-gcm:pass")}@a.example.net:8388?type=tcp"
        ).associateWith { VpnServerSwitchEngine.unsupportedReason(VpnProfile(id = "x", name = "x", vlessUri = it)) }
        assertEquals(emptyMap<String, String?>(), taken.filterValues { it != null })
    }

    @Test
    fun `a Shadowsocks 2022 key without padding gets the padding Xray needs`() {
        val link = "ss://${b64("2022-blake3-aes-128-gcm:${key16.trimEnd('=')}")}@a.example.net:8388"
        assertTrue(XrayConfigBuilder.buildXrayConfigJson(vlessUri = link, adBlockEnabled = false).contains("\"password\":\"$key16\""))
    }
}
