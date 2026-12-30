package com.opsdeck.app.work

import com.jcraft.jsch.JSch
import com.opsdeck.app.model.SshPolicy
import com.opsdeck.app.model.SshPool
import com.opsdeck.app.vpn.VpnTrafficMonitor
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundBatteryTest {

    @Test
    fun `keepalives slow down in the background but stay inside the usual NAT timeout`() {
        assertEquals(45_000, SshPolicy.keepAliveIntervalMs(isAppInForeground = true))
        val background = SshPolicy.keepAliveIntervalMs(isAppInForeground = false)
        assertTrue(background in 180_000..290_000)
    }

    @Test
    fun `switching between foreground and background is tracked`() {
        val pool = SshPool()
        pool.onAppForegrounded()
        assertTrue(pool.isAppInForeground)
        pool.onAppBackgrounded()
        assertFalse(pool.isAppInForeground)
        assertEquals(0, pool.sessions.disconnectIdleBackgroundSessions("test"))
    }

    @Test
    fun `an unconnected session accepts a new keepalive interval`() {
        val session = JSch().getSession("user", "host.example.net", 22)
        session.serverAliveInterval = 240_000
        assertEquals(240_000, session.serverAliveInterval)
    }

    @Test
    fun `the traffic notification is redrawn less often in battery saver`() {
        assertEquals(10_000L, VpnTrafficMonitor.notificationIntervalMs(isPowerSaveMode = false))
        assertEquals(30_000L, VpnTrafficMonitor.notificationIntervalMs(isPowerSaveMode = true))
    }

    @Test
    fun `background workers close the sessions they opened`() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        listOf("FleetSyncWorker", "AiHealthAndSslWorker").forEach { name ->
            val source = File(dir, "com/opsdeck/app/work/$name.kt").readText()
            val end = source.substringAfter("} finally {").substringBefore("\n    }")
            assertTrue(name, "isAppInForeground" in end && "disconnectIdleBackgroundSessions(\"worker_done\")" in end)
        }
    }
}
