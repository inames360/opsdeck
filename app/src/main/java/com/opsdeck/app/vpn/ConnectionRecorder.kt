package com.opsdeck.app.vpn

import android.content.Context
import android.os.Process
import com.opsdeck.app.model.LogRedactor
import com.opsdeck.app.model.SafeLog
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One connection of an app. [app] is null when Android did not say whose it is. */
data class RecordedConnection(
    val id: String,
    val app: String?,
    val network: String,
    val target: String,
    val atMs: Long,
    /** The name in the request. The core connects to it instead of to [target]. */
    val name: String? = null,
    val way: Way? = null,
    val openedAfterMs: Long? = null,
    val error: String? = null
) {
    enum class Way(val label: String) { DIRECT("no VPN"), SERVER("VPN server"), REFUSED("refused") }
}

/** @property others connections of apps that are not recorded: only their number is kept. */
data class ConnectionRecording(
    val startedAtMs: Long = 0L,
    val endsAtMs: Long = 0L,
    val connections: List<RecordedConnection> = emptyList(),
    val others: Int = 0
) {
    fun isRunning(nowMs: Long): Boolean = nowMs in startedAtMs until endsAtMs
}

/**
 * Notes for a few minutes where the connections of Chinese apps go, after the user asked for it. An app such as WeChat
 * that does not load something does not say which server it wanted, and the log of the core does not say which app asked.
 *
 * It reads the lines that [BlockedSiteLog] gets from the core anyway. Nothing reaches the disk or leaves the phone,
 * unless the user shares the VPN report.
 */
object ConnectionRecorder {
    const val MINUTES = 5
    internal const val MAX_CONNECTIONS = 400
    private const val MAX_ERROR = 200

    private val ID = Regex("""\[(\d+)] """)
    private val START = Regex("""processing from (tcp|udp):(\S+):(\d+) to (?:tcp|udp):(\S+):(\d+)""")
    private val WAY = Regex("""taking detour \[([^\]]+)]""")

    private val _state = MutableStateFlow(ConnectionRecording())
    val state: StateFlow<ConnectionRecording> = _state.asStateFlow()

    /** What the core says about a connection that is not recorded is dropped without looking at it again. */
    private var open = LinkedHashMap<String, RecordedConnection>()
    private var ownerOf: (network: String, source: String, sourcePort: Int, target: String, targetPort: Int) -> Owner = { _, _, _, _, _ -> Owner.Unknown }

    /** What no rule names goes to the VPN server, and with Ads only straight to the internet. */
    private var defaultWay = RecordedConnection.Way.SERVER

    internal sealed interface Owner {
        data class Recorded(val app: String) : Owner
        data object Other : Owner
        data object Unknown : Owner
    }

    /** False when the core does not report connections now: the VPN is off, or started without them. */
    fun start(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (OpsDeckVpnService.state.value.state != VpnConnectionState.CONNECTED || !BlockedSiteLog.seesConnections) return false
        val ids = ConnectionApps.installedAppIds(context)
        val recorded = VpnSettings().appsOf(TrafficKind.CHINA, ids.keys, context.packageName).mapNotNull { name -> ids[name]?.let { it to name } }.toMap()
        val lookUp = ConnectionApps.ownerLookup(context)
        begin(nowMs, usesServers = BlockedSiteLog.seesServers) { network, source, sourcePort, target, targetPort ->
            val appId = lookUp?.invoke(network, source, sourcePort, target, targetPort) ?: Process.INVALID_UID
            if (appId == Process.INVALID_UID) Owner.Unknown else recorded[appId]?.let { Owner.Recorded(it) } ?: Owner.Other
        }
        return true
    }

    @Synchronized
    internal fun begin(nowMs: Long, usesServers: Boolean = true, owner: (String, String, Int, String, Int) -> Owner) {
        open = LinkedHashMap()
        ownerOf = owner
        defaultWay = if (usesServers) RecordedConnection.Way.SERVER else RecordedConnection.Way.DIRECT
        _state.value = ConnectionRecording(startedAtMs = nowMs, endsAtMs = nowMs + MINUTES * 60_000L)
    }

