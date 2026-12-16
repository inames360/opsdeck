package com.opsdeck.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.ConfigExporter
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigParser
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.ImportFailedException
import com.opsdeck.app.config.ImportMode
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.SshRuntimeContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for 1.0.0-pre.68 (Cycle 5/30):
 * Atomic Device Bridge, Merge/Replace Dedupe & Instant Live Reload.
 */
@RunWith(RobolectricTestRunner::class)
class Pre68AtomicImportAndLiveReloadTest {

    @Test
    fun midImportFailure_rollsBackAllStoresAndAppCatalogAtomically() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = AppContainer.get(context).securityPreferences
        prefs.themeMode = "LIGHT"
        prefs.routingMode = "public"
        prefs.periodicSyncIntervalMinutes = 30
        SshRuntimeContext.routingMode = "public"

        val incoming = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 2,
              "sections": {
                "ui": { "version": 1, "data": { "themeMode": "DARK", "liveRefreshSeconds": 60, "terminalFontSizeSp": 15 } },
                "ssh.settings": { "version": 1, "data": { "routingMode": "tailscale", "idleTimeoutMinutes": 60 } },
                "sync": { "version": 1, "data": { "periodicSyncEnabled": true, "intervalMinutes": 120 } }
              }
            }
        """.trimIndent()

        val plan = ConfigImporter.prepare(incoming, password = null)
        var failed = false
        try {
            ConfigImporter.afterSectionHookForTests = { section ->
                if (section == ConfigSection.SSH_SETTINGS) {
                    throw IllegalStateException("Simulated disk write failure")
                }
            }
            ConfigImporter.apply(context, plan, plan.availableSections.associateWith { ImportMode.REPLACE })
        } catch (_: ImportFailedException) {
            failed = true
        } finally {
            ConfigImporter.afterSectionHookForTests = null
        }

        assertTrue("Expected ImportFailedException on mid-import failure", failed)
        assertEquals("LIGHT", prefs.themeMode)
        assertEquals("public", prefs.routingMode)
        assertEquals(30, prefs.periodicSyncIntervalMinutes)
        assertEquals("public", SshRuntimeContext.routingMode)
    }

    @Test
    fun repeatedMerge_deduplicatesNodesSnippetsAndBookmarksCaseInsensitively() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val first = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 2,
              "sections": {
                "fleet.nodes": {
                  "version": 1,
                  "data": {
                    "items": [
                      { "hostname": "Edge-Alpha", "publicIp": "198.51.100.10", "sshPort": 22, "sshUser": "ops" }
                    ]
                  }
                },
                "ssh.snippets": {
                  "version": 1,
                  "data": {
                    "items": [
                      { "id": "DiskCheck", "name": "Disk", "command": "df -h" }
                    ]
                  }
                },
                "ssh.bookmarks": {
                  "version": 1,
                  "data": {
                    "items": [
                      { "user": "Ops", "host": "198.51.100.10", "port": 2222 }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val second = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 2,
              "sections": {
                "fleet.nodes": {
                  "version": 1,
                  "data": {
                    "items": [
                      { "hostname": "edge-alpha", "publicIp": "198.51.100.20", "sshPort": 2222, "sshUser": "ops" }
                    ]
                  }
                },
                "ssh.snippets": {
                  "version": 1,
                  "data": {
                    "items": [
                      { "id": "diskcheck", "name": "Disk v2", "command": "df -Th" }
                    ]
                  }
                },
                "ssh.bookmarks": {
                  "version": 1,
                  "data": {
                    "items": [
                      { "user": "ops", "host": "198.51.100.10", "port": 2222 }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val p1 = ConfigImporter.prepare(first, password = null)
        ConfigImporter.apply(context, p1, p1.availableSections.associateWith { ImportMode.REPLACE })
        val p2 = ConfigImporter.prepare(second, password = null)
        ConfigImporter.apply(context, p2, p2.availableSections.associateWith { ImportMode.MERGE })

        val out = ConfigParser.parse(ConfigExporter.export(context)).envelope
        val nodes = out.sectionData("fleet.nodes")?.asJsonObject?.getAsJsonArray("items")
        assertEquals(1, nodes?.size())
        assertEquals("198.51.100.20", nodes?.get(0)?.asJsonObject?.get("publicIp")?.asString)

        val snippets = out.sectionData("ssh.snippets")?.asJsonObject?.getAsJsonArray("items")
        assertEquals(1, snippets?.size())
        assertEquals("Disk v2", snippets?.get(0)?.asJsonObject?.get("name")?.asString)

        val bookmarks = out.sectionData("ssh.bookmarks")?.asJsonObject?.getAsJsonArray("items")
        assertEquals(1, bookmarks?.size())
    }

    @Test
    fun postApply_updatesSshRuntimeContextAndVpnSettingsVersionImmediately() {
        val context: Context = ApplicationProvider.getApplicationContext()
        SshRuntimeContext.routingMode = "public"
        val beforeVpnVer = SecurityPreferences.vpnSettingsVersion.value

        val incoming = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 2,
              "sections": {
                "ssh.settings": { "version": 1, "data": { "routingMode": "tailscale", "idleTimeoutMinutes": 45 } },
                "vpn": {
                  "version": 1,
                  "data": { "profiles": [{ "id": "vp-live", "name": "Live VPN" }], "activeProfileId": "vp-live" }
                }
              },
              "secrets": {
                "encoding": "plaintext",
                "data": {
                  "vpn": { "profileUris": { "vp-live": "vless://11111111-1111-1111-1111-111111111111@vpn.example.com:443#Live" } }
                }
              }
            }
        """.trimIndent()

        val plan = ConfigImporter.prepare(incoming, password = null)
        ConfigImporter.apply(context, plan, plan.availableSections.associateWith { ImportMode.REPLACE })

        assertEquals("tailscale", SshRuntimeContext.routingMode)
        assertEquals("tailscale", SshRuntimeContext.routingModeFlow.value)
        assertTrue(SecurityPreferences.vpnSettingsVersion.value > beforeVpnVer)
        AppCatalog.reload(context)
    }
}
