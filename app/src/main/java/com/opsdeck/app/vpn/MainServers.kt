package com.opsdeck.app.vpn

/**
 * The servers that the running core can send the main traffic to, and the one it uses now.
 *
 * In the app the outbound "proxy" always means the main server in use. In the core that name stays with the server it was
 * started with, whatever it uses now. So names of outbounds are translated on their way in and out of the core, and
 * nothing else has to know that the server changed without a new core.
 */
internal class MainServers(
    /** What the core was started with. */
    private val settings: VpnSettings,
    private val startedWith: String,
    private val standby: Set<String>
) {
    constructor(settings: VpnSettings, main: VpnProfile, backups: List<VpnProfile>) : this(settings, main.id, backups.mapTo(HashSet()) { it.id })

    /** The server the core uses, or null when it did not answer the last request to change it. */
    @Volatile
    var current: String? = startedWith
        private set

    @Volatile
    private var lastKnown: String = startedWith

    fun onMoved(serverId: String) {
        lastKnown = serverId
        current = serverId
    }

    fun onNoAnswer() {
        current = null
    }

    /** False for the server in use too: that one is only chosen again to make a new connection. */
    fun canMoveTo(server: VpnProfile, now: VpnSettings): Boolean =
        server.id != lastKnown && (server.id == startedWith || server.id in standby) && now.withoutResults() == settings.withoutResults()

    /** Everything but the choice of the server and what tests found out: any other change needs a new core. */
    private fun VpnSettings.withoutResults(): VpnSettings =
        copy(activeProfileId = null, profiles = profiles.map { it.copy(lastRealDelayMs = 0L, lastDelayCheckedAtMs = 0L) })

    fun tagInCore(tag: String): String = when (tag) {
        TrafficRouteTags.MAIN -> coreTagOf(lastKnown)
        TrafficRouteTags.serverTag(startedWith) -> TrafficRouteTags.MAIN
        else -> tag
    }

    fun tagInApp(tag: String): String = when (tag) {
        coreTagOf(lastKnown) -> TrafficRouteTags.MAIN
        TrafficRouteTags.MAIN -> TrafficRouteTags.serverTag(startedWith)
        else -> tag
    }

    private fun coreTagOf(serverId: String): String =
        if (serverId == startedWith) TrafficRouteTags.MAIN else TrafficRouteTags.serverTag(serverId)
}

/** Loads backups next to the main server, so that a change of server needs no new core and cuts no connection. */
internal object MainServerSwitch {
    /**
     * Off until it was tried with a real core on a phone. While it is off no backup is loaded, so the configuration and
     * every change of server are the same as without this file.
     */
    private const val IS_ON = false

    /** Each server costs memory in the core. */
    const val MAX_LOADED = 4

    @Volatile
    internal var isOnOverride: Boolean? = null

    private val isOn: Boolean get() = isOnOverride ?: IS_ON

    /** Those of the running core; null when it has only one. */
    @Volatile
    var loaded: MainServers? = null

    fun tagInCore(tag: String): String = loaded?.tagInCore(tag) ?: tag

    fun tagInApp(tag: String): String = loaded?.tagInApp(tag) ?: tag

    /**
     * The servers to load next to [main]: the user's own one when a backup starts, then those that the automatic change
     * would try, the most promising first. All of them need the same configuration as [main].
     */
    fun backupsFor(settings: VpnSettings, main: VpnProfile, candidates: () -> List<VpnProfile>): List<VpnProfile> {
        if (!isOn || (settings.sendsRestDirect && !settings.usesMainServer)) return emptyList()
        val own = settings.profiles.find { it.id == settings.activeProfileId }?.takeIf {
            VpnServerChooser.of(settings.switchRule) == VpnServerChooser.USER && VpnServerSwitchEngine.isSyncedProfile(it)
        }
        val mainTag = TrafficRouteTags.serverTag(main.id)
        return (listOfNotNull(own) + candidates())
            .filter {
                settings.effectiveRoutingMode(it) == settings.effectiveRoutingMode(main) &&
                    settings.effectiveAdBlock(it) == settings.effectiveAdBlock(main) &&
                    XrayConfigBuilder.canUse(it.asStandby())
            }
            .distinctBy { TrafficRouteTags.serverTag(it.id) }
            .filter { TrafficRouteTags.serverTag(it.id) != mainTag }
            .take(MAX_LOADED - 1)
    }
}

internal fun VpnProfile.asStandby() = RouteServer(vlessUri, cdnAddressOverride, cdnPortOverride, tag = TrafficRouteTags.serverTag(id))
