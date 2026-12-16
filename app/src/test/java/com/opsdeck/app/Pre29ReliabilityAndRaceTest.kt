package com.opsdeck.app

import com.opsdeck.app.model.SshRuntimeContext
import com.opsdeck.app.vpn.VpnAutoCheckInterval
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnHealth
import com.opsdeck.app.vpn.VpnHealthPolicy
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.XrayCoreBridge
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Concurrency, generation-token fencing, and failure-mode tests for 1.0.0-pre.29.
 */
class Pre29ReliabilityAndRaceTest {

    @After
    fun tearDown() {
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.stop()
    }

    @Test
    fun xrayCoreBridge_generationTokenFencingTearsDownLateReturningStart() {
        val entered = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val lateStopCalls = AtomicInteger(0)

        XrayCoreBridge.coreStarterOverride = { _, _, _ ->
            entered.countDown()
            allowFinish.await(5, TimeUnit.SECONDS)
            Result.success { lateStopCalls.incrementAndGet() }
        }

        val startThread = Thread {
            XrayCoreBridge.start(configJson = "{}", tunFd = 42, onStatus = { _, _ -> })
        }
        startThread.start()
        assertTrue("Starter hook should enter", entered.await(3, TimeUnit.SECONDS))

        // Stop while start() is still blocked -> bumps startGeneration token
        XrayCoreBridge.stop()
        assertFalse(XrayCoreBridge.isRunning())

        // Now let the stale start() return -> must detect stale generation and tear down immediately
        allowFinish.countDown()
        startThread.join(3_000)

        assertFalse("Stale start must not leave bridge running", XrayCoreBridge.isRunning())
        assertTrue("Stale start's stop handle must be invoked", lateStopCalls.get() >= 1)
    }

    @Test
    fun xrayCoreBridge_rapidStartStopCycles_leaveCleanStoppedState() {
        val startedCount = AtomicInteger(0)
        val stoppedCount = AtomicInteger(0)

        XrayCoreBridge.coreStarterOverride = { _, _, _ ->
            startedCount.incrementAndGet()
            Result.success { stoppedCount.incrementAndGet() }
        }

        repeat(10) {
            val res = XrayCoreBridge.start(configJson = "{}", tunFd = 10 + it, onStatus = { _, _ -> })
            assertTrue(res.isSuccess)
            assertTrue(XrayCoreBridge.isRunning())
            XrayCoreBridge.stop()
            assertFalse(XrayCoreBridge.isRunning())
        }

        assertEquals(10, startedCount.get())
        assertEquals(10, stoppedCount.get())
    }

    @Test
    fun sshRuntimeContext_normalizeRoutingMode_handlesConcurrentAndEdgeInputs() = runBlocking {
        val inputs = listOf("tailscale", " TAILSCALE ", "public", "dual", "", null, "unknown-mode")
        val results = (1..20).map { idx ->
            async(Dispatchers.Default) {
                SshRuntimeContext.normalizeRoutingMode(inputs[idx % inputs.size])
            }
        }.awaitAll()

        assertTrue(results.all { it in setOf("tailscale", "public", "dual") })
        assertEquals("tailscale", SshRuntimeContext.normalizeRoutingMode("  TAILSCALE "))
        assertEquals("public", SshRuntimeContext.normalizeRoutingMode("PUBLIC"))
        assertEquals("dual", SshRuntimeContext.normalizeRoutingMode("invalid"))
    }

    @Test
    fun vpnHealthPolicy_fencesStaleSessionsAndEnforcesSwitchCooldown() {
        val live = VpnRuntimeSnapshot(
            state = VpnConnectionState.CONNECTED,
            health = VpnHealth.OK,
            sessionId = 42L
        )
        assertTrue(VpnHealthPolicy.isSameLiveSession(live, 42L))
        assertFalse(VpnHealthPolicy.isSameLiveSession(live, 41L))

        val nowMs = 500_000L
        val gate = VpnHealthPolicy.gateAutoCheck(
            rule = VpnServerSwitchRule.MANUAL_FAILOVER,
            mode = VpnAutoCheckInterval.TEN_MIN,
            forced = true,
            networkChanged = false,
            coreStopped = false,
            nowMs = nowMs,
            lastCheckAtMs = nowMs - 10_000L,
            intervalMs = 900_000L,
            lastAutoSwitchAtMs = nowMs - 30_000L
        )
        assertEquals(VpnHealthPolicy.AutoCheckGate.LIVE_ONLY, gate)
    }
}
