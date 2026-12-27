package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator

/** A key made for this test run only. */
internal fun newTestKeyPem(): String = "-----BEGIN PRIVATE KEY-----\n" +
    Base64Compat.encodeToString(KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private.encoded) +
    "\n-----END PRIVATE KEY-----"

class CloudIpRotatorTest {

    private fun node(host: String): FleetNode =
        FleetInventory.INITIAL_NODES.first { it.hostname.equals(host, ignoreCase = true) }

    @Test
    fun `resolveOciRegion and isGcpNode map all built-in nodes accurately`() {
        assertEquals("eu-frankfurt-1", CloudReIpSettings.resolveOciRegion(node("charlie")))
        assertEquals("eu-frankfurt-1", CloudReIpSettings.resolveOciRegion(node("alpha")))
        assertEquals("uk-london-1", CloudReIpSettings.resolveOciRegion(node("golf")))
        assertNull(CloudReIpSettings.resolveOciRegion(node("delta")))
        val selfHosted = FleetNode(hostname = "node-a", region = "custom-region", provider = "custom")
        assertNull(CloudReIpSettings.resolveOciRegion(selfHosted))

        assertTrue(CloudReIpSettings.isGcpNode(node("delta")))
        assertFalse(CloudReIpSettings.isGcpNode(node("charlie")))
        assertFalse(CloudReIpSettings.isGcpNode(selfHosted))
    }

    @Test
    fun `parseOciConfigSnippet extracts tenancy, user, fingerprint, and region`() {
        val snippet = """
            [DEFAULT]
            user=ocid1.user.oc1..aaaa
            fingerprint=aa:bb:cc:dd:ee:ff
            tenancy=ocid1.tenancy.oc1..bbbb
            region=uk-london-1
            key_file=~/.oci/oci_api_key.pem
        """.trimIndent()
        val parsed = CloudReIpSettings.parseOciConfigSnippet(snippet, OciRegionAccount(region = "uk-london-1"))
        assertEquals("ocid1.user.oc1..aaaa", parsed.userOcid)
        assertEquals("aa:bb:cc:dd:ee:ff", parsed.fingerprint)
        assertEquals("ocid1.tenancy.oc1..bbbb", parsed.tenancyOcid)
        assertEquals("uk-london-1", parsed.region)
        assertEquals("ocid1.tenancy.oc1..bbbb", parsed.effectiveCompartmentOcid)
    }

    @Test
    fun `OciIpRotator signs HTTP request with valid OCI Signature v1 header`() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pem = "-----BEGIN PRIVATE KEY-----\n" +
            Base64Compat.encodeToString(keyPair.private.encoded) +
            "\n-----END PRIVATE KEY-----"
        val acct = OciRegionAccount(
            region = "eu-frankfurt-1",
            tenancyOcid = "ocid1.tenancy.oc1..t1",
            userOcid = "ocid1.user.oc1..u1",
            fingerprint = "11:22:33:44",
            privateKeyPem = pem
        )
        assertTrue(acct.isConfigured)
        val parsedKey = OciIpRotator.parseRsaPrivateKey(pem)
        val (authHeader, extraHeaders) = OciIpRotator.buildAuthorizationHeader(
            method = "POST",
            host = "iaas.eu-frankfurt-1.oraclecloud.com",
            path = "/20160918/publicIps",
            dateHeader = "Sun, 22 Nov 2026 05:00:00 GMT",
            bodyBytes = """{"lifetime":"EPHEMERAL"}""".toByteArray(Charsets.UTF_8),
            account = acct,
            privateKey = parsedKey
        )
        assertTrue(authHeader.startsWith("Signature version=\"1\""))
        assertTrue(authHeader.contains("keyId=\"ocid1.tenancy.oc1..t1/ocid1.user.oc1..u1/11:22:33:44\""))
        assertTrue(authHeader.contains("algorithm=\"rsa-sha256\""))
        assertTrue(extraHeaders.containsKey("x-content-sha256"))
    }

    @Test
    fun `GcpIpRotator parses Service Account JSON and builds RS256 JWT assertion`() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pem = "-----BEGIN PRIVATE KEY-----\\n" +
            Base64Compat.encodeToString(keyPair.private.encoded) +
            "\\n-----END PRIVATE KEY-----"
        val json = """
            {
              "type": "service_account",
              "project_id": "my-gcp-project",
              "client_email": "reip-bot@my-gcp-project.iam.gserviceaccount.com",
              "private_key": "$pem",
              "token_uri": "https://oauth2.googleapis.com/token"
            }
        """.trimIndent()
        val sa = GcpIpRotator.parseServiceAccountJson(json).getOrThrow()
        assertEquals("my-gcp-project", sa.projectId)
        val jwt = GcpIpRotator.buildSignedJwtAssertion(sa, keyPair.private, nowEpochSec = 1_795_300_000L)
        assertEquals(3, jwt.split('.').size)
    }
}
