package com.opsdeck.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.HostSshAuthMode
import com.opsdeck.app.model.HostSshOverride
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.model.SshConnectionState
import com.opsdeck.app.model.SshCredentials
import com.opsdeck.app.model.SshEndpoint
import com.opsdeck.app.model.SshJsch
import com.opsdeck.app.model.SshLease
import com.opsdeck.app.model.SshPool
import com.opsdeck.app.model.SshTarget
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the functional bugs fixed in 1.0.0-pre.32:
 * 1. Invalid private key fails fast in [SshConnectionManager] without tripping exponential backoff.
 * 2. Concurrent [SecurityPreferences.saveHostSshOverride] mutations remain atomic and consistent.
 */
@RunWith(RobolectricTestRunner::class)
class Pre32FunctionalRegressionTest {
    private val ssh = SshPool()

    @Test
    fun invalidPrivateKey_failsFastWithoutTrippingHostBackoff() = runBlocking {
        val node = FleetNode(
            hostname = "edge-keyfail-1",
            publicIp = "203.0.113.55",
            tailscaleIp = "100.64.0.55",
            sshUser = "ops",
            sshPort = 22
        )
        val badCreds = SshCredentials(
            privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nNOT_VALID_KEY_DATA\n-----END OPENSSH PRIVATE KEY-----",
            passphrase = "",
            password = ""
        )

        var threw = false
        try {
            ssh.sessions.acquire(
                SshTarget(
                    node = node,
                    user = "ops",
                    endpoints = listOf(
                        SshEndpoint("100.64.0.55", 22),
                        SshEndpoint("203.0.113.55", 22)
                    ),
                    credentials = badCreds
                ),
                SshLease(node, ssh.scope)
            )
        } catch (_: Exception) {
            threw = true
        }

        assertTrue("Invalid private key must throw immediately", threw)
        assertFalse("Invalid private key must NOT lock host into exponential backoff", ssh.sessions.isHostInBackoff(node))
        val status = ssh.sessions.status(node)
        assertEquals(SshConnectionState.IDLE, status?.state)
    }

    @Test
    fun securityPreferences_concurrentHostSshOverrideWrites_doNotClobberEachOther() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurityPreferences(ctx)
        prefs.clearHostSshOverrides()

        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..16).map { i ->
                Callable {
                    prefs.saveHostSshOverride(
                        "edge-node-$i",
                        HostSshOverride(authMode = HostSshAuthMode.PASSWORD_ONLY, password = "pw-$i")
                    )
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }

        val loaded = prefs.loadHostSshOverrides()
        assertEquals(16, loaded.size)
        prefs.invalidateCaches()
        assertEquals(16, prefs.loadHostSshOverrides().size)
    }

    @Test
    fun sshSessionPolicyHelper_createSession_rejectsMalformedKeyDirectly() {
        var threw = false
        try {
            SshJsch.createSession(
                user = "ops",
                host = "203.0.113.55",
                port = 22,
                credentials = SshCredentials(privateKey = "-----BEGIN RSA PRIVATE KEY-----\nBROKEN\n-----END RSA PRIVATE KEY-----", passphrase = "", password = ""),
                isStrict = false,
                onTrustNewHost = {}
            )
        } catch (_: Exception) {
            threw = true
        }
        assertTrue(threw)
    }
}
