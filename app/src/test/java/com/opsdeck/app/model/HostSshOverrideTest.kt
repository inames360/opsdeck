package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostSshOverrideTest {

    private val globalCreds = SshCredentials(
        privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nGLOBAL\n-----END OPENSSH PRIVATE KEY-----",
        password = "global-password",
        passphrase = "global-pass",
        knownHostsLines = listOf("203.0.113.4 ssh-ed25519 AAAA")
    )

    @Test
    fun `password-only override strips global private key and keeps known hosts`() {
        val override = HostSshOverride(
            authMode = HostSshAuthMode.PASSWORD_ONLY,
            password = "host-secret-pw"
        )
        val resolved = SshCredentialResolver().resolve(null, globalCreds, override)
        assertEquals("", resolved.privateKey)
        assertEquals("host-secret-pw", resolved.password)
        assertEquals("", resolved.passphrase)
        assertEquals(globalCreds.knownHostsLines, resolved.knownHostsLines)
    }

    @Test
    fun `key-only override uses per-host key and passphrase without global password`() {
        val override = HostSshOverride(
            authMode = HostSshAuthMode.KEY_ONLY,
            privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nHOSTKEY\n-----END OPENSSH PRIVATE KEY-----",
            keyPassphrase = "key-pass"
        )
        val resolved = SshCredentialResolver().resolve(null, globalCreds, override)
        assertTrue(resolved.privateKey.contains("HOSTKEY"))
        assertEquals("", resolved.password)
        assertEquals("key-pass", resolved.passphrase)
    }

    @Test
    fun `global default mode falls back cleanly to global credentials`() {
        val resolved = SshCredentialResolver().resolve(null, globalCreds, HostSshOverride(HostSshAuthMode.GLOBAL_DEFAULT))
        assertEquals(globalCreds, resolved)
    }
}
