package com.opsdeck.app.vpn

import android.content.Context
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile

/** One domain that AdBlock stopped while recording. */
data class BlockedSite(val domain: String, val lastSeenMs: Long, val count: Int)

data class BlockedSiteRecording(val isRecording: Boolean = false, val sites: List<BlockedSite> = emptyList())

/**
 * Finds out which domains AdBlock is stopping, so a wrongly blocked site can be allowed without guessing.
 *
 * Xray reports blocks only in its info log, which also names every site that was not blocked. So this runs only when
 * the user asks and stops by itself; the log sits in the private cache and is emptied every [POLL_MS], and only blocked
 * domains are kept, in memory.
 */
object BlockedSiteRecorder {
    const val MAX_DURATION_MS = 5 * 60_000L
    private const val POLL_MS = 1_500L
    private const val MAX_READ_BYTES = 1_000_000
    private const val MAX_SITES = 50

    /** Polls without a tunnel before giving up. The restart that turns the log on passes through "connecting". */
    private const val MAX_IDLE_POLLS = 4

    // One 0.0.0.0 per matching rule, so a site on two lists has two
    private val DNS_BLOCK = Regex("""returning \d+ IP\(s\) for domain (\S+) -> \[0\.0\.0\.0(?: 0\.0\.0\.0)*]""")

    // Refused by the ad-blocking resolver, which has its own list
    private val RESOLVER_BLOCK = Regex("""got answer: (\S+?)\.? TypeA -> \[0\.0\.0\.0]""")

    // UDP 443 is refused for every site so that it falls back to TCP: that is not a blocked site
    private val ROUTE_BLOCK = Regex("""taking detour \[block] for \[tcp:([^\]]+):\d+]""")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val _state = MutableStateFlow(BlockedSiteRecording())
    val state: StateFlow<BlockedSiteRecording> = _state.asStateFlow()

    private fun logFile(context: Context) = File(context.cacheDir, "blocked_sites.log")

    /** Log file for the core session about to start, or null (and no leftover file) when nothing is being recorded. */
    fun sessionLogPath(context: Context): String? {
        val file = logFile(context)
        if (_state.value.isRecording) return file.absolutePath
        file.delete()
        return null
    }

    /** Starts recording and restarts the running tunnel, because Xray reads its log settings only at start. */
    @Synchronized
    fun start(context: Context) {
        val app = context.applicationContext
        if (_state.value.isRecording || !isTunnelActive()) return
        _state.value = BlockedSiteRecording(isRecording = true)
        restartTunnel(app)
        job?.cancel()
        job = scope.launch {
            val endsAt = System.currentTimeMillis() + MAX_DURATION_MS
            var idlePolls = 0
            var carry = ""
            while (isActive && idlePolls < MAX_IDLE_POLLS) {
                delay(POLL_MS)
                val text = carry + drain(logFile(app))
                carry = text.substringAfterLast('\n')
                val domains = text.substringBeforeLast('\n', "").lineSequence().mapNotNull(::blockedDomain).toList()
                if (domains.isNotEmpty()) {
                    _state.update { it.copy(sites = merge(it.sites, domains, System.currentTimeMillis())) }
                }
                if (System.currentTimeMillis() >= endsAt) {
                    stop(app)
                    return@launch
                }
                idlePolls = if (isTunnelActive()) 0 else idlePolls + 1
            }
            if (isActive) {
                _state.update { it.copy(isRecording = false) }
                logFile(app).delete()
            }
        }
    }

    /** Stops recording but keeps the list on screen, and restarts the tunnel without the log. */
    @Synchronized
    fun stop(context: Context) {
        if (!_state.value.isRecording) return
        _state.update { it.copy(isRecording = false) }
        job?.cancel()
        job = null
        if (isTunnelActive()) restartTunnel(context.applicationContext) else logFile(context).delete()
    }

    private fun isTunnelActive(): Boolean = OpsDeckVpnService.state.value.state.let {
        it == VpnConnectionState.CONNECTED || it == VpnConnectionState.CONNECTING
    }

    private fun restartTunnel(context: Context) {
        runCatching {
            OpsDeckVpnService.startVpn(context, OpsDeckVpnService.state.value.activeProfileId, honorSwitchRule = false)
        }.onFailure { SafeLog.w("BlockedSites", "Tunnel restart refused: ${it.message}") }
    }

    /** Reads what the core wrote and empties the file. The core appends, so it carries on from the start. */
    private fun drain(file: File): String = runCatching {
        if (!file.exists()) return ""
        RandomAccessFile(file, "rw").use { raf ->
            val bytes = ByteArray(minOf(raf.length(), MAX_READ_BYTES.toLong()).toInt())
            raf.readFully(bytes)
            raf.setLength(0)
            String(bytes, Charsets.UTF_8)
        }
    }.getOrDefault("")

    /** Domain that this Xray log line reports as blocked, or null. */
    internal fun blockedDomain(line: String): String? {
        val host = (DNS_BLOCK.find(line) ?: RESOLVER_BLOCK.find(line) ?: ROUTE_BLOCK.find(line))?.groupValues?.get(1)?.lowercase() ?: return null
        // Sinkholed on purpose so browsers use the VPN DNS
        if (host == "use-application-dns.net") return null
        // Also drops bare IP addresses, which cannot be allowlisted
        return AdBlockListManager.normalizeCustomDomain(host)?.takeIf { d -> d.substringAfterLast('.').any { it.isLetter() } }
    }

    internal fun merge(current: List<BlockedSite>, domains: List<String>, nowMs: Long): List<BlockedSite> {
        val byDomain = current.associateBy { it.domain }.toMutableMap()
        domains.forEach { d -> byDomain[d] = BlockedSite(d, nowMs, (byDomain[d]?.count ?: 0) + 1) }
        return byDomain.values.sortedByDescending { it.lastSeenMs }.take(MAX_SITES)
    }
}
