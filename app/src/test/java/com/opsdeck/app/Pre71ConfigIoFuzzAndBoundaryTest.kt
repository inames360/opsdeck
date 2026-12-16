package com.opsdeck.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.CanonicalJson
import com.opsdeck.app.config.ConfigFormat
import com.opsdeck.app.config.ConfigFormatException
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigParser
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.ImportMode
import com.opsdeck.app.model.AppContainer
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Fuzz & Boundary Hardening tests for 1.0.0-pre.71 (Cycle 8/30):
 * Adversarial JSON nesting, UTF-8 byte bounds, huge scientific notation,
 * wrong primitive types, null array elements, and NUL/control character rejection.
 */
@RunWith(RobolectricTestRunner::class)
class Pre71ConfigIoFuzzAndBoundaryTest {

    @Test
    fun canonicalJson_handlesHugeScientificNotationAndNonFiniteWithoutOom() {
        val hugePos = CanonicalJson.normalizeNumber("1e100000000")
        val hugeNeg = CanonicalJson.normalizeNumber("1e-100000000")
        assertTrue(hugePos.length < 32)
        assertTrue(hugeNeg.length < 32)
        assertEquals("\"NaN\"", CanonicalJson.normalizeNumber("NaN"))
        assertEquals("\"Infinity\"", CanonicalJson.normalizeNumber("Infinity"))

        val deepDoc = """{"format":"opsdeck-config","schemaVersion":2,"sections":{"ui":{"version":1,"data":{"a":${"[".repeat(40)}1${"]".repeat(40)}}}}}"""
        assertThrows(ConfigFormatException::class.java) {
            ConfigParser.parse(deepDoc, verifyChecksum = false)
        }
    }

    @Test
    fun utf8ByteLength_andOversizedStringsOrArrays_areRejectedCleanly() {
        // 4-byte emoji (🚀) counts as 4 UTF-8 bytes even though String.length == 2
        assertEquals(4, ConfigParser.utf8ByteLength("🚀"))
        assertEquals(6, ConfigParser.utf8ByteLength("中文"))

        val tooLongString = "a".repeat(ConfigFormat.MAX_STRING_CHARS + 1)
        val doc = """{"format":"opsdeck-config","schemaVersion":2,"sections":{"ui":{"version":1,"data":{"themeMode":"$tooLongString"}}}}"""
        assertThrows(ConfigFormatException::class.java) {
            ConfigParser.parse(doc, verifyChecksum = false)
        }
    }

    @Test
    fun adversarialTypesControlCharsAndNullArrayElements_failSafelyWithoutMutatingState() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = AppContainer.get(context).securityPreferences
        prefs.themeMode = "DARK"

        val badInputs = listOf(
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{"ui":{"version":true,"data":{}}}}""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{"ui":{"version":1,"data":[1,2,3]}}}""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{"fleet.nodes":{"version":1,"data":{"items":{}}}}}""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{"ui":{"version":1,"data":{"bad\u0000key":1}}}}""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{"fleet.nodes":{"version":1,"data":{"items":[{"hostname":"bad\u0000host","sshPort":22}]}}}}""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{"ssh.bookmarks":{"version":1,"data":{"items":[{"host":"bad\nhost","port":22}]}}}}""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{"ui":{"version":1,"data":{"themeMode":NaN}}}}"""
        )

        badInputs.forEach { raw ->
            assertThrows("Expected ConfigFormatException for: $raw", ConfigFormatException::class.java) {
                ConfigImporter.prepare(raw, password = null, verifyChecksum = false)
            }
        }
        assertEquals("DARK", prefs.themeMode)

        // Null elements inside arrays are filtered safely rather than throwing NPE
        val withNullItem = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 2,
              "sections": {
                "fleet.nodes": {
                  "version": 1,
                  "data": {
                    "items": [null, { "hostname": "safe-node", "publicIp": "203.0.113.5", "sshPort": 22, "sshUser": "ops" }]
                  }
                }
              }
            }
        """.trimIndent()
        val plan = ConfigImporter.prepare(withNullItem, password = null, verifyChecksum = false)
        val summary = ConfigImporter.apply(context, plan, mapOf(ConfigSection.FLEET_NODES to ImportMode.REPLACE))
        assertEquals(1, summary.applied.first().count)
        assertEquals("DARK", prefs.themeMode)
    }
}
