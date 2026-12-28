package com.opsdeck.app.model

import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.VpnStatusWidgetProvider
import com.opsdeck.app.vpn.VpnToggleActivity
import com.opsdeck.app.vpn.XrayCoreBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class Pre6HardeningTest {

    @After
    fun tearDown() {
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.stop()
    }

    @Test
    fun `XrayCoreBridge startWithTimeout exits promptly on hung blocking starter and cleans up late success`() = runBlocking {
        val startedLatch = CountDownLatch(1)
        val releaseHungStartLatch = CountDownLatch(1)
        val lateStopCalled = CountDownLatch(1)
        val onTimedOutCalled = AtomicBoolean(false)

        XrayCoreBridge.coreStarterOverride = { _, _, _ ->
            startedLatch.countDown()
            // Simulate a genuinely hung JNI startLoop() that ignores coroutine cancellation
            releaseHungStartLatch.await(5, TimeUnit.SECONDS)
            Result.success {
                lateStopCalled.countDown()
            }
        }

        val startMs = System.currentTimeMillis()
        val result = XrayCoreBridge.startWithTimeout(
            configJson = "{}",
            tunFd = 42,
            timeoutMs = 150L,
            onTimedOut = { onTimedOutCalled.set(true) }
        )
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Starter should have entered blocking call", startedLatch.await(2, TimeUnit.SECONDS))
        assertTrue("Expected timeout failure result", result.isFailure)
        assertTrue("onTimedOut (TUN close) must fire on timeout", onTimedOutCalled.get())
        assertTrue("startWithTimeout must return promptly (took ${elapsedMs}ms)", elapsedMs < 2_000L)
        assertFalse("Core must not report running after timeout", XrayCoreBridge.isRunning())

        // Unblock the late-returning startLoop() and prove it is immediately torn down
        releaseHungStartLatch.countDown()
        assertTrue("Late-returning controller must be stopped immediately", lateStopCalled.await(3, TimeUnit.SECONDS))
        assertFalse("Core must remain stopped after late return cleanup", XrayCoreBridge.isRunning())
    }

    @Test
    fun `XrayCoreBridge startWithTimeout keeps the TUN and stops the late starter when caller coroutine is cancelled`() = runBlocking {
        val startedLatch = CountDownLatch(1)
        val releaseStartLatch = CountDownLatch(1)
        val lateStopCalled = CountDownLatch(1)
        val onTimedOutCalled = AtomicBoolean(false)

        XrayCoreBridge.coreStarterOverride = { _, _, _ ->
            startedLatch.countDown()
            releaseStartLatch.await(5, TimeUnit.SECONDS)
            Result.success { lateStopCalled.countDown() }
        }

        val job = launch(Dispatchers.Default) {
            XrayCoreBridge.startWithTimeout(
                configJson = "{}",
                tunFd = 43,
                timeoutMs = 10_000L,
                onTimedOut = { onTimedOutCalled.set(true) }
            )
        }
        try {
            assertTrue("Starter should enter blocking call", startedLatch.await(2, TimeUnit.SECONDS))
            job.cancel()
            job.join()

            assertFalse("The newer start replaces the TUN; without one apps would use the normal network", onTimedOutCalled.get())
            assertFalse("Core must not report running after cancellation", XrayCoreBridge.isRunning())

            releaseStartLatch.countDown()
            assertTrue("Late-returning starter after cancellation must tear down immediately", lateStopCalled.await(3, TimeUnit.SECONDS))
            assertFalse("Core must remain stopped after cancelled start finishes", XrayCoreBridge.isRunning())
        } finally {
            releaseStartLatch.countDown()
        }
    }

    @Test
    fun `AdBlockListManager parseFilterListWithStats samples A to Z uniformly when capped and reports total eligible`() {
        val sb = StringBuilder()
        sb.append("! Alphabetical EasyList-style fixture\n")
        for (ch in 'a'..'z') {
            for (i in 0 until 100) {
                sb.append("||${ch}%03d.ads.example.test^\n".format(i))
            }
        }
        val raw = sb.toString()

        val parsed = AdBlockListManager.parseFilterListWithStats(raw, maxDomains = 260)
        assertEquals(260, parsed.domains.size)
        assertEquals(2600, parsed.totalEligibleCount)

        // Coverage must span the full alphabet (including both 'a' and 'z'), not just the first N entries
        val firstLetters = parsed.domains.map { it.first() }.toSet()
        assertTrue("Expected 'a' domains kept", 'a' in firstLetters)
        assertTrue("Expected 'm' domains kept", 'm' in firstLetters)
        assertTrue("Expected 'z' domains kept", 'z' in firstLetters)
        assertEquals(26, firstLetters.size)

        // Deterministic across repeated runs
        val parsedAgain = AdBlockListManager.parseFilterListWithStats(raw, maxDomains = 260)
        assertEquals(parsed.domains, parsedAgain.domains)

        // Default cap must hold all ~47.4k EasyList eligible rules without truncation
        assertTrue(AdBlockListManager.MAX_DOMAINS_PER_LIST >= 50_000)
    }

    @Test
    fun `XrayCoreBridge suppresses measureDelay warnings while stopped or tearing down`() {
        XrayCoreBridge.stop()
        assertTrue(XrayCoreBridge.shouldSuppressMeasureDelayWarning(0L))
    }

    @Test
    fun `VpnStatusWidgetProvider formats widget vs direct launch source accurately`() {
        assertEquals("Home widget", VpnStatusWidgetProvider.formatToggleSourceLabel(VpnToggleActivity.SOURCE_WIDGET))
        assertEquals("VpnToggleActivity (direct)", VpnStatusWidgetProvider.formatToggleSourceLabel(VpnToggleActivity.SOURCE_DIRECT))
    }
}
