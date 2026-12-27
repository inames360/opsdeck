package com.opsdeck.app.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import android.system.OsConstants
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Immutable
import com.google.gson.annotations.SerializedName
import libv2ray.ProcessFinder
import java.net.InetAddress
import java.net.InetSocketAddress

/** Where one kind of traffic goes, see [VpnSettings.trafficRoutes]. */
@Immutable
data class TrafficRoute(
    @SerializedName("kind") val kind: TrafficKind,
    /** Empty = like all other traffic, [DIRECT], [MAIN_SERVER], or the country code of the servers to use. */
    @SerializedName("target") val target: String = "",
    /** The user's changes to the apps found automatically, so an AI app installed later still joins. */
    @SerializedName("addedApps") val addedApps: List<String> = emptyList(),
    @SerializedName("removedApps") val removedApps: List<String> = emptyList(),
    @SerializedName("sites") val sites: List<String> = emptyList()
) {
    val isDirect: Boolean get() = target == DIRECT
    val country: String? get() = target.takeIf { it.isNotEmpty() && it != DIRECT && it != MAIN_SERVER }

    companion object {
        const val DIRECT = "DIRECT"

        /** The VPN server in use, for when all other traffic goes direct. */
        const val MAIN_SERVER = "VPN"

        /** Anything but a known target counts as "like all other traffic". */
        internal fun cleanTarget(raw: String?): String {
            val target = raw?.trim()?.uppercase().orEmpty()
            return if (target == DIRECT || (target.length in 2..3 && target.all { it in 'A'..'Z' })) target else ""
        }
    }
}

fun VpnSettings.routeOf(kind: TrafficKind): TrafficRoute = trafficRoutes.orEmpty().find { it.kind == kind } ?: TrafficRoute(kind)

fun VpnSettings.withRoute(route: TrafficRoute): VpnSettings =
    copy(trafficRoutes = TrafficKind.entries.map { if (it == route.kind) route else routeOf(it) })

/** Countries with a server that can carry traffic; servers without a country cannot be chosen by country. */
fun VpnSettings.routeCountries(): List<String> =
    VpnServerSwitchEngine.availableCountries(profiles.filter { VpnServerSwitchEngine.isSyncedProfile(it) })
        .filter { it != VpnServerSwitchEngine.COUNTRY_UNKNOWN }.sorted()

/** Turns the routes on or off. The first time, AI, Hong Kong and China get the usual way out if there is a server for it. */
fun VpnSettings.withTrafficRoutes(on: Boolean): VpnSettings {
    if (!on || trafficRoutes != null) return copy(trafficRoutesEnabled = on)
    val countries = routeCountries()
    return copy(
        trafficRoutesEnabled = true,
        trafficRoutes = listOf(
            TrafficRoute(TrafficKind.AI, AI_COUNTRIES.firstOrNull { it in countries }.orEmpty()),
            TrafficRoute(TrafficKind.HONG_KONG, if ("HK" in countries) "HK" else ""),
            TrafficRoute(TrafficKind.CHINA, TrafficRoute.DIRECT)
        )
    )
}

/** Countries the AI services accept, nearest to China and Hong Kong first. */
internal val AI_COUNTRIES = listOf("JP", "SG", "TW", "KR", "US", "GB", "DE")

/** The usable servers of [country], best first: the one in use, then by the last measured delay, unreachable ones last. */
fun VpnSettings.serversIn(country: String, main: VpnProfile?): List<VpnProfile> =
    profiles.filter { VpnServerSwitchEngine.inferCountryCode(it) == country && VpnServerSwitchEngine.isSyncedProfile(it) }
        .sortedWith(
            compareBy(
                { it.id != main?.id },
                { it.lastRealDelayMs == VpnServerSwitchEngine.DELAY_UNREACHABLE },
                { it.lastRealDelayMs <= 0L },
                { it.lastRealDelayMs }
            )
        )

/** A backup that did not answer last time would be worse than none: after a short outage Xray stays on it for minutes. */
private fun List<VpnProfile>.withoutDeadBackups(): List<VpnProfile> =
    filterIndexed { i, server -> i == 0 || server.lastRealDelayMs != VpnServerSwitchEngine.DELAY_UNREACHABLE }

/** The apps of [kind] among [installed]. An app the user added to one kind leaves the others. */
fun VpnSettings.appsOf(kind: TrafficKind, installed: Set<String>, selfPackage: String): Set<String> {
    if (installed.isEmpty()) return emptySet()
    val route = routeOf(kind)
    val found = when (kind) {
        TrafficKind.AI -> PerAppPresets.resolve(PerAppPresets.AI_APPS, installed, selfPackage).packages - PerAppPresets.NON_EXCLUSIVE_AI_RUNTIME_PACKAGES
        TrafficKind.HONG_KONG -> PerAppPresets.resolve(PerAppPresets.HONG_KONG_APPS, installed, selfPackage).packages
        TrafficKind.CHINA -> PerAppPresets.resolve(PerAppPresets.BYPASS_CN_LOCAL, installed, selfPackage).packages
    }
    val addedElsewhere = trafficRoutes.orEmpty().filter { it.kind != kind }.flatMap { it.addedApps }.toSet()
    return (found - route.removedApps.toSet() - addedElsewhere + route.addedApps).filterTo(LinkedHashSet()) { it in installed && it != selfPackage }
}

