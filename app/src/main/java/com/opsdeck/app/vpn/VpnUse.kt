package com.opsdeck.app.vpn

import android.content.Context
import androidx.annotation.StringRes
import com.opsdeck.app.R
import java.util.Locale

/*
 * What the VPN is used for. Where everything else goes without VPN, "Protected" and the name of the main server would
 * say more than is true, so every place that shows the status asks here.
 */

/** The kinds of traffic that [rules] send through a server. */
internal fun kindsOnServers(rules: List<TrafficRouteRule>): List<TrafficKind> = rules.filter { rule ->
    when (val exit = rule.exit) {
        RouteExit.Direct -> false
        RouteExit.MainServer -> true
        is RouteExit.Servers -> exit.servers.isNotEmpty()
    }
}.map { it.kind }

/** The only traffic in the VPN right now, without what goes direct for now; null when everything uses it. */
internal val VpnRuntimeSnapshot.carriesOnly: List<TrafficKind>?
    get() = vpnOnlyFor?.filter { kind -> standIns.none { it.kind == kind && it.via == TrafficRoute.DIRECT } }

/** "Only AI uses the VPN" */
@StringRes
internal fun onlyTitleRes(kinds: List<TrafficKind>): Int {
    val ai = TrafficKind.AI in kinds
    val hongKong = TrafficKind.HONG_KONG in kinds
    val china = TrafficKind.CHINA in kinds
    return when {
        ai && hongKong && china -> R.string.vpn_only_ai_hk_cn
        ai && hongKong -> R.string.vpn_only_ai_hk
        ai && china -> R.string.vpn_only_ai_cn
        hongKong && china -> R.string.vpn_only_hk_cn
        ai -> R.string.vpn_only_ai
        hongKong -> R.string.vpn_only_hk
        china -> R.string.vpn_only_cn
        else -> R.string.vpn_only_none
    }
}

/** What stands under [onlyTitleRes]. */
@StringRes
internal fun onlyHintRes(kinds: List<TrafficKind>): Int = if (kinds.isEmpty()) R.string.vpn_only_none_hint else R.string.vpn_only_rest

/** Title and hint for the widget, the tile and the notification; null when the usual ones are right. */
internal fun VpnRuntimeSnapshot.onlyTexts(context: Context): Pair<String, String>? {
    if (state != VpnConnectionState.CONNECTED || health == VpnHealth.DEGRADED || health == VpnHealth.VERIFYING) return null
    return carriesOnly?.let { context.getString(onlyTitleRes(it)) to context.getString(onlyHintRes(it)) }
}

/**
 * How the traffic goes right now, for the notification: "AI → United States", then "Everything else → No VPN". What goes
 * the same way shares a line. Empty without routes.
 */
internal fun routeLines(context: Context, settings: VpnSettings, standIns: List<RouteStandIn>): List<String> {
    if (!settings.usesTrafficRoutes) return emptyList()
    val rest = if (settings.sendsRestDirect) TrafficRoute.DIRECT else TrafficRoute.MAIN_SERVER
    fun placeName(target: String): String = when (target) {
        TrafficRoute.DIRECT -> context.getString(R.string.vpn_route_direct)
        TrafficRoute.MAIN_SERVER -> context.getString(R.string.vpn_route_main_server)
        "HK" -> context.getString(R.string.vpn_route_hk)
        VpnServerSwitchEngine.COUNTRY_UNKNOWN -> context.getString(R.string.vpn_country_unknown)
        else -> Locale("", target).getDisplayCountry(context.resources.configuration.locales[0]).ifBlank { target }
    }
    val ways = TrafficKind.entries.map { kind ->
        val name = context.getString(
            when (kind) {
                TrafficKind.AI -> R.string.vpn_route_ai
                TrafficKind.HONG_KONG -> R.string.vpn_route_hk_traffic
                TrafficKind.CHINA -> R.string.vpn_route_cn_traffic
            }
        )
        val standIn = standIns.find { it.kind == kind }
        val place = placeName(standIn?.via ?: settings.routeOf(kind).target.ifEmpty { rest })
        name to if (standIn != null) context.getString(R.string.vpn_route_for_now, place) else place
    } + (context.getString(R.string.vpn_route_rest) to placeName(rest))
    return ways.groupBy({ it.second }, { it.first }).map { (place, names) -> "${names.joinToString(" / ")} → $place" }
}

/** [routeLines] of the running tunnel; Ads only uses none. */
internal fun VpnRuntimeSnapshot.runningRouteLines(context: Context): List<String> =
    if (activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) emptyList()
    else OpsDeckVpnService.runningRoutes?.let { routeLines(context, it.settings, standIns) }.orEmpty()

/** Why nothing gets through: the main server, or the phone's own connection where the main server is not used. */
@StringRes
internal fun VpnRuntimeSnapshot.noTrafficHintRes(): Int =
    if (isMainServerIdle) R.string.vpn_only_no_internet_hint else R.string.vpn_no_traffic_hint

/** What the main server does with these settings. */
internal sealed interface MainServerUse {
    /** Everything without a choice of its own goes through it. */
    data object Everything : MainServerUse

    /** Only [kinds] go through it. */
    data class Only(val kinds: List<TrafficKind>) : MainServerUse

    /** AI moves to it when no server in the chosen country answers. */
    data object BackupForAi : MainServerUse

    data object Unused : MainServerUse
}

/**
 * [mainServerUse] of [server], the one in use or the one that would connect. Null while that is not known: until it
 * connects, an automatic rule has not picked the main server.
 */
internal fun VpnSettings.knownMainServerUse(server: VpnProfile?, isConnected: Boolean): MainServerUse? =
    server?.takeIf { isConnected || VpnServerChooser.of(switchRule) == VpnServerChooser.USER }?.let { mainServerUse(it) }

internal fun VpnSettings.mainServerUse(main: VpnProfile): MainServerUse {
    if (!sendsRestDirect) return MainServerUse.Everything
    val ways = TrafficKind.entries.associateWith { kind -> routeWays(kind, main)?.options.orEmpty() }
    // It is one of the servers of the chosen country, or the first one to try because that country has none
    val kinds = TrafficKind.entries.filter { kind ->
        val options = ways.getValue(kind)
        routeOf(kind).target == TrafficRoute.MAIN_SERVER || options.firstOrNull()?.isMain == true || options.any { it.isMain && it.rank == 0 }
    }
    return when {
        kinds.isNotEmpty() -> MainServerUse.Only(kinds)
        // Hong Kong and China go without VPN when their servers fail, so only AI can need it
        ways.getValue(TrafficKind.AI).any { it.isMain } -> MainServerUse.BackupForAi
        else -> MainServerUse.Unused
    }
}
