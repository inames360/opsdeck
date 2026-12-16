package com.opsdeck.app.vpn

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class VpnEventKind(val label: String) {
    CONNECTED("Connected"),
    DISCONNECTED("Disconnected"),
    FAILOVER("Auto-Switch"),
    WATCHDOG("Watchdog"),
    NETWORK_DROP("Network Drop"),
    ERROR("Error")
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
 * Bounded thread-safe in-memory ring buffer of the latest [MAX_EVENTS] VPN lifecycle transitions
 * for instant on-device diagnosis inside [com.opsdeck.app.ui.vpn.VpnRecoverySheet].
 */
object VpnEventTimeline {
    const val MAX_EVENTS = 30

    private val lock = Any()
    private val buffer = ArrayDeque<VpnEvent>(MAX_EVENTS)
    private var nextSeq = 1L
    private val _events = MutableStateFlow<List<VpnEvent>>(emptyList())
    val events: StateFlow<List<VpnEvent>> = _events.asStateFlow()

    fun record(
        kind: VpnEventKind,
        profileName: String = "",
        detail: String = "",
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val snapshot: List<VpnEvent>
        synchronized(lock) {
            while (buffer.size >= MAX_EVENTS) {
                buffer.removeFirst()
            }
            buffer.addLast(
                VpnEvent(
                    timestampMs = timestampMs,
                    kind = kind,
                    profileName = com.opsdeck.app.model.LogRedactor.redact(profileName).trim().take(80),
                    detail = com.opsdeck.app.model.LogRedactor.redact(detail).trim().take(180),
                    seq = nextSeq++
                )
            )
            snapshot = buffer.toList().asReversed()
        }
        _events.value = snapshot
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
        }
        _events.value = emptyList()
    }
}
