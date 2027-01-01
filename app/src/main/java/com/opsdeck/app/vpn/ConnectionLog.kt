package com.opsdeck.app.vpn

import android.content.Context
import android.content.SharedPreferences
import android.os.Process
import androidx.compose.runtime.Immutable
import androidx.core.content.edit
import com.opsdeck.app.model.LogRedactor
import com.opsdeck.app.model.SafeLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One connection of an app. [app] is its package, or null when Android did not say whose it is. */
@Immutable
data class LoggedConnection(
    val id: String,
    val app: String?,
    val network: String,
    val target: String,
    val atMs: Long,
    /** The name in the request. The core connects to it instead of to [target]. */
    val name: String? = null,
    val way: Way? = null,
    /** The route it belongs to; null while nobody knows, and when it was refused. */
    val lane: RouteLane? = null,
    /** The name of the VPN server it went through. */
    val server: String? = null,
    val openedAfterMs: Long? = null,
    val error: String? = null
) {
    enum class Way(val label: String) { DIRECT("no VPN"), SERVER("VPN server"), REFUSED("refused") }

    /** Refused for every site, so that it comes again over TCP. That is no problem. */
    val isQuicRefusal: Boolean get() = way == Way.REFUSED && network == "udp" && target.endsWith(":443")

    /** Nothing came back yet. The core says when a connection is open only where it goes without VPN. */
    fun isUnanswered(nowMs: Long): Boolean =
        way == Way.DIRECT && network == "tcp" && openedAfterMs == null && error == null && nowMs - atMs >= ANSWER_MS

    fun isProblem(nowMs: Long): Boolean = error != null || isUnanswered(nowMs) || (way == Way.REFUSED && !isQuicRefusal)

    private companion object {
        const val ANSWER_MS = 5_000L
    }
}

/**
 * Notes where the connections of all apps go, as long as the user wants it. An app that does not load something does not
 * say which server it wanted, and the log of the core does not say which app asked.
 *
 * It reads the lines that [BlockedSiteLog] gets from the core anyway. The latest connections are kept in memory until the
 * user clears them or the app ends. None reaches the disk or leaves the phone, unless the user shares the VPN report.
 */
object ConnectionLog {
    internal const val MAX_CONNECTIONS = 2_000
    private const val MAX_ERROR = 200
    private const val APPS_AGE_MS = 60_000L
    private const val KEY_ON = "isOn"
    private const val SNIFFED = "sniffed domain: "

    private val ID = Regex("""\[(\d+)] """)
    private val START = Regex("""processing from (tcp|udp):(\S+):(\d+) to (?:tcp|udp):(\S+):(\d+)""")
    private val WAY = Regex("""taking detour \[([^\]]+)]""")

    private val _isOn = MutableStateFlow(false)
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    private val _changes = MutableStateFlow(0L)

    /** Counts up with every change of [connections], so that a page need not copy the list for each line of the core. */
    val changes: StateFlow<Long> = _changes.asStateFlow()

    private val kept = LinkedHashMap<String, LoggedConnection>()
    private var store: SharedPreferences? = null

    /** Package of the app behind a connection, null when Android does not know. */
    private var appOf: (network: String, source: String, sourcePort: Int, target: String, targetPort: Int) -> String? = { _, _, _, _, _ -> null }

    /** Name of the server behind an outbound of the app. */
    private var serverOf: (tag: String) -> String? = { null }

    /** Reads the switch. A core that starts later is logged without another tap. */
    @Synchronized
    fun load(context: Context) {
        if (store != null) return
        val app = context.applicationContext ?: context
        store = app.getSharedPreferences("opsdeck_connection_log", Context.MODE_PRIVATE)
        val lookUp = ConnectionApps.ownerLookup(app)
        val apps = InstalledApps(app)
        appOf = { network, source, sourcePort, target, targetPort ->
            lookUp?.invoke(network, source, sourcePort, target, targetPort)?.takeIf { it != Process.INVALID_UID }?.let(apps::packageOf)
        }
        serverOf = { tag ->
            if (tag == TrafficRouteTags.MAIN) OpsDeckVpnService.state.value.activeProfileName.ifBlank { null }
            else OpsDeckVpnService.runningRoutes?.settings?.profiles?.find { TrafficRouteTags.serverTag(it.id) == tag }?.name
        }
        _isOn.value = store?.getBoolean(KEY_ON, false) == true
    }

    @Synchronized
    fun setOn(context: Context, on: Boolean) {
        load(context)
        _isOn.value = on
        store?.edit { putBoolean(KEY_ON, on) }
    }

    /** Oldest first. */
    @Synchronized
    fun connections(): List<LoggedConnection> = kept.values.toList()

    @Synchronized
    fun clear() {
        kept.clear()
        _changes.value++
    }

    /** Every line of the core's info log. Costs nothing while the log is off. */
    fun onLine(line: String, nowMs: Long = System.currentTimeMillis()) {
        if (!_isOn.value) return
        android.util.Log.i("COREX", line.take(260))
        runCatching { read(line, nowMs) }.onFailure { SafeLog.w("ConnectionLog", "A line could not be read: ${it.message}") }
    }

