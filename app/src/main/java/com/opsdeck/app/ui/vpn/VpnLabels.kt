package com.opsdeck.app.ui.vpn

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.opsdeck.app.R
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.LanInterfaceKind
import com.opsdeck.app.vpn.VpnAutoCheckInterval
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnHealth
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnTunnelMode

/*
 * Translated labels for VPN types. The English text on the types themselves stays for logs and notifications;
 * VpnTranslationTest keeps both in step.
 */

@get:StringRes
internal val VpnServerSwitchRule.shortRes: Int
    get() = when (this) {
        VpnServerSwitchRule.AUTO_BEST_MS -> R.string.vpn_rule_fastest
        VpnServerSwitchRule.COUNTRY_BEST -> R.string.vpn_rule_country
        VpnServerSwitchRule.MANUAL_FAILOVER -> R.string.vpn_rule_failover
        VpnServerSwitchRule.MANUAL_STRICT -> R.string.vpn_rule_lock
        VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL -> R.string.vpn_rule_country_fb
        VpnServerSwitchRule.SMART_STICKY -> R.string.vpn_rule_sticky
    }

@get:StringRes
internal val VpnServerSwitchRule.titleRes: Int
    get() = when (this) {
        VpnServerSwitchRule.AUTO_BEST_MS -> R.string.vpn_rule_fastest_title
        VpnServerSwitchRule.COUNTRY_BEST -> R.string.vpn_rule_country_title
        VpnServerSwitchRule.MANUAL_FAILOVER -> R.string.vpn_rule_failover_title
        VpnServerSwitchRule.MANUAL_STRICT -> R.string.vpn_rule_lock_title
        VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL -> R.string.vpn_rule_country_fb_title
        VpnServerSwitchRule.SMART_STICKY -> R.string.vpn_rule_sticky_title
    }

@get:StringRes
internal val VpnServerSwitchRule.subtitleRes: Int
    get() = when (this) {
        VpnServerSwitchRule.AUTO_BEST_MS -> R.string.vpn_rule_fastest_sub
        VpnServerSwitchRule.COUNTRY_BEST -> R.string.vpn_rule_country_sub
        VpnServerSwitchRule.MANUAL_FAILOVER -> R.string.vpn_rule_failover_sub
        VpnServerSwitchRule.MANUAL_STRICT -> R.string.vpn_rule_lock_sub
        VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL -> R.string.vpn_rule_country_fb_sub
        VpnServerSwitchRule.SMART_STICKY -> R.string.vpn_rule_sticky_sub
    }

@get:StringRes
internal val VpnAutoCheckInterval.shortRes: Int
    get() = when (this) {
        VpnAutoCheckInterval.NEVER -> R.string.vpn_int_never
        VpnAutoCheckInterval.ON_DISCONNECT_ONLY -> R.string.vpn_int_drop
        VpnAutoCheckInterval.TEN_MIN -> R.string.vpn_int_10m
        VpnAutoCheckInterval.THIRTY_MIN -> R.string.vpn_int_30m
        VpnAutoCheckInterval.SIX_HOURS -> R.string.vpn_int_6h
    }

@get:StringRes
internal val VpnRoutingMode.shortRes: Int
    get() = when (this) {
        VpnRoutingMode.GLOBAL_NO_ROUTING -> R.string.vpn_route_none
        VpnRoutingMode.BYPASS_LAN_AND_PRIVATE -> R.string.vpn_routing_split_lan
        VpnRoutingMode.BYPASS_LAN_AND_CN -> R.string.vpn_routing_lan_cn
        VpnRoutingMode.BYPASS_LAN_CN_HK -> R.string.vpn_route_hk
    }

