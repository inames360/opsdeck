package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Unit tests for 1.0.0-pre.11 Phase 1 hardening:
 * - Fail-closed Keystore retry & SecretBlockingSharedPreferences
 * - Cancellation-safe runSuspendCatching
 * - Centralized JsonCodecs
 * - Isolated TlsCertificateInspector
 */
@RunWith(RobolectricTestRunner::class)
class Pre11Phase1HardeningTest {

    @Test
    fun secretBlockingSharedPreferences_blocksSensitiveKeysAndAllowsNonSecrets() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val backing = ctx.getSharedPreferences("test_blocking_backing", Context.MODE_PRIVATE)
        backing.edit().clear().commit()

        val blocked = mutableListOf<String>()
        val wrapped = SecretBlockingSharedPreferences(backing) { blocked.add(it) }

        wrapped.edit()
            .putString("ssh_private_key", "-----BEGIN OPENSSH PRIVATE KEY-----\nSECRET")
            .putString("ssh_password", "super-secret")
            .putString("cloudflare_api_token", "cf-token-123")
            .putString("theme_mode", "dark")
            .putInt("live_refresh_seconds", 15)
            .commit()

        assertEquals(listOf("ssh_private_key", "ssh_password", "cloudflare_api_token"), blocked)
        assertNull(backing.getString("ssh_private_key", null))
        assertNull(backing.getString("ssh_password", null))
        assertNull(backing.getString("cloudflare_api_token", null))
        assertEquals("dark", backing.getString("theme_mode", null))
        assertEquals(15, backing.getInt("live_refresh_seconds", 0))
    }

    @Test
    fun createPrefsWithRetry_recoversFromTransientFirstFailure() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val fakeEncrypted = ctx.getSharedPreferences("test_fake_encrypted", Context.MODE_PRIVATE)
        var attempts = 0

        val result = SecurityPreferences.createPrefsWithRetry(
            context = ctx,
            isTestEnvironment = false,
            encryptedFactory = {
                attempts++
                if (attempts == 1) throw IllegalStateException("Transient Keystore error")
                fakeEncrypted
            }
        )

        assertEquals(2, attempts)
        assertTrue(result === fakeEncrypted)
        assertFalse(SecurityPreferences.isPlaintextFallbackActive)
        assertFalse(SecurityPreferences.isSecretWriteBlocked)
    }

    @Test
    fun createPrefsWithRetry_realDevicePersistentFailureEntersFailClosedMode() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val fallbackRaw = ctx.getSharedPreferences("opsdeck_sec_fallback", Context.MODE_PRIVATE)
        fallbackRaw.edit().clear().commit()

        var attempts = 0
        val result = SecurityPreferences.createPrefsWithRetry(
            context = ctx,
            isTestEnvironment = false,
            encryptedFactory = {
                attempts++
                throw IllegalStateException("Permanent Keystore failure")
            }
        )

        assertEquals(2, attempts)
        assertTrue(SecurityPreferences.isPlaintextFallbackActive)
        assertTrue(SecurityPreferences.isSecretWriteBlocked)
        assertTrue(result is SecretBlockingSharedPreferences)

        result.edit()
            .putString("ssh_private_key", "MUST_NOT_PERSIST")
            .putString("theme_mode", "system")
            .commit()

        assertNull(fallbackRaw.getString("ssh_private_key", null))
        assertEquals("system", fallbackRaw.getString("theme_mode", null))
    }

    @Test
    fun runSuspendCatching_rethrowsCancellationAndCapturesRegularErrors() {
        val ok = runSuspendCatching("TestTag") { 42 }
        assertTrue(ok.isSuccess)
        assertEquals(42, ok.getOrNull())

        val failed = runSuspendCatching("TestTag", "parse") { throw IllegalArgumentException("bad input") }
        assertTrue(failed.isFailure)
        assertTrue(failed.exceptionOrNull() is IllegalArgumentException)

        try {
            runSuspendCatching("TestTag") { throw CancellationException("cancelled") }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected
        }
    }

    @Test
    fun jsonCodecs_preserveExpectedFormattingAndNullBehavior() {
        data class Sample(val url: String, val optional: String?)

        val compact = JsonCodecs.compact.toJson(Sample("https://a.example/?x=1&y=2", null))
        assertTrue(compact.contains("x=1&y=2"))
        assertFalse(compact.contains("\\u0026"))
        assertFalse(compact.contains("\"optional\":null"))

        val nullSafe = JsonCodecs.nullSafe.toJson(Sample("https://a.example/?x=1&y=2", null))
        assertTrue(nullSafe.contains("\"optional\":null"))

        val pretty = JsonCodecs.pretty.toJson(Sample("https://a.example/?x=1&y=2", "v"))
        assertTrue(pretty.contains("\n"))
    }

    @Test
    fun tlsCertificateInspector_rejectsEmptyChain() {
        val (trusted, reason) = TlsCertificateInspector.evaluateServerTrust(
            certs = emptyArray(),
            domain = "example.com",
            session = null
        )
        assertFalse(trusted)
        assertEquals("Empty certificate chain", reason)
    }
}
