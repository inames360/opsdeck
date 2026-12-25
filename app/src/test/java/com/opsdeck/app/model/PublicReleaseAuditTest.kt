package com.opsdeck.app.model

import com.opsdeck.app.config.PublicDataScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Public-release audit (2026-12-13): log IP masking, placeholder proxy credentials, stale docs. */
class PublicReleaseAuditTest {

    @Test
    fun `log redaction cuts IPv4 addresses to the first octet`() {
        val out = LogRedactor.maskIpAddresses("ssh 198.51.100.12 lan 192.168.1.10 tailnet 100.64.1.1 done")
        assertEquals("ssh 198.x.x.x lan 192.x.x.x tailnet 100.x.x.x done", out)
    }

    @Test
    fun `log redaction keeps loopback, any-address, versions and non-addresses`() {
        val raw = "bind 127.0.0.1 and 0.0.0.0, version 1.0.0-pre.99, bogus 999.1.1.1"
        assertEquals(raw, LogRedactor.maskIpAddresses(raw))
    }

    @Test
    fun `redactForLog removes proxy credentials and the server address`() {
        val uuid = listOf("3f2b9c1e", "7d4a", "4e21", "9b8c", "5a6d7e8f9012").joinToString("-")
        val out = LogRedactor.redactForLog("start vless://$uuid@198.51.100.12:443?pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&sid=01")
        assertFalse(out.contains(uuid))
        assertFalse(out.contains("198.51.100.12"))
        assertTrue(out.contains("198.x.x.x"))
    }

    @Test
    fun `scanner accepts placeholder UUIDs only`() {
        assertTrue(PublicDataScanner.isPlaceholderUuid("00000000-0000-4000-8000-000000000301"))
        assertTrue(PublicDataScanner.isPlaceholderUuid("11111111-2222-3333-4444-555555555555"))
        assertTrue(PublicDataScanner.isPlaceholderUuid("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"))
        assertFalse(PublicDataScanner.isPlaceholderUuid(listOf("3f2b9c1e", "7d4a", "4e21", "9b8c", "5a6d7e8f9012").joinToString("-")))
    }

    @Test
    fun `security and contributor docs describe the public build as it ships`() {
        val root = File(System.getProperty("opsdeck.projectDir") ?: return)
        val security = File(root, "SECURITY.md").readText()
        assertFalse("SECURITY.md still mentions a sample seed", security.contains("sample seed"))
        assertTrue(security.contains("fail-closed"))
        val contributing = File(root, "CONTRIBUTING.md").readText()
        assertFalse("CONTRIBUTING.md points at a public seed asset", contributing.contains("app/src/public/assets/seed-config.json"))
        assertTrue(contributing.contains("bundles no seed or sample data"))
        assertTrue(File(root, "scripts/smoke-test.ps1").readText().contains("[string]\$Flavor = \"public\""))
    }
}
