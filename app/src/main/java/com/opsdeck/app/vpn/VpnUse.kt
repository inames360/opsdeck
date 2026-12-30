package com.opsdeck.app.vpn

import android.content.Context
import androidx.annotation.StringRes
import com.opsdeck.app.R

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

/** The servers of a chosen country do not answer and no other server helps: that traffic goes direct for now, or nowhere. */
internal val VpnRuntimeSnapshot.isPartlyDown: Boolean
    get() = standIns.any { it.via == TrafficRoute.DIRECT } || routesDown.any { country -> standIns.none { it.country == country } }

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
