package com.opsdeck.app.vpn

import android.content.Context
import android.content.SharedPreferences
import android.system.Os
import android.system.OsConstants
import androidx.core.content.edit
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.InputStream
import java.util.TimeZone
import kotlin.concurrent.thread

/** One domain that AdBlock stopped. */
data class BlockedSite(val domain: String, val lastSeenMs: Long, val count: Int)

/** @property count blocks on [day]; [sites] are the latest ones, newest first, and only kept while the app runs. */
data class BlockedSites(val day: Long = 0L, val count: Int = 0, val sites: List<BlockedSite> = emptyList()) {
    fun countOn(today: Long): Int = if (day == today) count else 0
}

/**
 * Counts what AdBlock stops and names the latest domains, so a wrongly blocked one can be allowed without guessing.
 *
 * Xray reports blocks only in its info log, which also names every site that was not blocked. So the log goes through a
 * pipe that only this app reads: it never reaches the disk, blocked domains stay in memory, and only the number of the
 * day is saved. The reader sleeps until the core writes something. It also tells [OutboundActivity] which server a new
 * connection uses, so a server that stops answering is noticed at once.
 */
object BlockedSiteLog {
    private const val MAX_SITES = 50
    private const val SAVE_AFTER_MS = 60_000L
    private const val DETOUR = "taking detour ["

    /** An app asks for the IPv4 and IPv6 address of a domain together, and that is one block. */
    private const val SAME_REQUEST_MS = 1_000L

    // One 0.0.0.0 per matching rule, so a site on two lists has two
    private val DNS_BLOCK = Regex("""returning \d+ IP\(s\) for domain (\S+) -> \[0\.0\.0\.0(?: 0\.0\.0\.0)*]""")

    // Refused by the ad-blocking resolver, which has its own list
    private val RESOLVER_BLOCK = Regex("""got answer: (\S+?)\.? TypeA -> \[0\.0\.0\.0]""")

    // UDP 443 is refused for every site so that it falls back to TCP: that is not a blocked site
    private val ROUTE_BLOCK = Regex("""taking detour \[block] for \[tcp:([^\]]+):\d+]""")

    private val _state = MutableStateFlow(BlockedSites())
    val state: StateFlow<BlockedSites> = _state.asStateFlow()

    private var store: SharedPreferences? = null
    private var savedCount = 0
    private var savedDay = 0L
    private var isSavePlanned = false

    /** Whether the core reports what it blocks. Blocking itself always goes on. */
    enum class Counting { ON, UNTIL_RECONNECT, NOT_ON_THIS_PHONE }

    private val _counting = MutableStateFlow(Counting.ON)
    val counting: StateFlow<Counting> = _counting.asStateFlow()

    /** Kept open as long as it is read: the core can then always open its end, and never gets an error for writing. */
    private var pipe: FileDescriptor? = null

    /** Where the running core logs to, or null when nothing is read. */
    @Volatile
    internal var sessionPath: String? = null
        private set

    @Volatile
    private var countsBlocks = true

    /** Off while only ads are blocked: "default route" is then the phone's own connection, not a server. */
    @Volatile
    internal var seesServers = false
        private set

    /** Whether new connections are seen now. */
    internal val seesConnections: Boolean get() = sessionPath != null && _counting.value != Counting.UNTIL_RECONNECT

    /**
     * The log target for the core session about to start, or null when there is nothing to read from it (no ad is
     * blocked and no server used) or a pipe is not possible.
     */
    @Synchronized
    fun sessionLogPath(context: Context, blocksAds: Boolean, usesServers: Boolean = false): String? {
        // Written by versions before 1.1.0-rc.3
        File(context.cacheDir, "blocked_sites.log").delete()
        load(context)
        save()
        ConnectionLog.load(context)
        countsBlocks = blocksAds
        seesServers = usesServers
        sessionPath = if (blocksAds || usesServers) openPipe(File(context.noBackupFilesDir, "blocked_sites.pipe")) else null
        _counting.value = if (blocksAds && sessionPath == null) Counting.NOT_ON_THIS_PHONE else Counting.ON
        return sessionPath
    }

    /** The output of the core is lost until the next connection, after an error or a second core in this process. */
    internal fun onOutputLost() {
        _counting.value = Counting.UNTIL_RECONNECT
    }

    /** Reads the count of the day, so it is there before the first block. */
    @Synchronized
    fun load(context: Context) {
        if (store != null) return
        val prefs = context.applicationContext.getSharedPreferences("opsdeck_blocked_today", Context.MODE_PRIVATE)
        store = prefs
        savedCount = prefs.getInt("count", 0)
        savedDay = prefs.getLong("day", 0L)
        if (_state.value.day == 0L) _state.value = BlockedSites(day = savedDay, count = savedCount)
    }

