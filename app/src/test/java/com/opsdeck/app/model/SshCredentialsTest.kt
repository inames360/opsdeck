package com.opsdeck.app.model

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SshCredentialsTest {
    @Test
    fun `private key is loaded into independent clients without sharing identities`() {
        val generated = KeyPair.genKeyPair(JSch(), KeyPair.RSA, 2048)
        val output = ByteArrayOutputStream()
        generated.writePrivateKey(output)
        val credentials = SshCredentials(output.toString("UTF-8"), " password ", "")
        val first = credentials.createClient()
        val second = credentials.createClient()

        first.removeAllIdentity()
        assertNotSame(first, second)
        assertEquals(1, second.identityRepository.identities.size)
        assertEquals(" password ", credentials.password)
        generated.dispose()
    }

    @Test(expected = IllegalArgumentException::class)
    fun `invalid key is reported instead of silently falling back`() {
        SshCredentials("invalid key", "", "").createClient()
    }

    @Test
    fun `knownHostsLines are loaded into JSch hostKeyRepository when provided`() {
        val generated = KeyPair.genKeyPair(JSch(), KeyPair.ED25519)
        val privOut = ByteArrayOutputStream()
        generated.writeOpenSSHv1PrivateKey(privOut, null)
        val pubB64 = java.util.Base64.getEncoder().encodeToString(generated.publicKeyBlob)
        generated.dispose()

        val entry = "[100.64.1.8]:2222 ssh-ed25519 $pubB64"
        val creds = SshCredentials(
            privateKey = privOut.toString("UTF-8"),
            password = "",
            passphrase = "",
            knownHostsLines = listOf(entry)
        )
        val client = creds.createClient()
        assertTrue(client.hostKeyRepository.hostKey.isNotEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `encrypted key without a passphrase is reported`() {
        val generated = KeyPair.genKeyPair(JSch(), KeyPair.RSA, 2048)
        val output = ByteArrayOutputStream()
        generated.writePrivateKey(output, "test passphrase".toByteArray())
        generated.dispose()
        SshCredentials(output.toString("UTF-8"), "", "").createClient()
    }

    @Test
    fun `encrypted key is unlocked with the separate passphrase`() {
        val generated = KeyPair.genKeyPair(JSch(), KeyPair.RSA, 2048)
        val output = ByteArrayOutputStream()
        generated.writePrivateKey(output, "test passphrase".toByteArray())
        generated.dispose()
        val client = SshCredentials(output.toString("UTF-8"), "", "test passphrase").createClient()
        assertTrue(client.identityRepository.identities.none { it.isEncrypted })
    }

    @Test
    fun `encrypted OpenSSH Ed25519 key accepts CRLF and a separate account password`() {
        SshCredentials("", "", "").createClient()
        val generated = KeyPair.genKeyPair(JSch(), KeyPair.ED25519)
        val output = ByteArrayOutputStream()
        generated.writeOpenSSHv1PrivateKey(output, "key passphrase".toByteArray())
        generated.dispose()
        val credentials = SshCredentials(
            output.toString("UTF-8").replace("\n", "\r\n"),
            "account password",
            "key passphrase"
        )
        assertTrue(credentials.createClient().identityRepository.identities.none { it.isEncrypted })
        assertEquals("account password", credentials.password)
    }
}
