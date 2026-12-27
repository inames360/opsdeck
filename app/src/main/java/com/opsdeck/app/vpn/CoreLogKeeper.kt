package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import kotlin.concurrent.thread

/**
 * Keeps [BlockedSiteLog] going while servers are tested and after that.
 *
 * Xray has one log output per process and every core that starts takes it over for good. A server test starts a core and
 * ends it, and from then on the running tunnel would log into nothing. An empty core with the same log target, which
 * stays until the tunnel ends, takes the output back.
 */
internal object CoreLogKeeper {
    private val lock = Any()
    private var runningTests = 0
    private var startedTests = 0
    private var isTaken = false
    private var path: String? = null
    private var stopKeeper: (() -> Unit)? = null

    /** Starts an empty core that logs to the path and returns how to stop it. Tests replace it. */
    @Volatile
    internal var starter: (String) -> () -> Unit = ::startEmptyCore

    /** The core of a test has started by then. A test can take many seconds, and they often follow each other. */
    @Volatile
    internal var takeBackAfterMs = 300L

    /** The core of the tunnel is about to start and takes the output itself. */
    fun onTunnelStarting() = synchronized(lock) { isTaken = runningTests > 0 }

    fun onTunnelStarted(logPath: String?) = synchronized(lock) {
        path = logPath
        if (runningTests == 0) takeBackIfNeeded()
    }

    /** Returns how to stop the empty core, which can take a moment. */
    fun onTunnelStopped(): (() -> Unit)? = synchronized(lock) {
        path = null
        stopKeeper.also { stopKeeper = null }
    }

    fun <T> duringTest(test: () -> T): T {
        synchronized(lock) {
            runningTests++
            startedTests++
            isTaken = true
            if (path != null) takeBackDuringTest(startedTests)
        }
        try {
            return test()
        } finally {
            synchronized(lock) {
                runningTests--
                if (runningTests == 0) takeBackIfNeeded()
            }
        }
    }

    /** Not needed when another test has started since: that one takes the output again and has its own turn here. */
    private fun takeBackDuringTest(test: Int) {
        thread(isDaemon = true, name = "core-log-keeper") {
            Thread.sleep(takeBackAfterMs)
            synchronized(lock) {
                if (test == startedTests && runningTests > 0) {
                    takeBackIfNeeded()
                    // On a slow phone the test may have started later than that, so it is done once more at the end
                    isTaken = true
                }
            }
        }
    }

    private fun takeBackIfNeeded() {
        val target = path ?: return
        if (!isTaken) return
        val previous = stopKeeper
        runCatching { starter(target) }
            .onSuccess {
                isTaken = false
                stopKeeper = it
                previous?.invoke()
            }
            .onFailure {
                SafeLog.w("CoreLogKeeper", "Blocks are not counted until the VPN restarts: ${it.message}")
                BlockedSiteLog.onOutputLost()
            }
    }

    internal fun resetForTests() = synchronized(lock) {
        starter = ::startEmptyCore
        takeBackAfterMs = 300L
        isTaken = false
    }

    private fun startEmptyCore(logPath: String): () -> Unit {
        val controller: CoreController = Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun startup(): Long = 0L
            override fun shutdown(): Long = 0L
            override fun onEmitStatus(l: Long, s: String?): Long = 0L
        })
        controller.startLoop(XrayConfigBuilder.buildLogOnlyConfigJson(logPath), 0)
        return { runCatching { controller.stopLoop() }.onFailure { SafeLog.w("CoreLogKeeper", "stop: ${it.message}") } }
    }
}
