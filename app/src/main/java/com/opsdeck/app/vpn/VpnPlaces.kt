package com.opsdeck.app.vpn

import android.content.Context
import android.telephony.TelephonyManager
import androidx.compose.runtime.Immutable
import com.google.gson.annotations.SerializedName

/** Where the user is. Each place sets every route by itself, see [usualRoutes] and [withPlace]. */
enum class VpnPlace {
    /** Behind the firewall: only China is reached directly. */
    MAINLAND,

    /** Only AI needs a server, because it refuses Hong Kong. */
    HONG_KONG,

    /** Hong Kong and China need a server in Hong Kong, and AI needs one too, because some countries refuse it. */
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

/** The automatic routes of [place], as far as there are servers for them. */
internal fun VpnSettings.usualRoutes(place: VpnPlace): PlaceRoutes = PlaceRoutes.of(place, restDirect = place != VpnPlace.MAINLAND) { kind ->
    when {
        kind.info.home == place -> TrafficRoute.DIRECT
        // Abroad, Chinese apps get a Chinese address from Hong Kong. Without a server there they go direct
        kind.countries.isEmpty() -> usualCountry(TrafficKind.HONG_KONG).takeIf { place == VpnPlace.ABROAD } ?: TrafficRoute.DIRECT
        else -> usualCountry(kind) ?: when {
            !kind.needsServer || place == VpnPlace.MAINLAND -> ""
            place == VpnPlace.HONG_KONG -> TrafficRoute.MAIN_SERVER
            else -> TrafficRoute.DIRECT
        }
    }
}

private fun VpnSettings.currentRoutes(place: VpnPlace): PlaceRoutes = PlaceRoutes.of(place, restDirect) { routeOf(it).target }

/** False when the user changed the routes of [place], which is in use. Automatic routes may always use another country for now. */
fun VpnSettings.hasUsualRoutes(place: VpnPlace): Boolean = !onlyChosenCountries && currentRoutes(place) == usualRoutes(place)

/** True when the user chose another way for [kind] than the place does; null is everything without a kind of its own. */
fun VpnSettings.isChangedByUser(kind: TrafficKind?): Boolean {
    val usual = usualRoutes(activePlace ?: return false)
    return if (kind == null) restDirect != usual.restDirect else routeOf(kind).target != usual.targetOf(kind)
}

/** The way that [kind] takes automatically in the present place, or null without a place. */
fun VpnSettings.automaticTarget(kind: TrafficKind?): String? = activePlace?.let { place ->
    val usual = usualRoutes(place)
    val rest = if (usual.restDirect) TrafficRoute.DIRECT else TrafficRoute.MAIN_SERVER
    if (kind == null) rest else usual.targetOf(kind).ifEmpty { rest }
}

/** The way that [kind] takes now, as the user sees it: a kind without a route of its own goes with everything else. */
fun VpnSettings.chosenTarget(kind: TrafficKind?): String {
    val rest = if (restDirect) TrafficRoute.DIRECT else TrafficRoute.MAIN_SERVER
    return if (kind == null) rest else routeOf(kind).target.ifEmpty { rest }
}

/** The ways the user can choose for [kind], the automatic one first. Countries that the kind refuses are left out. */
fun VpnSettings.routeChoices(kind: TrafficKind?): List<String> {
    val ends = listOf(TrafficRoute.MAIN_SERVER, TrafficRoute.DIRECT)
    if (kind == null) return ends
    val countries = routeCountries().filter { it !in kind.refusedCountries }
    val mainRefused = activeProfile?.let { VpnServerSwitchEngine.inferCountryCode(it) in kind.refusedCountries } == true
    val all = listOfNotNull(automaticTarget(kind)) + kind.countries.filter { it in countries } + countries + ends.filterNot { it == TrafficRoute.MAIN_SERVER && mainRefused }
    val chosen = chosenTarget(kind)
    return (if (chosen in all) all else listOf(chosen) + all).distinct()
}

/** The user chose [target] for [kind]. Choosing the automatic way makes the kind automatic again. */
fun VpnSettings.withChosenRoute(kind: TrafficKind?, target: String): VpnSettings {
    if (kind == null) return copy(restDirect = target == TrafficRoute.DIRECT)
    val usual = activePlace?.let { usualRoutes(it) }?.takeIf { target == automaticTarget(kind) }?.let { usual ->
        // "Like everything else" is only the automatic way while everything else is automatic too
        usual.targetOf(kind).takeIf { it.isNotEmpty() || usual.restDirect == restDirect }
    }
    return withRoute(routeOf(kind).copy(target = usual ?: target))
}

/** Undoes every change of the user to the routes of the present place. Own apps and sites stay. */
fun VpnSettings.withAutomaticRoutes(): VpnSettings {
    val here = activePlace ?: return this
    return withTargets(usualRoutes(here)).copy(onlyChosenCountries = false)
}

private fun VpnSettings.withTargets(routes: PlaceRoutes): VpnSettings = TrafficKind.entries
    .fold(this) { settings, kind -> settings.withRoute(settings.routeOf(kind).copy(target = routes.targetOf(kind))) }
    .copy(restDirect = routes.restDirect)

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
    return withTargets(routes).copy(
        place = next,
        placeRoutes = kept,
        placeKept = null,
        trafficRoutesEnabled = true,
        adBlockEnabled = true
    )
}

/**
 * Routes that the user did not change follow the servers: with the first server in the United States AI moves there, and
 * without the last one it moves on. Every choice of the user stays as it is.
 */
fun VpnSettings.withRoutesForNewServers(before: VpnSettings): VpnSettings {
    val here = activePlace ?: return this
    if (before.activePlace != here || routeCountries() == before.routeCountries()) return this
    val usualBefore = before.usualRoutes(here)
    val usualNow = usualRoutes(here)
    return TrafficKind.entries.fold(this) { settings, kind ->
        val route = settings.routeOf(kind)
        // "Never use another country" holds for a country, not for a kind that had no server
        val mayFollow = route.country == null || !onlyChosenCountries
        if (mayFollow && route.target == usualBefore.targetOf(kind)) settings.withRoute(route.copy(target = usualNow.targetOf(kind))) else settings
    }
}

/** Up to 1.1.0-rc.24 AI preferred these countries in this order, and abroad China went direct. */
private val AI_COUNTRIES_BEFORE = listOf("JP", "SG", "TW", "KR", "US", "GB", "DE")

/**
 * Once after the update: routes that are still the automatic ones of an older version become the present ones. Nobody
 * can tell them from the same choice made by hand, but any other choice stays.
 */
internal fun VpnSettings.withPresentUsualRoutes(): VpnSettings {
    if (onlyChosenCountries) return this
    val countries = routeCountries()
    fun renewed(routes: PlaceRoutes): PlaceRoutes {
        val now = usualRoutes(routes.place)
        val before = now.copy(ai = AI_COUNTRIES_BEFORE.firstOrNull { it in countries } ?: now.ai, china = TrafficRoute.DIRECT)
        return PlaceRoutes.of(routes.place, routes.restDirect) { kind ->
            if (routes.targetOf(kind) == before.targetOf(kind)) now.targetOf(kind) else routes.targetOf(kind)
        }
    }
    val kept = placeRoutes?.map(::renewed)?.filter { it != usualRoutes(it.place) }
    val here = place ?: return copy(placeRoutes = kept)
    return withTargets(renewed(currentRoutes(here))).copy(placeRoutes = kept)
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
