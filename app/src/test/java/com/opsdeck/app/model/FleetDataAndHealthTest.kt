package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.opsdeck.app.ops.AlertKind

class FleetDataAndHealthTest {
    @Test
    fun `dns mismatch is not counted as a match`() {
        val node = FleetDataRepository.getInitialNodes().first().copy(
            cloudflareDns = CloudflareDnsInfo(status = "mismatch", record = "host.example")
        )

        assertEquals(0, FleetDataRepository.calculateKpi(listOf(node)).dnsMatches)
    }

    @Test
    fun `dns record pointing at another ip is not a match and raises an alert`() {
        val node = FleetDataRepository.getInitialNodes().first().copy(
            cloudflareDns = CloudflareDnsInfo(status = "mismatch (203.0.113.4)", record = "alpha.example.net", dnsIp = "203.0.113.4")
        )

        assertEquals(0, FleetDataRepository.calculateKpi(listOf(node)).dnsMatches)
        assertTrue(
            FleetHealthMonitor.generateAlerts(listOf(node))
                .any { it.id == "dns_${node.hostname}" && it.description.contains("203.0.113.4") }
        )
    }

    @Test
    fun `legacy resolved status from older cache is no longer counted as verified`() {
        assertFalse(CloudflareDnsInfo(status = "resolved (9.9.9.9)", record = "x.example.net").isVerifiedMatch)
        assertTrue(CloudflareDnsInfo(status = "match", record = "x.example.net").isVerifiedMatch)
    }

    @Test
    fun `cached node json missing newer fields is repaired instead of crashing`() {
        val legacyJson = """{"hostname":"legacy1","tailscaleIp":"100.1.1.1","publicIp":"1.1.1.1","region":"eu-frankfurt-1"}"""
        val decoded = com.google.gson.Gson().fromJson(legacyJson, FleetNode::class.java)

        val repaired = FleetDataRepository.sanitizeDecodedNode(decoded)

        assertNotNull(repaired)
        repaired!!
        assertEquals("legacy1", repaired.hostname)
        assertEquals(22, repaired.sshPort)
        assertTrue(repaired.containers.isEmpty())
        assertTrue(repaired.services.isEmpty())
        assertTrue(repaired.roles.isEmpty())
        assertEquals("missing", repaired.cloudflareDns.status)
        assertEquals("unprobed", repaired.status)
        // Previously these reads threw NullPointerException on launch
        assertTrue(FleetHealthMonitor.generateAlerts(listOf(repaired)).isNotEmpty())
        assertEquals(1, FleetDataRepository.calculateKpi(listOf(repaired)).totalNodes)
    }

    @Test
    fun `cached entry without hostname is dropped`() {
        val decoded = com.google.gson.Gson().fromJson("""{"publicIp":"1.1.1.1"}""", FleetNode::class.java)
        assertNull(FleetDataRepository.sanitizeDecodedNode(decoded))
    }

    @Test
    fun `unknown memory availability does not trigger low memory alert`() {
        val node = FleetDataRepository.getInitialNodes().first()

        assertFalse(
            FleetHealthMonitor.generateAlerts(listOf(node))
                .any { it.kind == AlertKind.MEMORY }
        )
    }

    @Test
    fun `measured low memory still triggers a low memory alert`() {
        val node = FleetDataRepository.getInitialNodes().first().copy(
            resources = NodeResources(memoryAvailableMb = 50)
        )

        assertTrue(
            FleetHealthMonitor.generateAlerts(listOf(node))
                .any { it.kind == AlertKind.MEMORY }
        )
    }

