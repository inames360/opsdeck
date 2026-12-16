package com.opsdeck.app

import com.opsdeck.app.config.ConfigFormat
import com.opsdeck.app.config.ConfigFormatException
import com.opsdeck.app.config.ConfigMigrations
import com.opsdeck.app.config.ConfigParser
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.SectionMigrations
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for 1.0.0-pre.64 (Cycle 1/30):
 * Config Schema & Per-Section Migration Registry (`core:common`).
 */
class Pre64ConfigSchemaMigrationTest {

    @Test
    fun configMigrations_defaultsOmittedSectionVersionTo1_andParserHandlesFutureSchemas() {
        val sections = JsonParser.parseString(
            """{"ui":{"data":{"themeMode":"dark"}}}"""
        ).asJsonObject
        val envelope = com.opsdeck.app.config.ConfigEnvelope(
            schemaVersion = 2,
            sections = sections
        )
        assertEquals(null, envelope.sectionVersion("ui"))
        val migrated = ConfigMigrations.migrate(envelope)
        assertEquals(1, migrated.envelope.sectionVersion("ui"))
        assertEquals("DARK", migrated.envelope.sectionData("ui")?.asJsonObject?.get("themeMode")?.asString)

        // Future schemaVersion with compatible minReaderVersion -> non-fatal warning
        val futureCompat = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 99,
              "minReaderVersion": 2,
              "sections": {
                "ui": {
                  "version": 99,
                  "data": { "themeMode": "LIGHT", "futureFlag": true }
                }
              }
            }
        """.trimIndent()
        val futureParsed = ConfigParser.parse(futureCompat, verifyChecksum = false)
        assertTrue(futureParsed.warnings.any { it.contains("schema v99") })
        assertTrue(futureParsed.warnings.any { it.contains("Section 'ui' v99") })

        // Future minReaderVersion -> clear ConfigFormatException
        val incompatible = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 99,
              "minReaderVersion": 99,
              "sections": {}
            }
        """.trimIndent()
        var rejected = false
        try {
            ConfigParser.parse(incompatible, verifyChecksum = false)
        } catch (e: ConfigFormatException) {
            rejected = e.message?.contains("update", ignoreCase = true) == true
        }
        assertTrue("minReaderVersion > SCHEMA_VERSION must fail with upgrade message", rejected)
    }

    @Test
    fun sectionMigrations_upgradesMultiStepAndNormalizesLegacyAliasesAndEnums() {
        val v0Data = JsonParser.parseString(
            """{"connMode":"AUTO","sshIdleTimeoutMinutes":45}"""
        ).asJsonObject
        val sshOutcome = SectionMigrations.migrate(ConfigSection.SSH_SETTINGS.key, fromVersion = 0, data = v0Data)
        assertEquals(1, sshOutcome.version)
        assertTrue(sshOutcome.applied.contains("ssh.settings:v0->v1"))
        assertEquals("dual", sshOutcome.data.get("routingMode").asString)
        assertEquals(45, sshOutcome.data.get("idleTimeoutMinutes").asInt)

        // Multi-step custom chain v1 -> v2 -> v3
        val steps = listOf(
            SectionMigrations.Step("ui", 1, 2) { o -> o.apply { addProperty("step2", true) } },
            SectionMigrations.Step("ui", 2, 3) { o -> o.apply { addProperty("step3", "done") } }
        )
        val uiObj = JsonParser.parseString("""{"themeMode":"light","fontSize":14}""").asJsonObject
        val multi = SectionMigrations.migrate("ui", fromVersion = 1, data = uiObj, targetVersion = 3, customSteps = steps)
        assertEquals(3, multi.version)
        assertEquals(listOf("ui:v1->v2", "ui:v2->v3"), multi.applied)
        assertEquals("LIGHT", multi.data.get("themeMode").asString)
        assertEquals(14, multi.data.get("terminalFontSizeSp").asInt)
        assertTrue(multi.data.get("step2").asBoolean)
        assertEquals("done", multi.data.get("step3").asString)

        // Missing optional sub-objects in VPN & hostOverrides enum normalization
        val vpnObj = JsonParser.parseString(
            """{"profiles":[{"id":"p1","routingModeOverride":"global"}]}"""
        ).asJsonObject
        val vpnNorm = SectionMigrations.normalizeSectionData(ConfigSection.VPN.key, vpnObj)
        assertTrue(vpnNorm.get("settings").isJsonObject)
        assertEquals(
            "GLOBAL_NO_ROUTING",
            vpnNorm.getAsJsonArray("profiles")[0].asJsonObject.get("routingModeOverride").asString
        )

        val overridesObj = JsonParser.parseString(
            """{"items":[{"hostname":"n1","authMode":"KEY_ONLY"}]}"""
        ).asJsonObject
        val overridesNorm = SectionMigrations.normalizeSectionData(ConfigSection.SSH_HOST_OVERRIDES.key, overridesObj)
        assertEquals(
            "key",
            overridesNorm.getAsJsonArray("items")[0].asJsonObject.get("authMode").asString
        )
    }

    @Test
    fun configMigrations_migrate_runsEnvelopeAndSectionStepsAndRecomputesChecksum() {
        val rawV1 = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 1,
              "sections": {
                "fleet.nodes": {
                  "version": 0,
                  "data": {
                    "items": [
                      { "hostname": "node-a", "sshAuthMode": "PASSWORD_ONLY", "oci": null }
                    ]
                  }
                },
                "sync": {
                  "version": 1,
                  "data": { "periodicSyncIntervalMinutes": 30, "periodicSyncWifiOnly": true }
                }
              }
            }
        """.trimIndent()
        val env = ConfigParser.parse(rawV1, verifyChecksum = false).envelope
        val res = ConfigMigrations.migrate(env)
        assertEquals(ConfigFormat.SCHEMA_VERSION, res.envelope.schemaVersion)
        assertTrue(res.applied.contains("v1 -> v2"))
        assertTrue(res.applied.contains("fleet.nodes:v0->v1"))
        assertEquals(res.envelope.computeChecksum(), res.envelope.checksum)

        val fleetObj = res.envelope.sectionData(ConfigSection.FLEET_NODES.key)?.asJsonObject ?: error("missing fleet.nodes")
        val nodeItem = fleetObj.getAsJsonArray("items")[0].asJsonObject
        assertTrue(nodeItem.get("uuid").asString.isNotBlank())
        assertEquals("password", nodeItem.get("sshAuthMode").asString)
        assertTrue(nodeItem.get("oci").isJsonObject)

        val syncData = res.envelope.sectionData(ConfigSection.SYNC.key)?.asJsonObject ?: error("missing sync")
        assertEquals(30, syncData.get("intervalMinutes").asInt)
        assertTrue(syncData.get("wifiOnly").asBoolean)
    }
}
