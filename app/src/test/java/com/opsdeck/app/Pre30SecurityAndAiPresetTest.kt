package com.opsdeck.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.LogRedactor
import com.opsdeck.app.model.SecretBlockingSharedPreferences
import com.opsdeck.app.vpn.AI_ONLY_SELECTED_PRESET_PACKAGES
import com.opsdeck.app.vpn.GFW_ONLY_SELECTED_PRESET_PACKAGES
import com.opsdeck.app.vpn.resolveInstalledPresetPackages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Unit tests for 1.0.0-pre.30 security hardening and AI Apps Per-App VPN preset.
 */
@RunWith(RobolectricTestRunner::class)
class Pre30SecurityAndAiPresetTest {

    @Test
    fun secretBlockingPrefs_blocksVpnSettingsAndPinV2MaterialInFallbackMode() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val raw = ctx.getSharedPreferences("pre30_sec_block_test", Context.MODE_PRIVATE)
        raw.edit().clear().commit()
        val blockedKeys = mutableListOf<String>()
        val wrapped = SecretBlockingSharedPreferences(raw) { blockedKeys += it }

        wrapped.edit()
            .putString("xray_vpn_settings_json", """{"profiles":[{"vlessUri":"vless://secret@203.0.113.10:443"}]}""")
            .putString("user_pin_hash_v2", "hash-bytes-b64")
            .putString("user_pin_salt_v2", "salt-bytes-b64")
            .putString("theme_mode", "DARK")
            .commit()

        assertNull(raw.getString("xray_vpn_settings_json", null))
        assertNull(raw.getString("user_pin_hash_v2", null))
        assertNull(raw.getString("user_pin_salt_v2", null))
        assertEquals("DARK", raw.getString("theme_mode", null))
        assertTrue(blockedKeys.containsAll(listOf("xray_vpn_settings_json", "user_pin_hash_v2", "user_pin_salt_v2")))
    }

    @Test
    fun logRedactor_scrubsVmessBlobsAndStandaloneTailscaleKeys() {
        val raw = "Failed probe vmess://eyJhZGQiOiIyMDMuMC4xMTMuMTAiLCJpZCI6InNlY3JldCJ9 and ss://YWVzLTI1Ni1nY206c2VjcmV0QDIwMy4wLjExMy4xMDo4Mzg4 with tskey-api-k1234567890abcdef and tskey-client-xyz987654"
        val out = LogRedactor.redact(raw)
        assertFalse(out.contains("eyJhZGQi"))
        assertFalse(out.contains("k1234567890abcdef"))
        assertFalse(out.contains("xyz987654"))
        assertTrue(out.contains("vmess://[REDACTED]"))
        assertTrue(out.contains("ss://[REDACTED]"))
        assertFalse(out.contains("YWVzLTI1Ni1nY206"))
        assertTrue(out.contains("[REDACTED_TSKEY]"))
    }

    @Test
    fun aiOnlySelectedPreset_containsMajorCnHkRestrictedAiAppsAndIsSubsetOfGfwPreset() {
        val requiredAiPackages = listOf(
            "com.openai.chatgpt",
            "com.anthropic.claude",
            "com.google.android.apps.bard",
            "com.google.android.apps.labs.language.tailwind",
            "ai.x.grok",
            "ai.perplexity.app.android",
            "ai.perplexity.comet",
            "com.microsoft.copilot",
            "ai.mistral.chat",
            "com.facebook.stella",
            "tech.butterfly.app",
            "com.poe.android",
            "com.replit.app",
            "io.elevenlabs.coreapp",
            "com.suno.android",
            "com.google.android.gms"
        )
        assertEquals(
            "AI preset must not contain duplicate package names",
            AI_ONLY_SELECTED_PRESET_PACKAGES.size,
            AI_ONLY_SELECTED_PRESET_PACKAGES.distinct().size
        )
        assertTrue(
            "AI preset must contain all major region-restricted AI & agent apps",
            AI_ONLY_SELECTED_PRESET_PACKAGES.containsAll(requiredAiPackages)
        )
        assertTrue(
            "GFW preset must include every AI preset package",
            GFW_ONLY_SELECTED_PRESET_PACKAGES.containsAll(AI_ONLY_SELECTED_PRESET_PACKAGES)
        )
    }

    @Test
    fun resolveInstalledPresetPackages_filtersToInstalledAndHandlesEmptyDevice() {
        val installed = setOf("com.anthropic.claude", "com.openai.chatgpt", "com.example.bank")
        val matched = resolveInstalledPresetPackages(AI_ONLY_SELECTED_PRESET_PACKAGES, installed)
        assertEquals(listOf("com.openai.chatgpt", "com.anthropic.claude"), matched)

        val noneMatched = resolveInstalledPresetPackages(AI_ONLY_SELECTED_PRESET_PACKAGES, setOf("com.example.bank"))
        assertTrue(noneMatched.isEmpty())

        val loadingFallback = resolveInstalledPresetPackages(AI_ONLY_SELECTED_PRESET_PACKAGES, emptySet())
        assertEquals(AI_ONLY_SELECTED_PRESET_PACKAGES, loadingFallback)
    }
}