    @Synchronized
    private fun read(line: String, nowMs: Long) {
        val id = ID.find(line)?.groupValues?.get(1) ?: return
        val start = if (line.contains("processing from ")) START.find(line) else null
        if (start != null) return begins(id, start.groupValues, nowMs)
        val known = kept[id] ?: return
        kept[id] = when {
            line.contains(SNIFFED) -> known.copy(name = line.substringAfter(SNIFFED).trim())
            line.contains("taking detour [") -> known.leaving(WAY.find(line)?.groupValues?.get(1).orEmpty())
            line.contains("default route for ") -> known.leaving(if (BlockedSiteLog.seesServers) TrafficRouteTags.MAIN else TrafficRouteTags.DIRECT)
            line.contains("connection opened to ") -> known.copy(openedAfterMs = nowMs - known.atMs)
            line.contains("failed to ") -> known.copy(error = reason(line, known.way))
            else -> return
        }
        _changes.value++
    }

    private fun begins(id: String, parts: List<String>, nowMs: Long) {
        val (network, source, sourcePort, target, targetPort) = parts.drop(1)
        // Names are asked for at the VPN's own resolver, which is not where the app goes
        if (targetPort == "53") return
        val app = appOf(network, source.trim('[', ']'), sourcePort.toInt(), target.trim('[', ']'), targetPort.toInt())
        // A later core can use a number again
        kept.remove(id)
        if (kept.size >= MAX_CONNECTIONS) kept.remove(kept.keys.first())
        kept[id] = LoggedConnection(id, app, network, "$target:$targetPort", nowMs)
        _changes.value++
    }

    private fun LoggedConnection.leaving(coreTag: String): LoggedConnection {
        if (coreTag == "block") return copy(way = LoggedConnection.Way.REFUSED, lane = null)
        // An outbound that only leads to the rules once more: the next line says where it goes
        val lane = RouteLane.ofOutbound(coreTag) ?: return this
        val tag = TrafficRouteTags.split(coreTag).second
        val isDirect = tag == TrafficRouteTags.DIRECT || tag == TrafficRouteTags.LAN_DIRECT
        return if (isDirect) copy(way = LoggedConnection.Way.DIRECT, lane = lane, server = null)
        else copy(way = LoggedConnection.Way.SERVER, lane = lane, server = serverOf(MainServerSwitch.tagInApp(tag)))
    }

    /** The last part says what went wrong, the ones before it only where it was noticed. */
    private fun reason(line: String, way: LoggedConnection.Way?): String {
        val text = line.substringAfter("failed to ").split(" > ").filterNot { it.contains("all retry attempts failed") }.last().trim().trim('[', ']').take(MAX_ERROR)
        // On the way to a server it names the server, which stays out of the log
        return if (way == LoggedConnection.Way.DIRECT) text else LogRedactor.redactForLog(text)
    }

    /** Lines for the VPN report, oldest first. [cleanName] takes addresses out of the names of servers. */
    internal fun report(
        connections: List<LoggedConnection> = connections(),
        nowMs: Long = System.currentTimeMillis(),
        cleanName: (String) -> String = { it }
    ): List<String> {
        val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
        val names = HashMap<String, String>()
        return connections.map { c ->
            buildString {
                append(time.format(Date(c.atMs))).append(' ')
                append(c.app ?: "app not known").append(' ').append(c.network).append(' ').append(c.target)
                if (c.name != null) append(" as ").append(c.name)
                append(" -> ")
                c.lane?.kind?.let { append(it.label).append(", ") }
                append(c.way?.label ?: "not sent on")
                if (c.server != null) append(" (").append(names.getOrPut(c.server) { cleanName(c.server) }).append(')')
                if (c.openedAfterMs != null) append(", open after ").append(c.openedAfterMs).append(" ms")
                if (c.isUnanswered(nowMs)) append(", no answer")
                if (c.error != null) append(", failed: ").append(c.error)
            }
        }
    }

    /** For tests: logs with these names instead of asking Android. */
    internal fun beginForTests(
        app: (network: String, source: String, sourcePort: Int, target: String, targetPort: Int) -> String? = { _, _, _, _, _ -> null },
        server: (tag: String) -> String? = { null }
    ) = synchronized(this) {
        store = null
        appOf = app
        serverOf = server
        kept.clear()
        _isOn.value = true
    }

    internal fun resetForTests() = synchronized(this) {
        store = null
        kept.clear()
        _isOn.value = false
    }

    /** The package behind an app ID. An app that was installed meanwhile is found after a minute. */
    private class InstalledApps(private val context: Context) {
        private var names = emptyMap<Int, String>()
        private var readAtMs = 0L

        fun packageOf(appId: Int): String {
            val nowMs = XrayCoreBridge.monotonicNowMs()
            if (appId !in names && (readAtMs == 0L || nowMs - readAtMs >= APPS_AGE_MS)) {
                // Several packages can share one ID; the shortest name is the one of the app itself
                names = ConnectionApps.installedAppIds(context).entries.groupBy({ it.value }, { it.key }).mapValues { (_, packages) -> packages.minBy { it.length } }
                readAtMs = nowMs
            }
            return names[appId] ?: "system $appId"
        }
    }
}