    @Test
    fun `parseCloudflareDnsRecordsJson handles nested objects, escaped quotes, empty arrays, and malformed JSON`() {
        val complexJson = """
            {
              "success": true,
              "result": [
                {
                  "id": "rec-1",
                  "comment": "edge \"primary\" node",
                  "meta": { "name": "nested-meta-name-must-be-ignored", "auto_added": false },
                  "name": "CHARLIE.example.net",
                  "content": "198.51.100.12"
                },
                {
                  "id": "rec-2",
                  "settings": { "ipv4_only": true },
                  "name": "golf.example.net",
                  "content": "198.51.100.16"
                }
              ]
            }
        """.trimIndent()
        val parsed = FleetDataRepository.parseCloudflareDnsRecordsJson(complexJson)
        assertEquals(mapOf("charlie.example.net" to "198.51.100.12", "golf.example.net" to "198.51.100.16"), parsed)

        assertTrue(FleetDataRepository.parseCloudflareDnsRecordsJson("""{"result":[]}""").isEmpty())
        assertTrue(FleetDataRepository.parseCloudflareDnsRecordsJson("{malformed json").isEmpty())
        assertTrue(FleetDataRepository.parseCloudflareDnsRecordsJson("").isEmpty())
        assertTrue(FleetDataRepository.parseCloudflareDnsRecordsJson(null).isEmpty())
    }

    @Test
    fun `AiGatewayProbeEngine JSON parsers handle nested objects, escaped quotes, empty arrays, and malformed JSON`() {
        val openAiJson = """
            {
              "object": "list",
              "data": [
                {
                  "id": "gpt-4o",
                  "description": "flagship \"omni\" model",
                  "permission": [{ "id": "modelperm-nested-must-be-ignored" }]
                },
                {
                  "id": "claude-3-5-sonnet",
                  "model_info": { "id": "nested-info-id-ignored" }
                }
              ]
            }
        """.trimIndent()
        assertEquals(listOf("gpt-4o", "claude-3-5-sonnet"), AiGatewayProbeEngine.parseOpenAiModelIdsJson(openAiJson))
        assertTrue(AiGatewayProbeEngine.parseOpenAiModelIdsJson("""{"data":[]}""").isEmpty())
        assertTrue(AiGatewayProbeEngine.parseOpenAiModelIdsJson("{truncated").isEmpty())
        assertTrue(AiGatewayProbeEngine.parseOpenAiModelIdsJson(null).isEmpty())

        val ollamaJson = """
            {
              "models": [
                {
                  "name": "qwen2.5:14b",
                  "details": { "family": "qwen2 \"instruct\"", "name": "nested-detail-ignored" }
                },
                {
                  "name": "llama3.1:8b",
                  "details": { "parameter_size": "8B" }
                }
              ]
            }
        """.trimIndent()
        assertEquals(listOf("qwen2.5:14b", "llama3.1:8b"), AiGatewayProbeEngine.parseOllamaModelNamesJson(ollamaJson))
        assertTrue(AiGatewayProbeEngine.parseOllamaModelNamesJson("""{"models":[]}""").isEmpty())
        assertTrue(AiGatewayProbeEngine.parseOllamaModelNamesJson("not-json").isEmpty())
        assertTrue(AiGatewayProbeEngine.parseOllamaModelNamesJson(null).isEmpty())
    }

    @Test
    fun `RealNetworkProbeEngine parseLocalIpInfoJson handles nested objects, escaped quotes, and malformed JSON`() {
        val ipApiJson = """
            {
              "meta": { "city": "NestedIgnoredCity" },
              "city": "Frankfurt",
              "isp": "Cox \"Gigablast\" Communications"
            }
        """.trimIndent()
        assertEquals(
            "Frankfurt" to "Cox \"Gigablast\" Communications",
            RealNetworkProbeEngine.parseLocalIpInfoJson(ipApiJson)
        )
        assertEquals("Unknown City" to "Unknown ISP", RealNetworkProbeEngine.parseLocalIpInfoJson("{}"))
        assertEquals("Unknown City" to "Unknown ISP", RealNetworkProbeEngine.parseLocalIpInfoJson("[]"))
        assertEquals("Unknown City" to "Unknown ISP", RealNetworkProbeEngine.parseLocalIpInfoJson("{malformed"))
        assertEquals("Unknown City" to "Unknown ISP", RealNetworkProbeEngine.parseLocalIpInfoJson(null))
    }

