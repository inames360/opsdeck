package com.opsdeck.app.ui.vpn

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.opsdeck.app.R
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.LanInterfaceKind
import com.opsdeck.app.vpn.PerAppPresets
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.VpnAutoCheckInterval
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnHealth
import com.opsdeck.app.vpn.VpnPhase
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnServerChooser
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.onlyTitleRes
import com.opsdeck.app.vpn.phaseTitleRes
import java.util.Locale

/*
 * Translated labels for VPN types. The English text on the types themselves stays for logs and notifications;
 * Rc14UxFixesTest keeps both in step.
 */

@get:StringRes
internal val VpnServerChooser.titleRes: Int
    get() = when (this) {
        VpnServerChooser.USER -> R.string.vpn_choose_me
        VpnServerChooser.FASTEST -> R.string.vpn_choose_fastest
        VpnServerChooser.COUNTRY -> R.string.vpn_choose_country
    }

@get:StringRes
internal val VpnServerChooser.hintRes: Int
    get() = when (this) {
        VpnServerChooser.USER -> R.string.vpn_choose_me_hint
        VpnServerChooser.FASTEST -> R.string.vpn_choose_fastest_hint
        VpnServerChooser.COUNTRY -> R.string.vpn_choose_country_hint
    }

@get:StringRes
internal val VpnServerChooser.switchTitleRes: Int
    get() = when (this) {
        VpnServerChooser.USER -> R.string.vpn_switch_backup
        VpnServerChooser.FASTEST -> R.string.vpn_switch_steady
        VpnServerChooser.COUNTRY -> R.string.vpn_switch_abroad
    }

@get:StringRes
internal val VpnServerChooser.switchHintRes: Int
    get() = when (this) {
        VpnServerChooser.USER -> R.string.vpn_switch_backup_hint
        VpnServerChooser.FASTEST -> R.string.vpn_switch_steady_hint
        VpnServerChooser.COUNTRY -> R.string.vpn_switch_abroad_hint
    }

/** "Japan" for "JP", in the language of the app. */
@Composable
internal fun countryName(code: String): String {
    if (code == VpnServerSwitchEngine.COUNTRY_UNKNOWN) return stringResource(R.string.vpn_country_unknown)
    val locale = LocalConfiguration.current.locales[0]
    return Locale("", code).getDisplayCountry(locale).ifBlank { code }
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
internal val VpnRoutingMode.titleRes: Int
    get() = when (this) {
        VpnRoutingMode.GLOBAL_NO_ROUTING -> R.string.vpn_traffic_all
        VpnRoutingMode.BYPASS_LAN_AND_PRIVATE -> R.string.vpn_traffic_lan
        VpnRoutingMode.BYPASS_LAN_AND_CN -> R.string.vpn_traffic_cn
        VpnRoutingMode.BYPASS_LAN_CN_HK -> R.string.vpn_traffic_hk
    }

@get:StringRes
internal val VpnRoutingMode.hintRes: Int
    get() = when (this) {
        VpnRoutingMode.GLOBAL_NO_ROUTING -> R.string.vpn_traffic_all_hint
        VpnRoutingMode.BYPASS_LAN_AND_PRIVATE -> R.string.vpn_traffic_lan_hint
        VpnRoutingMode.BYPASS_LAN_AND_CN -> R.string.vpn_traffic_cn_hint
        VpnRoutingMode.BYPASS_LAN_CN_HK -> R.string.vpn_traffic_hk_hint
    }

@get:StringRes
internal val PerAppProxyMode.titleRes: Int
    get() = when (this) {
        PerAppProxyMode.ALL_APPS -> R.string.vpn_apps_all
        PerAppProxyMode.BYPASS_SELECTED -> R.string.vpn_apps_mode_bypass
        PerAppProxyMode.ONLY_SELECTED -> R.string.vpn_apps_mode_only
    }

@get:StringRes
internal val PerAppProxyMode.hintRes: Int
    get() = when (this) {
        PerAppProxyMode.ALL_APPS -> R.string.vpn_apps_mode_all_hint
        PerAppProxyMode.BYPASS_SELECTED -> R.string.vpn_apps_mode_bypass_hint
        PerAppProxyMode.ONLY_SELECTED -> R.string.vpn_apps_mode_only_hint
    }

/** Name of a built-in app group, or null for one without a translated name. */
@StringRes
internal fun appGroupTitleRes(groupId: String): Int? = when (groupId) {
    PerAppPresets.AI_APPS.id -> R.string.vpn_group_ai
    PerAppPresets.GFW_GLOBAL.id -> R.string.vpn_group_blocked_cn
    PerAppPresets.GOOGLE_SUITE.id -> R.string.vpn_group_google
    PerAppPresets.SOCIAL_CHAT.id -> R.string.vpn_group_social
    PerAppPresets.BROWSERS.id -> R.string.vpn_group_browsers
    PerAppPresets.DEV_CLOUD.id -> R.string.vpn_group_work
    PerAppPresets.MEDIA_NEWS.id -> R.string.vpn_group_media
    PerAppPresets.BYPASS_CN_LOCAL.id -> R.string.vpn_group_cn
    else -> null
}

/** Tag of an app row for [PerAppPresets.categoryTagFor]. */
@StringRes
internal fun appTagRes(tag: String): Int? = when (tag) {
    "AI" -> R.string.vpn_group_ai
    "Browser" -> R.string.vpn_group_browsers
    "Google" -> R.string.vpn_group_google
    "Social" -> R.string.vpn_group_social
    "Dev" -> R.string.vpn_group_work
    "Media" -> R.string.vpn_group_media
    "CN" -> R.string.vpn_group_cn
    else -> null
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

/**
 * Same rules as [com.opsdeck.app.vpn.VpnHealthPolicy.heroTitle]. [carriesOnly]: only this traffic uses the VPN, so the
 * title says that instead of "Protected".
 */
@StringRes
internal fun vpnTitleRes(
    state: VpnConnectionState,
    health: VpnHealth,
    isAdBlockOnly: Boolean,
    carriesOnly: List<TrafficKind>? = null,
    phase: VpnPhase = VpnPhase.USUAL
): Int = phaseTitleRes(phase) ?: when (state) {
    VpnConnectionState.CONNECTED -> if (isAdBlockOnly) R.string.vpn_title_adonly else when (health) {
        VpnHealth.DEGRADED -> R.string.vpn_title_no_traffic
        VpnHealth.VERIFYING -> R.string.vpn_title_verifying
        VpnHealth.OK -> carriesOnly?.let(::onlyTitleRes) ?: R.string.vpn_title_protected
        VpnHealth.UNKNOWN -> carriesOnly?.let(::onlyTitleRes) ?: R.string.vpn_title_connected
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
        else -> pluralStringResource(R.plurals.adb_fresh_d, days.toInt(), days.toInt())
    }
}
