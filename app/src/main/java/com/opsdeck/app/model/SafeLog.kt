package com.opsdeck.app.model

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

enum class AppLogLevel(val shortTag: String) {
    INFO("INFO"),
    WARN("WARN"),
    ERROR("ERR"),
    CRASH("CRASH")
}

@Immutable
data class AppLogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: AppLogLevel,
    val tag: String,
    val message: String,
    val stackTrace: String = ""
) {
    fun formattedLine(): String {
        val ts = SafeLog.formatTimestamp(timestampMs)
        return "$ts [${level.shortTag}][$tag] $message"
    }
}

/**
 * App-wide persistent error & diagnostic logger.
 *
 * - Keeps the latest [MAX_ENTRIES] entries in memory (`StateFlow<List<AppLogEntry>>`) for live UI viewing.
 * - Persists logs to `filesDir/logs/app_error_log.txt` so VPN, SSH, and crash logs survive app restarts.
 * - Installs a global uncaught-exception handler in [init] so fatal crashes are captured to disk.
 * - Always rethrows [CancellationException] so structured concurrency is never broken.
 */
object SafeLog {
    private const val MAX_ENTRIES = 250
    private val timestampFormatter = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
    }

    internal fun formatTimestamp(epochMs: Long): String =
        (timestampFormatter.get() ?: SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)).format(Date(epochMs))
    private const val MAX_LOG_FILE_BYTES = 256 * 1024L
    private const val RECORD_SEP = "\u001E"
    private const val FIELD_SEP = "\u001F"

    private val lock = Any()
    private val diskWriter = Executors.newSingleThreadExecutor { r ->
        Thread(r, "safelog-disk-writer").apply { isDaemon = true }
    }
    private val buffer = ArrayDeque<AppLogEntry>(MAX_ENTRIES)
    private var nextId = 1L

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var initialized = false

    private val _entries = MutableStateFlow<List<AppLogEntry>>(emptyList())
    val entries: StateFlow<List<AppLogEntry>> = _entries.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            initialized = true
            val appCtx = context.applicationContext ?: context
            val dir = File(appCtx.filesDir, "logs")
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, "app_error_log.txt")
                logFile = file
                loadPersistedEntriesLocked(file)
            }
            installUncaughtExceptionHandler()
        }
        com.opsdeck.app.vpn.VpnEventTimeline.init(context)
    }

    private fun installUncaughtExceptionHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                record(
                    level = AppLogLevel.CRASH,
                    tag = "Crash/${thread.name}",
                    message = "${throwable.javaClass.simpleName}: ${throwable.message ?: "Uncaught exception"}",
                    stackTrace = stackTraceToString(throwable)
                )
            } catch (_: Throwable) {
                // Never block Android's default crash handler
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    /** Lightweight logcat-only diagnostic (does not consume persistent error-log ring slots). */
    fun d(tag: String, message: String) {
        val safeMsg = LogRedactor.redactForLog(message)
        runCatching { Log.d(tag, safeMsg) }
    }

    fun i(tag: String, message: String) {
        val safeMsg = LogRedactor.redactForLog(message)
        record(AppLogLevel.INFO, tag, safeMsg)
        tryLogcat { Log.i(tag, safeMsg) }
    }

    fun w(tag: String, message: String) {
        val safeMsg = LogRedactor.redactForLog(message)
        record(AppLogLevel.WARN, tag, safeMsg)
        tryLogcat { Log.w(tag, safeMsg) }
    }

    fun w(tag: String, operation: String, error: Throwable) {
        if (error is CancellationException) throw error
        val msg = LogRedactor.redactForLog("[$operation] ${error.javaClass.simpleName}: ${error.message?.take(200) ?: "no message"}")
        record(AppLogLevel.WARN, tag, msg, stackTrace = stackTraceToString(error, maxLines = 12))
        tryLogcat { Log.w(tag, msg) }
    }

    fun e(tag: String, message: String, error: Throwable? = null) {
        if (error is CancellationException) throw error
        val rawFullMsg = if (error != null) {
            "$message (${error.javaClass.simpleName}: ${error.message?.take(200) ?: "no message"})"
        } else {
            message
        }
        val safeFullMsg = LogRedactor.redactForLog(rawFullMsg)
        val trace = if (error != null) stackTraceToString(error, maxLines = 24) else ""
        record(AppLogLevel.ERROR, tag, safeFullMsg, stackTrace = trace)
        tryLogcat { Log.e(tag, safeFullMsg) }
    }

    fun recentWarnings(limit: Int = 50): List<String> = synchronized(lock) {
        buffer.takeLast(limit.coerceAtLeast(1)).map { it.formattedLine() }
    }

    fun recentEntries(limit: Int = MAX_ENTRIES): List<AppLogEntry> = synchronized(lock) {
        buffer.takeLast(limit.coerceAtLeast(1))
    }

    fun formatAllForExport(
        appVersion: String = AppVersion.CURRENT_VERSION,
        filter: ((AppLogEntry) -> Boolean)? = null
    ): String {
        val snapshot = synchronized(lock) {
            val list = buffer.toList()
            if (filter != null) list.filter(filter) else list
        }
        val sb = StringBuilder()
        sb.appendLine("=== OpsDeck App Error Log ===")
        sb.appendLine("Version: $appVersion")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
        sb.appendLine("Entries: ${snapshot.size}")
        sb.appendLine()
        snapshot.forEach { entry ->
            sb.appendLine(entry.formattedLine())
            if (entry.stackTrace.isNotBlank()) {
                sb.appendLine(entry.stackTrace)
            }
        }
        val vpnEvents = com.opsdeck.app.vpn.VpnEventTimeline.events.value.take(100)
        if (vpnEvents.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("=== Recent VPN Lifecycle Events (${vpnEvents.size}) ===")
            vpnEvents.forEach { ev ->
                sb.appendLine("${formatTimestamp(ev.timestampMs)} [${ev.kind.label}] ${ev.profileName} ${ev.detail}".trim())
            }
        }
        return LogRedactor.redactForLog(sb.toString())
    }

    /**
     * Exports a redacted, machine-parseable JSON diagnostic bundle for bug reports and CI triage.
     * Uses [JsonCodecs.pretty] and [LogRedactor.redact] so no credentials or private keys leak.
     */
    fun exportStructuredJson(
        appVersion: String,
        routingMode: String = SshRuntimeContext.routingMode,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val snapshot = synchronized(lock) { buffer.toList() }
        val levelCounts = linkedMapOf(
            "INFO" to snapshot.count { it.level == AppLogLevel.INFO },
            "WARN" to snapshot.count { it.level == AppLogLevel.WARN },
            "ERROR" to snapshot.count { it.level == AppLogLevel.ERROR },
            "CRASH" to snapshot.count { it.level == AppLogLevel.CRASH }
        )
        val entryMaps = snapshot.map { entry ->
            linkedMapOf<String, Any>(
                "id" to entry.id,
                "timestampMs" to entry.timestampMs,
                "level" to entry.level.name,
                "tag" to LogRedactor.redactForLog(entry.tag),
                "message" to LogRedactor.redactForLog(entry.message),
                "stackTrace" to LogRedactor.redactForLog(entry.stackTrace)
            )
        }
        val payload = linkedMapOf<String, Any>(
            "schemaVersion" to 1,
            "appVersion" to appVersion,
            "generatedAtMs" to nowMs,
            "routingMode" to routingMode,
            "keystoreFallbackActive" to SecurityPreferences.isPlaintextFallbackActive,
            "secretWriteBlocked" to SecurityPreferences.isSecretWriteBlocked,
            "entryCount" to snapshot.size,
            "levelCounts" to levelCounts,
            "entries" to entryMaps
        )
        return LogRedactor.redactForLog(JsonCodecs.pretty.toJson(payload))
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
            runCatching { logFile?.writeText("", Charsets.UTF_8) }
        }
    }

    fun clearForTests() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }

    private fun record(
        level: AppLogLevel,
        tag: String,
        message: String,
        stackTrace: String = ""
    ) {
        val entry = synchronized(lock) {
            val item = AppLogEntry(
                id = nextId++,
                timestampMs = System.currentTimeMillis(),
                level = level,
                tag = LogRedactor.redactForLog(tag).take(40),
                message = LogRedactor.redactForLog(message.trim()).take(500),
                stackTrace = LogRedactor.redactForLog(stackTrace).take(2_400)
            )
            buffer.addLast(item)
            while (buffer.size > MAX_ENTRIES) buffer.removeFirst()
            _entries.value = buffer.toList()
            if (level == AppLogLevel.CRASH) {
                appendToDiskLocked(item)
            }
            item
        }
        if (entry.level == AppLogLevel.CRASH) {
            tryLogcat { Log.e(entry.tag, entry.message) }
        } else {
            runCatching {
                diskWriter.execute {
                    synchronized(lock) { appendToDiskLocked(entry) }
                }
            }
        }
    }

    private fun appendToDiskLocked(entry: AppLogEntry) {
        val file = logFile ?: return
        runCatching {
            val encoded = listOf(
                entry.timestampMs.toString(),
                entry.level.name,
                entry.tag.replace(FIELD_SEP, " ").replace(RECORD_SEP, " "),
                entry.message.replace(FIELD_SEP, " ").replace(RECORD_SEP, " "),
                entry.stackTrace.replace(FIELD_SEP, " ").replace(RECORD_SEP, " ")
            ).joinToString(FIELD_SEP) + RECORD_SEP
            file.appendText(encoded, Charsets.UTF_8)
            if (file.length() > MAX_LOG_FILE_BYTES) {
                rewriteDiskFromBufferLocked(file)
            }
        }
    }

    private fun rewriteDiskFromBufferLocked(file: File) {
        // Keep only the newest records that fit in HALF the cap: rewriting the full buffer could itself exceed the
        // cap, which made every later append rewrite ~300 KB again while holding the log lock.
        val records = ArrayDeque<String>()
        var total = 0
        for (entry in buffer.reversed()) {
            val rec = StringBuilder()
                .append(entry.timestampMs).append(FIELD_SEP)
                .append(entry.level.name).append(FIELD_SEP)
                .append(entry.tag.replace(FIELD_SEP, " ").replace(RECORD_SEP, " ")).append(FIELD_SEP)
                .append(entry.message.replace(FIELD_SEP, " ").replace(RECORD_SEP, " ")).append(FIELD_SEP)
                .append(entry.stackTrace.replace(FIELD_SEP, " ").replace(RECORD_SEP, " "))
                .append(RECORD_SEP)
                .toString()
            if (total + rec.length > MAX_LOG_FILE_BYTES / 2) break
            records.addFirst(rec)
            total += rec.length
        }
        file.writeText(records.joinToString(""), Charsets.UTF_8)
    }

    private fun loadPersistedEntriesLocked(file: File) {
        if (!file.exists() || file.length() <= 0L) return
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return
        val parsed = raw.split(RECORD_SEP).mapNotNull { rec ->
            if (rec.isBlank()) return@mapNotNull null
            val parts = rec.split(FIELD_SEP)
            if (parts.size < 4) return@mapNotNull null
            val ts = parts[0].toLongOrNull() ?: return@mapNotNull null
            val lvl = runCatching { AppLogLevel.valueOf(parts[1]) }.getOrDefault(AppLogLevel.WARN)
            val tag = parts[2]
            val msg = parts[3]
            val trace = parts.getOrElse(4) { "" }
            AppLogEntry(
                id = nextId++,
                timestampMs = ts,
                level = lvl,
                tag = tag,
                message = msg,
                stackTrace = trace
            )
        }.takeLast(MAX_ENTRIES)
        buffer.clear()
        parsed.forEach { buffer.addLast(it) }
        _entries.value = buffer.toList()
    }

    private fun stackTraceToString(error: Throwable, maxLines: Int = 35): String {
        val sw = StringWriter()
        error.printStackTrace(PrintWriter(sw))
        return sw.toString().lines().take(maxLines).joinToString("\n")
    }

    private inline fun tryLogcat(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // Unit tests running on JVM without Android Log stub
        }
    }
}
