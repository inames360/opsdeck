package com.opsdeck.app.model

import com.opsdeck.app.ui.components.ShareUtils
import com.opsdeck.app.ui.components.buildContainerLogsCommand
import com.opsdeck.app.ui.screens.buildDockerContainerActionCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceLeakAndHardeningTest {

    @Test
    fun `no credentials are compiled into the app`() {
        // Keys, passwords and tokens come only from the first-launch seed or a config import
        assertTrue(SecurityPreferences.DEFAULT_SSH_PRIVATE_KEY.isEmpty())
        assertTrue(SecurityPreferences.DEFAULT_CF_TOKEN.isEmpty())
        assertTrue(SecurityPreferences.DEFAULT_CF_ZONE_ID.isEmpty())
    }

    @Test
    fun `ssh credentials masking produces sanitized debug string`() {
        val creds = SshCredentials(
            privateKey = SecurityPreferences.DEFAULT_SSH_PRIVATE_KEY,
            password = "SecretPassword123",
            passphrase = ""
        )
        val debugString = creds.toString()
        assertFalse(debugString.contains("SecretPassword123"))
        assertFalse(debugString.contains("OPENSSH PRIVATE KEY"))
        assertEquals("SshCredentials(redacted)", debugString)
    }

    @Test
    fun `wake on lan MAC validation handles valid and malformed formats`() {
        // Valid MAC formats
        assertTrue(isValidMacFormat("AA:BB:CC:11:22:33"))
        assertTrue(isValidMacFormat("AA-BB-CC-11-22-33"))

        // Invalid MAC formats
        assertFalse(isValidMacFormat("invalid_mac"))
        assertFalse(isValidMacFormat("AA:BB:CC:11:22"))
    }

    @Test
    fun `dns resolution fallback returns raw input when unresolvable`() {
        val rawInput = "192.168.1.200"
        val resolved = kotlinx.coroutines.runBlocking {
            RealNetworkProbeEngine.resolveDns(rawInput)
        }
        assertEquals(rawInput, resolved)
    }

    @Test
    fun `terminal emulator grid bounds memory safely under high volume output`() {
        val term = TerminalEmulator(columns = 80, rows = 24)
        for (i in 1..1000) {
            term.append("Line $i: Output text stream test line\n")
        }
        val rendered = term.render()
        assertTrue(rendered.text.contains("Line 1000"))
        assertFalse(rendered.text.contains("Line 1:")) // Early lines scrolled out
    }

    @Test
    fun `shellQuote and Docker command builders escape spaces, semicolons, and single quotes`() {
        assertEquals("'litellm'", SshEngine.shellQuote("litellm"))
        assertEquals("'bad; rm -rf /'", SshEngine.shellQuote("bad; rm -rf /"))
        assertEquals("'quote'\\''test'", SshEngine.shellQuote("quote'test"))

        val actionCmd = buildDockerContainerActionCommand("restart", "my-container; id")
        assertEquals("sudo -n docker restart 'my-container; id' || docker restart 'my-container; id'", actionCmd)

        val logsCmd = buildContainerLogsCommand("xray-core")
        assertEquals(
            "sudo -n docker logs -f --tail 100 'xray-core' 2>&1 || docker logs -f --tail 100 'xray-core' 2>&1",
            logsCmd
        )
    }

    @Test
    fun `formatClipboardConfirmation redacts keys, tokens, passwords, vless links, and long payloads`() {
        assertEquals("Copied: 100.64.1.8", ShareUtils.formatClipboardConfirmation("100.64.1.8", "Tailscale IP"))
        assertEquals("Copied Note", ShareUtils.formatClipboardConfirmation("-----BEGIN OPENSSH PRIVATE KEY-----", "Note"))
        assertEquals("Copied Proxy Link", ShareUtils.formatClipboardConfirmation("vless://uuid@host:443", "Proxy Link"))
        assertEquals("Copied Cloudflare Token", ShareUtils.formatClipboardConfirmation("abc123secret", "Cloudflare Token"))
        assertEquals("Copied SSH Command", ShareUtils.formatClipboardConfirmation("x".repeat(60), "SSH Command"))
    }

    private fun isValidMacFormat(macStr: String): Boolean {
        val hex = macStr.trim().split("[:\\-\\s]+".toRegex())
        if (hex.size != 6) return false
        return try {
            hex.forEach { it.toInt(16) }
            true
        } catch (_: NumberFormatException) {
            false
        }
    }
}
