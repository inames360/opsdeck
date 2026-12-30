package com.opsdeck.app.model

import com.opsdeck.app.ui.components.ShareUtils
import com.opsdeck.app.ui.screens.buildDockerContainerActionCommand
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.buildAdBlockOnlyConfigJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Pre4HardeningTest {

    @Test
    fun `ShareUtils detects sensitive clipboard payloads accurately`() {
        assertTrue(ShareUtils.isSensitiveClipboardPayload("vless://uuid@example.com:443?security=reality#Node", "Node"))
        assertTrue(ShareUtils.isSensitiveClipboardPayload("vmess://eyJ2IjoiMiJ9", "Node"))
        assertTrue(ShareUtils.isSensitiveClipboardPayload("trojan://secret@example.com:443", "Node"))
        assertTrue(ShareUtils.isSensitiveClipboardPayload("ss://YWVzLTI1Ni1nY206cGFzcw@example.com:8388", "Node"))
        assertTrue(ShareUtils.isSensitiveClipboardPayload("-----BEGIN PRIVATE KEY-----\nabc", "SSH"))
        assertTrue(ShareUtils.isSensitiveClipboardPayload("plain-value", "API Token"))
        assertTrue(ShareUtils.isSensitiveClipboardPayload("plain-value", "SSH Password"))

        assertFalse(ShareUtils.isSensitiveClipboardPayload("100.64.0.10", "DERP IPv4"))
        assertFalse(ShareUtils.isSensitiveClipboardPayload("example.com", "REALITY SNI"))
    }

    @Test
    fun `XrayConfigBuilder sanitizeAdBlockDomain rejects malformed entries and prefixes`() {
        assertEquals("ads.example.com", XrayConfigBuilder.sanitizeAdBlockDomain("  ADS.Example.COM  "))
        assertEquals("tracker.example.org", XrayConfigBuilder.sanitizeAdBlockDomain("domain:tracker.example.org"))

        assertNull(XrayConfigBuilder.sanitizeAdBlockDomain("full:ads.example.com"))
        assertNull(XrayConfigBuilder.sanitizeAdBlockDomain("regexp:.*ads.*"))
        assertNull(XrayConfigBuilder.sanitizeAdBlockDomain("http://ads.example.com/ad.js"))
        assertNull(XrayConfigBuilder.sanitizeAdBlockDomain("ads.example.com # comment"))
        assertNull(XrayConfigBuilder.sanitizeAdBlockDomain("localhost"))
        assertNull(XrayConfigBuilder.sanitizeAdBlockDomain(""))

        val json = XrayConfigBuilder.buildAdBlockOnlyConfigJson(
            includeDefaultDomains = false,
            customBlockedDomains = listOf(
                "valid.ads.test",
                "full:invalid.prefix.test",
                "http://bad.url.test/x",
                "bad space.test"
            )
        )
        assertTrue(json.contains("domain:valid.ads.test"))
        assertFalse(json.contains("invalid.prefix.test"))
        assertFalse(json.contains("bad.url.test"))
        assertFalse(json.contains("bad space.test"))
    }

    @Test
    fun `TerminalEmulator resists CSI overflow, excessive CSI params, and unterminated OSC`() {
        val term = TerminalEmulator(40, 10)
        // Massive CSI digit overflow + 100 semicolon params must not throw or wedge
        val hugeParams = (1..100).joinToString(";") { "999999999999" }
        term.append("\u001B[${hugeParams}H")
        term.append("\r\nOK")
        assertTrue(term.render().text.contains("OK"))

        // Unterminated OSC (>512 chars without BEL/ST) must auto-recover so subsequent output renders
        val term2 = TerminalEmulator(40, 10)
        term2.append("\u001B]0;" + "x".repeat(600) + "RECOVERED")
        assertTrue(term2.render().text.contains("RECOVERED"))
    }

    @Test
    fun `buildDockerContainerActionCommand allowlists verbs and rejects invalid input`() {
        val restartCmd = buildDockerContainerActionCommand("restart", "xray-proxy")
        assertTrue(restartCmd.contains("docker restart 'xray-proxy'"))

        val stopCmd = buildDockerContainerActionCommand("STOP", "web'box")
        assertTrue(stopCmd.contains("docker stop 'web'\\''box'"))

        var threwOnBadVerb = false
        try {
            buildDockerContainerActionCommand("rm -f", "xray-proxy")
        } catch (_: IllegalArgumentException) {
            threwOnBadVerb = true
        }
        assertTrue(threwOnBadVerb)

        var threwOnBlankName = false
        try {
            buildDockerContainerActionCommand("start", "   ")
        } catch (_: IllegalArgumentException) {
            threwOnBlankName = true
        }
        assertTrue(threwOnBlankName)
    }

    @Test
    fun `OCI and Tailscale read-only retry classifiers only retry 429 and 5xx`() {
        for (code in listOf(429, 500, 502, 503, 504)) {
            assertTrue("Expected retryable for $code", OciIpRotator.isRetryableReadStatus(code))
            assertTrue("Expected retryable for $code", TailscaleAclClient.isRetryableReadStatus(code))
        }
        for (code in listOf(200, 201, 400, 401, 403, 404, 409, 412)) {
            assertFalse("Expected non-retryable for $code", OciIpRotator.isRetryableReadStatus(code))
            assertFalse("Expected non-retryable for $code", TailscaleAclClient.isRetryableReadStatus(code))
        }
    }
}
