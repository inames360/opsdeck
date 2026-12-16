package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HighRoiFeaturesTest {

    @Test
    fun `LogRedactor scrubs PEM keys, proxy URI credentials, Bearer tokens, and JSON passwords`() {
        val raw = """
            -----BEGIN OPENSSH PRIVATE KEY-----
            b3BlbnNzaC1rZXktdjEAAAAABG5vbmU=
            -----END OPENSSH PRIVATE KEY-----
            Connecting vless://00000000-0000-4000-8000-000000000301@198.51.100.13:443?type=tcp
            Authorization: Bearer secret_token_abc123
            {"api_key":"cf_live_9999","password":"mySecretPassword"}
            token=tskey-api-xyz987
        """.trimIndent()

        val scrubbed = LogRedactor.redact(raw)
        assertFalse(scrubbed.contains("b3BlbnNzaC1rZXktdjE"))
        assertFalse(scrubbed.contains("00000000-0000-4000-8000-000000000301"))
        assertFalse(scrubbed.contains("secret_token_abc123"))
        assertFalse(scrubbed.contains("cf_live_9999"))
        assertFalse(scrubbed.contains("mySecretPassword"))
        assertFalse(scrubbed.contains("tskey-api-xyz987"))
        assertTrue(scrubbed.contains("[REDACTED_PRIVATE_KEY]"))
        assertTrue(scrubbed.contains("vless://[REDACTED]@198.51.100.13:443"))
    }

    @Test
    fun `FakeAppClock advances deterministically without real sleeps`() {
        val clock = FakeAppClock(initialEpochMs = 1_700_000_000_000L, initialNanos = 10_000L)
        assertEquals(1_700_000_000_000L, clock.epochMs())
        clock.advanceMs(5_000L)
        assertEquals(1_700_000_005_000L, clock.epochMs())
        assertEquals(5_000_010_000L, clock.elapsedNanos())
    }

    @Test
    fun `SshSnippetStore flags destructive commands and ships read-only built-ins`() {
        assertTrue(SshSnippetStore.BUILTIN_SNIPPETS.size >= 6)
        assertTrue(SshSnippetStore.looksDestructive("sudo rm -rf /tmp/foo"))
        assertTrue(SshSnippetStore.looksDestructive("docker system prune -f"))
        assertTrue(SshSnippetStore.looksDestructive("sudo reboot"))
        assertFalse(SshSnippetStore.looksDestructive("uptime && df -h"))
    }

    @Test
    fun `SshPortForwardManager provides role-aware tunnel presets`() {
        val charlie = FleetInventory.INITIAL_NODES.first { it.hostname == "charlie" }
        val ollamaPresets = SshPortForwardManager.presetsForNode(charlie)
        assertTrue(ollamaPresets.any { it.remotePort == 11434 && it.label.contains("Ollama") })

        val golf = FleetInventory.INITIAL_NODES.first { it.hostname == "golf" }
        val gatewayPresets = SshPortForwardManager.presetsForNode(golf)
        assertTrue(gatewayPresets.any { it.remotePort == 4000 && it.label.contains("LiteLLM") })
    }
}
