package com.opsdeck.app.vpn

/**
 * Pure, unit-testable VPN traffic accounting engine extracted from [OpsDeckVpnService].
 *
 * Separates Xray-core proxied bytes from direct bytes while eliminating Android `tun0`
 * double-counting (subtracting both Xray's physical UID bytes and its virtual `tun0` copy
 * from device-wide `TrafficStats` totals).
 */
class VpnTrafficTracker(
    initialUidRx: Long,
    initialUidTx: Long,
    initialTotRx: Long,
    initialTotTx: Long,
    initialTimeMs: Long,
    private val hasTunInterface: Boolean = true,
    /** The routes to count apart, see [VpnSettings.routeTraffic]. */
    private var routes: List<RouteTraffic> = emptyList()
) {
    data class TrafficSample(
        val proxyRxBytesPerSec: Long,
        val proxyTxBytesPerSec: Long,
        val directRxBytesPerSec: Long,
        val directTxBytesPerSec: Long,
        val proxyTotalRxBytes: Long,
        val proxyTotalTxBytes: Long,
        val directTotalRxBytes: Long,
        val directTotalTxBytes: Long,
        val routes: List<RouteTraffic> = emptyList()
    )

    private var prevUidRx: Long = initialUidRx.coerceAtLeast(0L)
    private var prevUidTx: Long = initialUidTx.coerceAtLeast(0L)
    private var prevTotRx: Long = initialTotRx.coerceAtLeast(0L)
    private var prevTotTx: Long = initialTotTx.coerceAtLeast(0L)
    private var prevTimeMs: Long = initialTimeMs

    var accProxyRx: Long = 0L
        private set
    var accProxyTx: Long = 0L
        private set
    var accDirectRx: Long = 0L
        private set
    var accDirectTx: Long = 0L
        private set

    /** Resets baseline counters (e.g. after screen-off sleep) without losing cumulative totals. */
    fun resetBaseline(
        uidRx: Long,
        uidTx: Long,
        totRx: Long,
        totTx: Long,
        nowMs: Long
    ) {
        prevUidRx = uidRx.coerceAtLeast(0L)
        prevUidTx = uidTx.coerceAtLeast(0L)
        prevTotRx = totRx.coerceAtLeast(0L)
        prevTotTx = totTx.coerceAtLeast(0L)
        prevTimeMs = nowMs
    }

    /**
     * Adds bytes that Xray counted while sampling was suspended (screen off) to the cumulative totals only.
     * Xray's counters reset on read, so without this the first sample after screen-on reports them as a huge rate.
     */
    fun absorbIntoTotalsOnly(
        proxyRxDelta: Long,
        proxyTxDelta: Long,
        directRxDelta: Long,
        directTxDelta: Long,
        lanes: Map<RouteLane, OutboundBytes> = emptyMap()
    ) {
        accProxyRx += proxyRxDelta.coerceAtLeast(0L)
        accProxyTx += proxyTxDelta.coerceAtLeast(0L)
        accDirectRx += directRxDelta.coerceAtLeast(0L)
        accDirectTx += directTxDelta.coerceAtLeast(0L)
        routes = routes.withBytes(lanes, seconds = null)
    }

    /** Records a new sample and returns computed per-second rates and cumulative totals. */
    fun recordSample(
        nowUidRx: Long,
        nowUidTx: Long,
        nowTotRx: Long,
        nowTotTx: Long,
        xrayProxyRxDelta: Long,
        xrayProxyTxDelta: Long,
        xrayDirectRxDelta: Long,
        xrayDirectTxDelta: Long,
        nowMs: Long,
        xrayLanes: Map<RouteLane, OutboundBytes> = emptyMap()
    ): TrafficSample {
        val dtSec = ((nowMs - prevTimeMs).coerceAtLeast(500L)) / 1000.0
        val cleanUidRx = nowUidRx.coerceAtLeast(0L)
        val cleanUidTx = nowUidTx.coerceAtLeast(0L)
        val cleanTotRx = nowTotRx.coerceAtLeast(0L)
        val cleanTotTx = nowTotTx.coerceAtLeast(0L)

        val uidRxDelta = (cleanUidRx - prevUidRx).coerceAtLeast(0L)
        val uidTxDelta = (cleanUidTx - prevUidTx).coerceAtLeast(0L)
        val totRxDelta = (cleanTotRx - prevTotRx).coerceAtLeast(0L)
        val totTxDelta = (cleanTotTx - prevTotTx).coerceAtLeast(0L)

        val pRxDelta = xrayProxyRxDelta.coerceAtLeast(0L)
        val pTxDelta = xrayProxyTxDelta.coerceAtLeast(0L)
        val xDirectRx = xrayDirectRxDelta.coerceAtLeast(0L)
        val xDirectTx = xrayDirectTxDelta.coerceAtLeast(0L)

        val xrayAllRx = pRxDelta + xDirectRx
        val xrayAllTx = pTxDelta + xDirectTx
        val bypassedDirectRx = if (hasTunInterface) (totRxDelta - uidRxDelta - xrayAllRx).coerceAtLeast(0L) else (totRxDelta - uidRxDelta).coerceAtLeast(0L)
        val bypassedDirectTx = if (hasTunInterface) (totTxDelta - uidTxDelta - xrayAllTx).coerceAtLeast(0L) else (totTxDelta - uidTxDelta).coerceAtLeast(0L)
        val dRxDelta = xDirectRx + bypassedDirectRx
        val dTxDelta = xDirectTx + bypassedDirectTx

        prevUidRx = cleanUidRx
        prevUidTx = cleanUidTx
        prevTotRx = cleanTotRx
        prevTotTx = cleanTotTx
        prevTimeMs = nowMs

        accProxyRx += pRxDelta
        accProxyTx += pTxDelta
        accDirectRx += dRxDelta
        accDirectTx += dTxDelta

        // What went past the core has no route there
        val inCore = xrayLanes[RouteLane.DIRECT] ?: OutboundBytes()
        val direct = OutboundBytes(received = inCore.received + bypassedDirectRx, sent = inCore.sent + bypassedDirectTx)
        routes = routes.withBytes(xrayLanes + (RouteLane.DIRECT to direct), dtSec)

        return TrafficSample(
            proxyRxBytesPerSec = (pRxDelta / dtSec).toLong(),
            proxyTxBytesPerSec = (pTxDelta / dtSec).toLong(),
            directRxBytesPerSec = (dRxDelta / dtSec).toLong(),
            directTxBytesPerSec = (dTxDelta / dtSec).toLong(),
            proxyTotalRxBytes = accProxyRx,
            proxyTotalTxBytes = accProxyTx,
            directTotalRxBytes = accDirectRx,
            directTotalTxBytes = accDirectTx,
            routes = routes
        )
    }
}
