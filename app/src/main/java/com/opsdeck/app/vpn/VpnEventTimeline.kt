package com.opsdeck.app.vpn

import android.content.Context
import androidx.compose.runtime.Immutable
import com.opsdeck.app.model.LogRedactor
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class VpnEventKind(val label: String) {
    CONNECTED("Connected"),
    DISCONNECTED("Disconnected"),
    FAILOVER("Auto-Switch"),
    WATCHDOG("Watchdog"),
    NETWORK_DROP("Network Drop"),
    ERROR("Error"),
    /** A test of the connection that says how it went. */
    CHECK("Tested"),
    /** Android ended the app while the VPN was on. */
    APP_ENDED("Ended by Android")
}

@Immutable
data class VpnEvent(
    val timestampMs: Long,
    val kind: VpnEventKind,
    val profileName: String,
    val detail: String,
    val seq: Long = 0L
)

/**
 * The latest [MAX_EVENTS] things that happened to the VPN. They are kept on the phone for [KEEP_MS], so after a night
 * without internet it can be seen what happened, even if Android ended the app meanwhile.
 */
object VpnEventTimeline {
    const val MAX_EVENTS = 500
    const val KEEP_MS = 7 * 24 * 3_600_000L
    private const val REPEATED_ERROR_MS = 3_000L

    private val lock = Any()
    private val disk = Executors.newSingleThreadExecutor { r -> Thread(r, "vpn-event-writer").apply { isDaemon = true } }
    private val buffer = ArrayDeque<VpnEvent>(MAX_EVENTS)
    private var nextSeq = 1L
    private var isVpnOn = false
    private var wasCleared = false

    @Volatile
    private var store: VpnEventStore? = null

    private val _events = MutableStateFlow<List<VpnEvent>>(emptyList())

    /** Newest first. */
    val events: StateFlow<List<VpnEvent>> = _events.asStateFlow()

    private val _noticeHiddenAtMs = MutableStateFlow(0L)

    /** The user has seen that Android ended the app up to this time. */
    val noticeHiddenAtMs: StateFlow<Long> = _noticeHiddenAtMs.asStateFlow()

    /** Reads the saved events and finds out how the last run of the app ended. Safe to call more than once. */
    fun init(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(lock) {
            if (store != null) return
            store = VpnEventStore(File(File(appContext.filesDir, "logs"), "vpn_events.txt"))
            wasCleared = false
        }
        load(System.currentTimeMillis()) { AppExit.latest(appContext) }
    }

    private fun load(nowMs: Long, latestExit: () -> AppExit?) = disk.execute {
        val target = store ?: return@execute
        val saved = target.read()
        val exit = latestExit()?.takeIf { it.atMs > saved.exitSeenAtMs }
        // Only the end of a run with the VPN on matters. After a restart of the phone Android names no reason.
        val ended = when {
            !saved.isVpnOn -> null
            exit == null -> VpnEvent(nowMs, VpnEventKind.DISCONNECTED, "", "The VPN was on when the phone or the app stopped")
            exit.isBySystem -> VpnEvent(exit.atMs, VpnEventKind.APP_ENDED, "", exit.reason)
            else -> VpnEvent(exit.atMs, VpnEventKind.DISCONNECTED, "", "The app ended: ${exit.reason}")
        }
        val kept = (saved.events + listOfNotNull(ended)).filter { nowMs - it.timestampMs < KEEP_MS }
            .sortedBy { it.timestampMs }.takeLast(MAX_EVENTS)
        _noticeHiddenAtMs.value = maxOf(_noticeHiddenAtMs.value, saved.noticeHiddenAtMs)
        // Records made meanwhile are written after this
        target.write(kept, isVpnOn = false, exitSeenAtMs = maxOf(saved.exitSeenAtMs, exit?.atMs ?: 0L), noticeHiddenAtMs = _noticeHiddenAtMs.value)
        synchronized(lock) {
            if (wasCleared) return@synchronized
            val meanwhile = buffer.toList()
            buffer.clear()
            (kept + meanwhile).takeLast(MAX_EVENTS).forEach { buffer.addLast(it.copy(seq = nextSeq++)) }
            _events.value = buffer.toList().asReversed()
        }
    }

    fun record(
        kind: VpnEventKind,
        profileName: String = "",
        detail: String = "",
        timestampMs: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            while (buffer.size >= MAX_EVENTS) {
                buffer.removeFirst()
            }
            val event = VpnEvent(
                timestampMs = timestampMs,
                kind = kind,
                profileName = LogRedactor.redact(profileName).trim().take(80),
                detail = LogRedactor.redact(detail).trim().take(180),
                seq = nextSeq++
            )
            buffer.addLast(event)
            _events.value = buffer.toList().asReversed()
            save { it.append(event) }
        }
    }

    /** Called for every new state of the VPN: notes that it ended or could not start, and whether it is on. */
    internal fun onState(snapshot: VpnRuntimeSnapshot) = synchronized(lock) {
        val wasOn = isVpnOn
        when (snapshot.state) {
            VpnConnectionState.CONNECTED -> isVpnOn = true
            VpnConnectionState.CONNECTING -> Unit
            VpnConnectionState.DISCONNECTED -> {
                isVpnOn = false
                if (wasOn) record(VpnEventKind.DISCONNECTED, detail = snapshot.statusMessage)
            }
            VpnConnectionState.ERROR -> {
                isVpnOn = false
                val last = buffer.lastOrNull()
                val isKnown = last?.kind == VpnEventKind.ERROR && System.currentTimeMillis() - last.timestampMs < REPEATED_ERROR_MS
                if (!isKnown) record(VpnEventKind.ERROR, snapshot.activeProfileName, snapshot.statusMessage)
            }
        }
        if (isVpnOn != wasOn) {
            val isOn = isVpnOn
            save { it.appendVpnOn(isOn) }
        }
    }

    fun hideEndedNotice(nowMs: Long = System.currentTimeMillis()) {
        _noticeHiddenAtMs.value = nowMs
        save { it.appendNoticeHidden(nowMs) }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            wasCleared = true
            _events.value = emptyList()
            save { it.removeEvents() }
        }
    }

    private fun save(block: (VpnEventStore) -> Unit) {
        val target = store ?: return
        disk.execute { block(target) }
    }

    internal fun awaitDiskForTests() {
        disk.submit {}.get()
    }

    /** Starts over like a new process that finds [file]; null = nothing is kept. */
    internal fun restartForTests(file: File?, nowMs: Long = System.currentTimeMillis(), latestExit: () -> AppExit? = { null }) {
        awaitDiskForTests()
        synchronized(lock) {
            buffer.clear()
            _events.value = emptyList()
            isVpnOn = false
            wasCleared = false
            store = file?.let { VpnEventStore(it) }
        }
        _noticeHiddenAtMs.value = 0L
        load(nowMs, latestExit)
        awaitDiskForTests()
    }
}
