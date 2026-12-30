package com.opsdeck.app.vpn

import android.content.Context
import android.telephony.TelephonyManager
import androidx.compose.runtime.Immutable
import com.google.gson.annotations.SerializedName

/** Where the user is. Each place needs other routes, see [withPlace]. */
enum class VpnPlace {
    /** Behind the firewall: only China is reached directly. */
    MAINLAND,

    /** Only AI needs a server, because it refuses Hong Kong. */
    HONG_KONG,

    /** Hong Kong needs a server, and so does AI, because some countries refuse it. The user can send AI direct. */
    ABROAD
}

/** The routes the user changed for a place they are not in now. A new kind of traffic needs a field here, to be saved. */
@Immutable
data class PlaceRoutes(
    @SerializedName("place") val place: VpnPlace,
    /** [TrafficRoute.target] of each kind. */
    @SerializedName("ai") val ai: String = "",
    @SerializedName("hongKong") val hongKong: String = "",
    @SerializedName("china") val china: String = "",
    @SerializedName("restDirect") val restDirect: Boolean = false
) {
    fun targetOf(kind: TrafficKind): String = when (kind) {
        TrafficKind.AI -> ai
        TrafficKind.HONG_KONG -> hongKong
        TrafficKind.CHINA -> china
    }

    companion object {
        internal fun of(place: VpnPlace, restDirect: Boolean, targetOf: (TrafficKind) -> String): PlaceRoutes = PlaceRoutes(
            place, ai = targetOf(TrafficKind.AI), hongKong = targetOf(TrafficKind.HONG_KONG), china = targetOf(TrafficKind.CHINA), restDirect = restDirect
        )
    }
}

/** The place whose routes are in use; null when none was chosen or the routes are off. */
val VpnSettings.activePlace: VpnPlace? get() = place.takeIf { trafficRoutesEnabled }

/** The country of the servers that [kind] uses if the user chooses nothing, or null without such a server. */
private fun VpnSettings.usualCountry(kind: TrafficKind): String? {
    val countries = routeCountries()
    return kind.countries.firstOrNull { it in countries } ?: countries.firstOrNull { kind.needsServer && kind.accepts(it) }
}

/** The usual routes of [place], as far as there are servers for them. */
internal fun VpnSettings.usualRoutes(place: VpnPlace): PlaceRoutes = PlaceRoutes.of(place, restDirect = place != VpnPlace.MAINLAND) { kind ->
    when {
        kind.countries.isEmpty() || kind.info.home == place -> TrafficRoute.DIRECT
        else -> usualCountry(kind) ?: when {
            !kind.needsServer || place == VpnPlace.MAINLAND -> ""
            place == VpnPlace.HONG_KONG -> TrafficRoute.MAIN_SERVER
            else -> TrafficRoute.DIRECT
        }
    }
}

private fun VpnSettings.currentRoutes(place: VpnPlace): PlaceRoutes = PlaceRoutes.of(place, restDirect) { routeOf(it).target }

/** False when the user changed the routes of [place], which is in use. The AI switch of [VpnPlace.ABROAD] has its own words. */
fun VpnSettings.hasUsualRoutes(place: VpnPlace): Boolean {
    val usual = usualRoutes(place)
    val current = currentRoutes(place)
    return current == usual || (place == VpnPlace.ABROAD && current.ai in listOf(TrafficRoute.DIRECT, aiServerAbroad()) && current.copy(ai = usual.ai) == usual)
}

/** Where AI goes abroad when it does not go direct, or null without a server that may work for it. */
fun VpnSettings.aiServerAbroad(): String? = usualCountry(TrafficKind.AI) ?: TrafficRoute.MAIN_SERVER.takeIf { hasServerWithoutCountry() }

/** For [VpnPlace.ABROAD]: the user knows whether the country refuses AI. Kept for the next trip like every changed route. */
fun VpnSettings.withAiThroughServer(on: Boolean): VpnSettings =
    withRoute(routeOf(TrafficKind.AI).copy(target = aiServerAbroad()?.takeIf { on } ?: TrafficRoute.DIRECT))

/** False when AI leaves without a server, also as part of all other traffic. */
val VpnSettings.sendsAiThroughServer: Boolean
    get() = when (routeOf(TrafficKind.AI).target) {
        TrafficRoute.DIRECT -> false
        "" -> !sendsRestDirect
        else -> true
    }