    @Synchronized
    fun save() {
        val current = _state.value
        if (current.count == savedCount && current.day == savedDay) return
        store?.edit {
            putLong("day", current.day)
            putInt("count", current.count)
        }
        savedCount = current.count
        savedDay = current.day
    }

    /** One write a minute at most, and none is left out when the blocks stop. The wait does not wake the phone. */
    private fun planSave() {
        if (isSavePlanned || store == null) return
        isSavePlanned = true
        thread(isDaemon = true, name = "blocked-sites-save") {
            Thread.sleep(SAVE_AFTER_MS)
            synchronized(this) {
                isSavePlanned = false
                save()
            }
        }
    }

    private fun openPipe(file: File): String? = runCatching {
        val isPipe = file.exists() && OsConstants.S_ISFIFO(Os.stat(file.path).st_mode)
        if (pipe == null || !isPipe) {
            if (!isPipe) {
                file.delete()
                Os.mkfifo(file.path, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
            }
            // Read and write, so opening does not wait for the core and the end of a session is not the end of the file
            val opened = Os.open(file.path, OsConstants.O_RDWR, 0)
            pipe = opened
            thread(isDaemon = true, name = "blocked-sites") {
                read(FileInputStream(opened))
                // Only after an error. The next connection starts again
                synchronized(this) { if (pipe === opened) pipe = null }
                onOutputLost()
            }
        }
        file.path
    }.onFailure { SafeLog.w("BlockedSites", "Blocks cannot be counted: ${it.message}") }.getOrNull()

    internal fun read(input: InputStream) {
        runCatching {
            input.bufferedReader().forEachLine { line ->
                ConnectionLog.onLine(line)
                if (countsBlocks) blockedDomain(line)?.let { add(it) }
                if (seesServers) serverOfConnection(line)?.let { OutboundActivity.onConnection(it, target = line.substringAfterLast(" for ")) }
            }
        }.onFailure { SafeLog.w("BlockedSites", "Reading blocks ended: ${it.message}") }
    }

    @Synchronized
    internal fun add(domain: String, nowMs: Long = System.currentTimeMillis()) {
        val today = localDay(nowMs)
        val current = _state.value.takeIf { it.day == today } ?: BlockedSites(day = today)
        val known = current.sites.find { it.domain == domain }
        if (known != null && nowMs - known.lastSeenMs in 0 until SAME_REQUEST_MS) return
        val site = BlockedSite(domain, nowMs, (known?.count ?: 0) + 1)
        _state.value = current.copy(count = current.count + 1, sites = (listOf(site) + (current.sites - setOfNotNull(known))).take(MAX_SITES))
        planSave()
    }

    internal fun localDay(nowMs: Long): Long = (nowMs + TimeZone.getDefault().getOffset(nowMs)) / 86_400_000L

    /** The outbound of the server that this Xray log line sends a new connection to, or null. */
    internal fun serverOfConnection(line: String): String? {
        val at = line.indexOf(DETOUR)
        if (at < 0) return if (line.contains("app/dispatcher: default route for ")) TrafficRouteTags.MAIN else null
        val start = at + DETOUR.length
        val (_, tag) = TrafficRouteTags.split(line.substring(start, line.indexOf(']', start).coerceAtLeast(start)))
        return if (tag == TrafficRouteTags.MAIN || tag.startsWith("${TrafficRouteTags.PREFIX}s-")) MainServerSwitch.tagInApp(tag) else null
    }

    /** Domain that this Xray log line reports as blocked, or null. */
    internal fun blockedDomain(line: String): String? {
        // Most lines are about sites that are not blocked, so they must cost next to nothing
        val match = when {
            // A route without a server, or a DNS service that would skip the lists: refused, but not an ad
            line.contains("rule: [refused-") -> null
            line.contains("[0.0.0.0") -> DNS_BLOCK.find(line) ?: RESOLVER_BLOCK.find(line)
            line.contains("detour [block]") -> ROUTE_BLOCK.find(line)
            else -> null
        }
        val host = match?.groupValues?.get(1)?.lowercase() ?: return null
        // Sinkholed on purpose so browsers use the VPN DNS
        if (host == "use-application-dns.net") return null
        // Also drops bare IP addresses, which cannot be allowlisted
        return AdBlockListManager.normalizeCustomDomain(host)?.takeIf { d -> d.substringAfterLast('.').any { it.isLetter() } }
    }

    internal fun resetForTests() {
        store = null
        savedCount = 0
        savedDay = 0L
        _counting.value = Counting.ON
        countsBlocks = true
        _state.value = BlockedSites()
    }
}
