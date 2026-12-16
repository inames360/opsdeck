package com.opsdeck.app.model

import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure-JVM unit tests for 1.0.0-pre.19 structured observability JSON export in [SafeLog].
 */
class Pre19StructuredObservabilityTest {

    @Before
    fun setUp() {
        SafeLog.clearForTests()
    }

    @After
    fun tearDown() {
        SafeLog.clearForTests()
    }

    @Test
    fun exportStructuredJson_emitsValidSchemaCountsAndMetadata() {
        SafeLog.i("VpnService", "Connected to golf")
        SafeLog.w("SshEngine", "Retry attempt 1")
        SafeLog.e("Keystore", "Init error")

        val rawJson = SafeLog.exportStructuredJson(
            appVersion = "1.0.0-pre.19",
            routingMode = "dual",
            nowMs = 1_750_000_000_000L
        )
        val root = JsonParser.parseString(rawJson).asJsonObject
        assertEquals(1, root.get("schemaVersion").asInt)
        assertEquals("1.0.0-pre.19", root.get("appVersion").asString)
        assertEquals(1_750_000_000_000L, root.get("generatedAtMs").asLong)
        assertEquals("dual", root.get("routingMode").asString)
        assertEquals(3, root.get("entryCount").asInt)

        val counts = root.getAsJsonObject("levelCounts")
        assertEquals(1, counts.get("INFO").asInt)
        assertEquals(1, counts.get("WARN").asInt)
        assertEquals(1, counts.get("ERROR").asInt)
        assertEquals(0, counts.get("CRASH").asInt)

        val entries = root.getAsJsonArray("entries")
        assertEquals(3, entries.size())
        assertEquals("VpnService", entries[0].asJsonObject.get("tag").asString)
    }

    @Test
    fun exportStructuredJson_redactsSensitiveTokens() {
        SafeLog.w("Auth", "Authorization: Bearer super_secret_token_9876543210")
        val rawJson = SafeLog.exportStructuredJson(appVersion = "1.0.0-pre.19", routingMode = "public")
        assertFalse("Raw bearer token must be redacted", rawJson.contains("super_secret_token_9876543210"))
        assertTrue("Valid JSON object expected", JsonParser.parseString(rawJson).isJsonObject)
    }

    @Test
    fun exportStructuredJson_handlesEmptyBufferCleanly() {
        val rawJson = SafeLog.exportStructuredJson(appVersion = "1.0.0-pre.19", routingMode = "tailscale")
        val root = JsonParser.parseString(rawJson).asJsonObject
        assertEquals(0, root.get("entryCount").asInt)
        assertEquals(0, root.getAsJsonArray("entries").size())
    }
}