private fun VpnSettings.hasServerWithoutCountry(): Boolean =
    profiles.any { VpnServerSwitchEngine.isSyncedProfile(it) && VpnServerSwitchEngine.inferCountryCode(it) == VpnServerSwitchEngine.COUNTRY_UNKNOWN }

/**
 * Switches to the routes of [next] and keeps the ones of the place before, if the user changed them. The user's own apps
 * and sites belong to a kind of traffic, so they stay the same everywhere. Ads are blocked in every place.
 */
fun VpnSettings.withPlace(next: VpnPlace): VpnSettings {
    // Routes set up before there were places are the ones for the mainland
    val before = place ?: VpnPlace.MAINLAND.takeIf { trafficRoutes != null }
    val kept = placeRoutes.orEmpty().filter { it.place != before }.toMutableList()
    if (before != null) currentRoutes(before).takeIf { it != usualRoutes(before) }?.let { kept += it }
    val routes = if (before == next) currentRoutes(next) else kept.find { it.place == next } ?: usualRoutes(next)
    return TrafficKind.entries.fold(this) { settings, kind -> settings.withRoute(settings.routeOf(kind).copy(target = routes.targetOf(kind))) }.copy(
        place = next,
        placeRoutes = kept,
        placeKept = null,
        restDirect = routes.restDirect,
        trafficRoutesEnabled = true,
        adBlockEnabled = true
    )
}

/**
 * Gives a kind of traffic its usual way out when the first server for it arrives after the place was chosen. A way out
 * that works, and every choice of the user, stays as it is.
 */
fun VpnSettings.withRoutesForNewServers(before: VpnSettings): VpnSettings {
    val here = activePlace ?: return this
    if (before.activePlace != here || routeCountries() == before.routeCountries()) return this
    val usualBefore = before.usualRoutes(here)
    val usualNow = usualRoutes(here)
    // A server that does not say its country may already carry this traffic, and an account must not change its country
    val mainMayWork = before.hasServerWithoutCountry()
    return TrafficKind.entries.fold(this) { settings, kind ->
        val target = routeOf(kind).target
        val hadNoServer = target.isEmpty() || (target == TrafficRoute.MAIN_SERVER && !mainMayWork)
        // Abroad AI goes direct only for want of a server, unless the user chose that with a server there
        val wentDirectForNow = target == TrafficRoute.DIRECT && usualNow.targetOf(kind) != target
        if ((hadNoServer || wentDirectForNow) && target == usualBefore.targetOf(kind)) settings.withRoute(settings.routeOf(kind).copy(target = usualNow.targetOf(kind)))
        else settings
    }
}

/** The place to offer, or null: nothing known, already there, or the user wants to stay with the present one. */
fun VpnSettings.placeToOffer(found: VpnPlace?): VpnPlace? {
    val current = activePlace ?: return null
    return found?.takeIf { it != current && it != placeKept }
}

@Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
internal fun cleanPlaceRoutes(routes: List<PlaceRoutes?>?): List<PlaceRoutes>? =
    routes?.mapNotNull { saved ->
        if (saved == null || saved.place == null) null
        else PlaceRoutes.of(saved.place, saved.restDirect) { TrafficRoute.cleanTarget(saved.targetOf(it)) }
    }?.distinctBy { it.place }

/** Reads the country of the mobile network. That needs no permission and no location; Wi-Fi alone tells nothing. */
object PlaceFinder {
    data class Found(val place: VpnPlace, /** A foreign SIM: its mobile data usually leaves from its home country. */ val isRoaming: Boolean)

    fun find(context: Context): Found? {
        val phone = context.getSystemService(TelephonyManager::class.java) ?: return null
        val place = placeOf(phone.networkCountryIso.orEmpty()) ?: return null
        return Found(place, phone.isNetworkRoaming)
    }

    internal fun placeOf(countryIso: String): VpnPlace? = when (countryIso.trim().lowercase()) {
        "" -> null
        "cn" -> VpnPlace.MAINLAND
        "hk" -> VpnPlace.HONG_KONG
        else -> VpnPlace.ABROAD
    }
}