    @Test
    fun `isBuiltInNode protects every catalog node and identifies custom hosts`() {
        val builtInHosts = listOf("alpha", "bravo", "charlie", "delta", "golf")
        builtInHosts.forEach { host ->
            assertTrue("Expected $host to be protected as built-in", FleetDataRepository.isBuiltInNode(host))
            assertTrue("Expected uppercase $host to be protected as built-in", FleetDataRepository.isBuiltInNode(host.uppercase()))
        }
        assertFalse(FleetDataRepository.isBuiltInNode("custom-lab-1"))
        assertFalse(FleetDataRepository.isBuiltInNode(""))
        assertFalse(FleetDataRepository.isBuiltInNode(null))
    }

    @Test
    fun `delta GCP VLESS-REALITY node is present with configured region grouping and RTT sanity floor`() {
        val delta = FleetDataRepository.getInitialNodes().find { it.hostname == "delta" }
        assertNotNull("Expected delta node in initial fleet", delta)
        assertEquals("100.64.1.4", delta!!.tailscaleIp)
        assertEquals("198.51.100.13", delta.publicIp)
        assertEquals(22, delta.sshPort)
        assertEquals("NL", delta.regionShortCode)
        assertEquals("🇳🇱 NL (GCP)", delta.regionDisplayName)
        assertEquals("gcp-e2-micro", delta.provider)
        assertFalse(RealNetworkProbeEngine.validatePingSanity(delta, 3L, "Tailscale", "100.64.1.4"))
        assertTrue(RealNetworkProbeEngine.validatePingSanity(delta, 95L, "Tailscale", "100.64.1.4"))
    }

    @Test
    fun `foreground fleet refresh bounds concurrent SSH probes to eight`() {
        assertEquals(8, FleetDataRepository.MAX_CONCURRENT_FOREGROUND_PROBES)
    }

    @Test
    fun `sanitizeDecodedNode guards null ufw fields and parseOciMeta handles JsonNull`() {
        val legacyJson = """{"hostname":"delta","resources":{"diskFree":"10G","uptime":"2d"}}"""
        val decoded = FleetDataRepository.gson.fromJson(legacyJson, FleetNode::class.java)
        val repaired = FleetDataRepository.sanitizeDecodedNode(decoded)
        assertNotNull(repaired)
        assertEquals("Inactive", repaired?.resources?.ufwStatus)
        assertEquals(0, repaired?.resources?.ufwRules?.size ?: 0)
        assertEquals("", repaired?.ociCloudInfo?.shape)

        val nullOci = FleetDataRepository.parseOciMeta("""{"shape":null,"availabilityDomain":"AD-1","shapeConfig":{"networkingBandwidthInGbps":null},"systemTags":{"orcl-cloud":null}}""")
        assertEquals("", nullOci.shape)
        assertEquals("AD-1", nullOci.availabilityDomain)
        assertEquals(-1.0, nullOci.bandwidthGbps, 0.001)
    }

    @Test
    fun `nodeTelemetryParser parses UFW status and rules cleanly`() {
        val parsed = NodeTelemetryParser.parseUfwStatus("Status: active; 2222/tcp ALLOW Anywhere; 443/tcp ALLOW Anywhere")
        assertNotNull(parsed)
        assertEquals("Active", parsed?.first)
        assertEquals(2, parsed?.second?.size)
        assertEquals(null, NodeTelemetryParser.parseUfwStatus("   "))
    }

    @Test
    fun streamingUtf8DecoderHandlesSplitMultiByteCjkAndBoxDrawing() {
        val original = "中文測試 ┌──┐ 🚀 OK"
        val raw = original.toByteArray(Charsets.UTF_8)
        val decoder = SshEngine.StreamingUtf8Decoder()
        val sb = StringBuilder()
        // Feed 1 byte at a time to stress-test multi-byte UTF-8 boundaries
        for (i in raw.indices) {
            sb.append(decoder.decode(raw, i, 1))
        }
        sb.append(decoder.flush())
        assertEquals(original, sb.toString())
    }

    @Test
    fun shellQuoteSafelyEscapesQuotesAndMetacharacters() {
        val quoted = SshCommandCatalog.shellQuote("us'max;rm -rf /")
        assertEquals("'us'\\''max;rm -rf /'", quoted)
    }

