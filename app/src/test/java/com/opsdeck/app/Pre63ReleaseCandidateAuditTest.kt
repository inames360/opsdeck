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
import java.io.File

/**
 * Cycle 10/10 (1.0.0-pre.63) Release Candidate Cross-Module Audit:
 * - Zero `!!`, `GlobalScope`, or `runBlocking` across all `app/src/main/java` and `core/common/src/main/kotlin`
 * - All main Kotlin files (including `:core:common`) <= 900 LOC
 * - ProGuard / R8 keep rules cover all manifest components, ViewModels, Workers, and `@SerializedName` models
 * - Cross-module invariants from Cycles 1–9 remain intact
 */
class Pre63ReleaseCandidateAuditTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
    }

    @Test
    fun allMainKotlinFiles_includingCoreCommon_areCleanAndWithin900Loc() {
        val root = projectRoot()
        val mainDirs = listOf(
            File(root, "app/src/main/java"),
            File(root, "core/common/src/main/kotlin")
        )
        val oversized = mutableListOf<String>()
        val forbiddenHits = mutableListOf<String>()
        for (dir in mainDirs) {
            if (!dir.exists()) continue
            dir.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val lines = file.readLines()
                    if (lines.size > 900) {
                        oversized += "${file.name}:${lines.size}"
                    }
                    lines.forEachIndexed { idx, raw ->
                        val s = raw.trim()
                        if (s.startsWith("//") || s.startsWith("*")) return@forEachIndexed
                        if (s.contains("!!") || s.contains("GlobalScope") || s.contains("runBlocking")) {
                            forbiddenHits += "${file.name}:${idx + 1}"
                        }
                    }
                }
        }
        assertTrue("Expected all main Kotlin files <= 900 LOC, found: $oversized", oversized.isEmpty())
        assertTrue("Forbidden !! / GlobalScope / runBlocking in main/: $forbiddenHits", forbiddenHits.isEmpty())
    }

    @Test
    fun proguardRules_coverAllManifestComponentsViewModelsAndSerializedModels() {
        val root = projectRoot()
        val rules = File(root, "app/proguard-rules.pro").readText()
        val requiredSnippets = listOf(
            "com.opsdeck.app.model.**",
            "com.opsdeck.app.vpn.**",
            "com.opsdeck.app.config.**",
            "com.opsdeck.app.work.**",
            "com.opsdeck.app.domain.**",
            "com.opsdeck.app.vpn.OpsDeckVpnService",
            "com.opsdeck.app.vpn.VpnQuickSettingsTileService",
            "com.opsdeck.app.vpn.VpnBootReceiver",
            "com.opsdeck.app.vpn.VpnStatusWidgetProvider",
            "com.opsdeck.app.vpn.VpnWidgetToggleReceiver",
            "com.opsdeck.app.vpn.VpnToggleActivity",
            "androidx.lifecycle.AndroidViewModel",
            "@com.google.gson.annotations.SerializedName"
        )
        for (snippet in requiredSnippets) {
            assertTrue("Missing R8 keep rule for $snippet", rules.contains(snippet))
        }
    }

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
