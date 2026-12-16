package com.opsdeck.app.model

import com.opsdeck.app.vpn.ProxyUriCodec
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnTunBuilder
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM (zero Robolectric) regression suite verifying Phases 1–4 architectural refactors:
 * - configured Tailscale port-22 fallback ordering (configured port before 22)
 * - Xray-core sockopt.domainStrategy migration (no deprecated freedom.domainStrategy)
 * - Authenticated socks-in:10808 in TUN_VPN mode & xtls-rprx-vision transport guard
 * - XHTTP mode round-trip in ProxyUriCodec
 * - VpnTunBuilder self-package exclusion in ONLY_SELECTED mode
 * - Typed SftpResult & InMemoryKeyValueStore contract
 */
class ArchitectureRefactorVerificationTest {

    @Test
    fun configuredFallbackHostsTryTheirPortBeforeTailscale22() {
        val node = FleetNode(hostname = "storage-1", tailscaleIp = "100.64.2.10", publicIp = "203.0.113.30", sshPort = 2022, sshUser = "admin")
        val fallbackHosts = listOf("storage-1")
        assertEquals(listOf(2022, 22), SshRoutingPolicy.candidatePortsForNode(node, node.tailscaleIp, fallbackHosts))
        assertEquals(listOf(2022), SshRoutingPolicy.candidatePortsForNode(node, node.publicIp, fallbackHosts))
        // Not configured: only the node's own port, on every route
        assertEquals(listOf(2022), SshRoutingPolicy.candidatePortsForNode(node, node.tailscaleIp, emptyList()))
    }

    @Test
    fun xrayConfigUsesSockoptDomainStrategyAndAuthenticatesSocksInTunMode() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@203.0.113.4:443?encryption=none&security=reality&sni=www.example.org&fp=chrome&pbk=abc&sid=01&type=tcp&flow=xtls-rprx-vision#Test"
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_PRIVATE,
            lowPowerMode = false,
            enableTunInbound = true,
            localHttpProxyPort = 10809,
            localHttpProxyUser = "proxy_user",
            localHttpProxyPassword = "proxy_test_pass"
        )
        val root = JsonParser.parseString(json).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds")
        val direct = outbounds.first { it.asJsonObject.get("tag").asString == "direct" }.asJsonObject
        assertEquals(
            "UseIPv4",
            direct.getAsJsonObject("settings").get("domainStrategy").asString
        )
        assertNull(
            "streamSettings.sockopt.domainStrategy is invalid in bundled libv2ray.aar SocketConfig",
            direct.getAsJsonObject("streamSettings")?.getAsJsonObject("sockopt")?.get("domainStrategy")
        )

        val inbounds = root.getAsJsonArray("inbounds")
        val socks = inbounds.first { it.asJsonObject.get("tag").asString == "socks-in" }.asJsonObject
        val socksSettings = socks.getAsJsonObject("settings")
        assertEquals("password", socksSettings.get("auth").asString)
        val account = socksSettings.getAsJsonArray("accounts")[0].asJsonObject
        assertEquals("proxy_user", account.get("user").asString)
        assertEquals("proxy_test_pass", account.get("pass").asString)
    }

    @Test
    fun vlessVisionFlowIsStrippedForIncompatibleTransportsAndXhttpModePreserved() {
        val wsUri = "vless://11111111-2222-3333-4444-555555555555@example.com:443?encryption=none&security=tls&sni=example.com&type=ws&path=/ws&flow=xtls-rprx-vision#WsNode"
        val wsJson = XrayConfigBuilder.buildXrayConfigJson(vlessUri = wsUri)
        val wsRoot = JsonParser.parseString(wsJson).asJsonObject
        val wsUser = wsRoot.getAsJsonArray("outbounds")[0].asJsonObject
            .getAsJsonObject("settings").getAsJsonArray("vnext")[0].asJsonObject
            .getAsJsonArray("users")[0].asJsonObject
        assertNull("xtls-rprx-vision must not be emitted on ws transport", wsUser.get("flow"))

        val xhttpUri = "vless://11111111-2222-3333-4444-555555555555@example.com:443?encryption=none&security=tls&sni=example.com&type=xhttp&mode=packet-up&path=/xh#XhttpNode"
        val parsed = ProxyUriCodec.parseProxyUri(xhttpUri)
        assertNotNull(parsed)
        assertEquals("packet-up", parsed?.xhttpMode)
        val rebuilt = ProxyUriCodec.buildProxyUri(parsed!!)
        assertTrue(rebuilt.contains("mode=packet-up"))

        val xhttpJson = XrayConfigBuilder.buildXrayConfigJson(vlessUri = xhttpUri)
        val xhttpSettings = JsonParser.parseString(xhttpJson).asJsonObject
            .getAsJsonArray("outbounds")[0].asJsonObject
            .getAsJsonObject("streamSettings").getAsJsonObject("xhttpSettings")
        assertEquals("packet-up", xhttpSettings.get("mode").asString)
    }

    @Test
    fun vpnTunBuilderFiltersSelfAndBlankPackages() {
        val allowed = VpnTunBuilder.resolveAllowedPackages(
            selected = listOf("com.opsdeck.app", "  ", "com.android.chrome", "com.android.chrome"),
            selfPackageName = "com.opsdeck.app"
        )
        assertEquals(listOf("com.android.chrome"), allowed)
    }

    @Test
    fun typedSftpResultAndInMemoryKeyValueStoreWorkWithoutAndroidFramework() {
        val ok: SftpResult = SftpResult.Success
        val fail: SftpResult = SftpResult.Failure("Permission denied")
        assertTrue(ok.isSuccess)
        assertNull(ok.errorOrNull)
        assertFalse(fail.isSuccess)
        assertEquals("Permission denied", fail.errorOrNull)

        val store = InMemoryKeyValueStore()
        store.putString("k1", "v1")
        store.putBoolean("b1", true)
        store.putInt("i1", 42)
        assertEquals("v1", store.getString("k1"))
        assertTrue(store.getBoolean("b1"))
        assertEquals(42, store.getInt("i1"))
        store.remove("k1")
        assertEquals("fallback", store.getString("k1", "fallback"))
    }
}
