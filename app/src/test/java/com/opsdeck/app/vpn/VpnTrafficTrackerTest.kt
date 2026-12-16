package com.opsdeck.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class VpnTrafficTrackerTest {

    @Test
    fun recordSample_eliminatesTun0DoubleCountingForProxyTraffic() {
        val tracker = VpnTrafficTracker(
            initialUidRx = 1000L,
            initialUidTx = 500L,
            initialTotRx = 10_000L,
            initialTotTx = 5_000L,
            initialTimeMs = 1_000L
        )

        // 2000B proxied traffic appears once in UID (physical socket) and once in tun0 -> 4000B in total TrafficStats.
        // Direct bypassed traffic should be 0B, not 2000B.
        val sample = tracker.recordSample(
            nowUidRx = 3000L,
            nowUidTx = 1500L,
            nowTotRx = 14_000L,
            nowTotTx = 7_000L,
            xrayProxyRxDelta = 2000L,
            xrayProxyTxDelta = 1000L,
            xrayDirectRxDelta = 0L,
            xrayDirectTxDelta = 0L,
            nowMs = 3_000L
        )

        assertEquals(1000L, sample.proxyRxBytesPerSec)
        assertEquals(500L, sample.proxyTxBytesPerSec)
        assertEquals(0L, sample.directRxBytesPerSec)
        assertEquals(0L, sample.directTxBytesPerSec)
        assertEquals(2000L, sample.proxyTotalRxBytes)
        assertEquals(0L, sample.directTotalRxBytes)
    }

    @Test
    fun recordSample_accumulatesBypassedAndXrayDirectTrafficAccurately() {
        val tracker = VpnTrafficTracker(0L, 0L, 0L, 0L, 0L)

        // 1000B Xray-direct + 500B bypassed direct app = 2500B total (1000 UID + 1000 tun0 + 500 bypassed)
        val sample = tracker.recordSample(
            nowUidRx = 1000L,
            nowUidTx = 0L,
            nowTotRx = 2500L,
            nowTotTx = 0L,
            xrayProxyRxDelta = 0L,
            xrayProxyTxDelta = 0L,
            xrayDirectRxDelta = 1000L,
            xrayDirectTxDelta = 0L,
            nowMs = 1_000L
        )

        assertEquals(1500L, sample.directRxBytesPerSec)
        assertEquals(1500L, sample.directTotalRxBytes)
        assertEquals(0L, sample.proxyTotalRxBytes)
    }

    @Test
    fun resetBaseline_preservesCumulativeTotalsAcrossSleep() {
        val tracker = VpnTrafficTracker(0L, 0L, 0L, 0L, 0L)
        tracker.recordSample(1000L, 0L, 2000L, 0L, 1000L, 0L, 0L, 0L, 1_000L)
        tracker.resetBaseline(5000L, 0L, 10_000L, 0L, 11_000L)
        val after = tracker.recordSample(6000L, 0L, 12_000L, 0L, 1000L, 0L, 0L, 0L, 13_000L)

        assertEquals(2000L, after.proxyTotalRxBytes)
        assertEquals(500L, after.proxyRxBytesPerSec)
    }
}
