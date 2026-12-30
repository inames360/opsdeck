package com.opsdeck.app

import com.opsdeck.app.config.CanonicalJson
import com.opsdeck.app.config.ConfigEnvelope
import com.opsdeck.app.config.ConfigFormat
import com.opsdeck.app.config.ConfigJsonMerge
import com.opsdeck.app.config.ConfigMigrations
import com.opsdeck.app.config.ConfigParser
import com.opsdeck.app.config.StableIds
import com.opsdeck.app.domain.ComposeStackInfo
import com.opsdeck.app.domain.DockerComposeCommandBuilder
import com.opsdeck.app.model.Base64Compat
import com.opsdeck.app.model.BenchmarkRecord
import com.opsdeck.app.model.LogRedactor
import com.opsdeck.app.model.PasswordAead
import com.google.gson.JsonParser
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests exercising the 10 Android-independent modules migrated into `:core:common` in 1.0.0-pre.27.
 */
class CoreCommonExpandedTest {

    @Test
    fun base64Compat_roundTripsPayloads() {
        val raw = "OpsDeck:203.0.113.10/check?ok=1".toByteArray(Charsets.UTF_8)
        val encoded = Base64Compat.encodeToString(raw)
        assertArrayEquals(raw, Base64Compat.decode(encoded))
        assertEquals("OpsDeck:203.0.113.10/check?ok=1", Base64Compat.decodeToString(encoded))
    }

    @Test
    fun logRedactor_scrubsSecretsAndBearerTokens() {
        val sample = "Authorization: Bearer super-secret-token-12345 password=myPass99 vless://secret-uuid-99@203.0.113.10:443"
        val redacted = LogRedactor.redact(sample)
        assertFalse(redacted.contains("super-secret-token-12345"))
        assertFalse(redacted.contains("myPass99"))
        assertFalse(redacted.contains("secret-uuid-99"))
    }

    @Test
    fun logRedactor_masksIpv6AddressesAndMoreHostEndings() {
        assertEquals("connect [2001::x]:443", LogRedactor.redactForLog("connect [2001:db8::1]:443"))
        assertEquals("node:2001::x: refused", LogRedactor.redactForLog("node:2001:db8:1:2:3:4:5:6: refused"))
        assertEquals("route fd7a::x/48 via ::x.x.x.x", LogRedactor.redactForLog("route fd7a:115c:a1e0::/48 via ::ffff:198.51.100.7"))
        val keep = "at 12:34:56 on ::1 or :: from 02:00:00:aa:bb:cc, List::size in install.sh and geosite.dat"
        assertEquals(keep, LogRedactor.redactForLog(keep))
        listOf("cc", "tv", "ai").forEach { ending ->
            val out = LogRedactor.redactForLog("connect node-a.corp-lab.$ending:22")
            assertFalse(out, out.contains("corp-lab"))
            assertTrue(out, out.endsWith(".$ending:22"))
            assertEquals(out, LogRedactor.redactForLog(out))
        }
        // A long line of the same signs must not end the app
        assertTrue(LogRedactor.redactForLog("a:".repeat(50_000)).isNotEmpty())
    }

    @Test
    fun passwordAead_sealsOpensAndRejectsWrongPassword() {
        val plaintext = "sensitive-fleet-config".toByteArray(Charsets.UTF_8)
        val aad = "opsdeck-config-v1".toByteArray(Charsets.UTF_8)
        val sealed = PasswordAead.seal(plaintext, "correct-horse-battery", aad = aad, iterations = 1_000)
        assertArrayEquals(plaintext, PasswordAead.open(sealed, "correct-horse-battery", aad = aad, iterations = 1_000))

        var failed = false
        try {
            PasswordAead.open(sealed, "wrong-password", aad = aad, iterations = 1_000)
        } catch (_: AEADBadTagException) {
            failed = true
        }
        assertTrue("Wrong password must fail AEAD authentication", failed)
    }

    @Test
    fun canonicalJson_producesKeyOrderIndependentDigest() {
        val a = JsonParser.parseString("""{"b":1,"a":{"z":true,"m":[2,1]}}""")
        val b = JsonParser.parseString("""{"a":{"m":[2,1],"z":true},"b":1}""")
        assertEquals(CanonicalJson.write(a), CanonicalJson.write(b))
        assertEquals(CanonicalJson.sha256Hex(a), CanonicalJson.sha256Hex(b))
    }

