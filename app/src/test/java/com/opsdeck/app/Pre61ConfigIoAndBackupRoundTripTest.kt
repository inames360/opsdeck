package com.opsdeck.app

import com.opsdeck.app.config.ConfigFormatException
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.model.Base64Compat
import com.opsdeck.app.model.QrCodeDecoder
import com.opsdeck.app.model.QrMatrixEncoder
import com.opsdeck.app.ui.components.ShareUtils
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for 1.0.0-pre.61 (Cycle 8/10):
 * Output / Input I — Config Export/Import, Encrypted Backup, QR & Sharing.
 */
class Pre61ConfigIoAndBackupRoundTripTest {

    @Test
    fun configImporter_validateSection_enforcesSyncIntervalBounds() {
        val validMin = JsonParser.parseString("""{"periodicSyncEnabled":true,"intervalMinutes":15}""").asJsonObject
        val validMax = JsonParser.parseString("""{"periodicSyncEnabled":true,"intervalMinutes":1440}""").asJsonObject
        ConfigImporter.validateSection(ConfigSection.SYNC, validMin)
        ConfigImporter.validateSection(ConfigSection.SYNC, validMax)

        val tooSmall = JsonParser.parseString("""{"periodicSyncEnabled":true,"intervalMinutes":5}""").asJsonObject
        val tooLarge = JsonParser.parseString("""{"periodicSyncEnabled":true,"intervalMinutes":5000}""").asJsonObject

        var failedSmall = false
        try {
            ConfigImporter.validateSection(ConfigSection.SYNC, tooSmall)
        } catch (_: ConfigFormatException) {
            failedSmall = true
        }
        assertTrue("intervalMinutes < 15 must be rejected", failedSmall)

        var failedLarge = false
        try {
            ConfigImporter.validateSection(ConfigSection.SYNC, tooLarge)
        } catch (_: ConfigFormatException) {
            failedLarge = true
        }
        assertTrue("intervalMinutes > 1440 must be rejected", failedLarge)
    }

    @Test
    fun qrEncoderAndDecoder_enforcePayloadAndPixelBounds() {
        assertNull(QrMatrixEncoder.encode(""))
        assertNull(QrMatrixEncoder.encode("A".repeat(QrMatrixEncoder.MAX_PAYLOAD_BYTES + 1)))

        val payload = "vless://11111111-1111-1111-1111-111111111111@203.0.113.10:443?security=reality#TestNode"
        val grid = QrMatrixEncoder.encode(payload) ?: error("QR encode returned null")
        val modules = grid.size
        val quiet = 4
        val scale = 4
        val dim = (modules + quiet * 2) * scale
        val pixels = IntArray(dim * dim) { 0xFFFFFFFF.toInt() }
        for (r in 0 until modules) {
            for (c in 0 until modules) {
                if (grid[r][c]) {
                    val y0 = (r + quiet) * scale
                    val x0 = (c + quiet) * scale
                    for (dy in 0 until scale) {
                        for (dx in 0 until scale) {
                            pixels[(y0 + dy) * dim + (x0 + dx)] = 0xFF000000.toInt()
                        }
                    }
                }
            }
        }
        assertEquals(payload, QrCodeDecoder.decodePixels(pixels, dim, dim))

        // Overflow / oversized dimensions must safely return null instead of throwing
        assertNull(QrCodeDecoder.decodePixels(IntArray(16), 100_000, 100_000))
        assertNull(QrCodeDecoder.decodePixels(IntArray(4), 10, 10))
        assertNull(QrCodeDecoder.decodePixels(IntArray(0), 0, 10))
    }

    @Test
    fun shareUtils_detectsSensitivePayloadsAndLabels() {
        assertTrue(ShareUtils.isSensitiveClipboardPayload("tskey-api-sample123", "Token"))
        assertTrue(ShareUtils.isSensitiveClipboardPayload("1234", "App PIN"))
        assertTrue(ShareUtils.isSensitiveClipboardPayload("opaque-value", "OAuth Secret"))
        assertEquals("Copied OAuth Secret", ShareUtils.formatClipboardConfirmation("opaque-value", "OAuth Secret"))

        assertFalse(ShareUtils.isSensitiveClipboardPayload("198.51.100.10", "IP Address"))
        assertEquals("Copied: 198.51.100.10", ShareUtils.formatClipboardConfirmation("198.51.100.10", "IP Address"))
    }
}
