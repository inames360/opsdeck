package com.opsdeck.app.model

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Pre85ServicesAndCloudToolsTest {

    @Test
    fun httpTransport_validatesHttpAndHttpsUrlsOnly() {
        assertTrue(HttpTransport.isValidHttpUrl("https://api.cloudflare.com/client/v4/zones"))
        assertTrue(HttpTransport.isValidHttpUrl("  http://127.0.0.1:8080/health  "))
        assertFalse(HttpTransport.isValidHttpUrl(""))
        assertFalse(HttpTransport.isValidHttpUrl("   "))
        assertFalse(HttpTransport.isValidHttpUrl("ftp://example.com/file"))
        assertFalse(HttpTransport.isValidHttpUrl("file:///etc/passwd"))
        assertFalse(HttpTransport.isValidHttpUrl("https://"))
        assertFalse(HttpTransport.isValidHttpUrl("https://example.com/with space"))
    }

    @Test
    fun tlsCertificateInspector_sanitizesDomainsAndRejectsInvalid() = runBlocking {
        assertEquals("example.com", TlsCertificateInspector.sanitizeDomain("  HTTPS://EXAMPLE.COM/path?x=1  "))
        assertEquals("api.example.com", TlsCertificateInspector.sanitizeDomain("https://api.example.com:443/v1"))
        assertEquals("", TlsCertificateInspector.sanitizeDomain("   "))
        assertEquals("", TlsCertificateInspector.sanitizeDomain("bad..domain.com"))
        assertEquals("", TlsCertificateInspector.sanitizeDomain("example.com/path with space"))

        val info = TlsCertificateInspector.inspectDomain("   ")
        assertFalse(info.isReachable)
        assertEquals("Invalid domain", info.errorMessage)
    }

    @Test
    fun tailscaleAclClient_fastFailsWhenUnconfiguredOrBlankHujson() = runBlocking {
        val unconfigured = TailscaleApiSettings()
        assertFalse(unconfigured.isConfigured)

        val fetchRes = TailscaleAclClient.fetchPolicy(unconfigured)
        assertTrue(fetchRes.isFailure)
        assertTrue(fetchRes.exceptionOrNull()?.message?.contains("Settings") == true)

        val valUnconfigured = TailscaleAclClient.validatePolicy(unconfigured, "{}")
        assertTrue(valUnconfigured.isFailure)

        val saveUnconfigured = TailscaleAclClient.savePolicy(unconfigured, "{}", null)
        assertTrue(saveUnconfigured.isFailure)

        val configured = TailscaleApiSettings(apiKey = "tskey-api-test-placeholder")
        val valBlank = TailscaleAclClient.validatePolicy(configured, "   ")
        assertTrue(valBlank.isSuccess)
        assertFalse(valBlank.getOrThrow().valid)

        val saveBlank = TailscaleAclClient.savePolicy(configured, "   ", null)
        assertTrue(saveBlank.isFailure)
    }

    @Test
    fun cloudflareDnsClient_upsertRejectsBlankRecordName() = runBlocking {
        val res = CloudflareDnsClient.upsertARecord(
            recordName = "   ",
            ipAddress = "203.0.113.10",
            proxied = false
        )
        assertFalse(res.isSuccess)
        assertTrue(res is CloudflareDnsClient.DnsUpsertResult.Failed)
    }
}
