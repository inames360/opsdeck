package com.opsdeck.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.ConfigExporter
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigParser
import com.opsdeck.app.config.ConfigResidue
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.ImportMode
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for 1.0.0-pre.65 (Cycle 2/30):
 * Lossless Forward-Compat Unknown Field & List-Item Residue.
 */
@RunWith(RobolectricTestRunner::class)
class Pre65ForwardCompatResidueTest {

    @Test
    fun configResidue_matchesListItemsCaseInsensitivelyAndAcrossBookmarksAndPrefixes() {
        val incoming = JsonParser.parseString(
            """
            {
              "items": [
                { "user": "Admin", "host": "203.0.113.50", "port": 2222, "jumpHost": "bastion-1" }
              ]
            }
            """.trimIndent()
        )
        val residue = ConfigResidue.extract(ConfigSection.SSH_BOOKMARKS, incoming)
        assertNotNull(residue)

        // Exported item has different casing and includes a newly generated uuid
        val exported = JsonParser.parseString(
            """
            {
              "items": [
                { "uuid": "generated-uuid-1", "user": "admin", "host": "203.0.113.50", "port": 2222 }
              ]
            }
            """.trimIndent()
        )
        val restored = ConfigResidue.restore(exported, residue).asJsonObject
        val item = restored.getAsJsonArray("items")[0].asJsonObject
        assertEquals("bastion-1", item.get("jumpHost").asString)

        // PrefixShortCode in regionRules
        val regionIn = JsonParser.parseString(
            """{"triagePrefixes":[{"prefix":"EDGE","shortCode":"ED","colorHint":"cyan"}]}"""
        )
        val regionResidue = ConfigResidue.extract(ConfigSection.REGION_RULES, regionIn)
        assertNotNull(regionResidue)
        val regionOut = JsonParser.parseString(
            """{"triagePrefixes":[{"prefix":"edge","shortCode":"ED"}]}"""
        )
        val regionRestored = ConfigResidue.restore(regionOut, regionResidue).asJsonObject
        assertEquals(
            "cyan",
            regionRestored.getAsJsonArray("triagePrefixes")[0].asJsonObject.get("colorHint").asString
        )
    }

    @Test
    fun fullImportThenExport_losslesslyPreservesFutureWrapperVersionUnknownSectionsAndItemFields() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val futureJson = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 99,
              "minReaderVersion": 2,
              "appVersion": "9.9.0",
              "exportedAt": "2026-12-07T00:00:00Z",
              "futureTopFlag": "keep-me",
              "extensions": { "org.example": { "enabled": true } },
              "sections": {
                "ui": {
                  "version": 4,
                  "writerTag": "next-gen",
                  "data": {
                    "themeMode": "DARK",
                    "liveRefreshSeconds": 0,
                    "terminalFontSizeSp": 13,
                    "compactDensity": true
                  }
                },
                "fleet.nodes": {
                  "version": 1,
                  "data": {
                    "items": [
                      {
                        "uuid": "11111111-1111-1111-1111-111111111111",
                        "hostname": "alpha-edge",
                        "publicIp": "198.51.100.10",
                        "sshPort": 22,
                        "sshUser": "root",
                        "rackUnit": "U14"
                      }
                    ]
                  }
                },
                "future.telemetry": {
                  "version": 1,
                  "data": { "sampleRateHz": 5 }
                }
              }
            }
        """.trimIndent()

        val plan = ConfigImporter.prepare(futureJson, password = null)
        ConfigImporter.apply(
            context,
            plan,
            mapOf(
                ConfigSection.UI to ImportMode.REPLACE,
                ConfigSection.FLEET_NODES to ImportMode.REPLACE
            )
        )

        val reExportedJson = ConfigExporter.export(context)
        val reParsed = ConfigParser.parse(reExportedJson).envelope

        // Top-level unknown field + extensions + unknown section
        assertEquals("keep-me", reParsed.unknownEnvelopeFields.get("futureTopFlag").asString)
        assertTrue(reParsed.extensions.getAsJsonObject("org.example").get("enabled").asBoolean)
        assertEquals(5, reParsed.sectionData("future.telemetry")?.asJsonObject?.get("sampleRateHz")?.asInt)

        // Future section version + wrapper metadata + unknown data field
        val uiWrapper = reParsed.sections.getAsJsonObject("ui")
        assertEquals(4, uiWrapper.get("version").asInt)
        assertEquals("next-gen", uiWrapper.get("writerTag").asString)
        assertTrue(uiWrapper.getAsJsonObject("data").get("compactDensity").asBoolean)

        // List-item unknown field preserved by uuid
        val alphaNode = reParsed.sectionData("fleet.nodes")?.asJsonObject
            ?.getAsJsonArray("items")?.firstOrNull {
                it.asJsonObject.get("hostname").asString == "alpha-edge"
            }?.asJsonObject
        assertNotNull(alphaNode)
        assertEquals("U14", alphaNode?.get("rackUnit")?.asString)
    }
}
