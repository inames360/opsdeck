package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The phone learns which servers are steady, per network and part of the day. */
@RunWith(RobolectricTestRunner::class)
class ServerMemoryTest {
    private val day = 24 * 3_600_000L
    private val now = 1_700_000_000_000L
    private val evening = Situation(isMobile = false, dayPart = 3)

    private fun after(vararg delays: Long, at: Situation = evening) =
        delays.fold(emptyMap<String, ServerRecord>()) { all, ms -> ServerMemory.withTests(all, at, mapOf("a" to ms), now) }

    private fun Map<String, ServerRecord>.penalty(at: Situation = evening, atMs: Long = now) = ServerExperience(this, at, atMs).penaltyMs("a")

    @Test
    fun `little experience and good servers cost nothing`() {
        assertEquals(0L, after(-2L, -2L).penalty())
        assertEquals(0L, after(50L, 60L, 70L, 50L, 60L).penalty())
    }

    @Test
    fun `failures cost most in the same part of the day, nothing on another network, and fade`() {
        val shaky = after(50L, -2L, 50L, -2L, 50L)
        assertTrue(shaky.penalty() > 500L)
        assertTrue(shaky.penalty(evening.copy(dayPart = 0)) in 1L until shaky.penalty())
        assertEquals(0L, shaky.penalty(evening.copy(isMobile = true)))
        assertEquals("after two weeks the server gets a new chance", 0L, shaky.penalty(atMs = now + 14 * day))
    }

    @Test
    fun `losing a server in use counts more than a failed test`() {
        val good = after(50L, 50L, 50L, 50L)
        val failed = ServerMemory.withTests(good, evening, mapOf("a" to -2L), now)
        assertTrue(ServerMemory.withLoss(good, evening, "a", now).penalty() > failed.penalty())
    }

    @Test
    fun `the usual delay follows the tests slowly`() {
        assertEquals(100L, ServerExperience(after(100L), evening, now).typicalMs("a"))
        assertTrue(ServerExperience(after(100L, 1_000L), evening, now).typicalMs("a")!! < 500L)
        assertNull(ServerExperience(after(100L), evening.copy(isMobile = true), now).typicalMs("a"))
    }

    @Test
    fun `it is kept on the phone, and a round without any answer teaches nothing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ServerMemory.resetInMemoryForTesting()
        repeat(4) { ServerMemory.learn(context, mapOf("a" to -2L, "b" to -2L), now) }
        assertEquals("the phone itself was offline", 0L, ServerMemory.experience(context, now).penaltyMs("a"))
        repeat(4) { ServerMemory.learn(context, mapOf("a" to -2L, "b" to 40L), now) }
        ServerMemory.resetInMemoryForTesting()
        val loaded = ServerMemory.experience(context, now)
        assertTrue(loaded.penaltyMs("a") > 1_000L)
        assertEquals(40L, loaded.typicalMs("b"))
    }

    @Test
    fun `automatic switching prefers a steady server to a slightly faster shaky one`() {
        fun server(id: String) = VpnProfile(
            id = id, name = id, countryCode = "JP", vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?security=tls&type=ws&sni=$id.example.net"
        )
        val settings = VpnSettings(profiles = listOf(server("main"), server("a"), server("b")), activeProfileId = "main", switchRule = VpnServerSwitchRule.MANUAL_FAILOVER)
        val measured = mapOf("main" to -2L, "a" to 50L, "b" to 90L)
        fun target(experience: ServerExperience) =
            VpnServerSwitchEngine.evaluateSwitchRule(settings, "main", measured, experience = experience).targetProfile?.id
        assertEquals("a", target(ServerExperience()))
        assertEquals("b", target(ServerExperience(after(50L, -2L, 50L, -2L), evening, now)))
    }
}
