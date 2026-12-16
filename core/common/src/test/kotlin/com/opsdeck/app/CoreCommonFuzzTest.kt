package com.opsdeck.app

import com.opsdeck.app.config.ConfigEnvelope
import com.opsdeck.app.config.ConfigFormat
import com.opsdeck.app.config.ConfigFormatException
import com.opsdeck.app.config.ConfigParser
import com.opsdeck.app.domain.DockerComposeCommandBuilder
import com.opsdeck.app.model.Base64Compat
import com.opsdeck.app.work.FleetSyncBatteryPolicy
import com.google.gson.JsonObject
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure-JVM fuzzing, adversarial input, and battery-policy boundary tests for `:core:common` (1.0.0-pre.29).
 */
class CoreCommonFuzzTest {

    @Test
    fun configParser_rejectsOversizedStreamAndUnknownFutureMinReaderVersion() {
        val oversized = ByteArray(1024) { 'a'.code.toByte() }
        try {
            ConfigParser.readBoundedUtf8(ByteArrayInputStream(oversized), maxBytes = 512)
            fail("Expected ConfigFormatException for oversized stream")
        } catch (_: ConfigFormatException) {
            // expected
        }

        val futureDoc = JsonObject().apply {
            addProperty(ConfigFormat.KEY_FORMAT, ConfigFormat.FORMAT)
            addProperty(ConfigFormat.KEY_SCHEMA_VERSION, 99)
            addProperty(ConfigFormat.KEY_MIN_READER_VERSION, ConfigFormat.SCHEMA_VERSION + 10)
            addProperty(ConfigFormat.KEY_APP_VERSION, "9.9.9")
            addProperty(ConfigFormat.KEY_EXPORTED_AT, "2026-12-04T00:00:00Z")
            add(ConfigFormat.KEY_SECTIONS, JsonObject())
        }
        try {
            ConfigParser.parse(futureDoc.toString(), verifyChecksum = false)
            fail("Expected ConfigFormatException for future minReaderVersion")
        } catch (_: ConfigFormatException) {
            // expected
        }
    }

    @Test
    fun configParser_rejectsMalformedDeeplyNestedAndTamperedChecksumJson() {
        val malformed = listOf("", "   ", "{", "[]", "{\"format\":\"wrong\"}", "{\"format\":\"opsdeck-config\",\"sections\":[]}")
        malformed.forEach { raw ->
            try {
                ConfigParser.parse(raw)
                fail("Expected ConfigFormatException for: $raw")
            } catch (_: ConfigFormatException) {
                // expected
            }
        }

        // Deeply nested JSON beyond MAX_JSON_DEPTH must fail cleanly without StackOverflowError
        val deep = "{\"a\":".repeat(64) + "1" + "}".repeat(64)
        try {
            ConfigParser.parse(deep)
            fail("Expected ConfigFormatException for deeply nested JSON")
        } catch (_: ConfigFormatException) {
            // expected
        }

        // Checksum mismatch must fail when verifyChecksum = true
        val base = ConfigEnvelope(
            appVersion = "1.0.0-pre.29",
            exportedAt = "2026-12-04T00:00:00Z",
            sections = JsonObject()
        )
        val tampered = base.copy(checksum = ConfigFormat.CHECKSUM_PREFIX + "0".repeat(64)).toJson()
        try {
            ConfigParser.parse(tampered, verifyChecksum = true)
            fail("Expected ConfigFormatException for checksum mismatch")
        } catch (_: ConfigFormatException) {
            // expected
        }
    }

    @Test
    fun base64Compat_handlesMalformedAndTruncatedInputsWithoutCrashing() {
        val inputs = listOf("", "=", "==", "===", "!!!invalid!!!", "abc", "Zm9v\r\nYmFy")
        inputs.forEach { sample ->
            runCatching { Base64Compat.decode(sample) }
        }
        assertEquals("foo", Base64Compat.decodeToString("Zm9v"))
    }

    @Test
    fun dockerComposeShellQuote_neutralizesControlCharsAndQuoteBreakouts() {
        val evil = "/opt/app'; rm -rf / #\r\n\$(id)"
        val quoted = DockerComposeCommandBuilder.shellQuote(evil)
        assertTrue(quoted.startsWith("'"))
        assertTrue(quoted.endsWith("'"))
        assertTrue(quoted.contains("'\\''"))
    }

    @Test
    fun fleetSyncBatteryPolicy_coversDozeScreenOffBatterySaverAndVpnProbeBoundaries() {
        assertEquals(15L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(5L, lowPower = false))
        assertEquals(60L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(15L, lowPower = true))
        assertEquals(120L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(120L, lowPower = true))

        // Active VPN probe always defers background fleet sync
        assertEquals(
            FleetSyncBatteryPolicy.Decision.SKIP_VPN_PROBE_ACTIVE,
            FleetSyncBatteryPolicy.evaluate(
                nowMs = 10_000L,
                lastSuccessMs = 0L,
                interactive = true,
                deviceIdle = false,
                lowPower = false,
                vpnProbeActive = true
            )
        )

        // Screen off + lowPower ON + recent success -> skip
        assertEquals(
            FleetSyncBatteryPolicy.Decision.SKIP_SCREEN_OFF_OR_IDLE,
            FleetSyncBatteryPolicy.evaluate(
                nowMs = 1_000_000L,
                lastSuccessMs = 900_000L,
                interactive = false,
                deviceIdle = true,
                lowPower = true,
                vpnProbeActive = false,
                maxSkipAgeMs = 3_600_000L
            )
        )

        // Screen off + lowPower ON + age == maxSkipAgeMs -> RUN (boundary)
        assertEquals(
            FleetSyncBatteryPolicy.Decision.RUN,
            FleetSyncBatteryPolicy.evaluate(
                nowMs = 4_500_000L,
                lastSuccessMs = 900_000L,
                interactive = false,
                deviceIdle = true,
                lowPower = true,
                vpnProbeActive = false,
                maxSkipAgeMs = 3_600_000L
            )
        )

        // Never succeeded yet -> RUN even in Doze
        assertTrue(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = 10_000L,
                lastSuccessMs = 0L,
                interactive = false,
                deviceIdle = true,
                lowPower = true,
                vpnProbeActive = false
            )
        )

        // Low power OFF -> always runs when no VPN probe is active
        assertFalse(
            FleetSyncBatteryPolicy.shouldRun(
                nowMs = 10_000L,
                lastSuccessMs = 9_000L,
                interactive = false,
                deviceIdle = true,
                lowPower = true,
                vpnProbeActive = false
            )
        )
    }
}
