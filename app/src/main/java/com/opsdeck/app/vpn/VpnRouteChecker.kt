package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class RouteAnswer {
    OK, NONE,

    /** The running tunnel has no such route: the settings were changed after it started. */
    NOT_IN_TUNNEL
}

/** What the checks of the routes found. */
internal data class RouteStatus(
    /** Chosen countries that no server reaches, with nothing that stands in. */
    val down: List<String> = emptyList(),
    val standIns: List<RouteStandIn> = emptyList()
)

/** Traffic of [kind] now leaves through [to], or direct when that is null. */
internal data class RouteMove(val kind: TrafficKind, val country: String, val to: RouteOption?)

/**
 * Checks the servers of the "Different routes" and moves a kind of traffic to the next way out when its server fails.
 * The check of the tunnel only sees the main server, so a dead connection to the server for AI, for example, would leave
 * those apps offline while everything says "Protected". A move happens inside the running core and cuts nothing else.
 */
internal class VpnRouteChecker(
    private val clock: () -> Long,
    private val isScreenOn: () -> Boolean,
    private val isNetworkAvailable: () -> Boolean,
    private val readSettings: () -> VpnSettings,
    private val saveDelays: (Map<String, Long>) -> Unit,
    private val testServers: suspend (List<VpnProfile>) -> Map<String, Long>,
    /** Opens a page through one outbound of the running core. */
    private val testOutbound: suspend (tag: String) -> RouteAnswer = ::testThroughCore,
    private val useOutbound: suspend (balancerTag: String, tag: String) -> Boolean = XrayRouteControl::use,
    /** The server failed while another way worked. */
    private val learnLost: (serverId: String) -> Unit = {},
    private val experience: () -> ServerExperience = { ServerExperience() },
    private val runningRoutes: () -> RunningRoutes? = { null },
    /** False while the traffic of the apps already shows that this outbound works. */
    private val needsTest: (tag: String) -> Boolean = { true },
    private val onTested: (tag: String, works: Boolean) -> Unit = { _, _ -> },
    /** Interval between screen-on route checks; widens to 10 min while the log pipe tracks new connections. */
    private val screenOnCheckMs: () -> Long = { SCREEN_ON_CHECK_MS }
) {
    private class Restarts(var count: Int = 0, var lastAtMs: Long = 0L)

    /** Outlives a session, because a restart starts a new one. */
    private val restarts = HashMap<TrafficKind, Restarts>()

    /**
     * The way a kind of traffic takes; [serverId] null is direct. It is always set explicitly, because the order of the
     * servers changes with their results. It outlives a session, so a new one does not start on a server that failed.
     */
    private class Choice(val country: String, val serverId: String?) {
        /** The running core was told. */
        var isApplied = false

        /** Checks in a row in which a better way worked. */
        var goodRounds = 0
    }

    private val choices = HashMap<TrafficKind, Choice>()

    private var running: RunningRoutes? = null

    private enum class Outcome {
        FINE, STANDING_IN, RECOVERING, DOWN, RESTARTING,

        /** The phone lost its own network during the test. */
        UNKNOWN
    }

    /**
     * Runs until the session ends or [restart] was asked for. A request says that the main server was just tested; true
     * means that the phone was woken up or changed its network.
     */
    suspend fun run(
        activeProfileId: String,
        requests: ReceiveChannel<Boolean>,
        show: (RouteStatus) -> Unit,
        onMoved: (RouteMove) -> Unit,
        restart: (server: VpnProfile, country: String, delayMs: Long) -> Unit
    ) {
        running = runningRoutes() ?: readSettings().let { settings ->
            val main = settings.profiles.find { it.id == activeProfileId }
            RunningRoutes(settings, if (main == null) emptyList() else settings.trafficRouteRules(main, emptyMap(), "", experience()))
        }
        choices.values.forEach {
            it.isApplied = false
            // The connections were cut anyway, so one good test is enough to go back
            it.goodRounds = ROUNDS_TO_RETURN - 1
        }
        applyChoices(activeProfileId)
        delay(FIRST_CHECK_MS)
        var isNewSituation = false
        var failedRounds = 0
        while (true) {
            if (running?.canMoveMain == true) applyChoices(activeProfileId)
            val ways = waysOf(activeProfileId)
            val outcomes = LinkedHashMap<RouteWays, Outcome>()
            for (each in ways) {
                // An outage of the phone itself says nothing about the servers
                if (!isNetworkAvailable()) break
                outcomes[each] = check(each, isNewSituation, onMoved, restart)
                if (outcomes[each] == Outcome.RESTARTING) return
            }
            // A round without a network found out nothing, so what was shown before still stands
            if (outcomes.size == ways.size && Outcome.UNKNOWN !in outcomes.values) show(statusOf(outcomes))
            val isDown = Outcome.DOWN in outcomes.values
            failedRounds = if (isDown) failedRounds + 1 else 0
            val waitMs = when {
                isDown -> VpnHealthPolicy.degradedRetryDelayMs(failedRounds, isScreenOn())
                Outcome.RECOVERING in outcomes.values -> RECOVERING_CHECK_MS
                // Nothing to change to, so the checks that others ask for are enough
                ways.none { it.hasChoice } -> null
                !isScreenOn() -> SCREEN_OFF_CHECK_MS
                Outcome.STANDING_IN in outcomes.values -> SCREEN_ON_CHECK_MS
                else -> screenOnCheckMs()
            }
            isNewSituation = if (waitMs == null) requests.receive() else withTimeoutOrNull(waitMs) { requests.receive() } ?: false
        }
    }

    /** Whether traffic that uses no server gets through the running core. */
    suspend fun testDirect(): RouteAnswer = testTwice(TrafficRouteTags.DIRECT)

    private fun waysOf(activeProfileId: String, also: (RouteWays) -> Boolean = { false }): List<RouteWays> {
        val started = running ?: return emptyList()
        val settings = started.settingsWith(readSettings().profiles)
        val main = settings.profiles.find { it.id == activeProfileId } ?: return emptyList()
        return settings.checkedWays(main, experience(), started::serversOf, also)
    }

    /**
     * Another main server can come without a new core. Then every switch may still lead to the one before, also that of a
     * route with nothing else to change to.
     */
    private suspend fun applyChoices(activeProfileId: String) =
        waysOf(activeProfileId, also = { running?.canMoveMain == true }).forEach { applyChoice(it) }

    private fun statusOf(outcomes: Map<RouteWays, Outcome>) = RouteStatus(
        down = outcomes.filterValues { it == Outcome.DOWN }.keys.map { it.country }.distinct(),
        standIns = outcomes.filterValues { it == Outcome.STANDING_IN || it == Outcome.RECOVERING }.keys.map { ways ->
            RouteStandIn(ways.kind, ways.country, via = currentOf(ways).viaName(ways.kind))
        }
    )

    private suspend fun check(
        ways: RouteWays,
        isNewSituation: Boolean,
        onMoved: (RouteMove) -> Unit,
        restart: (server: VpnProfile, country: String, delayMs: Long) -> Unit
    ): Outcome {
        applyChoice(ways)
        val current = currentOf(ways)
        val isKnownToWork = current != null && !isNewSituation && !needsTest(tagOf(current))
        when (if (isKnownToWork) RouteAnswer.OK else testTwice(tagOf(current))) {
            RouteAnswer.NOT_IN_TUNNEL -> return Outcome.FINE
            RouteAnswer.OK -> {
                restarts.remove(ways.kind)
                return if (current != null && current.rank == 0) Outcome.FINE else tryToReturn(ways, current, onMoved)
            }
            RouteAnswer.NONE -> if (!isNetworkAvailable()) return Outcome.UNKNOWN
        }
        // The first way in the order that works. Direct comes last and shows that the phone itself is online.
        val others = ways.options.filter { it != current }
        val working = firstWorking(others)
        if (working != null) {
            if (current != null) learnLost(current.server.id)
            if (move(ways, working, onMoved)) return if (working.rank == 0) Outcome.FINE else Outcome.STANDING_IN
        }
        // Nothing gets through this core. A server that answers a fresh connection is worth a new start.
        val measured = testServers(ways.options.map { it.server })
        if (measured.isNotEmpty()) saveDelays(measured)
        val answering = ways.options.find { (measured[it.server.id] ?: 0L) > 0L }
        if (answering != null && mayRestart(ways.kind, isNewSituation)) {
            choices[ways.kind] = Choice(ways.country, answering.server.id)
            restart(answering.server, ways.country, measured.getValue(answering.server.id))
            return Outcome.RESTARTING
        }
        if (ways.mayGoDirect && current != null && testOutbound(TrafficRouteTags.DIRECT) == RouteAnswer.OK) {
            learnLost(current.server.id)
            if (move(ways, null, onMoved)) return Outcome.STANDING_IN
        }
        return Outcome.DOWN
    }

    /** Goes back to a better way once it worked in several checks in a row, so a shaky server does not pull it to and fro. */
    private suspend fun tryToReturn(ways: RouteWays, current: RouteOption?, onMoved: (RouteMove) -> Unit): Outcome {
        val state = choices.getValue(ways.kind)
        val better = firstWorking(ways.options.filter { current == null || it.rank < current.rank })
        state.goodRounds = if (better == null) 0 else state.goodRounds + 1
        if (better == null) return Outcome.STANDING_IN
        if (state.goodRounds < ROUNDS_TO_RETURN || !move(ways, better, onMoved)) return Outcome.RECOVERING
        return if (better.rank == 0) Outcome.FINE else Outcome.STANDING_IN
    }

    private suspend fun firstWorking(options: List<RouteOption>): RouteOption? = coroutineScope {
        val answers = options.map { async { OutboundActivity.testing(it.tag) { testOutbound(it.tag) } } }.awaitAll()
        options.forEachIndexed { i, option -> if (answers[i] != RouteAnswer.NOT_IN_TUNNEL) onTested(option.tag, answers[i] == RouteAnswer.OK) }
        options.filterIndexed { i, _ -> answers[i] == RouteAnswer.OK }.firstOrNull()
    }

    private suspend fun move(ways: RouteWays, to: RouteOption?, onMoved: (RouteMove) -> Unit): Boolean {
        if (!useOutbound(TrafficRouteTags.balancerTag(ways.kind), tagOf(to))) return false
        choices[ways.kind] = Choice(ways.country, to?.server?.id).apply { isApplied = true }
        onMoved(RouteMove(ways.kind, ways.country, to))
        return true
    }

    /** Makes sure that the core uses the current choice; one that the settings no longer allow gives way to the usual start. */
    private suspend fun applyChoice(ways: RouteWays) {
        val old = choices[ways.kind]
        val isAllowed = old != null && old.country == ways.country &&
            if (old.serverId == null) ways.mayGoDirect else ways.options.any { it.server.id == old.serverId }
        val choice = if (old != null && isAllowed) old else Choice(ways.country, ways.startOrder.first().server.id).also {
            it.goodRounds = ROUNDS_TO_RETURN - 1
            choices[ways.kind] = it
        }
        if (!choice.isApplied) {
            choice.isApplied = (!ways.hasChoice && running?.canMoveMain != true) || useOutbound(TrafficRouteTags.balancerTag(ways.kind), tagOf(currentOf(ways)))
        }
    }

    /** The server that carries the traffic now, null when it goes direct or was removed from [ways]. */
    private fun currentOf(ways: RouteWays): RouteOption? =
        choices[ways.kind]?.serverId?.let { id -> ways.options.firstOrNull { it.server.id == id } }

    private fun tagOf(option: RouteOption?): String = option?.tag ?: TrafficRouteTags.DIRECT

    private suspend fun testTwice(tag: String): RouteAnswer {
        val answer = OutboundActivity.testing(tag) {
            val first = testOutbound(tag)
            if (first != RouteAnswer.NONE) return@testing first
            delay(SECOND_TEST_MS)
            testOutbound(tag)
        }
        if (answer != RouteAnswer.NOT_IN_TUNNEL) onTested(tag, answer == RouteAnswer.OK)
        return answer
    }

    /** A restart interrupts every app, so it is not repeated when it did not help. */
    private fun mayRestart(kind: TrafficKind, isNewSituation: Boolean): Boolean {
        val past = restarts.getOrPut(kind) { Restarts() }
        val sinceMs = clock() - past.lastAtMs
        val allowed = when {
            past.count == 0 -> true
            sinceMs < VpnHealthPolicy.SWITCH_COOLDOWN_MS -> false
            past.count < MAX_RESTARTS -> true
            else -> isNewSituation && sinceMs >= EXTRA_RESTART_MS
        }
        if (allowed) {
            past.count++
            past.lastAtMs = clock()
        }
        return allowed
    }

    companion object {
        private const val TAG = "VpnRouteChecker"
        private const val FIRST_CHECK_MS = 8_000L
        private const val SECOND_TEST_MS = 2_000L
        internal const val SCREEN_ON_CHECK_MS = 2 * 60_000L
        private const val SCREEN_OFF_CHECK_MS = 15 * 60_000L
        private const val RECOVERING_CHECK_MS = 60_000L
        private const val ROUNDS_TO_RETURN = 3
        private const val MAX_RESTARTS = 2
        private const val EXTRA_RESTART_MS = 30 * 60_000L
        private const val TIMEOUT_MS = 6_000
        private val TEST_URLS = listOf("http://cp.cloudflare.com/generate_204", "http://www.gstatic.com/generate_204")

        /** How a status names this way out of [kind]. */
        internal fun RouteOption?.viaName(kind: TrafficKind): String = when {
            this == null -> TrafficRoute.DIRECT
            isMain && !kind.needsServer -> TrafficRoute.MAIN_SERVER
            else -> VpnServerSwitchEngine.inferCountryCode(server)
        }

        /** The routes to check. One that has only the main server is already checked with the tunnel. */
        internal fun VpnSettings.checkedWays(
            main: VpnProfile,
            experience: ServerExperience = ServerExperience(),
            loaded: (TrafficKind) -> Set<String>? = { null },
            also: (RouteWays) -> Boolean = { false }
        ): List<RouteWays> =
            if (!usesTrafficRoutes) emptyList()
            else TrafficKind.entries.mapNotNull { routeWays(it, main, experience, loaded(it)) }
                .filter { it.options.isNotEmpty() && (it.hasChoice || !it.options[0].isMain || !usesMainServer || also(it)) }

        /** Opens a page through the running core, on the login that takes the outbound [tag]. */
        private suspend fun testThroughCore(tag: String): RouteAnswer = withContext(Dispatchers.IO) {
            val proxy = OpsDeckVpnService.activeLocalHttpProxy
            if (proxy.username.isEmpty()) return@withContext RouteAnswer.NOT_IN_TUNNEL
            TEST_URLS.forEach { url ->
                val answer = testOnce(proxy, TrafficRouteTags.loginFor(MainServerSwitch.tagInCore(tag)), url)
                if (answer != RouteAnswer.NONE) return@withContext answer
            }
            RouteAnswer.NONE
        }

        internal fun testOnce(proxy: OpsDeckVpnService.LocalHttpProxyEndpoint, login: String, url: String): RouteAnswer = try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", proxy.port), TIMEOUT_MS)
                socket.soTimeout = TIMEOUT_MS
                val request = "GET $url HTTP/1.1\r\nHost: ${URI(url).host}\r\n" +
                    "Proxy-Authorization: ${okhttp3.Credentials.basic(login, proxy.password)}\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().apply {
                    write(request.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                val status = socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine().orEmpty().split(' ').getOrNull(1)?.toIntOrNull()
                when {
                    status == 407 -> RouteAnswer.NOT_IN_TUNNEL
                    // The pages answer with exactly this. Anything else comes from Xray (503) or a Wi-Fi login page.
                    status == 204 -> RouteAnswer.OK
                    else -> RouteAnswer.NONE
                }
            }
        } catch (e: IOException) {
            SafeLog.d(TAG, "$login: ${e.javaClass.simpleName}")
            RouteAnswer.NONE
        }
    }
}
