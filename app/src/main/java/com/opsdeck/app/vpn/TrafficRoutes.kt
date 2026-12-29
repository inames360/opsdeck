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
            return if (target == DIRECT || (target.length in 2..3 && target.all { it in 'A'..'Z' })) VpnServerSwitchEngine.twoLetterCode(target) else ""
        }
    }
}

/** Name for the event list, which is English only. */
internal val TrafficKind.label: String
    get() = when (this) {
        TrafficKind.AI -> "AI"
        TrafficKind.HONG_KONG -> "Hong Kong sites"
        TrafficKind.CHINA -> "Chinese sites"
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

/** Regions the AI services refuse, in both spellings a server can have, so a server there is never picked for AI. */
private val NO_AI_COUNTRIES = setOf(
    "HK", "HKG", "CN", "CHN", "MO", "MAC", "RU", "RUS", "BY", "BLR", "IR", "IRN", "KP", "PRK", "SY", "SYR", "CU", "CUB",
    VpnServerSwitchEngine.COUNTRY_UNKNOWN
)

internal fun acceptsAi(country: String): Boolean = country !in NO_AI_COUNTRIES

/** Best first: the one in use, then the quickest steady one in [experience], ones that did not answer last time at the end. */
private fun List<VpnProfile>.bestFirst(main: VpnProfile?, experience: ServerExperience): List<VpnProfile> = sortedWith(
    compareBy(
        { it.id != main?.id || experience.penaltyMs(it.id) > 0L },
        { it.lastRealDelayMs == VpnServerSwitchEngine.DELAY_UNREACHABLE },
        { it.lastRealDelayMs <= 0L },
        { (experience.typicalMs(it.id) ?: it.lastRealDelayMs) + experience.penaltyMs(it.id) }
    )
)

/** A server that can carry a kind of traffic. [rank] 0 is the chosen country; higher ones only stand in for it. */
data class RouteOption(val server: VpnProfile, val rank: Int, val isMain: Boolean) {
    /** Its outbound in the running core. */
    val tag: String get() = if (isMain) TrafficRouteTags.MAIN else TrafficRouteTags.serverTag(server.id)
}

/** Every way out for one kind of traffic, in the order to try them. [mayGoDirect]: goes direct when no server works. */
data class RouteWays(val kind: TrafficKind, val country: String, val options: List<RouteOption>, val mayGoDirect: Boolean) {
    /** False when there is nothing to change to. */
    val hasChoice: Boolean get() = options.size > 1 || (options.isNotEmpty() && mayGoDirect)

    /** The order for a new tunnel: it starts on a server that answered last time, even if that only stands in. */
    val startOrder: List<RouteOption> get() = options.sortedBy { it.server.lastRealDelayMs == VpnServerSwitchEngine.DELAY_UNREACHABLE }
}

private const val MAX_CHOSEN_SERVERS = 3
private const val MAX_ROUTE_SERVERS = 6

/**
 * The ways out for [kind], or null when it has no country. AI moves on to other countries that the AI services accept
 * and is never sent direct. Sites of Hong Kong and China use what all other traffic uses: the VPN server, or no server.
 */
fun VpnSettings.routeWays(
    kind: TrafficKind,
    main: VpnProfile,
    experience: ServerExperience = ServerExperience(),
    /** Outbounds to choose from; null before the core has any. */
    among: Set<String>? = null
): RouteWays? {
    val country = routeOf(kind).country ?: return null
    val usable = profiles.filter { VpnServerSwitchEngine.isSyncedProfile(it) }.bestFirst(main, experience)
    fun countryOf(server: VpnProfile) = VpnServerSwitchEngine.inferCountryCode(server)
    fun rankOf(server: VpnProfile): Int? = when {
        countryOf(server) == country -> 0
        onlyChosenCountries -> null
        kind != TrafficKind.AI -> 1.takeIf { server.id == main.id && !restDirect }
        countryOf(server) in AI_COUNTRIES -> 1
        acceptsAi(countryOf(server)) -> 2
        else -> null
    }
    val ranked = usable.mapNotNull { server -> rankOf(server)?.let { RouteOption(server, it, isMain = server.id == main.id) } }
        .filter { among == null || it.tag in among }
    val (chosen, standIns) = ranked.partition { it.rank == 0 }
    return RouteWays(
        kind = kind,
        country = country,
        options = (chosen.take(MAX_CHOSEN_SERVERS) + standIns.sortedBy { it.rank }).take(MAX_ROUTE_SERVERS),
        mayGoDirect = kind != TrafficKind.AI && restDirect && !onlyChosenCountries
    )
}

/**
 * What a tunnel was started with. The core knows only the servers it got then, and the order of the servers changes
 * with every test, so the checks must not work out anew which ones there are: traffic sent to a server that is not in
 * the core is dropped.
 */
internal class RunningRoutes(private val settings: VpnSettings, private val loaded: Map<TrafficKind, Set<String>>) {
    constructor(settings: VpnSettings, rules: List<TrafficRouteRule>) : this(
        settings, rules.associate { rule -> rule.kind to (rule.exit as? RouteExit.Servers)?.servers.orEmpty().map { it.tag }.toSet() }
    )

    /** The settings of the start with the newest [results] of the servers. */
    fun settingsWith(results: List<VpnProfile>): VpnSettings {
        val delays = results.associate { it.id to it.lastRealDelayMs }
        return settings.copy(profiles = settings.profiles.map { server -> delays[server.id]?.let { server.copy(lastRealDelayMs = it) } ?: server })
    }

    /** The servers in the running core. */
    val serverIds: Set<String>
        get() = settings.profiles.filterTo(ArrayList()) { server -> loaded.values.any { TrafficRouteTags.serverTag(server.id) in it } }.mapTo(HashSet()) { it.id }

    fun serversOf(kind: TrafficKind): Set<String> = loaded[kind].orEmpty()
}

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

/**
 * True when some traffic depends on the VPN server in use. Otherwise it can be down without anyone noticing, and
 * switching to another one would only interrupt the traffic that goes direct.
 */
val VpnSettings.usesMainServer: Boolean
    get() = !sendsRestDirect || trafficRoutes.orEmpty().any { it.target == TrafficRoute.MAIN_SERVER }

/** What Xray needs for the routes in use. [appIds] is the Android app ID of every installed package. */
fun VpnSettings.trafficRouteRules(
    main: VpnProfile,
    appIds: Map<String, Int>,
    selfPackage: String,
    experience: ServerExperience = ServerExperience()
): List<TrafficRouteRule> {
    if (!usesTrafficRoutes) return emptyList()
    return TrafficKind.entries.map { routeOf(it) }.filter { it.target.isNotEmpty() }.map { route ->
        val ways = routeWays(route.kind, main, experience)
        TrafficRouteRule(
            kind = route.kind,
            exit = when {
                route.target == TrafficRoute.MAIN_SERVER -> RouteExit.MainServer
                ways == null -> RouteExit.Direct
                else -> RouteExit.Servers(
                    servers = ways.startOrder.map { RouteServer(it.server.vlessUri, it.server.cdnAddressOverride, it.server.cdnPortOverride, it.isMain, it.tag) },
                    mayGoDirect = ways.mayGoDirect
                )
            },
            appIds = appsOf(route.kind, appIds.keys, selfPackage).mapNotNull { appIds[it] }.distinct().sorted(),
            sites = route.sites
        )
    }
}

/** Without a TUN Android cannot tell which app a connection belongs to, so [hasTun] off leaves the apps out. */
fun VpnSettings.trafficRouteRules(context: Context, main: VpnProfile, hasTun: Boolean): List<TrafficRouteRule> {
    val appIds = if (hasTun && usesTrafficRoutes) ConnectionApps.installedAppIds(context) else emptyMap()
    return trafficRouteRules(main, appIds, context.packageName, ServerMemory.experience(context))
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
        return runCatching {
            context.packageManager.getInstalledApplications(0).associate { it.packageName to it.uid % IDS_PER_USER }
        }.getOrDefault(emptyMap())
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
