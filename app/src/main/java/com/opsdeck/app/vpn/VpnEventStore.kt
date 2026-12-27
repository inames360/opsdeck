package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import java.io.File
import java.io.IOException

/**
 * File behind [VpnEventTimeline]: one line per event, and lines starting with "#" for the few facts that must outlive
 * the process. Only used on the writer thread of the timeline.
 */
internal class VpnEventStore(private val file: File) {

    class Saved(
        val events: List<VpnEvent>,
        /** The VPN was on when the last process ended. */
        val isVpnOn: Boolean,
        val exitSeenAtMs: Long,
        val noticeHiddenAtMs: Long
    )

    fun read(): Saved {
        val events = mutableListOf<VpnEvent>()
        val facts = HashMap<String, Long>()
        guarded("read") {
            if (file.exists()) file.readLines().forEach { line ->
                val parts = line.split(SEPARATOR)
                if (line.startsWith("#")) {
                    parts.getOrNull(1)?.toLongOrNull()?.let { facts[parts[0]] = it }
                } else {
                    parse(parts)?.let { events += it }
                }
            }
        }
        return Saved(events, facts[VPN_ON] == 1L, facts[EXIT_SEEN] ?: 0L, facts[NOTICE_HIDDEN] ?: 0L)
    }

    /** A line cut off by the end of the process, or one of a newer version, is left out. */
    private fun parse(parts: List<String>): VpnEvent? {
        val at = parts[0].toLongOrNull() ?: return null
        val kind = VpnEventKind.entries.find { it.name == parts.getOrNull(1) } ?: return null
        return if (parts.size < 4) null else VpnEvent(at, kind, parts[2], parts[3])
    }

    fun append(event: VpnEvent) {
        appendLine(event.line())
        if (file.length() > MAX_BYTES) removeEvents(keepNewest = VpnEventTimeline.MAX_EVENTS)
    }

    fun appendVpnOn(isOn: Boolean) = appendLine("$VPN_ON$SEPARATOR${if (isOn) 1 else 0}")

    fun appendNoticeHidden(atMs: Long) = appendLine("$NOTICE_HIDDEN$SEPARATOR$atMs")

    fun removeEvents(keepNewest: Int = 0) {
        val saved = read()
        write(saved.events.takeLast(keepNewest), saved.isVpnOn, saved.exitSeenAtMs, saved.noticeHiddenAtMs)
    }

    fun write(events: List<VpnEvent>, isVpnOn: Boolean, exitSeenAtMs: Long, noticeHiddenAtMs: Long) = guarded("write") {
        file.parentFile?.mkdirs()
        val facts = listOf(VPN_ON to (if (isVpnOn) 1L else 0L), EXIT_SEEN to exitSeenAtMs, NOTICE_HIDDEN to noticeHiddenAtMs)
        val lines = facts.map { (key, value) -> "$key$SEPARATOR$value" } + events.map { it.line() }
        // Replaced in one step, so the end of the process cannot leave half a file
        val next = File(file.parentFile, file.name + ".new")
        next.writeText(lines.joinToString("") { it + "\n" })
        if (!next.renameTo(file)) throw IOException("rename failed")
    }

    private fun appendLine(line: String) = guarded("append") { file.appendText(line + "\n") }

    private fun VpnEvent.line() = listOf(timestampMs.toString(), kind.name, profileName, detail)
        .joinToString(SEPARATOR) { it.replace(SEPARATOR, " ").replace('\n', ' ').replace('\r', ' ') }

    private fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            // The events are still shown until the app ends
            SafeLog.d(TAG, "$what: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "VpnEventStore"
        const val SEPARATOR = "\u001F"
        const val VPN_ON = "#on"
        const val EXIT_SEEN = "#exit"
        const val NOTICE_HIDDEN = "#hidden"
        const val MAX_BYTES = 256 * 1024L
    }
}
