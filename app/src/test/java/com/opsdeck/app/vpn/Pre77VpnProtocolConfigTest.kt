package com.opsdeck.app.vpn

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Pre77VpnProtocolConfigTest {

    @Test
    fun splithttpNormalizesToXhttpAndSanitizesMissingLeadingSlash() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@edge.example.net:443" +
            "?security=tls&type=splithttp&host=cdn.example.net&path=custom&mode=packet-up#SplitHttp"
        val json = XrayConfigBuilder.buildXrayConfigJson(uri)
        val stream = JsonParser.parseString(json).asJsonObject
            .getAsJsonArray("outbounds")[0].asJsonObject
            .getAsJsonObject("streamSettings")

        assertEquals("xhttp", stream.get("network").asString)
        val xhttp = stream.getAsJsonObject("xhttpSettings")
        assertEquals("/custom", xhttp.get("path").asString)
        assertEquals("cdn.example.net", xhttp.get("host").asString)
        assertEquals("packet-up", xhttp.get("mode").asString)
    }

    @Test
    fun h2AndGrpcMultiModeWithAuthorityBuildValidStreamSettingsAndRoundTrip() {
        val h2Uri = "vless://11111111-2222-3333-4444-555555555555@h2.example.net:443" +
            "?security=tls&type=h2&host=a.example.net,b.example.net&path=h2path&alpn=h2,%20,http/1.1&allowInsecure=1#H2"
        val h2Stream = JsonParser.parseString(XrayConfigBuilder.buildXrayConfigJson(h2Uri)).asJsonObject
            .getAsJsonArray("outbounds")[0].asJsonObject
            .getAsJsonObject("streamSettings")

        assertEquals("h2", h2Stream.get("network").asString)
        val httpSettings = h2Stream.getAsJsonObject("httpSettings")
        assertEquals("/h2path", httpSettings.get("path").asString)
        assertEquals(listOf("a.example.net", "b.example.net"), httpSettings.getAsJsonArray("host").map { it.asString })
        val tlsSettings = h2Stream.getAsJsonObject("tlsSettings")
        assertTrue(tlsSettings.get("allowInsecure").asBoolean)
        assertEquals(listOf("h2", "http/1.1"), tlsSettings.getAsJsonArray("alpn").map { it.asString })

        val grpcUri = "trojan://secretPass@grpc.example.net:443" +
            "?security=tls&type=grpc&serviceName=tun&mode=multi&authority=auth.example.net#gRPC"
        val parsedGrpc = XrayConfigBuilder.parseProxyUri(grpcUri)!!
        val roundTripped = XrayConfigBuilder.parseProxyUri(XrayConfigBuilder.buildProxyUri(parsedGrpc))!!
        assertEquals("multi", roundTripped.grpcMode)
        assertEquals("auth.example.net", roundTripped.authority)

        val grpcStream = JsonParser.parseString(XrayConfigBuilder.buildXrayConfigJson(grpcUri)).asJsonObject
            .getAsJsonArray("outbounds")[0].asJsonObject
            .getAsJsonObject("streamSettings")
        val grpcSettings = grpcStream.getAsJsonObject("grpcSettings")
        assertEquals("tun", grpcSettings.get("serviceName").asString)
        assertTrue(grpcSettings.get("multiMode").asBoolean)
        assertEquals("auth.example.net", grpcSettings.get("authority").asString)
    }

    @Test
    fun cdnOverrideLocksOriginalSniAndHostOnlyWhenEnabled() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@origin.example.net:443" +
            "?security=tls&type=ws&path=/ws#Origin"
        val withoutCdn = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(uri, cdnAddressOverride = "", cdnPortOverride = 0)
        ).asJsonObject.getAsJsonArray("outbounds")[0].asJsonObject
        val vnextOff = withoutCdn.getAsJsonObject("settings").getAsJsonArray("vnext")[0].asJsonObject
        assertEquals("origin.example.net", vnextOff.get("address").asString)
        assertEquals(443, vnextOff.get("port").asInt)

        val withCdn = JsonParser.parseString(
            XrayConfigBuilder.buildXrayConfigJson(uri, cdnAddressOverride = "104.16.1.1", cdnPortOverride = 2053)
        ).asJsonObject.getAsJsonArray("outbounds")[0].asJsonObject
        val vnextOn = withCdn.getAsJsonObject("settings").getAsJsonArray("vnext")[0].asJsonObject
        assertEquals("104.16.1.1", vnextOn.get("address").asString)
        assertEquals(2053, vnextOn.get("port").asInt)
        val streamOn = withCdn.getAsJsonObject("streamSettings")
        assertEquals("origin.example.net", streamOn.getAsJsonObject("tlsSettings").get("serverName").asString)
        assertEquals(
            "origin.example.net",
            streamOn.getAsJsonObject("wsSettings").getAsJsonObject("headers").get("Host").asString
        )
        assertFalse(streamOn.getAsJsonObject("tlsSettings").get("allowInsecure").asBoolean)
    }

    @Test
    fun malformedProfilesFailFastWithActionableDiagnostics() {
        val missingPbk = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?security=reality&sni=www.example.org"
        val realityErr = runCatching { XrayConfigBuilder.buildXrayConfigJson(missingPbk) }.exceptionOrNull()
        assertTrue(realityErr is IllegalArgumentException)
        assertTrue(realityErr?.message.orEmpty().contains("pbk"))

        val badNet = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?security=tls&type=unknownproto"
        val netErr = runCatching { XrayConfigBuilder.buildXrayConfigJson(badNet) }.exceptionOrNull()
        assertTrue(netErr is IllegalArgumentException)
        assertTrue(netErr?.message.orEmpty().contains("Unsupported transport network"))
    }
}