@get:StringRes
internal val VpnRoutingMode.subtitleRes: Int
    get() = when (this) {
        VpnRoutingMode.GLOBAL_NO_ROUTING -> R.string.vpn_route_none_sub
        VpnRoutingMode.BYPASS_LAN_AND_PRIVATE -> R.string.vpn_route_lan_sub
        VpnRoutingMode.BYPASS_LAN_AND_CN -> R.string.vpn_route_cn_sub
        VpnRoutingMode.BYPASS_LAN_CN_HK -> R.string.vpn_route_hk_sub
    }

@get:StringRes
internal val VpnTunnelMode.shortRes: Int
    get() = if (this == VpnTunnelMode.TUN_VPN) R.string.vpn_mode_tun else R.string.vpn_mode_proxy

@get:StringRes
internal val VpnTunnelMode.subtitleRes: Int
    get() = if (this == VpnTunnelMode.TUN_VPN) R.string.vpn_mode_tun_sub else R.string.vpn_mode_proxy_sub

@get:StringRes
internal val LanInterfaceKind.labelRes: Int
    get() = when (this) {
        LanInterfaceKind.HOTSPOT -> R.string.vpn_lan_hotspot
        LanInterfaceKind.USB_TETHER -> R.string.vpn_lan_usb
        LanInterfaceKind.ETHERNET -> R.string.vpn_lan_ethernet
        LanInterfaceKind.WIFI_LAN -> R.string.vpn_lan_wifi
    }

/** Same rules as [com.opsdeck.app.vpn.VpnHealthPolicy.heroTitle]. */
@StringRes
internal fun vpnTitleRes(state: VpnConnectionState, health: VpnHealth, isAdBlockOnly: Boolean): Int = when (state) {
    VpnConnectionState.CONNECTED -> if (isAdBlockOnly) R.string.vpn_title_adonly else when (health) {
        VpnHealth.DEGRADED -> R.string.vpn_title_no_traffic
        VpnHealth.VERIFYING -> R.string.vpn_title_verifying
        VpnHealth.OK -> R.string.vpn_title_protected
        VpnHealth.UNKNOWN -> R.string.vpn_title_connected
    }
    VpnConnectionState.CONNECTING -> R.string.vpn_title_connecting
    VpnConnectionState.ERROR -> R.string.vpn_title_error
    VpnConnectionState.DISCONNECTED -> R.string.vpn_title_off
}

/** Description of a downloadable filter list, or null for a list without a translated one. */
@StringRes
internal fun filterListDescriptionRes(listId: String): Int? = when (listId) {
    AdBlockListManager.LIST_AWAVENUE_ADS -> R.string.adb_desc_awavenue
    AdBlockListManager.LIST_EASYLIST -> R.string.adb_desc_easylist
    AdBlockListManager.LIST_EASYLIST_CHINA -> R.string.adb_desc_easylist_cn
    AdBlockListManager.LIST_ANTI_AD -> R.string.adb_desc_antiad
    AdBlockListManager.LIST_EASYPRIVACY -> R.string.adb_desc_easyprivacy
    AdBlockListManager.LIST_OISD_SMALL -> R.string.adb_desc_oisd
    AdBlockListManager.LIST_STEVENBLACK -> R.string.adb_desc_stevenblack
    AdBlockListManager.LIST_PETER_LOWE -> R.string.adb_desc_peterlowe
    else -> null
}

/** Same rules as [AdBlockListManager.formatFreshnessLabel]. */
@Composable
internal fun adBlockFreshnessText(lastUpdatedMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (lastUpdatedMs <= 0L) return stringResource(R.string.adb_not_downloaded)
    val hours = (nowMs - lastUpdatedMs).coerceAtLeast(0L) / 3_600_000L
    val days = hours / 24
    return when {
        AdBlockListManager.isStale(lastUpdatedMs, nowMs) -> stringResource(R.string.adb_stale, days)
        hours < 1L -> stringResource(R.string.adb_fresh_now)
        days < 1L -> stringResource(R.string.adb_fresh_h, hours)
        else -> stringResource(R.string.adb_fresh_d, days)
    }
}
