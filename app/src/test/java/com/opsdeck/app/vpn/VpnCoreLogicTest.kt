package com.opsdeck.app.vpn

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class VpnCoreLogicTest {

    private val sampleRealityUri =
        "vless://11111111-2222-3333-4444-555555555555@198.51.100.13:443?type=tcp&security=reality&sni=www.example.com&fp=chrome&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&sid=abcd&flow=xtls-rprx-vision#delta-reality"

    private fun testProfiles(): List<VpnProfile> = listOf(
        VpnProfile(id = "us1", name = "🇩🇪 NL Amsterdam · delta", vlessUri = sampleRealityUri, nodeHostname = "delta", countryCode = "DE"),
        VpnProfile(id = "us2", name = "🇩🇪 DE Frankfurt · charlie", vlessUri = sampleRealityUri, nodeHostname = "charlie", countryCode = "DE"),
        VpnProfile(id = "jp1", name = "🇬🇧 UK London · echo", vlessUri = sampleRealityUri, nodeHostname = "echo", countryCode = "GB"),
        VpnProfile(id = "jp2", name = "🇬🇧 UK London · golf", vlessUri = sampleRealityUri, nodeHostname = "golf", countryCode = "GB"),
        VpnProfile(id = "kr1", name = "🇳🇱 FR Paris · juliet", vlessUri = sampleRealityUri, nodeHostname = "juliet", countryCode = "NL")
    )

    @Test
    fun defaultFleetProfilesComeOnlyFromTheImportedCatalog() {
        // JVM tests load the synthetic test catalog; on a public device this list is empty
        assertEquals(4, DEFAULT_FLEET_VPN_PROFILES.size)
        assertEquals(4, DEFAULT_FLEET_VPN_PROFILES.map { it.id }.toSet().size)
        DEFAULT_FLEET_VPN_PROFILES.forEach { profile ->
            assertNotNull("Failed to parse URI for ${profile.id}", XrayConfigBuilder.parseProxyUri(profile.vlessUri))
            val probeJson = XrayConfigBuilder.buildProbeConfigJson(profile.vlessUri, resolvedAddressOverride = "203.0.113.4")
            assertNotNull("Failed to build probe JSON for ${profile.id}", probeJson)
        }
    }

    @Test
    fun xrayConfigEnablesStatsAndTunSchemaInLowPowerMode() {
        val jsonStr = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = sampleRealityUri,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockEnabled = true,
            useAdBlockDns = true,
            lowPowerMode = true,
            enableTunInbound = true
        )
        val root = JsonParser.parseString(jsonStr).asJsonObject
        assertNotNull("stats block must exist", root.getAsJsonObject("stats"))
        val systemPolicy = root.getAsJsonObject("policy").getAsJsonObject("system")
        assertTrue(systemPolicy.get("statsOutboundUplink").asBoolean)
        assertTrue(systemPolicy.get("statsOutboundDownlink").asBoolean)

        val tunInbound = root.getAsJsonArray("inbounds")[0].asJsonObject
        assertEquals("tun", tunInbound.get("protocol").asString)
        assertEquals(0, tunInbound.get("port").asInt)
        assertEquals(1500, tunInbound.getAsJsonObject("settings").get("mtu").asInt)
    }

    @Test
    fun probeConfigHasEmptyInboundsForConcurrentRealDelayTesting() {
        val probeJson = XrayConfigBuilder.buildProbeConfigJson(sampleRealityUri)
        assertNotNull(probeJson)
        val root = JsonParser.parseString(probeJson).asJsonObject
        assertEquals(0, root.getAsJsonArray("inbounds").size())
        assertEquals("proxy", root.getAsJsonArray("outbounds")[0].asJsonObject.get("tag").asString)
    }

    @Test
    fun multiProtocolUrisParseAndGenerateNativeXrayOutbounds() {
        // 1. VMess (base64 JSON)
        val vmessJson = """{"v":"2","ps":"FR-VMess","add":"fr.example.com","port":"443","id":"11111111-2222-3333-4444-555555555555","aid":"0","scy":"auto","net":"ws","host":"fr.example.com","path":"/ws","tls":"tls"}"""
        val vmessUri = "vmess://" + Base64.getEncoder().encodeToString(vmessJson.toByteArray(Charsets.UTF_8))
        val vmessOut = JsonParser.parseString(XrayConfigBuilder.buildXrayConfigJson(vmessUri))
            .asJsonObject.getAsJsonArray("outbounds")[0].asJsonObject
        assertEquals("vmess", vmessOut.get("protocol").asString)
        assertEquals("ws", vmessOut.getAsJsonObject("streamSettings").get("network").asString)

        // 2. Trojan
        val trojanUri = "trojan://mySecretPass@jp.example.com:443?security=tls&sni=jp.example.com&type=tcp#JP-Trojan"
        val trojanOut = JsonParser.parseString(XrayConfigBuilder.buildXrayConfigJson(trojanUri))
            .asJsonObject.getAsJsonArray("outbounds")[0].asJsonObject
        assertEquals("trojan", trojanOut.get("protocol").asString)
        assertEquals("mySecretPass", trojanOut.getAsJsonObject("settings").get("password").asString)

        // 3. Shadowsocks (SIP002)
        val ssCreds = Base64.getEncoder().encodeToString("aes-256-gcm:ssPass123".toByteArray(Charsets.UTF_8))
        val ssUri = "ss://$ssCreds@sg.example.com:8388#SG-SS"
        val ssOut = JsonParser.parseString(XrayConfigBuilder.buildXrayConfigJson(ssUri))
            .asJsonObject.getAsJsonArray("outbounds")[0].asJsonObject
        assertEquals("shadowsocks", ssOut.get("protocol").asString)
        assertEquals("aes-256-gcm", ssOut.getAsJsonObject("settings").get("method").asString)
    }

    @Test
    fun parseOutboundStatsRawSplitsProxyAndDirectCleanly() {
        val raw = "proxy,downlink,1048576;proxy,uplink,262144;direct,downlink,4096;direct,uplink,1024;block,downlink,512;"
        val parsed = XrayCoreBridge.parseOutboundStatsRaw(raw)
        assertEquals(1_048_576L, parsed.proxyRxBytes)
        assertEquals(262_144L, parsed.proxyTxBytes)
        assertEquals(4_096L, parsed.directRxBytes)
        assertEquals(1_024L, parsed.directTxBytes)
    }

    @Test
    fun parseOutboundStatsRawHandlesEmptyAndMalformedInput() {
        val empty = XrayCoreBridge.parseOutboundStatsRaw("")
        assertEquals(0L, empty.proxyRxBytes)
        assertEquals(0L, empty.directRxBytes)

        val bad = XrayCoreBridge.parseOutboundStatsRaw("garbage;proxy,downlink,-50;direct,uplink,abc")
        assertEquals(0L, bad.proxyRxBytes)
        assertEquals(0L, bad.directTxBytes)
    }

    @Test
    fun switchRule1AutoBestMsSelectsLowestRealDelayGlobally() {
        val settings = VpnSettings(
            profiles = testProfiles(),
            activeProfileId = "us1",
            switchRule = VpnServerSwitchRule.AUTO_BEST_MS
        )
        val delays = mapOf("us1" to 190L, "us2" to 210L, "jp1" to 92L, "jp2" to 110L, "kr1" to -2L)
        val decision = VpnServerSwitchEngine.evaluateSwitchRule(settings, "us1", delays)
        assertTrue(decision.shouldSwitch)
        assertEquals("jp1", decision.targetProfile?.id)
    }

    @Test
    fun switchRule2CountryBestPicksFastestWithinCountryOnly() {
        val settings = VpnSettings(
            profiles = testProfiles(),
            activeProfileId = "us1",
            switchRule = VpnServerSwitchRule.COUNTRY_BEST,
            preferredCountryCode = "GB"
        )
        // kr1 is faster globally (55ms), but rule 2 stays strictly inside JP
        val delays = mapOf("us1" to 150L, "jp1" to 120L, "jp2" to 88L, "kr1" to 55L)
        val decision = VpnServerSwitchEngine.evaluateSwitchRule(settings, "us1", delays)
        assertTrue(decision.shouldSwitch)
        assertEquals("jp2", decision.targetProfile?.id)
    }

    @Test
    fun switchRule3ManualFailoverStaysWhenHealthyAndFailsOverWhenDown() {
        val settings = VpnSettings(
            profiles = testProfiles(),
            activeProfileId = "us1",
            switchRule = VpnServerSwitchRule.MANUAL_FAILOVER
        )
        val healthy = VpnServerSwitchEngine.evaluateSwitchRule(
            settings,
            "us1",
            mapOf("us1" to 220L, "jp1" to 80L)
        )
        assertFalse(healthy.shouldSwitch)
        assertEquals("us1", healthy.targetProfile?.id)

        val down = VpnServerSwitchEngine.evaluateSwitchRule(
            settings,
            "us1",
            mapOf("us1" to VpnServerSwitchEngine.DELAY_UNREACHABLE, "jp1" to 105L, "kr1" to 90L)
        )
        assertTrue(down.shouldSwitch)
        assertEquals("kr1", down.targetProfile?.id)
    }

    @Test
    fun switchRule4ManualStrictNeverSwitchesEvenWhenUnreachable() {
        val settings = VpnSettings(
            profiles = testProfiles(),
            activeProfileId = "us1",
            switchRule = VpnServerSwitchRule.MANUAL_STRICT
        )
        val decision = VpnServerSwitchEngine.evaluateSwitchRule(
            settings,
            "us1",
            mapOf("us1" to VpnServerSwitchEngine.DELAY_UNREACHABLE, "jp1" to 60L)
        )
        assertFalse(decision.shouldSwitch)
        assertEquals("us1", decision.targetProfile?.id)
    }

    @Test
    fun switchRule5CountryFallbackGlobalFallsBackWhenCountryIsDown() {
        val settings = VpnSettings(
            profiles = testProfiles(),
            activeProfileId = "jp1",
            switchRule = VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL,
            preferredCountryCode = "GB"
        )
        val allJpDown = mapOf(
            "jp1" to VpnServerSwitchEngine.DELAY_UNREACHABLE,
            "jp2" to VpnServerSwitchEngine.DELAY_UNREACHABLE,
            "us1" to 170L,
            "kr1" to 95L
        )
        val decision = VpnServerSwitchEngine.evaluateSwitchRule(settings, "jp1", allJpDown)
        assertTrue(decision.shouldSwitch)
        assertEquals("kr1", decision.targetProfile?.id)
    }

    @Test
    fun switchRule6SmartStickyPreventsFlappingWithinHysteresisMargin() {
        val settings = VpnSettings(
            profiles = testProfiles(),
            activeProfileId = "us1",
            switchRule = VpnServerSwitchRule.SMART_STICKY,
            hysteresisMarginMs = 40
        )
        // Only 25ms faster (< 40ms threshold) -> stay on us1
        val minorGain = VpnServerSwitchEngine.evaluateSwitchRule(
            settings,
            "us1",
            mapOf("us1" to 130L, "jp1" to 105L)
        )
        assertFalse(minorGain.shouldSwitch)
        assertEquals("us1", minorGain.targetProfile?.id)

        // 55ms faster (>= 40ms threshold) -> switch to jp1
        val majorGain = VpnServerSwitchEngine.evaluateSwitchRule(
            settings,
            "us1",
            mapOf("us1" to 160L, "jp1" to 105L)
        )
        assertTrue(majorGain.shouldSwitch)
        assertEquals("jp1", majorGain.targetProfile?.id)
    }

    @Test
    fun autoCheckIntervalSupportsNeverOnDisconnectAndPeriodicModes() {
        assertEquals(VpnAutoCheckInterval.NEVER, VpnAutoCheckInterval.fromMinutes(-2))
        assertTrue(VpnAutoCheckInterval.NEVER.isNever)
        assertFalse(VpnAutoCheckInterval.NEVER.isPeriodic)

        assertEquals(VpnAutoCheckInterval.ON_DISCONNECT_ONLY, VpnAutoCheckInterval.fromMinutes(-1))
        assertTrue(VpnAutoCheckInterval.ON_DISCONNECT_ONLY.isOnDisconnectOnly)
        assertFalse(VpnAutoCheckInterval.ON_DISCONNECT_ONLY.isPeriodic)

        // Legacy 0 migrates safely to 30m default
        assertEquals(VpnAutoCheckInterval.THIRTY_MIN, VpnAutoCheckInterval.fromMinutes(0))
        assertTrue(VpnAutoCheckInterval.TEN_MIN.isPeriodic)
        assertTrue(VpnAutoCheckInterval.SIX_HOURS.isPeriodic)
    }

    @Test
    fun probeConfigPreResolvesDomainWhilePreservingTlsSniAndXhttpHost() {
        val xhttpUri = "vless://11111111-2222-3333-4444-555555555555@alpha.example.net:443?type=xhttp&security=tls&sni=alpha.example.net&host=alpha.example.net&path=/xhttp#alpha-xhttp"
        val probeJson = XrayConfigBuilder.buildProbeConfigJson(xhttpUri, resolvedAddressOverride = "104.21.10.20")
        assertNotNull(probeJson)
        val out = JsonParser.parseString(probeJson).asJsonObject.getAsJsonArray("outbounds")[0].asJsonObject
        val settings = out.getAsJsonObject("settings")
        assertEquals("104.21.10.20", settings.get("address").asString)
        val stream = out.getAsJsonObject("streamSettings")
        assertEquals("alpha.example.net", stream.getAsJsonObject("tlsSettings").get("serverName").asString)
        assertEquals("alpha.example.net", stream.getAsJsonObject("xhttpSettings").get("host").asString)
    }

    @Test
    fun bypassLanAndCnRoutingIncludesQuicBlockCnBypassAndMuxDisabled() {
        val jsonStr = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = sampleRealityUri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_CN,
            adBlockEnabled = false,
            includeGeositeAds = true
        )
        val root = JsonParser.parseString(jsonStr).asJsonObject
        val proxyOut = root.getAsJsonArray("outbounds")[0].asJsonObject
        assertFalse("Xray 26.12 ignores the legacy mux block", proxyOut.has("mux"))
        assertFalse(proxyOut.getAsJsonObject("settings").has("multiplex"))
        val rulesStr = root.getAsJsonObject("routing").getAsJsonArray("rules").toString()
        assertTrue(rulesStr.contains("geoip:cn"))
        assertTrue(rulesStr.contains("geosite:cn"))
        assertTrue(rulesStr.contains("\"port\":\"443\""))
    }

    @Test
    fun bypassLanAndCnStillWorksWhenAdBlockIsDisabled() {
        val jsonStr = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = sampleRealityUri,
            routingMode = VpnRoutingMode.BYPASS_LAN_AND_CN,
            adBlockEnabled = false,
            includeGeositeAds = false,
            hasGeoData = true
        )
        val rulesStr = JsonParser.parseString(jsonStr).asJsonObject
            .getAsJsonObject("routing").getAsJsonArray("rules").toString()
        assertTrue("CN IP bypass must work even with AdBlock OFF", rulesStr.contains("geoip:cn"))
        assertTrue("CN domain bypass must work even with AdBlock OFF", rulesStr.contains("geosite:cn"))
        assertFalse("AdBlock category-ads-all must stay OFF when adBlockEnabled=false", rulesStr.contains("category-ads-all"))
    }

    @Test
    fun quickSettingsTileFormatsSubtitleAcrossStates() {
        val connected = VpnRuntimeSnapshot(
            state = VpnConnectionState.CONNECTED,
            activeProfileName = "🇩🇪 NL Amsterdam · delta (REALITY)",
            lastDelayMs = 118L
        )
        assertEquals("delta (REALITY) · 118ms", VpnQuickSettingsTileService.formatTileSubtitle(connected, ""))

        val disconnected = VpnRuntimeSnapshot(state = VpnConnectionState.DISCONNECTED)
        assertEquals("Off · golf (REALITY XHTTP)", VpnQuickSettingsTileService.formatTileSubtitle(disconnected, "🇬🇧 UK London · golf (REALITY XHTTP)"))
    }

    @Test
    fun bootReceiverOnlyAutoStartsWhenOptedInPermittedAndSynced() {
        val syncedSettings = VpnSettings(profiles = testProfiles(), autoConnectOnBoot = true)
        assertTrue(VpnBootReceiver.shouldAutoStartOnBoot(syncedSettings, vpnPermissionGranted = true))
        assertFalse(VpnBootReceiver.shouldAutoStartOnBoot(syncedSettings, vpnPermissionGranted = false))
        assertFalse(VpnBootReceiver.shouldAutoStartOnBoot(syncedSettings.copy(autoConnectOnBoot = false), vpnPermissionGranted = true))
        val unsyncedOnly = VpnSettings(
            profiles = listOf(VpnProfile(id = "empty", name = "Empty", vlessUri = "")),
            autoConnectOnBoot = true
        )
        assertFalse(VpnBootReceiver.shouldAutoStartOnBoot(unsyncedOnly, vpnPermissionGranted = true))
    }

    @Test
    fun subscriptionImporterParsesPlainBulkAndBase64PayloadsWithDeduplication() {
        val trojan = "trojan://secret@node-b.example.com:443?security=tls#%F0%9F%87%AC%F0%9F%87%A7%20Trojan"
        val plainPayload = "$sampleRealityUri\n\n$trojan\n$sampleRealityUri"
        val fromPlain = VpnSubscriptionImporter.parseSubscriptionPayload(plainPayload)
        assertEquals(2, fromPlain.size)
        assertEquals("GB", fromPlain[1].countryCode)

        val encoded = Base64.getEncoder().encodeToString(plainPayload.toByteArray(Charsets.UTF_8))
        val fromB64 = VpnSubscriptionImporter.parseSubscriptionPayload(encoded)
        assertEquals(2, fromB64.size)
    }

    @Test
    fun latencyHistoryStoreComputesUptimeAverageAndBestMsCleanly() {
        assertEquals(null, VpnLatencyHistoryStore.computeStats(emptyList()))
        val samples = listOf(
            VpnLatencySample(1000L, 120L),
            VpnLatencySample(2000L, 100L),
            VpnLatencySample(3000L, VpnServerSwitchEngine.DELAY_UNREACHABLE),
            VpnLatencySample(4000L, 140L)
        )
        val stats = VpnLatencyHistoryStore.computeStats(samples)
        assertNotNull(stats)
        assertEquals(4, stats?.sampleCount)
        assertEquals(3, stats?.successCount)
        assertEquals(75, stats?.uptimePercent)
        assertEquals(120L, stats?.avgMs)
        assertEquals(100L, stats?.bestMs)
        assertEquals(140L, stats?.latestMs)
    }

    @Test
    fun homeWidgetFormatsProtectedAndOffStatusesCleanly() {
        val connected = VpnRuntimeSnapshot(
            state = VpnConnectionState.CONNECTED,
            activeProfileName = "🇩🇪 NL Amsterdam · delta (REALITY)",
            lastDelayMs = 112L
        )
        assertEquals("VPN Protected" to "delta (REALITY) · 112ms", VpnStatusWidgetProvider.formatWidgetStatus(connected, ""))

        val off = VpnRuntimeSnapshot(state = VpnConnectionState.DISCONNECTED)
        assertEquals("VPN Off" to "delta (REALITY)", VpnStatusWidgetProvider.formatWidgetStatus(off, "🇩🇪 NL Amsterdam · delta (REALITY)"))
    }

    @Test
    fun sshCommandCatalogAndVpnSettingsSchemaVersionAreValid() {
        val cmd = com.opsdeck.app.model.SshCommandCatalog.extractXrayVlessUri("delta", "198.51.100.13", "example.net")
        assertTrue(cmd.contains("delta"))
        assertTrue(cmd.contains("198.51.100.13"))
        assertTrue(com.opsdeck.app.model.SshCommandCatalog.CERT_STATUS.contains("certbot certificates"))

        val encoded = com.opsdeck.app.model.FleetDataRepository.gson.toJson(VpnSettings(profiles = testProfiles()))
        assertTrue(encoded.contains("\"schemaVersion\":${VpnSettings.CURRENT_SCHEMA_VERSION}"))
    }

    @Test
    fun proxyOnlyAndCustomTunMtuGenerateExpectedXrayInbounds() {
        val tunJson = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = sampleRealityUri,
            enableTunInbound = true,
            tunMtu = 1280
        )
        val tunIn = JsonParser.parseString(tunJson).asJsonObject.getAsJsonArray("inbounds")[0].asJsonObject
        assertEquals("tun", tunIn.get("protocol").asString)
        assertEquals(1280, tunIn.getAsJsonObject("settings").get("mtu").asInt)

        val proxyJson = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = sampleRealityUri,
            enableTunInbound = false
        )
        val inbounds = JsonParser.parseString(proxyJson).asJsonObject.getAsJsonArray("inbounds")
        val protocols = (0 until inbounds.size()).map { inbounds[it].asJsonObject.get("protocol").asString }.toSet()
        assertFalse(protocols.contains("tun"))
        assertTrue(protocols.contains("socks"))
        assertTrue(protocols.contains("http"))
    }

    @Test
    fun qrCodeDecoderRoundTripsEncodedVlessUri() {
        val matrix = com.opsdeck.app.model.QrMatrixEncoder.encode(sampleRealityUri)
        assertNotNull(matrix)
        val grid = matrix ?: return
        val scale = 4
        val pad = 4
        val size = (grid.size + pad * 2) * scale
        val pixels = IntArray(size * size) { 0xFFFFFFFF.toInt() }
        for (r in grid.indices) {
            for (c in grid[r].indices) {
                if (grid[r][c]) {
                    for (dy in 0 until scale) {
                        for (dx in 0 until scale) {
                            val y = (r + pad) * scale + dy
                            val x = (c + pad) * scale + dx
                            pixels[y * size + x] = 0xFF000000.toInt()
                        }
                    }
                }
            }
        }
        val decoded = com.opsdeck.app.model.QrCodeDecoder.decodePixels(pixels, size, size)
        assertEquals(sampleRealityUri, decoded)
    }

    @Test
    fun v2rayNgStructuredFieldsRoundTripAndBuildXrayJson() {
        val pqv = "A".repeat(2603) // 1952 bytes, the size Xray asks for
        val cfg = ParsedVlessConfig(
            uuid = "00000000-0000-4000-8000-000000000305",
            address = "198.51.100.12",
            port = 443,
            network = "raw",
            security = "reality",
            sni = "www.example.com",
            fingerprint = "firefox",
            publicKey = "FakeRealityPublicKeyForUnitTestsOnly0000000",
            shortId = "0123456789abcdef",
            flow = "xtls-rprx-vision",
            path = "",
            hostHeader = "",
            serviceName = "",
            remark = "charlie-reality",
            protocol = "vless",
            encryption = "none",
            headerType = "none",
            spiderX = "/spider",
            mldsa65Verify = pqv,
            finalMaskJson = "{\"type\":\"none\"}"
        )
        val uri = XrayConfigBuilder.buildProxyUri(cfg)
        val reparsed = XrayConfigBuilder.parseProxyUri(uri)
        assertNotNull(reparsed)
        assertEquals("198.51.100.12", reparsed!!.address)
        assertEquals(443, reparsed.port)
        assertEquals("xtls-rprx-vision", reparsed.flow)
        assertEquals("firefox", reparsed.fingerprint)
        assertEquals("www.example.com", reparsed.sni)
        assertEquals("FakeRealityPublicKeyForUnitTestsOnly0000000", reparsed.publicKey)
        assertEquals("0123456789abcdef", reparsed.shortId)
        assertEquals("/spider", reparsed.spiderX)
        assertEquals(pqv, reparsed.mldsa65Verify)
        assertEquals("{\"type\":\"none\"}", reparsed.finalMaskJson)

        val xrayJson = XrayConfigBuilder.buildXrayConfigJson(uri)
        assertTrue(xrayJson.contains("\"spiderX\":\"/spider\""))
        assertTrue(xrayJson.contains("\"mldsa65Verify\":\"$pqv\""))
        assertTrue(xrayJson.contains("\"finalmask\""))
    }

    @Test
    fun bootReceiverAllowsProxyOnlyWithoutAndroidVpnPermission() {
        val synced = VpnProfile(
            id = "p1",
            name = "charlie",
            vlessUri = "vless://00000000-0000-4000-8000-000000000305@198.51.100.12:443?type=tcp&security=reality&sni=www.example.com&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000"
        )
        val proxyOnly = VpnSettings(
            profiles = listOf(synced),
            activeProfileId = "p1",
            autoConnectOnBoot = true,
            tunnelMode = VpnTunnelMode.PROXY_ONLY
        )
        assertTrue(VpnBootReceiver.shouldAutoStartOnBoot(proxyOnly, vpnPermissionGranted = false))
        val tunMode = proxyOnly.copy(tunnelMode = VpnTunnelMode.TUN_VPN)
        assertFalse(VpnBootReceiver.shouldAutoStartOnBoot(tunMode, vpnPermissionGranted = false))
    }

    @Test
    fun cdnOverrideReplacesDialAddressAndPortWhilePreservingSniAndHost() {
        val uri = "vless://00000000-0000-4000-8000-000000000305@echo.example.net:443?type=xhttp&security=tls&sni=echo.example.net&host=echo.example.net&path=/xhttp#echo"
        val json = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = uri,
            cdnAddressOverride = "104.18.12.34",
            cdnPortOverride = 2083
        )
        assertTrue(json.contains("\"address\":\"104.18.12.34\""))
        assertTrue(json.contains("\"port\":2083"))
        assertTrue(json.contains("\"serverName\":\"echo.example.net\""))
        assertTrue(json.contains("\"host\":\"echo.example.net\""))

        val probeJson = XrayConfigBuilder.buildProbeConfigJson(
            vlessUri = uri,
            cdnAddressOverride = "104.18.12.34",
            cdnPortOverride = 2083
        )
        assertNotNull(probeJson)
        assertTrue(probeJson!!.contains("\"address\":\"104.18.12.34\""))
        assertTrue(probeJson.contains("\"port\":2083"))
        assertTrue(probeJson.contains("\"serverName\":\"echo.example.net\""))
    }

    @Test
    fun cloudflareEdgeTesterSamplesValidOfficialIpsAndPorts() {
        val ips = CloudflareEdgeTester.sampleCandidateIps(12)
        assertEquals(12, ips.size)
        assertTrue(ips.all { it.split('.').size == 4 })
        assertTrue(CloudflareEdgeTester.CLOUDFLARE_HTTPS_PORTS.containsAll(listOf(443, 2053, 2083, 8443)))
    }

    @Test
    fun realitySniProbeResultFlagsTls13H2AsRecommended() {
        val good = RealitySniProbeResult("www.example.com", true, 42L, "TLSv1.3", "h2", "DigiCert")
        assertTrue(good.isRecommended)
        val oldTls = RealitySniProbeResult("old.example.com", true, 30L, "TLSv1.2", "h2", "Let's Encrypt")
        assertFalse(oldTls.isRecommended)
        val down = RealitySniProbeResult("blocked.example.com", false, -1L, "", "", error = "Timeout")
        assertFalse(down.isRecommended)
    }

    @Test
    fun updateXrayRealitySniBuildsSafeScriptAndRejectsInjection() {
        val cmd = com.opsdeck.app.model.SshCommandCatalog.updateXrayRealitySni("www.example.com")
        assertNotNull(cmd)
        assertTrue(cmd!!.contains("'www.example.com'"))
        assertTrue(cmd.contains("serverNames"))
        assertEquals(null, com.opsdeck.app.model.SshCommandCatalog.updateXrayRealitySni("bad;rm -rf /"))
        assertEquals(null, com.opsdeck.app.model.SshCommandCatalog.updateXrayRealitySni(""))
    }

    @Test
    fun replaceSniInUriUpdatesSniWhilePreservingRealityKeys() {
        val orig = "vless://00000000-0000-4000-8000-000000000305@198.51.100.12:443?type=tcp&security=reality&sni=www.example.com&fp=firefox&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&sid=0123456789abcdef&flow=xtls-rprx-vision#charlie-reality"
        val updated = RealitySniServerUpdater.replaceSniInUri(orig, "www.example.net")
        assertNotNull(updated)
        val parsed = XrayConfigBuilder.parseProxyUri(updated!!)
        assertNotNull(parsed)
        assertEquals("www.example.net", parsed!!.sni)
        assertEquals("FakeRealityPublicKeyForUnitTestsOnly0000000", parsed.publicKey)
        assertEquals("0123456789abcdef", parsed.shortId)
        assertEquals("xtls-rprx-vision", parsed.flow)
    }
}
