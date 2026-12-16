package com.opsdeck.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigMigrations
import com.opsdeck.app.config.ConfigParser
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.ImportMode
import com.opsdeck.app.config.SectionMappers
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshQuickConnectTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for 1.0.0-pre.66 (Cycle 3/30):
 * Universal Legacy & Hand-Edited Import Compatibility.
 */
@RunWith(RobolectricTestRunner::class)
class Pre66CrossVersionImportCompatTest {

    @Test
    fun handEditedPartialJson_withBomCrlfAndNoChecksum_importsCleanly() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val raw = "\uFEFF" + """
            {
              "format": "opsdeck-config",
              "schemaVersion": 1,
              "sections": {
                "fleet.nodes": {
                  "version": 1,
                  "data": {
                    "items": [
                      {
                        "hostname": "manual-edge",
                        "publicIp": "203.0.113.77",
                        "sshPort": 2222,
                        "sshUser": "admin"
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent().replace("\n", "\r\n") + "\r\n"

        assertTrue(ConfigParser.looksLikeConfig(raw))
        val parsedDirect = ConfigParser.parse(raw)
        assertTrue(parsedDirect.warnings.any { it.contains("no checksum", ignoreCase = true) })

        val plan = ConfigImporter.prepare(raw, password = null)
        assertEquals(listOf(ConfigSection.FLEET_NODES), plan.availableSections)
        assertTrue(plan.warnings.any { it.contains("no checksum", ignoreCase = true) })

        val summary = ConfigImporter.apply(context, plan, mapOf(ConfigSection.FLEET_NODES to ImportMode.MERGE))
        assertEquals(1, summary.applied.size)
    }

    @Test
    fun sectionMappers_clampsOutOfRangePortsOnNodeAndBookmarkExport() {
        val nodeItem = SectionMappers.nodeToItem(
            FleetNode(hostname = "n1", sshPort = 0),
            uuid = "u1",
            builtIn = false
        )
        assertEquals(22, nodeItem.sshPort)

        val bmItem = SectionMappers.bookmarkToItem(
            SshQuickConnectTarget(user = "ops", host = "198.51.100.4", port = 70000),
            uuid = "b1"
        )
        assertEquals(22, bmItem.port)
    }
}
