package com.opsdeck.app.vpn

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Decides which servers an automatic check tests, and when it knows enough.
 *
 * - Nothing works now: every second counts. The most promising servers go first, a few at a time, and the first group
 *   with an answer ends the search. The fastest server of all can be found later, when apps have their connection back.
 * - The server in use works: only a possible better one is looked for, so a long list is not tested as a whole.
 */
internal class ServerProbePlanner(
    private val clock: () -> Long,
    private val probeAll: suspend (List<VpnProfile>, String) -> Map<String, Long>,
    private val probeUntilFirst: suspend (List<VpnProfile>, String) -> Map<String, Long> = probeAll
) {
    /** Servers that did not answer a search go to the end of the next one, so that every server gets its turn. */
    private val failedAtMs = HashMap<String, Long>()

    /**
     * Tests the servers that [settings] allow to take over from [activeId]. [activeDelayMs] is what is known about that
     * one; 0 or less means that it does not work. [mayGoOn] ends a search that nobody needs any more.
     */
    suspend fun measureOthers(
        settings: VpnSettings,
        activeId: String,
        activeDelayMs: Long,
        testUrl: String,
        experience: ServerExperience,
        mayGoOn: () -> Boolean
    ): Map<String, Long> {
        val isWorking = activeDelayMs > 0L
        if (isWorking && settings.switchRule == VpnServerSwitchRule.MANUAL_FAILOVER) return emptyMap()
        val groups = othersFor(settings, activeId)
        if (!isWorking) return findWorking(groups, testUrl, experience, mayGoOn)

        val country = VpnServerSwitchEngine.normalizedPreferredCountry(settings)
        val isActiveInCountry = settings.profiles.any { it.id == activeId && VpnServerSwitchEngine.inferCountryCode(it) == country }
        val measured = LinkedHashMap<String, Long>()
        for (group in groups) {
            if (!mayGoOn()) break
            measured += probeAll(worthComparing(group, experience), testUrl)
            if (isActiveInCountry || measured.values.any { it > 0L }) break
        }
        return measured
    }

    /** The servers that may take over from [activeId], in groups that count one after the other. */
    private fun othersFor(settings: VpnSettings, activeId: String): List<List<VpnProfile>> {
        val others = settings.profiles.filter {
            it.id != activeId && VpnServerSwitchEngine.isSyncedProfile(it) && !VpnServerSwitchEngine.isSkippedByAutoSwitch(settings, it)
        }
        val country = VpnServerSwitchEngine.normalizedPreferredCountry(settings)
        return when (settings.switchRule) {
            VpnServerSwitchRule.COUNTRY_BEST -> listOf(others.filter { VpnServerSwitchEngine.inferCountryCode(it) == country })
            // Other countries count only when no server in the chosen one answers
            VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL -> others.partition { VpnServerSwitchEngine.inferCountryCode(it) == country }.toList()
            else -> listOf(others)
        }.filter { it.isNotEmpty() }
    }

    /** The order in which a search would try them now. None for a rule that never leaves its server. */
    fun likelyNext(settings: VpnSettings, activeId: String, experience: ServerExperience): List<VpnProfile> =
        if (settings.switchRule == VpnServerSwitchRule.MANUAL_STRICT) emptyList()
        else othersFor(settings, activeId).flatMap { mostPromisingFirst(it, experience) }

    private suspend fun findWorking(
        groups: List<List<VpnProfile>>,
        testUrl: String,
        experience: ServerExperience,
        mayGoOn: () -> Boolean
    ): Map<String, Long> {
        val measured = LinkedHashMap<String, Long>()
        for (group in groups) {
            val endAtMs = clock() + SEARCH_MS / groups.size
            for ((round, few) in mostPromisingFirst(group, experience).chunked(AT_ONCE).withIndex()) {
                if (round > 0 && clock() >= endAtMs) break
                if (!mayGoOn()) return measured
                val answers = probeUntilFirst(few, testUrl)
                val now = clock()
                answers.forEach { (id, ms) -> if (ms > 0L) failedAtMs.remove(id) else failedAtMs[id] = now }
                measured += answers
                if (answers.values.any { it > 0L }) return measured
            }
        }
        return measured
    }

    internal fun mostPromisingFirst(servers: List<VpnProfile>, experience: ServerExperience): List<VpnProfile> {
        val now = clock()
        fun failed(server: VpnProfile): Long = failedAtMs[server.id]?.takeIf { now - it in 0L until FAILED_COUNTS_MS } ?: 0L
        return servers.sortedWith(compareBy<VpnProfile>({ failed(it) }, { expectedMs(it, experience, now) }))
    }

    /** All of a short list. Of a long one the best few, and the ones that were not tested for the longest time. */
    internal fun worthComparing(servers: List<VpnProfile>, experience: ServerExperience): List<VpnProfile> {
        if (servers.size <= COMPARE_BEST + COMPARE_OTHERS) return servers
        val now = clock()
        val best = servers.sortedBy { expectedMs(it, experience, now) }.take(COMPARE_BEST)
        val chosen = best.mapTo(HashSet()) { it.id }
        return best + servers.filter { it.id !in chosen }.sortedBy { it.lastDelayCheckedAtMs }.take(COMPARE_OTHERS)
    }

    private fun expectedMs(server: VpnProfile, experience: ServerExperience, now: Long): Long {
        val last = server.lastRealDelayMs
        val wasDown = last == VpnServerSwitchEngine.DELAY_UNREACHABLE && now - server.lastDelayCheckedAtMs in 0L until FAILED_COUNTS_MS
        val usual = experience.typicalMs(server.id) ?: last.takeIf { it > 0L } ?: UNKNOWN_MS
        return usual + experience.penaltyMs(server.id) + if (wasDown) WAS_DOWN_MS else 0L
    }

    companion object {
        const val AT_ONCE = 4
        const val SEARCH_MS = 20_000L
        const val COMPARE_BEST = 8
        const val COMPARE_OTHERS = 4
        private const val FAILED_COUNTS_MS = 10 * 60_000L
        private const val WAS_DOWN_MS = 5_000L
        private const val UNKNOWN_MS = 1_000L

        /** How long the first server that answers waits for a faster one of its group. */
        private const val FASTER_ONE_MS = 1_200L
        private const val GROUP_LIMIT_MS = 16_000L

        // A test cannot be interrupted. One that is no longer needed ends here, and nobody waits for it.
        private val tests = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /**
         * Tests all of [servers] at the same time and returns shortly after the first one answers. Servers without a
         * result by then are missing in the answer: they are not known to be down.
         */
        suspend fun untilFirst(
            servers: List<VpnProfile>,
            testUrl: String,
            probe: (VpnProfile) -> Long = { VpnServerSwitchEngine.defaultOutboundProbe(it, testUrl) }
        ): Map<String, Long> {
            if (servers.isEmpty()) return emptyMap()
            withContext(Dispatchers.IO) { XrayCoreBridge.serverTests?.prepare() }
            val answers = Channel<Pair<String, Long>>(Channel.UNLIMITED)
            val running = servers.map { server ->
                tests.launch {
                    val ms = runCatching { probe(server) }.getOrDefault(VpnServerSwitchEngine.DELAY_UNREACHABLE)
                    answers.trySend(server.id to if (ms > 0L) ms else VpnServerSwitchEngine.DELAY_UNREACHABLE)
                }
            }
            val measured = LinkedHashMap<String, Long>()
            try {
                withTimeoutOrNull(GROUP_LIMIT_MS) {
                    while (measured.size < servers.size && measured.values.none { it > 0L }) measured += answers.receive()
                    withTimeoutOrNull(FASTER_ONE_MS) { while (measured.size < servers.size) measured += answers.receive() }
                }
            } finally {
                running.forEach { it.cancel() }
            }
            if (measured.values.none { it > 0L }) servers.forEach { measured.putIfAbsent(it.id, VpnServerSwitchEngine.DELAY_UNREACHABLE) }
            return measured
        }
    }
}