    @Test
    fun configJsonMerge_replacesScalarAndMergesNestedObjects() {
        val existing = JsonParser.parseString("""{"a":1,"nested":{"keep":true,"x":1}}""")
        val incoming = JsonParser.parseString("""{"b":2,"nested":{"x":9}}""")
        val merged = ConfigJsonMerge.merge(existing, incoming).asJsonObject
        assertEquals(1, merged.get("a").asInt)
        assertEquals(2, merged.get("b").asInt)
        assertTrue(merged.getAsJsonObject("nested").get("keep").asBoolean)
        assertEquals(9, merged.getAsJsonObject("nested").get("x").asInt)
    }

    @Test
    fun configJsonMerge_keepsTwoRulesOfOneFileThatShareALabel() {
        fun rules(vararg hosts: String) = JsonParser.parseString(
            hosts.joinToString(",", "{\"rules\":[", "]}") { """{"label":"Web UI","remotePort":80,"hostnames":["$it"]}""" }
        )
        fun hostsOf(merged: com.google.gson.JsonElement) =
            merged.asJsonObject.getAsJsonArray("rules").map { it.asJsonObject.getAsJsonArray("hostnames")[0].asString }
        assertEquals(listOf("a", "b"), hostsOf(ConfigJsonMerge.merge(JsonParser.parseString("{\"rules\":[]}"), rules("a", "b"))))
        assertEquals("the same file again", listOf("a", "b"), hostsOf(ConfigJsonMerge.merge(rules("a", "b"), rules("a", "b"))))
        assertEquals("in another order", setOf("a", "b"), hostsOf(ConfigJsonMerge.merge(rules("a", "b"), rules("b", "a"))).toSet())
        assertEquals("one changed rule still replaces the old one", listOf("c"), hostsOf(ConfigJsonMerge.merge(rules("a"), rules("c"))))
        val nodes = JsonParser.parseString("""{"nodes":[{"hostname":"a","port":1},{"hostname":"A","port":2}]}""")
        val merged = ConfigJsonMerge.merge(JsonParser.parseString("{\"nodes\":[]}"), nodes).asJsonObject.getAsJsonArray("nodes")
        assertEquals("a name is still unique", 1, merged.size())
    }

    @Test
    fun configEnvelopeAndMigrations_roundTripAndPreserveSchemaVersion() {
        assertEquals(2, ConfigFormat.SCHEMA_VERSION)
        val nodeUuid = StableIds.forNode("edge-tyo-1")
        assertTrue(StableIds.isUuid(nodeUuid))
        assertEquals(nodeUuid, StableIds.forNode("  EDGE-TYO-1 "))

        val base = ConfigEnvelope(
            appVersion = "1.0.0-pre.27",
            exportedAt = "2026-12-04T00:00:00Z",
            sections = com.google.gson.JsonObject()
        )
        val env = base.copy(checksum = base.computeChecksum())
        val json = env.toJson()
        val parsed = ConfigParser.parse(json, verifyChecksum = true).envelope
        val migrated = ConfigMigrations.migrate(parsed)
        assertEquals(ConfigFormat.SCHEMA_VERSION, migrated.envelope.schemaVersion)
    }

    @Test
    fun dockerComposeCommandBuilder_quotesProjectPathsSafely() {
        val stack = ComposeStackInfo(
            name = "edge-stack",
            status = "running(2)",
            configFiles = "/opt/my stack/docker-compose.yml"
        )
        val cmd = DockerComposeCommandBuilder.buildRestartCommand(stack)
        assertTrue(cmd.contains("'/opt/my stack/docker-compose.yml'"))
        assertTrue(cmd.contains("restart"))
    }

    @Test
    fun benchmarkRecord_retainsThroughputAndLatencyFields() {
        val rec = BenchmarkRecord(
            timestamp = 1_700_000_000_000L,
            appToServerMbps = 185.5,
            serverToAppMbps = 310.2,
            pingMs = 28,
            hopCount = 7,
            city = "Tokyo"
        )
        assertEquals("Tokyo", rec.city)
        assertNotEquals(0.0, rec.appToServerMbps, 0.0)
    }
}
