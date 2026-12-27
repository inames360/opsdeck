package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray

/**
 * Keeps [BlockedSiteLog] going after a server test.
 *
 * Xray has one log output per process and every core that starts takes it over for good. A server test starts a core and
 * ends it, and from then on the running tunnel would log into nothing. An empty core with the same log target, which
 * stays until the tunnel ends, takes the output back.
 */
internal object CoreLogKeeper {
    private val lock = Any()
    private var runningTests = 0
    private var isTaken = false
    private var path: String? = null
    private var stopKeeper: (() -> Unit)? = null

    /** Starts an empty core that logs to the path and returns how to stop it. Tests replace it. */
    @Volatile
    internal var starter: (String) -> () -> Unit = ::startEmptyCore

    /** The core of the tunnel is about to start and takes the output itself. */
    fun onTunnelStarting() = synchronized(lock) { isTaken = runningTests > 0 }

    fun onTunnelStarted(logPath: String?) = synchronized(lock) {
        path = logPath
        takeBackIfNeeded()
    }

    /** Returns how to stop the empty core, which can take a moment. */
    fun onTunnelStopped(): (() -> Unit)? = synchronized(lock) {
        path = null
        stopKeeper.also { stopKeeper = null }
    }

    fun <T> duringTest(test: () -> T): T {
        synchronized(lock) {
            runningTests++
            isTaken = true
        }
        try {
            return test()
        } finally {
            synchronized(lock) {
                runningTests--
                takeBackIfNeeded()
            }
        }
    }

    private fun takeBackIfNeeded() {
        val target = path ?: return
        if (!isTaken || runningTests > 0) return
        val previous = stopKeeper
        runCatching { starter(target) }
            .onSuccess {
                isTaken = false
                stopKeeper = it
                previous?.invoke()
            }
            .onFailure { SafeLog.w("CoreLogKeeper", "Blocks are not counted until the VPN restarts: ${it.message}") }
    }

    internal fun resetForTests() = synchronized(lock) {
        starter = ::startEmptyCore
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
