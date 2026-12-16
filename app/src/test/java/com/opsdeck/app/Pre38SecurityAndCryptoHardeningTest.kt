package com.opsdeck.app

import com.opsdeck.app.model.HttpTransport
import com.opsdeck.app.model.LogRedactor
import com.opsdeck.app.vpn.AdBlockListManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for Cycle 6 (1.0.0-pre.38) security, redaction & URL validation hardening.
 * Uses only RFC 5737 / RFC 3849 synthetic IPs and domains.
 */
class Pre38SecurityAndCryptoHardeningTest {

    @Test
    fun logRedactor_scrubsProxyAuthApiKeyHeadersAndHttpUserInfo() {
        val sample = buildString {
            appendLine("Proxy-Authorization: Basic c2J4OnNlY3JldA==")
            appendLine("X-Auth-Key: cf_super_secret_token_12345")
            appendLine("X-API-Key: sk-test-secret-9999")
            appendLine("proxy=socks5://alice:s3cr3t@203.0.113.10:1080")
            appendLine("endpoint=https://admin:topsecret@edge.example.com/api")
        }
        val redacted = LogRedactor.redact(sample)
        assertFalse(redacted.contains("c2J4OnNlY3JldA=="))
        assertFalse(redacted.contains("cf_super_secret_token_12345"))
        assertFalse(redacted.contains("sk-test-secret-9999"))
        assertFalse(redacted.contains("alice:s3cr3t"))
        assertFalse(redacted.contains("admin:topsecret"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun httpTransport_bypassesLocalIpv6LoopbackUlaAndLinkLocalFromVpnProxy() {
        assertFalse(HttpTransport.shouldRouteThroughLocalVpnProxy("http://[::1]:8080/health", vpnConnected = true))
        assertFalse(HttpTransport.shouldRouteThroughLocalVpnProxy("http://[fd00:10::1]:4000/v1/models", vpnConnected = true))
        assertFalse(HttpTransport.shouldRouteThroughLocalVpnProxy("http://[fe80::1]:80/", vpnConnected = true))
        assertTrue(HttpTransport.shouldRouteThroughLocalVpnProxy("https://[2001:db8::1]:443/api", vpnConnected = true))
        assertTrue(HttpTransport.shouldRouteThroughLocalVpnProxy("https://api.example.com/v1", vpnConnected = true))
    }

    @Test
    fun adBlockListManager_rejectsNonHttpSchemesAndControlChars() {
        assertTrue(AdBlockListManager.isValidRemoteListUrl("https://lists.example.com/easylist.txt"))
        assertTrue(AdBlockListManager.isValidRemoteListUrl("http://203.0.113.20/rules.txt"))
        assertFalse(AdBlockListManager.isValidRemoteListUrl("file:///etc/passwd"))
        assertFalse(AdBlockListManager.isValidRemoteListUrl("javascript:alert(1)"))
        assertFalse(AdBlockListManager.isValidRemoteListUrl("https://lists.example.com/a\r\nb"))
        assertFalse(AdBlockListManager.isValidRemoteListUrl("   "))
    }
}
