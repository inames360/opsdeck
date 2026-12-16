package com.opsdeck.app.model

import android.content.Context
import androidx.compose.runtime.Immutable
import com.jcraft.jsch.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class PortForwardPreset(
    val label: String,
    val remoteHost: String = "127.0.0.1",
    val remotePort: Int,
    val scheme: String = "http"
)

@Immutable
data class ActivePortForward(
    val id: String,
    val hostname: String,
    val label: String,
    val localPort: Int,
    val remoteHost: String,
    val remotePort: Int,
    val scheme: String = "http"
) {
    val localUrl: String get() = "$scheme://127.0.0.1:$localPort"
}

/**
 * Manages local SSH port forwards (`ssh -L 127.0.0.1:<localPort>:<remoteHost>:<remotePort>`)
 * over [SshConnectionManager]'s pooled JSch sessions. Holds an active channel refcount while
 * a tunnel is active so idle eviction never closes an open local forward.
 */
object SshPortForwardManager {
    private const val TAG = "SshPortForward"
    private val lock = Any()
    private val activeHandles = LinkedHashMap<String, Pair<ActivePortForward, Pair<FleetNode, Session>>>()
    private val _activeForwards = MutableStateFlow<List<ActivePortForward>>(emptyList())
    val activeForwards: StateFlow<List<ActivePortForward>> = _activeForwards.asStateFlow()

    /** Role-aware 1-tap tunnel presets for a given [node]. */
    fun presetsForNode(node: FleetNode): List<PortForwardPreset> {
        val rolesLower = node.roles.map { it.lowercase() }
        val hostLower = node.hostname.lowercase()
        val rules = com.opsdeck.app.config.AppCatalog.current.portForward.rules
        fun PortForwardRuleToPreset(r: com.opsdeck.app.config.PortForwardRule) =
            PortForwardPreset(r.label, r.remoteHost.ifBlank { "127.0.0.1" }, r.remotePort, r.scheme.ifBlank { "http" })
        val presets = rules.filter { !it.fallbackOnly }.filter { r ->
            r.hostnames.any { it.equals(hostLower, ignoreCase = true) } ||
                r.roleKeywords.any { kw -> kw.isNotBlank() && rolesLower.any { role -> kw.lowercase() in role } }
        }.map(::PortForwardRuleToPreset).toMutableList()
        if (presets.isEmpty()) presets += rules.filter { it.fallbackOnly }.map(::PortForwardRuleToPreset)
        return presets
    }

    internal fun validateForwardRequest(
        remoteHost: String,
        remotePort: Int,
        preferredLocalPort: Int
    ): String? = when {
        remoteHost.isBlank() -> "Remote host cannot be blank"
        remotePort !in 1..65535 -> "Remote port $remotePort must be in 1..65535"
        preferredLocalPort != 0 && preferredLocalPort !in 1..65535 ->
            "Local port $preferredLocalPort must be 0 (auto) or in 1..65535"
        else -> null
    }

    internal fun findLocalPortConflict(localPort: Int, excludeId: String): ActivePortForward? {
        if (localPort <= 0) return null
        return synchronized(lock) {
            activeHandles.entries.firstOrNull { (k, v) ->
                k != excludeId && v.first.localPort == localPort && v.second.second.isConnected
            }?.value?.first
        }
    }

