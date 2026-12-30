package com.opsdeck.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.CanonicalJson
import com.opsdeck.app.config.ConfigExporter
import com.opsdeck.app.config.ConfigFormat
import com.opsdeck.app.config.ConfigFormatException
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigParser
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.ImportMode
import com.opsdeck.app.config.StableIds
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.HostSshAuthMode
import com.opsdeck.app.model.HostSshOverride
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Golden Cross-Version Fixture Matrix for 1.0.0-pre.67 (Cycle 4/30):
 * End-to-end verification across schema v1, partial v2, full 17-section+secrets,
 * future schema v99, and incompatible minReaderVersion > SCHEMA_VERSION.
 */
@RunWith(RobolectricTestRunner::class)
class Pre67GoldenConfigFixtureMatrixTest {

    @Test
    fun scenario2_schemaV1WithLegacyAliases_migratesToDeterministicV2WithIdempotentReimport() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val v1Json = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 1,
              "sections": {
                "fleet.nodes": {
                  "version": 1,
                  "data": {
                    "items": [
                      { "hostname": "v1-alpha", "publicIp": "198.51.100.11", "sshPort": 22, "sshUser": "root" }
                    ]
                  }
                },
                "ssh.settings": {
                  "version": 1,
                  "data": { "connMode": "auto", "sshIdleTimeoutMinutes": 45 }
                },
                "ui": {
                  "version": 1,
                  "data": { "themeMode": "light", "fontSize": 14 }
                }
              }
            }
        """.trimIndent()

        val plan1 = ConfigImporter.prepare(v1Json, password = null)
        ConfigImporter.apply(context, plan1, plan1.availableSections.associateWith { ImportMode.REPLACE })

        val exportedV2 = ConfigExporter.export(context)
        val parsedV2 = ConfigParser.parse(exportedV2).envelope
        assertEquals(2, parsedV2.schemaVersion)
        val nodeItem = parsedV2.sectionData("fleet.nodes")?.asJsonObject?.getAsJsonArray("items")?.get(0)?.asJsonObject
        val id = nodeItem?.get("uuid")?.asString.orEmpty()
        assertTrue("an old file has no ID for the node, so it got one here", StableIds.isUuid(id) && id != StableIds.forNode("v1-alpha"))
        assertEquals("dual", parsedV2.sectionData("ssh.settings")?.asJsonObject?.get("routingMode")?.asString)
        assertEquals(45, parsedV2.sectionData("ssh.settings")?.asJsonObject?.get("idleTimeoutMinutes")?.asInt)
        assertEquals("LIGHT", parsedV2.sectionData("ui")?.asJsonObject?.get("themeMode")?.asString)
        assertEquals(14, parsedV2.sectionData("ui")?.asJsonObject?.get("terminalFontSizeSp")?.asInt)

        // Idempotent re-import (MERGE) of our own export produces zero diff churn
        val plan2 = ConfigImporter.prepare(exportedV2, password = null)
        val preview2 = ConfigImporter.preview(context, plan2, plan2.defaultModes())
        assertTrue(
            "Re-importing own v2 export must produce zero changes: ${preview2.sections.filter { it.hasChanges }}",
            preview2.sections.none { it.hasChanges }
        )
    }

    @Test
    fun scenario3_partialOneSectionMerge_preservesOtherSections() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = AppContainer.get(context).securityPreferences
        prefs.themeMode = "DARK"
        prefs.routingMode = "public"

        val partialJson = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 2,
              "sections": {
                "fleet.nodes": {
                  "version": 1,
                  "data": {
                    "items": [
                      { "hostname": "partial-node", "publicIp": "203.0.113.99", "sshPort": 2222, "sshUser": "ubuntu" }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val plan = ConfigImporter.prepare(partialJson, password = null)
        assertEquals(listOf(ConfigSection.FLEET_NODES), plan.availableSections)
        ConfigImporter.apply(context, plan, mapOf(ConfigSection.FLEET_NODES to ImportMode.MERGE))

        // Unrelated sections remain intact
        assertEquals("DARK", prefs.themeMode)
        assertEquals("public", prefs.routingMode)
    }

    @Test
    fun scenario4_full17SectionsAndAll7Secrets_roundTripsLosslesslyThroughEncryptedAndPlaintext() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val fullSeedStyle = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 2,
              "minReaderVersion": 1,
              "sections": {
                "fleet.nodes": { "version": 1, "data": { "items": [{ "uuid": "${StableIds.forNode("full-a")}", "hostname": "full-a", "publicIp": "198.51.100.20", "sshPort": 22, "sshUser": "admin" }] } },
                "fleet.dns": { "version": 1, "data": { "domain": "example.org", "zoneId": "zone-full", "records": [] } },
                "aiGateway": { "version": 1, "data": { "monitoredModels": ["model-a"], "sslTargetDomains": ["example.org"] } },
                "portForwardPresets": { "version": 1, "data": { "rules": [{ "label": "Web", "remoteHost": "127.0.0.1", "remotePort": 8080 }] } },
                "regionRules": { "version": 1, "data": { "defaultRegion": "eu-central", "regions": [{ "code": "eu-central", "displayName": "EU Central", "shortCode": "USE" }] } },
                "ssh.settings": { "version": 1, "data": { "routingMode": "dual", "idleTimeoutMinutes": 30 } },
                "ssh.snippets": { "version": 1, "data": { "items": [{ "id": "snip1", "name": "Disk", "command": "df -h" }] } },
                "ssh.bookmarks": { "version": 1, "data": { "items": [{ "user": "ops", "host": "198.51.100.21", "port": 2222 }] } },
                "ssh.startupCommands": { "version": 1, "data": { "commands": { "full-a": "uptime" } } },
                "ssh.hostOverrides": { "version": 1, "data": { "items": [{ "hostname": "full-a", "authMode": "password" }] } },
                "ssh.knownHosts": { "version": 1, "data": { "strictHostKeyChecking": true, "entries": ["[198.51.100.20]:22 ssh-ed25519 AAAA"] } },
                "vpn": { "version": 1, "data": { "profiles": [{ "id": "vp1", "name": "Full VPN" }], "activeProfileId": "vp1", "settings": { "tunMtu": 1400 } } },
                "cloudReIp": { "version": 1, "data": { "ociAccounts": [{ "key": "eu-frankfurt-1", "region": "eu-frankfurt-1", "tenancyOcid": "ocid1.tenancy.oc1..demo", "userOcid": "ocid1.user.oc1..demo", "fingerprint": "aa:bb:cc" }], "gcp": { "zone": "europe-west4-b", "instanceName": "vm-1" } } },
                "tailscale": { "version": 1, "data": { "tailnet": "example.ts.net", "oauthClientId": "cid-demo" } },
                "security": { "version": 1, "data": { "lockEnabled": true, "autoLockTimeoutSeconds": 300 } },
                "sync": { "version": 1, "data": { "periodicSyncEnabled": true, "intervalMinutes": 30, "wifiOnly": true, "backgroundNotificationsEnabled": false } },
                "ui": { "version": 1, "data": { "themeMode": "DARK", "liveRefreshSeconds": 60, "terminalFontSizeSp": 14 } }
              },
              "secrets": {
                "encoding": "plaintext",
                "data": {
                  "ssh.credentials": { "password": "global-pw" },
                  "ssh.hostOverrides": { "full-a": { "password": "host-pw" } },
                  "fleet.dns": { "cloudflareApiToken": "cf-tok-full" },
                  "vpn": { "profileUris": { "vp1": "vless://11111111-1111-1111-1111-111111111111@vpn.example.com:443#Full" } },
                  "cloudReIp": { "ociPrivateKeys": { "eu-frankfurt-1": "-----BEGIN PRIVATE KEY-----\nDEMO\n-----END PRIVATE KEY-----" }, "gcpServiceAccountJson": "{\"project_id\":\"demo\"}" },
                  "tailscale": { "oauthClientSecret": "csec-demo" }
                }
              }
            }
        """.trimIndent()

        val planIn = ConfigImporter.prepare(fullSeedStyle, password = null)
        assertEquals(ConfigSection.entries.size, planIn.availableSections.size)
        ConfigImporter.apply(context, planIn, planIn.availableSections.associateWith { ImportMode.REPLACE })

        val encJson = ConfigExporter.export(
            context,
            ConfigExporter.Options(ConfigExporter.SecretsMode.ENCRYPTED, password = "matrix-password")
        )
        val encPlan = ConfigImporter.prepare(encJson, password = "matrix-password")
        assertEquals("global-pw", encPlan.secrets?.sshCredentials?.password)
        assertEquals("host-pw", encPlan.secrets?.hostOverrides?.get("full-a")?.password)
        assertEquals("cf-tok-full", encPlan.secrets?.dns?.cloudflareApiToken)
        assertTrue(encPlan.secrets?.vpn?.profileUris?.get("vp1")?.startsWith("vless://") == true)
        assertTrue(encPlan.secrets?.cloudReIp?.ociPrivateKeys?.containsKey("eu-frankfurt-1") == true)
        assertEquals("csec-demo", encPlan.secrets?.tailscale?.oauthClientSecret)

        val plain1 = ConfigExporter.export(context, ConfigExporter.Options(ConfigExporter.SecretsMode.PLAINTEXT_SEED_ONLY))
        val plain2 = ConfigExporter.export(context, ConfigExporter.Options(ConfigExporter.SecretsMode.PLAINTEXT_SEED_ONLY))
        assertEquals(
            CanonicalJson.write(ConfigParser.parse(plain1).envelope.sections),
            CanonicalJson.write(ConfigParser.parse(plain2).envelope.sections)
        )
    }

    @Test
    fun scenario5_futureSchemaV99_warnsAndPreservesUnknownStructuresAcrossDeviceEdit() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val v99 = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 99,
              "minReaderVersion": 1,
              "futureEnvelopeKey": "v99-marker",
              "extensions": { "future.ext": { "flag": 42 } },
              "sections": {
                "ui": {
                  "version": 5,
                  "writerHint": "future-ui",
                  "data": { "themeMode": "SYSTEM", "neonBorders": true }
                },
                "fleet.nodes": {
                  "version": 1,
                  "data": {
                    "items": [
                      { "uuid": "u-99", "hostname": "future-node", "publicIp": "203.0.113.88", "sshPort": 22, "sshUser": "root", "rackSlot": "B12" }
                    ]
                  }
                },
                "future.plugin": {
                  "version": 2,
                  "data": { "enabled": true }
                }
              }
            }
        """.trimIndent()

        val plan = ConfigImporter.prepare(v99, password = null)
        assertTrue(plan.warnings.any { it.contains("schema v99") })
        ConfigImporter.apply(context, plan, plan.availableSections.associateWith { ImportMode.REPLACE })

        // Simulate local device edit after import
        AppContainer.get(context).securityPreferences.themeMode = "DARK"

        val outEnv = ConfigParser.parse(ConfigExporter.export(context)).envelope
        assertEquals("v99-marker", outEnv.unknownEnvelopeFields.get("futureEnvelopeKey").asString)
        assertEquals(42, outEnv.extensions.getAsJsonObject("future.ext").get("flag").asInt)
        assertTrue(outEnv.sectionData("future.plugin")?.asJsonObject?.get("enabled")?.asBoolean == true)
        assertEquals(5, outEnv.sections.getAsJsonObject("ui").get("version").asInt)
        assertEquals("future-ui", outEnv.sections.getAsJsonObject("ui").get("writerHint").asString)
        assertEquals("DARK", outEnv.sectionData("ui")?.asJsonObject?.get("themeMode")?.asString)
        assertTrue(outEnv.sectionData("ui")?.asJsonObject?.get("neonBorders")?.asBoolean == true)
        val node = outEnv.sectionData("fleet.nodes")?.asJsonObject?.getAsJsonArray("items")?.get(0)?.asJsonObject
        assertEquals("B12", node?.get("rackSlot")?.asString)
    }

    @Test
    fun scenario6_incompatibleMinReaderVersion_rejectsWithoutMutatingDeviceState() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = AppContainer.get(context).securityPreferences
        prefs.themeMode = "LIGHT"

        val incompatible = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 99,
              "minReaderVersion": 99,
              "sections": {
                "ui": { "version": 1, "data": { "themeMode": "DARK" } }
              }
            }
        """.trimIndent()

        var threw = false
        try {
            ConfigImporter.prepare(incompatible, password = null)
        } catch (e: ConfigFormatException) {
            threw = e.message?.contains("update", ignoreCase = true) == true
        }
        assertTrue("Expected ConfigFormatException with upgrade guidance", threw)
        assertEquals("LIGHT", prefs.themeMode)
        assertFalse(prefs.themeMode == "DARK")
    }
}