    @Test
    fun ufwParserReturnsUnknownInsteadOfActiveWhenStatusMissing() {
        val parsed = NodeTelemetryParser.parseUfwStatus("22/tcp ALLOW Anywhere")
        assertNotNull(parsed)
        assertEquals("Unknown", parsed!!.first)
    }

    @Test
    fun healthMonitorScalesLoadThresholdByCpuCores() {
        val fourCoreNode = FleetNode(
            hostname = "charlie",
            status = "online",
            resources = NodeResources(load = 1.2, cpuPercent = -1.0, cpuCores = 4)
        )
        val alerts = FleetHealthMonitor.generateAlerts(listOf(fourCoreNode))
        assertTrue("1.2 load on 4-core CPU should not fire alert", alerts.none { it.id == "cpu_charlie" })

        val overloaded = fourCoreNode.copy(resources = fourCoreNode.resources.copy(load = 4.0))
        val overloadedAlerts = FleetHealthMonitor.generateAlerts(listOf(overloaded))
        assertTrue("4.0 load on 4-core CPU should fire alert", overloadedAlerts.any { it.id == "cpu_charlie" })
    }

    @Test
    fun cloudflareTotalPagesParserReadsResultInfo() {
        val json = "{\"result\":[],\"result_info\":{\"page\":1,\"total_pages\":3}}"
        assertEquals(3, CloudflareDnsClient.parseTotalPages(json))
        assertEquals(1, CloudflareDnsClient.parseTotalPages("{}"))
    }

    @Test
    fun sshCommandResultMapsSuccessAndErrorsCleanly() {
        val ok = SshCommandResult(exitCode = 0, stdout = "active", stderr = "")
        assertTrue(ok.isSuccess)
        assertEquals("active", ok.toLegacyString())

        val fail = SshCommandResult(exitCode = 1, stdout = "", stderr = "permission denied")
        assertFalse(fail.isSuccess)
        assertTrue(fail.toLegacyString().startsWith("ERROR:"))
    }

    @Test
    fun fleetNodeCopyProducesImmutableSnapshotWithoutMutatingOriginal() {
        val original = FleetNode(hostname = "charlie", status = "unprobed", networkSpeed = NodeNetworkSpeed(pingMs = -1))
        val updated = original.copy(status = "online", networkSpeed = original.networkSpeed.copy(pingMs = 42))
        assertEquals("unprobed", original.status)
        assertEquals(-1, original.networkSpeed.pingMs)
        assertEquals("online", updated.status)
        assertEquals(42, updated.networkSpeed.pingMs)
    }

    @Test
    fun fleetInventoryJsonExportImportRoundTripsCustomNodes() {
        val sample = listOf(
            FleetNode(
                hostname = "web-1",
                tailscaleIp = "100.64.4.8",
                publicIp = "203.0.113.4",
                region = "ap-singapore-1",
                sshPort = 2222,
                sshUser = "admin",
                roles = listOf("vless-reality-docker-xray"),
                provider = "custom"
            )
        )
        val json = FleetInventory.exportFleetJson(sample)
        val imported = FleetInventory.importFleetJson(json).getOrThrow()
        assertEquals(1, imported.size)
        assertEquals("web-1", imported.first().hostname)
        assertEquals("203.0.113.4", imported.first().publicIp)
        assertEquals(2222, imported.first().sshPort)
    }

    @Test
    fun fakeSshCommandRunnerSupportsUnitTestingWithoutSockets() = kotlinx.coroutines.runBlocking {
        val fake = object : SshCommandRunner {
            override suspend fun run(
                node: FleetNode,
                command: String,
                timeoutMs: Long,
                context: android.content.Context?,
                idempotent: Boolean
            ): SshCommandResult = SshCommandResult(0, "ok:${node.hostname}:$command", "")
        }
        val res = fake.run(FleetNode(hostname = "charlie"), "uptime")
        assertTrue(res.isSuccess)
        assertEquals("ok:charlie:uptime", res.stdout)
    }
}
