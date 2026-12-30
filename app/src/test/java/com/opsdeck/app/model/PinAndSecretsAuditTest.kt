package com.opsdeck.app.model

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.ui.components.ShareUtils
import java.security.ProviderException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PinAndSecretsAuditTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val backing: SharedPreferences = context.getSharedPreferences("pin_audit", Context.MODE_PRIVATE)
    private var isDown = false
    private val backend = object : PrefsCipherBackend {
        override fun encrypt(plaintext: String): String {
            if (isDown) throw ProviderException("Keystore does not answer")
            return AesGcmWireFormat.PREFIX + plaintext.reversed()
        }
        override fun decrypt(stored: String): String? = stored.removePrefix(AesGcmWireFormat.PREFIX).reversed()
    }
    private val prefs = SecurityPreferences(context).also {
        SecurityPreferences::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(it, KeystoreEncryptedPrefs(backing, backend))
    }

    @Before
    fun setUp() {
        backing.edit().clear().commit()
    }

    @After
    fun tearDown() {
        isDown = false
        prefs.resetPinToDefault()
    }

    @Test
    fun `a Keystore that does not answer ends neither saving a PIN nor the lock screen`() {
        isDown = true
        assertFalse(prefs.setNewPin("2468"))
        prefs.pinFailedAttempts = 5
        prefs.pinLockoutUntilMs = System.currentTimeMillis() + 30_000L
        prefs.resetPinLockout()
        isDown = false
        assertTrue(prefs.setNewPin("2468"))
    }

    @Test
    fun `the clock of the phone does not shorten the wait after wrong PINs`() {
        assertEquals("moved forward by a day", 30_000L, PinLockoutStore.remainingMs(leftOnClock = -86_400_000L, leftSinceBoot = 30_000L, isSameBoot = true))
        assertEquals("moved back by a day", 30_000L, PinLockoutStore.remainingMs(leftOnClock = 86_400_000L, leftSinceBoot = 30_000L, isSameBoot = true))
        assertEquals("over", 0L, PinLockoutStore.remainingMs(leftOnClock = 30_000L, leftSinceBoot = -1L, isSameBoot = true))
        assertEquals("after a restart", 20_000L, PinLockoutStore.remainingMs(leftOnClock = 20_000L, leftSinceBoot = 999_999L, isSameBoot = false))
        prefs.pinLockoutUntilMs = System.currentTimeMillis() + 60_000L
        // As if the clock had been set forward by an hour
        prefs.rawPrefs().edit().putLong("pin_lockout_until_ms", System.currentTimeMillis() - 3_540_000L).commit()
        val left = prefs.pinLockoutUntilMs - System.currentTimeMillis()
        assertTrue("$left", left in 50_000L..61_000L)
    }

    @Test
    fun `clearing an expired clip without one does nothing`() {
        ShareUtils.clearExpiredClip(context)
    }

    @Test
    fun `a trend after an outage needs an hour of new values`() {
        fun sample(minute: Int, mem: Float) = MetricSample(minute * 60_000L, mem >= 0f, -1, -1f, mem, -1f, -1L, -1L, -1f)
        val before = (0..8).map { sample(it * 30, 50f) }
        val offline = (0..7).map { sample(300 + it, -1f) }
        val after = listOf(sample(310, 50f), sample(311, 60f))
        assertEquals(60_000L, IncidentTriageEngine.trendSpanMsForMetric(before + offline + after, Metric.MEM))
        assertTrue(IncidentTriageEngine.rank(emptyList(), mapOf("web" to before + offline + after), emptyList(), emptyMap(), nodes = emptyList()).isEmpty())
        assertEquals(240 * 60_000L, IncidentTriageEngine.trendSpanMsForMetric(before, Metric.MEM))
    }

    @Test
    fun `a new password for a host ends the wait of the wrong one`() {
        val node = FleetNode(hostname = "adhoc.example.net", tailscaleIp = "", publicIp = "192.0.2.77", sshUser = "root", sshPort = 22)
        val slots = SshConnectionManager::class.java.getDeclaredField("slots").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val map = slots.get(SshConnectionManager) as MutableMap<String, SshPoolSlot>
        val slot = SshPoolSlot().apply {
            lastFailureKind = SshConnectionManager.FailureKind.AUTH
            state = SshConnectionManager.State.AUTH_LOCKED
            retryAtNanos = System.nanoTime() + 600_000_000_000L
        }
        map[SshConnectionManager.keyFor(node)] = slot
        try {
            SshEngine.setAdHocPassword(node.hostname, "wrong")
            assertEquals(null, slot.retryAtNanos)
            slot.lastFailureKind = SshConnectionManager.FailureKind.AUTH
            slot.retryAtNanos = 1L
            SshEngine.setAdHocPassword(node.hostname, "wrong")
            assertEquals("the same password again keeps the wait", 1L, slot.retryAtNanos)
        } finally {
            map.remove(SshConnectionManager.keyFor(node))
            SshEngine.clearAdHocPassword(node.hostname)
        }
    }
}
