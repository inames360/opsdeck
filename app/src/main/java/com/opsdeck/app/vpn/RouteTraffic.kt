package com.opsdeck.app.vpn

import androidx.compose.runtime.Immutable

/** What the speed is counted for: a kind of traffic with a route of its own, or all other traffic by its way out. */
enum class RouteLane(val kind: TrafficKind?) {
    AI(TrafficKind.AI),
    HONG_KONG(TrafficKind.HONG_KONG),
    CHINA(TrafficKind.CHINA),

    /** No route of its own, through the main server. */
    SERVER(null),

    /** No route of its own, without VPN. Also apps that are left out of the VPN. */
    DIRECT(null);

    companion object {
        /** The lane of an outbound of the core, or null for one that carries nothing by itself. */
        fun ofOutbound(coreTag: String): RouteLane? {
            val (kind, tag) = TrafficRouteTags.split(coreTag)
            val own = entries.find { kind != null && it.kind == kind }
            return when {
                own != null -> own
                tag == TrafficRouteTags.DIRECT || tag == TrafficRouteTags.LAN_DIRECT -> DIRECT
                tag == TrafficRouteTags.MAIN || tag.startsWith("${TrafficRouteTags.PREFIX}s-") -> SERVER
                else -> null
            }
        }
    }
}

/** Speed and data of one route since the VPN was connected. */
@Immutable
data class RouteTraffic(
    val lane: RouteLane,
    /** Where it was set to go, as in [TrafficRoute.target]. A server that stands in is in [VpnRuntimeSnapshot.standIns]. */
    val target: String,
    /** "Everything else". The other lane without a kind has only what belongs to no route, such as the home network. */
    val isRest: Boolean = false,
    val rxBytesPerSec: Long = 0L,
    val txBytesPerSec: Long = 0L,
    val totalBytes: Long = 0L
)

/** One entry for each route of a tunnel that starts with these settings; none where nothing has a route of its own. */
internal fun VpnSettings.routeTraffic(): List<RouteTraffic> {
    val own = RouteLane.entries.filter { lane -> lane.kind != null && usesTrafficRoutes && routeOf(lane.kind).target.isNotEmpty() }
    if (own.isEmpty()) return emptyList()
    return own.map { RouteTraffic(it, target = it.kind?.let { kind -> routeOf(kind).target }.orEmpty()) } +
        RouteTraffic(RouteLane.SERVER, TrafficRoute.MAIN_SERVER, isRest = !sendsRestDirect) +
        RouteTraffic(RouteLane.DIRECT, TrafficRoute.DIRECT, isRest = sendsRestDirect)
}

/** [bytes] of the last [seconds] on top of what was there; null seconds: nobody knows how long it took, so no speed. */
internal fun List<RouteTraffic>.withBytes(bytes: Map<RouteLane, OutboundBytes>, seconds: Double?): List<RouteTraffic> = map { route ->
    val new = bytes[route.lane] ?: OutboundBytes()
    val received = new.received.coerceAtLeast(0L)
    val sent = new.sent.coerceAtLeast(0L)
    route.copy(
        rxBytesPerSec = if (seconds == null) 0L else (received / seconds).toLong(),
        txBytesPerSec = if (seconds == null) 0L else (sent / seconds).toLong(),
        totalBytes = route.totalBytes + received + sent
    )
}
