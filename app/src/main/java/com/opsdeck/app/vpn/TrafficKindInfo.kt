package com.opsdeck.app.vpn

import androidx.annotation.StringRes
import com.opsdeck.app.R

/** What the app adds to a [TrafficKind]: its texts, its apps, and where its sites are at home. */
internal class TrafficKindInfo(
    @get:StringRes val titleRes: Int,
    @get:StringRes val hintRes: Int,
    /** The name inside a sentence: "Hong Kong sites and apps". */
    @get:StringRes val trafficRes: Int,
    val apps: PerAppPreset,
    /** In [apps] because its apps need them, but not of this kind themselves. */
    val sharedApps: Set<String> = emptySet(),
    /** Here its sites are reached without a server. */
    val home: VpnPlace? = null
)

private val INFO: Map<TrafficKind, TrafficKindInfo> = TrafficKind.entries.associateWith { kind ->
    when (kind) {
        TrafficKind.AI -> TrafficKindInfo(
            titleRes = R.string.vpn_route_ai, hintRes = R.string.vpn_route_ai_hint, trafficRes = R.string.vpn_route_ai,
            apps = PerAppPresets.AI_APPS, sharedApps = PerAppPresets.NON_EXCLUSIVE_AI_RUNTIME_PACKAGES
        )
        TrafficKind.HONG_KONG -> TrafficKindInfo(
            titleRes = R.string.vpn_route_hk, hintRes = R.string.vpn_route_hk_hint, trafficRes = R.string.vpn_route_hk_traffic,
            apps = PerAppPresets.HONG_KONG_APPS, home = VpnPlace.HONG_KONG
        )
        TrafficKind.CHINA -> TrafficKindInfo(
            titleRes = R.string.vpn_route_cn, hintRes = R.string.vpn_route_cn_hint, trafficRes = R.string.vpn_route_cn_traffic,
            apps = PerAppPresets.BYPASS_CN_LOCAL, home = VpnPlace.MAINLAND
        )
    }
}

internal val TrafficKind.info: TrafficKindInfo get() = INFO.getValue(this)

/** "Only AI uses the VPN". Each mix is a sentence of its own, because languages join names differently. */
private val ONLY_TITLES: Map<Set<TrafficKind>, Int> = mapOf(
    emptySet<TrafficKind>() to R.string.vpn_only_none,
    setOf(TrafficKind.AI) to R.string.vpn_only_ai,
    setOf(TrafficKind.HONG_KONG) to R.string.vpn_only_hk,
    setOf(TrafficKind.CHINA) to R.string.vpn_only_cn,
    setOf(TrafficKind.AI, TrafficKind.HONG_KONG) to R.string.vpn_only_ai_hk,
    setOf(TrafficKind.AI, TrafficKind.CHINA) to R.string.vpn_only_ai_cn,
    setOf(TrafficKind.HONG_KONG, TrafficKind.CHINA) to R.string.vpn_only_hk_cn,
    setOf(TrafficKind.AI, TrafficKind.HONG_KONG, TrafficKind.CHINA) to R.string.vpn_only_ai_hk_cn
)

/** The title when only [kinds] use the VPN. A mix without a sentence of its own gets a general one. */
@StringRes
internal fun onlyTitleRes(kinds: List<TrafficKind>): Int = ONLY_TITLES[kinds.toSet()] ?: R.string.vpn_only_some
