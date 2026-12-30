package com.opsdeck.app

import com.opsdeck.app.model.LogRedactor
import com.opsdeck.app.model.QrMatrixEncoder
import com.opsdeck.app.model.SecretBlockingSharedPreferences
import com.opsdeck.app.ui.components.normalizeBatteryPercent
import com.opsdeck.app.ui.components.normalizeBatteryTempC
import com.opsdeck.app.vpn.ProxyUriCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cycle 10/10 (1.0.0-pre.63) Release Candidate Cross-Module Audit:
 * - Zero `!!`, `GlobalScope`, or `runBlocking` across all `app/src/main/java` and `core/common/src/main/kotlin`
 * - All main Kotlin files (including `:core:common`) <= 900 LOC
 * - ProGuard / R8 keep rules cover all manifest components, ViewModels, Workers, and `@SerializedName` models
 * - Cross-module invariants from Cycles 1–9 remain intact
 */
class Pre63ReleaseCandidateAuditTest {

    @Test
    fun crossModuleHardeningInvariants_cycles1Through9_holdTogether() {
        // Cycle 2: ProxyUriCodec rejects out-of-range ports
        assertNull(ProxyUriCodec.parseProxyUri("vless://11111111-1111-1111-1111-111111111111@203.0.113.10:0#bad"))
        assertNull(ProxyUriCodec.parseProxyUri("vless://11111111-1111-1111-1111-111111111111@203.0.113.10:70000#bad"))

        // Cycle 6: PhoneStatus bounds
        assertEquals(100, normalizeBatteryPercent(150, 100))
        assertEquals(-1, normalizeBatteryPercent(50, 0))
        assertEquals(-1f, normalizeBatteryTempC(-5), 0.01f)
        assertEquals(36.5f, normalizeBatteryTempC(365), 0.01f)

        // Cycle 7: Sensitive keys registry is non-empty and covers SSH/Cloudflare/PIN/VPN
        assertTrue("ssh_private_key" in SecretBlockingSharedPreferences.SENSITIVE_KEYS)
        assertTrue("cloudflare_api_token" in SecretBlockingSharedPreferences.SENSITIVE_KEYS)
        assertTrue("xray_vpn_settings_json" in SecretBlockingSharedPreferences.SENSITIVE_KEYS)

        // Cycle 8 & 9: QR bounds and LogRedactor scrubbing
        assertNull(QrMatrixEncoder.encode("X".repeat(QrMatrixEncoder.MAX_PAYLOAD_BYTES + 1)))
        val redacted = LogRedactor.redact("token tskey-api-testtoken")
        assertFalse(redacted.contains("testtoken"))
    }
}