/** Puts [packageName] into [kind] or takes it out, and out of the kind that had it before. */
fun VpnSettings.withRoutedApp(kind: TrafficKind, packageName: String, on: Boolean): VpnSettings =
    TrafficKind.entries.fold(this) { settings, each ->
        val route = settings.routeOf(each)
        when {
            each != kind && !on -> settings
            each == kind && on -> settings.withRoute(
                route.copy(addedApps = (route.addedApps + packageName).distinct(), removedApps = route.removedApps - packageName)
            )
            each == kind -> settings.withRoute(
                route.copy(addedApps = route.addedApps - packageName, removedApps = (route.removedApps + packageName).distinct())
            )
            else -> settings.withRoute(route.copy(addedApps = route.addedApps - packageName))
        }
    }

/** Moves [site] to [kind]; a site has one way out only. */
fun VpnSettings.withRoutedSite(kind: TrafficKind, site: String): VpnSettings =
    TrafficKind.entries.fold(this) { settings, each ->
        val route = settings.routeOf(each)
        settings.withRoute(route.copy(sites = if (each == kind) (route.sites - site) + site else route.sites - site))
    }

/** True when the VPN sends some traffic another way than the rest. */
val VpnSettings.usesTrafficRoutes: Boolean
    get() = trafficRoutesEnabled && (restDirect || trafficRoutes.orEmpty().any { it.target.isNotEmpty() })

/** True when only traffic with a route of its own uses a server. */
val VpnSettings.sendsRestDirect: Boolean get() = trafficRoutesEnabled && restDirect

/** What Xray needs for the routes in use. [appIds] is the Android app ID of every installed package. */
fun VpnSettings.trafficRouteRules(main: VpnProfile, appIds: Map<String, Int>, selfPackage: String): List<TrafficRouteRule> {
    if (!usesTrafficRoutes) return emptyList()
    return TrafficKind.entries.map { routeOf(it) }.filter { it.target.isNotEmpty() }.map { route ->
        val country = route.country
        TrafficRouteRule(
            kind = route.kind,
            exit = when {
                route.target == TrafficRoute.MAIN_SERVER -> RouteExit.MainServer
                country == null -> RouteExit.Direct
                else -> RouteExit.Country(country, serversIn(country, main).withoutDeadBackups().map {
                    RouteServer(it.vlessUri, it.cdnAddressOverride, it.cdnPortOverride, isMain = it.id == main.id)
                })
            },
            appIds = appsOf(route.kind, appIds.keys, selfPackage).mapNotNull { appIds[it] }.distinct().sorted(),
            sites = route.sites
        )
    }
}

/** Without a TUN Android cannot tell which app a connection belongs to, so [hasTun] off leaves the apps out. */
fun VpnSettings.trafficRouteRules(context: Context, main: VpnProfile, hasTun: Boolean): List<TrafficRouteRule> {
    val appIds = if (hasTun && usesTrafficRoutes) ConnectionApps.installedAppIds(context) else emptyMap()
    return trafficRouteRules(main, appIds, context.packageName)
}

/** Tells Xray which app opened a connection, so apps can take different ways out while all of them stay in the VPN. */
object ConnectionApps {
    /** Android names the owner of a connection to the VPN app since version 10. */
    val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** A copy of an app in a second user space has the same app ID. */
    private const val IDS_PER_USER = 100_000

    /** The app ID of every installed package; empty where Android cannot tell apps apart. */
    fun installedAppIds(context: Context): Map<String, Int> {
        if (!isSupported) return emptyMap()
        return context.packageManager.getInstalledApplications(0).associate { it.packageName to it.uid % IDS_PER_USER }
    }

    /** Null when no route has apps, so connections are not looked up for nothing. */
    fun finderFor(routes: List<TrafficRouteRule>, context: Context): ProcessFinder? {
        if (!isSupported || routes.none { it.appIds.isNotEmpty() }) return null
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return ProcessFinder { network, sourceIp, sourcePort, targetIp, targetPort ->
            // Called from Go for each new connection. Unknown means that the rules for sites decide.
            runCatching { ownerOf(manager, network, sourceIp, sourcePort, targetIp, targetPort) }.getOrDefault(Process.INVALID_UID).toLong()
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun ownerOf(manager: ConnectivityManager, network: String, sourceIp: String, sourcePort: Long, targetIp: String, targetPort: Long): Int {
        val uid = manager.getConnectionOwnerUid(
            if (network == "udp") OsConstants.IPPROTO_UDP else OsConstants.IPPROTO_TCP,
            InetSocketAddress(InetAddress.getByName(sourceIp), sourcePort.toInt()),
            InetSocketAddress(InetAddress.getByName(targetIp), targetPort.toInt())
        )
        return if (uid == Process.INVALID_UID) uid else uid % IDS_PER_USER
    }
}