    suspend fun startForward(
        context: Context,
        node: FleetNode,
        preset: PortForwardPreset,
        preferredLocalPort: Int = 0
    ): Result<ActivePortForward> = withContext(Dispatchers.IO) {
        val validationError = validateForwardRequest(preset.remoteHost, preset.remotePort, preferredLocalPort)
        if (validationError != null) {
            return@withContext Result.failure(IllegalArgumentException(validationError))
        }
        val cleanRemoteHost = preset.remoteHost.trim()
        val id = "${node.hostname}:$cleanRemoteHost:${preset.remotePort}"
        var staleSnapshot: List<ActivePortForward>? = null
        val staleEntry: Pair<ActivePortForward, Pair<FleetNode, Session>>? = synchronized(lock) {
            val existing = activeHandles[id]
            if (existing != null && existing.second.second.isConnected) {
                return@withContext Result.success(existing.first)
            }
            if (existing != null) {
                val removed = activeHandles.remove(id)
                staleSnapshot = activeHandles.values.map { it.first }
                removed
            } else {
                null
            }
        }
        if (staleEntry != null) {
            staleSnapshot?.let { _activeForwards.value = it }
            runCatching { staleEntry.second.second.delPortForwardingL("127.0.0.1", staleEntry.first.localPort) }
            SshConnectionManager.releaseChannel(staleEntry.second.first)
        }
        findLocalPortConflict(preferredLocalPort, id)?.let { conflict ->
            return@withContext Result.failure(
                IllegalStateException("Local port $preferredLocalPort is already in use by ${conflict.label}")
            )
        }
        var boundSession: Session? = null
        var boundPort = 0
        try {
            val session = SshEngine.getSession(node, context)
            boundPort = session.setPortForwardingL(
                "127.0.0.1",
                preferredLocalPort,
                cleanRemoteHost,
                preset.remotePort
            )
            boundSession = session
            SshConnectionManager.acquireChannel(node)
            val info = ActivePortForward(
                id = id,
                hostname = node.hostname,
                label = preset.label,
                localPort = boundPort,
                remoteHost = preset.remoteHost,
                remotePort = preset.remotePort,
                scheme = preset.scheme
            )
            var duplicateWinner: ActivePortForward? = null
            var evictedDeadRace: Pair<ActivePortForward, Pair<FleetNode, Session>>? = null
            val snapshot: List<ActivePortForward>
            synchronized(lock) {
                val raced = activeHandles[id]
                if (raced != null && raced.second.second.isConnected) {
                    duplicateWinner = raced.first
                } else {
                    if (raced != null) evictedDeadRace = raced
                    activeHandles[id] = info to (node to session)
                }
                snapshot = activeHandles.values.map { it.first }
            }
            evictedDeadRace?.let { (deadInfo, deadNodeSession) ->
                runCatching { deadNodeSession.second.delPortForwardingL("127.0.0.1", deadInfo.localPort) }
                SshConnectionManager.releaseChannel(deadNodeSession.first)
            }
            if (duplicateWinner != null) {
                runCatching { session.delPortForwardingL("127.0.0.1", boundPort) }
                SshConnectionManager.releaseChannel(node)
                return@withContext Result.success(duplicateWinner)
            }
            _activeForwards.value = snapshot
            SafeLog.i(TAG, "Opened tunnel ${info.localUrl} -> ${node.hostname}:${preset.remotePort}")
            Result.success(info)
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (boundSession != null && boundPort > 0) {
                runCatching { boundSession.delPortForwardingL("127.0.0.1", boundPort) }
            }
            throw e
        } catch (e: Exception) {
            if (boundSession != null && boundPort > 0) {
                runCatching { boundSession.delPortForwardingL("127.0.0.1", boundPort) }
            }
            SafeLog.w(TAG, "Failed to open tunnel for ${node.hostname}:${preset.remotePort}: ${e.message}", e)
            Result.failure(e)
        }
    }

    fun stopForward(id: String) {
        val entry: Pair<ActivePortForward, Pair<FleetNode, Session>>?
        val snapshot: List<ActivePortForward>
        synchronized(lock) {
            entry = activeHandles.remove(id)
            snapshot = activeHandles.values.map { it.first }
        }
        _activeForwards.value = snapshot
        if (entry != null) {
            val (info, nodeSession) = entry
            val (node, session) = nodeSession
            val teardown = {
                runCatching { session.delPortForwardingL("127.0.0.1", info.localPort) }
                SshConnectionManager.releaseChannel(node)
                SafeLog.i(TAG, "Closed tunnel ${info.localUrl} (${node.hostname})")
            }
            val isMainThread = runCatching {
                val mainLooper = android.os.Looper.getMainLooper()
                mainLooper != null && android.os.Looper.myLooper() == mainLooper
            }.getOrDefault(false)
            if (isMainThread) {
                SshEngine.ioCleanupScope.launch { teardown() }
            } else {
                teardown()
            }
        }
    }

    /** Drops tunnels whose SSH session died (network change, server restart) so the UI never shows a dead URL as active. */
    fun pruneDisconnected() {
        val dead = synchronized(lock) { activeHandles.filterValues { !it.second.second.isConnected }.keys.toList() }
        dead.forEach { stopForward(it) }
    }

    fun stopForHost(hostname: String) {
        val clean = hostname.trim()
        if (clean.isEmpty()) return
        val matching = synchronized(lock) {
            activeHandles.filterValues { it.first.hostname.equals(clean, ignoreCase = true) }.keys.toList()
        }
        matching.forEach { stopForward(it) }
    }

    fun stopAll() {
        val allIds = synchronized(lock) { activeHandles.keys.toList() }
        allIds.forEach { stopForward(it) }
    }
}
