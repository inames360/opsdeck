package com.opsdeck.app

import com.opsdeck.app.model.Base64Compat
import com.opsdeck.app.vpn.ParsedVlessConfig
import com.opsdeck.app.vpn.ProxyUriCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cycle 2/10 (1.0.0-pre.55) regression tests for ProxyUriCodec strict port validation,
 * IPv6/percent-encoding round-trips, and cancellable TLS socket cleanup in CDN/SNI testers.
 */
class Pre55VpnProfilesAndToolsTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
    }

    @Test
    fun proxyUriCodec_rejectsExplicitInvalidPortsAcrossVlessTrojanAndVmess() {
        assertNull(ProxyUriCodec.parseProxyUri("vless://11111111-2222-3333-4444-555555555555@198.51.100.10:0?security=tls"))
        assertNull(ProxyUriCodec.parseProxyUri("vless://11111111-2222-3333-4444-555555555555@198.51.100.10:70000?security=tls"))
        assertNull(ProxyUriCodec.parseProxyUri("trojan://secretpw@198.51.100.10:0?security=tls"))
        assertNull(ProxyUriCodec.parseProxyUri("trojan://secretpw@198.51.100.10:99999?security=tls"))

        val badVmessJson = """{"v":"2","ps":"bad","add":"198.51.100.10","port":"99999","id":"11111111-2222-3333-4444-555555555555"}"""
        val badVmessUri = "vmess://" + Base64Compat.encodeToString(badVmessJson.toByteArray(Charsets.UTF_8))
        assertNull(ProxyUriCodec.parseProxyUri(badVmessUri))

        // Omitted port still defaults to 443 cleanly
        val omittedPort = ProxyUriCodec.parseProxyUri("vless://11111111-2222-3333-4444-555555555555@198.51.100.10?security=tls")
        assertNotNull(omittedPort)
        assertEquals(443, omittedPort?.port)
    }

    @Test
    fun proxyUriCodec_roundTripsIpv6AndPercentEncodedRemarksAcrossProtocols() {
        val vlessCfg = ParsedVlessConfig(
            uuid = "11111111-2222-3333-4444-555555555555",
            address = "[2001:db8::42]",
            port = 8443,
            network = "ws",
            security = "tls",
            sni = "edge.example.net",
            fingerprint = "chrome",
            publicKey = "",
            shortId = "",
            flow = "",
            path = "/ws?ed=2048",
            hostHeader = "edge.example.net",
            serviceName = "",
            remark = "FR Edge #1 (Fast)",
            protocol = "vless"
        )
        val builtVless = ProxyUriCodec.buildProxyUri(vlessCfg)
        assertTrue(builtVless.contains("@[2001:db8::42]:8443?"))
        val reparsedVless = ProxyUriCodec.parseProxyUri(builtVless)
        assertNotNull(reparsedVless)
        assertEquals("2001:db8::42", reparsedVless?.address)
        assertEquals(8443, reparsedVless?.port)
        assertEquals("/ws?ed=2048", reparsedVless?.path)
        assertEquals("FR Edge #1 (Fast)", reparsedVless?.remark)

        val vmessBuilt = ProxyUriCodec.buildProxyUri(vlessCfg.copy(protocol = "vmess", method = "auto"))
        val reparsedVmess = ProxyUriCodec.parseProxyUri(vmessBuilt)
        assertNotNull(reparsedVmess)
        assertEquals("2001:db8::42", reparsedVmess?.address)
        assertEquals(8443, reparsedVmess?.port)
    }

    @Test
    fun cdnAndSniTesters_closeBlockingSocketsImmediatelyOnCoroutineCancellation() {
        val root = projectRoot()
        val cfSrc = File(root, "app/src/main/java/com/opsdeck/app/vpn/CloudflareEdgeTester.kt").readText()
        assertTrue(
            "CloudflareEdgeTester must close SSLSocket via job.invokeOnCompletion on cancellation",
            cfSrc.contains("invokeOnCompletion { if (it != null) runCatching { raw.close() } }")
        )
        val sniSrc = File(root, "app/src/main/java/com/opsdeck/app/vpn/RealitySniTester.kt").readText()
        assertTrue(
            "RealitySniTester must close SSLSocket via job.invokeOnCompletion on cancellation",
            sniSrc.contains("invokeOnCompletion { if (it != null) runCatching { raw.close() } }")
        )
    }
}
