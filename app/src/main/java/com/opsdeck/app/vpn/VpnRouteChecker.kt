package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class RouteAnswer {
    OK, NONE,

    /** The running tunnel has no such route: the settings were changed after it started. */
    NOT_IN_TUNNEL
}

/**
 * Checks the servers of the "Different routes". The check of the tunnel only sees the main server, so a dead
 * connection to the server for AI, for example, would leave those apps offline while everything says "Protected".
 */
internal class VpnRouteChecker(
    private val clock: () -> Long,
    private val isScreenOn: () -> Boolean,
    private val isNetworkAvailable: () -> Boolean,
    private val readSettings: () -> VpnSettings,
    private val saveDelays: (Map<String, Long>) -> Unit,
    private val testServers: suspend (List<VpnProfile>) -> Map<String, Long>,
    private val testRoute: suspend (country: String) -> RouteAnswer = ::testRouteThroughCore
) {
    private class Restarts(var count: Int = 0, var lastAtMs: Long = 0L)

    /** Outlives a session, because a restart starts a new one. */
    private val restarts = HashMap<String, Restarts>()

    /**
     * Runs until the session ends or [restart] was asked for. A request says that the main server works; true means
     * that the phone was woken up or changed its network.
     */
    suspend fun run(
        activeProfileId: String,
        requests: ReceiveChannel<Boolean>,
        showDown: (List<String>) -> Unit,
        restart: (server: VpnProfile, country: String, delayMs: Long) -> Unit
    ) {
        delay(FIRST_CHECK_MS)
        var isNewSituation = false
        var failedRounds = 0
        while (true) {
            val settings = readSettings()
            val main = settings.profiles.find { it.id == activeProfileId }
            val down = mutableListOf<String>()
            if (main != null && isNetworkAvailable()) {
                for (country in settings.checkedCountries(main)) {
                    if (testTwice(country) != RouteAnswer.NONE) {
                        restarts.remove(country)
                        continue
                    }
                    // An outage of the phone itself says nothing about the server
                    if (!isNetworkAvailable()) break
                    val measured = testServers(settings.serversIn(country, main))
                    if (measured.isNotEmpty()) saveDelays(measured)
                    val best = measured.filterValues { it > 0L }.minByOrNull { it.value }
                    val server = settings.profiles.find { it.id == best?.key }
                    if (best != null && server != null && mayRestart(country, isNewSituation)) {
                        restart(server, country, best.value)
                        return
                    }
                    down += country
                }
            }
            showDown(down)
            failedRounds = if (down.isEmpty()) 0 else failedRounds + 1
            isNewSituation = if (down.isEmpty()) {
                requests.receive()
            } else {
                withTimeoutOrNull(VpnHealthPolicy.degradedRetryDelayMs(failedRounds, isScreenOn())) { requests.receive() } ?: false
            }
        }
    }

    private suspend fun testTwice(country: String): RouteAnswer {
        val first = testRoute(country)
        if (first != RouteAnswer.NONE) return first
        delay(SECOND_TEST_MS)
        return testRoute(country)
    }

    /** A restart interrupts every app, so it is not repeated when it did not help. */
    private fun mayRestart(country: String, isNewSituation: Boolean): Boolean {
        val past = restarts.getOrPut(country) { Restarts() }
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
        private const val MAX_RESTARTS = 2
        private const val EXTRA_RESTART_MS = 30 * 60_000L
        private const val TIMEOUT_MS = 6_000
        private val TEST_URLS = listOf("http://cp.cloudflare.com/generate_204", "http://www.gstatic.com/generate_204")

        /** Countries of the routes in use; the one of the main server is already checked with the tunnel. */
        internal fun VpnSettings.checkedCountries(main: VpnProfile): List<String> =
            if (!usesTrafficRoutes) emptyList()
            else trafficRoutes.orEmpty().mapNotNull { it.country }.distinct().filter { serversIn(it, main).let { all -> all.isNotEmpty() && all[0].id != main.id } }

        /** Opens a page through the running core, on the login that takes the route of [country]. */
        private suspend fun testRouteThroughCore(country: String): RouteAnswer = withContext(Dispatchers.IO) {
            val proxy = OpsDeckVpnService.activeLocalHttpProxy
            if (proxy.username.isEmpty()) return@withContext RouteAnswer.NOT_IN_TUNNEL
            TEST_URLS.forEach { url ->
                val answer = testOnce(proxy, TrafficRouteTags.loginFor(country), url)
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
                    // Xray itself answers 503 when it cannot reach the server
                    status != null && status < 500 -> RouteAnswer.OK
                    else -> RouteAnswer.NONE
                }
            }
        } catch (e: IOException) {
            SafeLog.d(TAG, "$login: ${e.javaClass.simpleName}")
            RouteAnswer.NONE
        }
    }
}