    @Synchronized
    fun stop(nowMs: Long = System.currentTimeMillis()) {
        if (_state.value.isRunning(nowMs)) _state.value = _state.value.copy(endsAtMs = nowMs)
    }

    /** Every line of the core's info log. Costs nothing while nothing is recorded. */
    fun onLine(line: String, nowMs: Long = System.currentTimeMillis()) {
        if (!_state.value.isRunning(nowMs)) return
        runCatching { read(line, nowMs) }.onFailure { SafeLog.w("ConnectionRecorder", "A line could not be read: ${it.message}") }
    }

    @Synchronized
    private fun read(line: String, nowMs: Long) {
        val id = ID.find(line)?.groupValues?.get(1) ?: return
        val known = open[id]
        if (known == null) {
            START.find(line)?.let { begins(id, it.groupValues, nowMs) }
            return
        }
        val changed = when {
            line.contains("sniffed domain: ") -> known.copy(name = line.substringAfter("sniffed domain: ").trim())
            line.contains("taking detour [") -> known.copy(way = wayOf(WAY.find(line)?.groupValues?.get(1).orEmpty()))
            line.contains("default route for ") -> known.copy(way = defaultWay)
            line.contains("connection opened to ") -> known.copy(openedAfterMs = nowMs - known.atMs)
            line.contains("failed to ") -> known.copy(error = reason(line, known.way))
            else -> return
        }
        open[id] = changed
        publish()
    }

    private fun begins(id: String, parts: List<String>, nowMs: Long) {
        val (network, source, sourcePort, target, targetPort) = parts.drop(1)
        // Names are asked for at the VPN's own resolver, which is not where the app goes
        if (targetPort == "53") return
        when (val owner = ownerOf(network, source.trim('[', ']'), sourcePort.toInt(), target.trim('[', ']'), targetPort.toInt())) {
            Owner.Other -> _state.value = _state.value.let { it.copy(others = it.others + 1) }
            else -> {
                if (open.size >= MAX_CONNECTIONS) open.remove(open.keys.first())
                open[id] = RecordedConnection(id, (owner as? Owner.Recorded)?.app, network, "$target:$targetPort", nowMs)
                publish()
            }
        }
    }

    private fun publish() {
        _state.value = _state.value.copy(connections = open.values.toList())
    }

    private fun wayOf(tag: String) = when {
        tag == "block" -> RecordedConnection.Way.REFUSED
        tag == "direct" || tag == TrafficRouteTags.LAN_DIRECT -> RecordedConnection.Way.DIRECT
        else -> RecordedConnection.Way.SERVER
    }

    /** The last part says what went wrong, the ones before it only where it was noticed. */
    private fun reason(line: String, way: RecordedConnection.Way?): String {
        val text = line.substringAfter("failed to ").split(" > ").filterNot { it.contains("all retry attempts failed") }.last().trim().trim('[', ']').take(MAX_ERROR)
        // On the way to a server it names the server, which stays out of the report
        return if (way == RecordedConnection.Way.DIRECT) text else LogRedactor.redactForLog(text)
    }

    /** Lines for the VPN report, oldest first. Empty when nothing was recorded. */
    fun report(recording: ConnectionRecording = _state.value): List<String> = recording.connections.map { c ->
        buildString {
            append("+").append(String.format(Locale.US, "%.1f", (c.atMs - recording.startedAtMs) / 1000.0)).append("s ")
            append(c.app ?: "app not known").append(" ").append(c.network).append(" ").append(c.target)
            if (c.name != null) append(" as ").append(c.name)
            append(" -> ").append(c.way?.label ?: "not sent on")
            if (c.openedAfterMs != null) append(", open after ").append(c.openedAfterMs).append(" ms")
            if (c.error != null) append(", failed: ").append(c.error)
        }
    }
}
