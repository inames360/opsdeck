package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import libv2ray.ProcessFinder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Direct Kotlin bridge to the bundled `app/libs/libv2ray.aar` (`2dust/AndroidLibXrayLite`).
 *
 * Uses concrete `CoreCallbackHandler` implementation instead of `java.lang.reflect.Proxy` so
 * gomobile's `go.Seq` JNI marshalling works reliably across all Android ABIs.
 *
 * Concurrency: uses an [AtomicReference] + monotonic [startGeneration] token instead of a single
 * `@Synchronized` monitor across [start] and [stop], so [stop] can never deadlock against a hung
 * JNI `startLoop()` call, and a late-returning start after timeout is immediately torn down.
 * [CoreHost] lets the native starts and stops themselves run one after the other.
 */
object XrayCoreBridge {

    private const val TAG = "XrayCoreBridge"
    private const val PROBE_HARD_TIMEOUT_SEC = 16L
    internal const val POST_SWITCH_QUIET_WINDOW_MS = 10_000L

    // Detached scope for blocking JNI startLoop() so withTimeoutOrNull() returns immediately on timeout
    // without waiting for a stuck native call to unwind.
    private val startScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    internal var host = CoreHost()

    // Bounded queued pool (6 core threads, 64 queue slots, 60s timeout on idle cores):
    // queues 9–30+ concurrent delay probes cleanly without throwing RejectedExecutionException.
    private val probeExecutor = ThreadPoolExecutor(
        6,
        6,
        60L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(64)
    ) { r ->
        Thread(r, "xray-probe-jni").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
    const val DEFAULT_DELAY_TEST_URL = "https://cp.cloudflare.com/generate_204"

    private val activeControllerRef = AtomicReference<CoreController?>(null)
    private val activeStopHandleRef = AtomicReference<(() -> Unit)?>(null)
    private val startGeneration = AtomicLong(0L)
    private val lastGenerationChangeMs = AtomicLong(0L)
    private val lastGenerationChangeMonoMs = AtomicLong(0L)
    private val hasProxyRxSample = AtomicBoolean(false)
    private val lastProxyRxMonoMs = AtomicLong(0L)

    internal fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L
    private val stopping = AtomicBoolean(false)

    fun clearRecentProxyActivity() {
        hasProxyRxSample.set(false)
        OutboundActivity.clear()
    }

    internal fun recordProxyDownlinkActivity(nowMonoMs: Long = monotonicNowMs()) {
        lastProxyRxMonoMs.set(nowMonoMs)
        hasProxyRxSample.set(true)
    }

    fun hasRecentProxyDownlink(withinMs: Long = 8_000L, nowMonoMs: Long = monotonicNowMs()): Boolean =
        hasProxyRxSample.get() && (nowMonoMs - lastProxyRxMonoMs.get()) in 0L..withinMs

    /** Test-only hook replacing live `controller.measureDelay`. */
    @Volatile
    internal var liveDelayProbeOverride: ((String, Long?) -> Long)? = null

    /**
     * Test-only hook replacing `Libv2ray.newCoreController` + `startLoop`.
     * Returns `Result.success(stopCallback)` when started, or `Result.failure(err)`.
     */
    @Volatile
    internal var coreStarterOverride: ((String, Int, (Long, String) -> Unit) -> Result<() -> Unit>)? = null

    /** Test-only hook replacing the native availability check (JVM tests cannot load libv2ray). */
    @Volatile
    internal var coreAvailableOverride: (() -> Boolean)? = null

    fun isCoreAvailable(): Boolean = coreAvailableOverride?.invoke() ?: try {
        Libv2ray.checkVersionX()
        true
    } catch (e: Throwable) {
        com.opsdeck.app.model.SafeLog.d("XrayCoreBridge", "L69: ${e.javaClass.simpleName}")
        false
    }

    /** Whether this build brings the core, without loading it: that takes a moment and memory. For buttons and hints. */
    fun isCoreBundled(): Boolean = coreAvailableOverride?.invoke() ?: try {
        Class.forName("libv2ray.Libv2ray", false, XrayCoreBridge::class.java.classLoader)
        true
    } catch (e: ClassNotFoundException) {
        SafeLog.d(TAG, "no core in this build: ${e.message}")
        false
    }

    fun coreVersion(): String = try {
        Libv2ray.checkVersionX().trim().ifEmpty { "Xray-core (libv2ray)" }
    } catch (t: Throwable) {
        if (t is NoClassDefFoundError || t is ClassNotFoundException || t is UnsatisfiedLinkError) {
            "Xray-core not bundled (missing app/libs/libv2ray.aar)"
        } else {
            "Xray-core error: ${t.localizedMessage ?: t.javaClass.simpleName}"
        }
    }

    fun initCoreEnv(assetDirPath: String) {
        try {
            Libv2ray.initCoreEnv(assetDirPath, "")
        } catch (t: Throwable) {
            SafeLog.w(TAG, "initCoreEnv warning: ${t.message}")
        }
    }

    private fun stopControllerSafely(controller: CoreController?) {
        if (controller == null) return
        try {
            if (controller.isRunning) {
                controller.stopLoop()
            }
        } catch (t: Throwable) {
            SafeLog.w(TAG, "stopLoop warning: ${t.message}")
        }
    }

    private fun startBlockingForGeneration(
        gen: Long,
        configJson: String,
        tunFd: Int,
        appFinder: ProcessFinder?,
        onStatus: (code: Long, message: String) -> Unit
    ): Result<Unit> {
        // Replaced while it waited for its turn: a core that nobody wants need not start at all
        if (startGeneration.get() != gen) return Result.failure(IllegalStateException("Xray-core start superseded"))
        val override = coreStarterOverride
        if (override != null) {
            val res = runCatching { override(configJson, tunFd, onStatus) }.getOrElse { Result.failure(it) }
            val stopFn = res.getOrElse { return Result.failure(it) }
            if (startGeneration.get() != gen || stopping.get()) {
                runCatching { stopFn() }
                return Result.failure(IllegalStateException("Xray-core start superseded or timed out"))
            }
            val prevStop = activeStopHandleRef.getAndSet(stopFn)
            if (prevStop != null) runCatching { prevStop() }
            if (startGeneration.get() != gen || stopping.get()) {
                if (activeStopHandleRef.compareAndSet(stopFn, null)) {
                    runCatching { stopFn() }
                }
                return Result.failure(IllegalStateException("Xray-core start superseded or timed out"))
            }
            return Result.success(Unit)
        }

        return try {
            val handler = object : CoreCallbackHandler {
                override fun startup(): Long = 0L
                override fun shutdown(): Long = 0L
                override fun onEmitStatus(l: Long, s: String?): Long {
                    onStatus(l, s.orEmpty())
                    return 0L
                }
            }
            val controller = Libv2ray.newCoreController(handler)
                ?: return Result.failure(IllegalStateException("Libv2ray.newCoreController returned null"))
            if (appFinder != null) controller.registerProcessFinder(appFinder)
            controller.startLoop(configJson, tunFd)
            if (startGeneration.get() != gen || stopping.get()) {
                stopControllerSafely(controller)
                return Result.failure(IllegalStateException("Xray-core start superseded or timed out"))
            }
            val previous = activeControllerRef.getAndSet(controller)
            if (previous != null && previous !== controller) {
                stopControllerSafely(previous)
            }
            // Re-check after publishing in case stop() raced between the first check and getAndSet.
            if (startGeneration.get() != gen || stopping.get()) {
                if (activeControllerRef.compareAndSet(controller, null)) {
                    stopControllerSafely(controller)
                }
                return Result.failure(IllegalStateException("Xray-core start superseded or timed out"))
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            SafeLog.e(TAG, "Failed to start Xray-core loop", t)
            Result.failure(t)
        }
    }

    /**
     * Synchronous blocking start preserved for existing callers.
     */
    fun start(
        configJson: String,
        tunFd: Int,
        onStatus: (code: Long, message: String) -> Unit = { _, _ -> }
    ): Result<Unit> {
        stop()
        clearRecentProxyActivity()
        val gen = startGeneration.incrementAndGet()
        lastGenerationChangeMs.set(System.currentTimeMillis())
        lastGenerationChangeMonoMs.set(monotonicNowMs())
        stopping.set(false)
        return host.nextTurn("start").run { startBlockingForGeneration(gen, configJson, tunFd, appFinder = null, onStatus) }
    }

    /**
     * Starts Xray-core on a detached [Dispatchers.IO] job and awaits completion up to [timeoutMs].
     *
     * Unlike wrapping a blocking JNI call directly in `withTimeoutOrNull`, this returns promptly when
     * `startLoop()` hangs: it invalidates the generation token, invokes [onTimedOut] (so the caller can
     * close the TUN fd and unblock Go), and calls [stop] without deadlocking. Any late-returning
     * controller sees the stale generation token and tears itself down immediately.
     */
    suspend fun startWithTimeout(
        configJson: String,
        tunFd: Int,
        timeoutMs: Long,
        /** Names the app of a connection; needed when the configuration has rules for apps. */
        appFinder: ProcessFinder? = null,
        onTimedOut: () -> Unit = {},
        onStatus: (code: Long, message: String) -> Unit = { _, _ -> }
    ): Result<Unit> {
        stop()
        clearRecentProxyActivity()
        val gen = startGeneration.incrementAndGet()
        lastGenerationChangeMs.set(System.currentTimeMillis())
        lastGenerationChangeMonoMs.set(monotonicNowMs())
        stopping.set(false)
        val turn = host.nextTurn("start")
        val deferred = startScope.async {
            turn.run { startBlockingForGeneration(gen, configJson, tunFd, appFinder, onStatus) }
        }
        val result = try {
            withTimeoutOrNull(timeoutMs) {
                deferred.await()
            }
        } catch (e: CancellationException) {
            // The interface stays: only a newer request cancels a start, and until that has its own interface apps would
            // use the normal network
            startGeneration.compareAndSet(gen, gen + 1L)
            stopAsync()
            throw e
        }
        if (result != null) return result

        // Timed out: invalidate this start generation so a late-returning startLoop tears itself down.
        startGeneration.compareAndSet(gen, gen + 1L)
        runCatching { onTimedOut() }
        stop()
        return Result.failure(
            IllegalStateException("Xray-core startup timed out after ${(timeoutMs / 1000L).coerceAtLeast(1L)}s")
        )
    }

    /** Returns when the core has ended, or after [CoreHost.MAX_CALL_MS]: a core that hangs must not keep the VPN on. */
    fun stop() {
        beginStop()?.awaitEnd("the rest of the disconnect")
    }

    /** Non-blocking core teardown for main-thread lifecycle callbacks (`Service.onDestroy`) and coroutine cancellation. */
    fun stopAsync() {
        beginStop()
    }

    private fun beginStop(): CoreHost.Turn? {
        val stopNow = detachActiveCore() ?: return null
        val turn = host.nextTurn("stop")
        startScope.launch { turn.run(stopNow) }
        return turn
    }

    /** Forgets the running core at once and returns what ends it, or null when none runs. */
    private fun detachActiveCore(): (() -> Unit)? {
        stopping.set(true)
        clearRecentProxyActivity()
        startGeneration.incrementAndGet()
        lastGenerationChangeMs.set(System.currentTimeMillis())
        lastGenerationChangeMonoMs.set(monotonicNowMs())
        BlockedSiteLog.save()
        val customStop = activeStopHandleRef.getAndSet(null)
        val controller = activeControllerRef.getAndSet(null)
        if (customStop == null && controller == null) return null
        return {
            if (customStop != null) runCatching { customStop() }
            stopControllerSafely(controller)
        }
    }

    fun isRunning(): Boolean = try {
        activeControllerRef.get()?.isRunning == true || activeStopHandleRef.get() != null
    } catch (e: Throwable) {
        com.opsdeck.app.model.SafeLog.d("XrayCoreBridge", "L223: ${e.javaClass.simpleName}")
        false
    }

    fun currentGeneration(): Long = startGeneration.get()

    internal fun shouldSuppressMeasureDelayWarning(
        genBefore: Long,
        expectedGeneration: Long? = null,
        nowMs: Long? = null
    ): Boolean {
        val current = startGeneration.get()
        if (expectedGeneration != null && current != expectedGeneration) return true
        if (stopping.get() || !isRunning() || current != genBefore) return true
        if (nowMs != null) {
            val changedAt = lastGenerationChangeMs.get()
            if (changedAt > 0L && (nowMs - changedAt) in 0L..POST_SWITCH_QUIET_WINDOW_MS) return true
        } else {
            val changedMono = lastGenerationChangeMonoMs.get()
            if (changedMono > 0L && (monotonicNowMs() - changedMono) in 0L..POST_SWITCH_QUIET_WINDOW_MS) return true
        }
        return false
    }

    /**
     * Measures real end-to-end HTTP delay through the currently running VPN tunnel.
     * When [expectedGeneration] is provided, probes belonging to a superseded session bail out early
     * and downgrade teardown/closed-pipe errors to DEBUG instead of polluting `app_error_log`.
     * Returns positive RTT in milliseconds, or -1L on failure/timeout.
     */
    fun measureDelay(
        testUrl: String = DEFAULT_DELAY_TEST_URL,
        expectedGeneration: Long? = null
    ): Long {
        val genBefore = expectedGeneration ?: startGeneration.get()
        if (expectedGeneration != null && startGeneration.get() != expectedGeneration) return -1L
        liveDelayProbeOverride?.let { return it(testUrl, expectedGeneration) }
        val controller = activeControllerRef.get() ?: return -1L
        var future: java.util.concurrent.Future<Long>? = null
        return try {
            future = probeExecutor.submit<Long> {
                val ms = controller.measureDelay(testUrl)
                if (ms > 0L) ms else -1L
            }
            future.get(PROBE_HARD_TIMEOUT_SEC, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            future?.cancel(true)
            if (shouldSuppressMeasureDelayWarning(genBefore, expectedGeneration)) {
                SafeLog.d(TAG, "Live tunnel measureDelay timed out during core teardown/switch ($testUrl)")
            } else {
                com.opsdeck.app.model.SafeLog.w(TAG, "Live tunnel measureDelay timed out after ${PROBE_HARD_TIMEOUT_SEC}s ($testUrl)")
            }
            -1L
        } catch (t: Throwable) {
            val rootCause = (t as? java.util.concurrent.ExecutionException)?.cause ?: t
            val reason = rootCause.message ?: rootCause.javaClass.simpleName
            if (shouldSuppressMeasureDelayWarning(genBefore, expectedGeneration)) {
                SafeLog.d(TAG, "Live tunnel measureDelay ended during teardown/switch ($testUrl): $reason")
            } else {
                com.opsdeck.app.model.SafeLog.w(TAG, "Live tunnel measureDelay failed ($testUrl): $reason")
            }
            -1L
        }
    }

    /** Set once at app start. */
    @Volatile
    internal var serverTests: ServerTestClient? = null

    /** The error of a test that needs the test process while that does not start. Says nothing about the server. */
    internal const val NO_TEST_PROCESS = "no process for server tests"

    /** Only without a VPN on a phone that does not start the test process, and for tests. */
    @Volatile
    internal var ownProcessTest: (String, String) -> Long = Libv2ray::measureOutboundDelay

    /**
     * Never starts a second core beside the running VPN: that would take its DNS and its log output until it restarts.
     * Throws [ServerTestClient.Unavailable] then, and also when the test may be what ended the test process.
     */
    internal fun testServer(configJson: String, testUrl: String): Long {
        try {
            serverTests?.let { return it.measure(configJson, testUrl) }
        } catch (e: ServerTestClient.Unavailable) {
            if (e.afterCrash || isRunning()) throw e
            SafeLog.d(TAG, "server test in this process: ${e.message}")
        }
        try {
            return ownProcessTest(configJson, testUrl)
        } finally {
            // The VPN was started meanwhile
            if (isRunning()) BlockedSiteLog.onOutputLost()
        }
    }

    /**
     * Measures real end-to-end proxy delay for any candidate server config WITHOUT disturbing
     * the active `tun0` VPN tunnel. Spins up a lightweight headless Xray outbound in another process via
     * `Libv2ray.measureOutboundDelay`, completes the proxy handshake (VLESS/VMess/Trojan/SS + TLS/REALITY),
     * and performs a real HTTP GET to [testUrl] (e.g. `https://cp.cloudflare.com/generate_204`).
     *
     * Returns positive RTT in milliseconds, or -1L if unreachable/failed.
     */
    fun measureOutboundRealDelay(
        probeConfigJson: String,
        testUrl: String = DEFAULT_DELAY_TEST_URL
    ): Long = measureOutboundRealDelayDetailed(probeConfigJson, testUrl).first

    /**
     * Same as [measureOutboundRealDelay] but returns `(delayMs, errorMessage)` and records
     * diagnostic warnings into [com.opsdeck.app.model.SafeLog].
     */
    fun measureOutboundRealDelayDetailed(
        probeConfigJson: String,
        testUrl: String = DEFAULT_DELAY_TEST_URL
    ): Pair<Long, String?> {
        var future: java.util.concurrent.Future<Pair<Long, String?>>? = null
        return try {
            future = probeExecutor.submit<Pair<Long, String?>> {
                val ms = testServer(probeConfigJson, testUrl)
                if (ms > 0L) ms to null else -1L to "returned ${ms}ms"
            }
            future.get(PROBE_HARD_TIMEOUT_SEC, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            future?.cancel(true)
            com.opsdeck.app.model.SafeLog.w(TAG, "Real MS probe hard-timed out after ${PROBE_HARD_TIMEOUT_SEC}s")
            -1L to "timed out after ${PROBE_HARD_TIMEOUT_SEC}s"
        } catch (t: Throwable) {
            val rootCause = (t as? java.util.concurrent.ExecutionException)?.cause ?: t
            if (rootCause is ServerTestClient.Unavailable) return -1L to NO_TEST_PROCESS
            val reason = rootCause.message?.trim().orEmpty().ifEmpty { rootCause.javaClass.simpleName }
            val isRoutineUnreachable = reason.contains("closed pipe", ignoreCase = true) ||
                reason.contains("EOF", ignoreCase = true) ||
                reason.contains("connection refused", ignoreCase = true) ||
                reason.contains("reset by peer", ignoreCase = true) ||
                reason.contains("i/o timeout", ignoreCase = true) ||
                reason.contains("context deadline", ignoreCase = true)
            if (isRoutineUnreachable) {
                SafeLog.d(TAG, "measureOutboundRealDelay unreachable ($testUrl): $reason")
            } else {
                SafeLog.w(TAG, "measureOutboundRealDelay failed ($testUrl): $reason")
            }
            -1L to reason
        }
    }

    /** Test-only hook replacing the native reset-on-read outbound counters. */
    @Volatile
    internal var outboundStatsOverride: (() -> OutboundStatsDelta)? = null

    data class OutboundStatsDelta(
        val proxyRxBytes: Long = 0L,
        val proxyTxBytes: Long = 0L,
        val directRxBytes: Long = 0L,
        val directTxBytes: Long = 0L,
        /** Part of [proxyRxBytes] that came through the server of a route, not the main one. */
        val routedRxBytes: Long = 0L,
        /** The bytes of each server by its outbound. */
        val servers: Map<String, OutboundBytes> = emptyMap(),
        /** All bytes, by what they are counted for. */
        val lanes: Map<RouteLane, OutboundBytes> = emptyMap()
    )

    /**
     * Queries and resets Xray-core's native outbound traffic counters (`tag,direction,value;...`).
     * Returns exact per-outbound byte deltas for `proxy` and `direct` without TUN double-counting.
     * [isRecent] is false when the counters cover a longer time, such as a night with the screen off: those bytes do
     * not prove that the tunnel works now.
     */
    fun queryOutboundTrafficStats(isRecent: Boolean = true): OutboundStatsDelta {
        val delta = outboundStatsOverride?.invoke() ?: run {
            val controller = activeControllerRef.get() ?: return OutboundStatsDelta()
            try {
                parseOutboundStatsRaw(controller.queryAllOutboundTrafficStats().orEmpty())
            } catch (e: Throwable) {
                com.opsdeck.app.model.SafeLog.d("XrayCoreBridge", "L348: ${e.javaClass.simpleName}")
                OutboundStatsDelta()
            }
        }
        // Only the main server's own traffic proves that it works
        if (isRecent && delta.proxyRxBytes > delta.routedRxBytes) {
            recordProxyDownlinkActivity()
        }
        if (isRecent) OutboundActivity.onSample(delta.servers) else OutboundActivity.onSamplesPaused()
        return delta
    }

    internal fun parseOutboundStatsRaw(raw: String): OutboundStatsDelta {
        android.util.Log.i("STATX", raw.take(600))
        if (raw.isBlank()) return OutboundStatsDelta()
        var proxyRx = 0L
        var proxyTx = 0L
        var directRx = 0L
        var directTx = 0L
        var routedRx = 0L
        val servers = HashMap<String, OutboundBytes>()
        val lanes = HashMap<RouteLane, OutboundBytes>()
        fun OutboundBytes?.plus(direction: String, bytes: Long): OutboundBytes = (this ?: OutboundBytes()).let {
            when (direction) {
                "downlink" -> it.copy(received = it.received + bytes)
                "uplink" -> it.copy(sent = it.sent + bytes)
                else -> it
            }
        }
        raw.split(';').forEach { entry ->
            val parts = entry.trim().split(',')
            if (parts.size == 3) {
                val coreTag = parts[0].trim().lowercase()
                // The checks of a server do not ask which kind of traffic used it
                val tag = MainServerSwitch.tagInApp(TrafficRouteTags.split(coreTag).second)
                val dir = parts[1].trim().lowercase()
                val value = parts[2].trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                val isRouted = tag.startsWith(TrafficRouteTags.PREFIX)
                if (isRouted && dir == "downlink") routedRx += value
                if (isRouted || tag == TrafficRouteTags.MAIN) servers[tag] = servers[tag].plus(dir, value)
                RouteLane.ofOutbound(coreTag)?.let { lanes[it] = lanes[it].plus(dir, value) }
                when (if (isRouted) "proxy" else tag) {
                    "proxy" -> if (dir == "downlink") proxyRx += value else if (dir == "uplink") proxyTx += value
                    "direct", TrafficRouteTags.LAN_DIRECT -> if (dir == "downlink") directRx += value else if (dir == "uplink") directTx += value
                }
            }
        }
        return OutboundStatsDelta(
            proxyRxBytes = proxyRx,
            proxyTxBytes = proxyTx,
            directRxBytes = directRx,
            directTxBytes = directTx,
            routedRxBytes = routedRx,
            servers = servers,
            lanes = lanes
        )
    }
}
