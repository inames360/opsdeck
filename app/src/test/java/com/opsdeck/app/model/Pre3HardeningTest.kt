package com.opsdeck.app.model

import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class Pre3HardeningTest {

    private fun buildEd25519KeyBlob(seedByte: Byte): ByteArray {
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        val algo = "ssh-ed25519".toByteArray(Charsets.US_ASCII)
        dos.writeInt(algo.size)
        dos.write(algo)
        val pub = ByteArray(32) { idx -> (seedByte.toInt() + idx).toByte() }
        dos.writeInt(pub.size)
        dos.write(pub)
        dos.flush()
        return out.toByteArray()
    }

    @Test
    fun `parseKnownHostLine validates key type, field count, and base64 payload`() {
        val keyB64 = Base64Compat.encodeToString(buildEd25519KeyBlob(1))
        val parsed = TofuHostKeyRepository.parseKnownHostLine("100.64.0.10 ssh-ed25519 $keyB64 root@vps")
        assertNotNull(parsed)
        assertEquals("100.64.0.10", parsed?.first)
        assertEquals("ssh-ed25519", parsed?.second)
        assertTrue(TofuHostKeyRepository.isValidKnownHostLine("[example.com]:2222 ssh-ed25519 $keyB64"))

        // Rejected inputs
        assertNull(TofuHostKeyRepository.parseKnownHostLine(""))
        assertNull(TofuHostKeyRepository.parseKnownHostLine("# comment line"))
        assertNull(TofuHostKeyRepository.parseKnownHostLine("100.64.0.10 ssh-ed25519"))
        assertNull(TofuHostKeyRepository.parseKnownHostLine("100.64.0.10 ssh-unknown $keyB64"))
        assertNull(TofuHostKeyRepository.parseKnownHostLine("100.64.0.10 ssh-ed25519 not!!valid!!base64"))
        // Decodes to < 16 bytes
        val tooShort = Base64Compat.encodeToString(byteArrayOf(1, 2, 3, 4))
        assertNull(TofuHostKeyRepository.parseKnownHostLine("100.64.0.10 ssh-ed25519 $tooShort"))
    }

    @Test
    fun `TofuHostKeyRepository isolates malformed known_hosts lines without unpinning valid hosts`() {
        val validKey = buildEd25519KeyBlob(7)
        val mitmKey = buildEd25519KeyBlob(99)
        val validB64 = Base64Compat.encodeToString(validKey)
        val lines = listOf(
            "corrupted line without key",
            "bad.host ssh-ed25519 !!!notbase64!!!",
            "100.64.0.42 ssh-ed25519 $validB64",
            "another-bad-line"
        )

        val repo = TofuHostKeyRepository(
            jsch = JSch(),
            knownHostsLines = lines,
            strictChecking = false
        )

        assertEquals(HostKeyRepository.OK, repo.check("100.64.0.42", validKey))
        assertEquals(HostKeyRepository.CHANGED, repo.check("100.64.0.42", mitmKey))
    }

    @Test
    fun `GcpIpRotator classifies 4xx except 429 as non-retryable op poll status`() {
        assertTrue(GcpIpRotator.isNonRetryableOpPollStatus(400))
        assertTrue(GcpIpRotator.isNonRetryableOpPollStatus(401))
        assertTrue(GcpIpRotator.isNonRetryableOpPollStatus(403))
        assertTrue(GcpIpRotator.isNonRetryableOpPollStatus(404))
        assertFalse(GcpIpRotator.isNonRetryableOpPollStatus(429))
        assertFalse(GcpIpRotator.isNonRetryableOpPollStatus(500))
        assertFalse(GcpIpRotator.isNonRetryableOpPollStatus(502))
        assertFalse(GcpIpRotator.isNonRetryableOpPollStatus(503))
        assertFalse(GcpIpRotator.isNonRetryableOpPollStatus(200))
    }

    @Test
    fun `CloudflareDnsClient parseUpsertResponse rejects HTTP 200 with success false`() {
        val apiErrorBody = """{"success":false,"errors":[{"code":1004,"message":"DNS validation error"}]}"""
        val failed = CloudflareDnsClient.parseUpsertResponse(
            code = 200,
            body = apiErrorBody,
            created = false,
            duplicateCount = 0
        )
        assertFalse(failed.isSuccess)
        assertTrue(failed is CloudflareDnsClient.DnsUpsertResult.Failed)
        assertTrue((failed as CloudflareDnsClient.DnsUpsertResult.Failed).reason.contains("DNS validation error"))

        val okBody = """{"success":true,"result":{"id":"abc123"}}"""
        val ok = CloudflareDnsClient.parseUpsertResponse(
            code = 200,
            body = okBody,
            created = true,
            duplicateCount = 2
        )
        assertTrue(ok.isSuccess)
        assertEquals(CloudflareDnsClient.DnsUpsertResult.Success(created = true, duplicateCount = 2), ok)

        val http500 = CloudflareDnsClient.parseUpsertResponse(
            code = 500,
            body = """{"errors":[{"message":"Internal error"}]}""",
            created = false,
            duplicateCount = 0
        )
        assertFalse(http500.isSuccess)
    }
}
