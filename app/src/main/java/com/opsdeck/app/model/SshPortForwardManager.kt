package com.opsdeck.app.model

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 * The local port forwards (`ssh -L 127.0.0.1:<localPort>:<remoteHost>:<remotePort>`) of an [SshPool]. Each holds its
 * lease on the shared session until it is stopped, so idle eviction never closes an open forward.
 */
class SshPortForwardManager internal constructor(private val ssh: SshPool) {
    private class Tunnel(val info: ActivePortForward, val lease: SshLease) {
        val isAlive: Boolean get() = lease.session.isConnected

        fun end() {
            runCatching { lease.session.delPortForwardingL(LOCALHOST, info.localPort) }
            lease.release()
        }
    }

    private val lock = Any()
    private val tunnels = LinkedHashMap<String, Tunnel>()
    private val _activeForwards = MutableStateFlow<List<ActivePortForward>>(emptyList())
    val activeForwards: StateFlow<List<ActivePortForward>> = _activeForwards.asStateFlow()

    /** Call under [lock]. */
    private fun publish() {
        _activeForwards.value = tunnels.values.map { it.info }
    }

    internal fun findLocalPortConflict(localPort: Int, excludeId: String): ActivePortForward? {
        if (localPort <= 0) return null
        return synchronized(lock) {
            tunnels.entries.firstOrNull { (id, tunnel) -> id != excludeId && tunnel.info.localPort == localPort && tunnel.isAlive }?.value?.info
        }
    }

    suspend fun startForward(node: FleetNode, preset: PortForwardPreset, preferredLocalPort: Int = 0): Result<ActivePortForward> =
        withContext(Dispatchers.IO) {
            val validationError = validateForwardRequest(preset.remoteHost, preset.remotePort, preferredLocalPort)
            if (validationError != null) return@withContext Result.failure(IllegalArgumentException(validationError))
            val id = "${node.hostname}:${preset.remoteHost.trim()}:${preset.remotePort}"
            val stale = synchronized(lock) {
                val existing = tunnels[id]
                if (existing != null && existing.isAlive) return@withContext Result.success(existing.info)
                tunnels.remove(id)?.also { publish() }
            }
            stale?.end()
            findLocalPortConflict(preferredLocalPort, id)?.let { conflict ->
                return@withContext Result.failure(
                    IllegalStateException("Local port $preferredLocalPort is already in use by ${conflict.label}")
                )
            }
            try {
                Result.success(open(id, node, preset, preferredLocalPort))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.w(TAG, "Failed to open tunnel for ${node.hostname}:${preset.remotePort}: ${e.message}", e)
                Result.failure(e)
            }
        }

    private suspend fun open(id: String, node: FleetNode, preset: PortForwardPreset, preferredLocalPort: Int): ActivePortForward {
        val lease = ssh.hold(node)
        val opened = try {
            val port = lease.session.setPortForwardingL(LOCALHOST, preferredLocalPort, preset.remoteHost.trim(), preset.remotePort)
            Tunnel(
                ActivePortForward(
                    id = id,
                    hostname = node.hostname,
                    label = preset.label,
                    localPort = port,
                    remoteHost = preset.remoteHost,
                    remotePort = preset.remotePort,
                    scheme = preset.scheme
                ),
                lease
            )
        } catch (e: Throwable) {
            lease.release()
            throw e
        }
        // Two taps can open the same tunnel twice. The first one stays, unless it is dead
        val (kept, dropped) = synchronized(lock) {
            val raced = tunnels[id]
            if (raced != null && raced.isAlive) {
                raced to opened
            } else {
                tunnels[id] = opened
                publish()
                opened to raced
            }
        }
        dropped?.end()
        if (kept === opened) SafeLog.i(TAG, "Opened tunnel ${opened.info.localUrl} -> ${node.hostname}:${preset.remotePort}")
        return kept.info
    }

    fun stopForward(id: String) {
        val tunnel = synchronized(lock) { tunnels.remove(id)?.also { publish() } } ?: return
        ssh.scope.runOffMain {
            tunnel.end()
            SafeLog.i(TAG, "Closed tunnel ${tunnel.info.localUrl} (${tunnel.info.hostname})")
        }
    }

    /** Drops tunnels whose SSH session died (network change, server restart) so the UI never shows a dead URL as active. */
    fun pruneDisconnected() = stopWhere { !it.isAlive }

    fun stopForHost(hostname: String) {
        val clean = hostname.trim()
        if (clean.isNotEmpty()) stopWhere { it.info.hostname.equals(clean, ignoreCase = true) }
    }

    fun stopAll() = stopWhere { true }

    private fun stopWhere(isWanted: (Tunnel) -> Boolean) {
        val ids = synchronized(lock) { tunnels.filterValues(isWanted).keys.toList() }
        ids.forEach { stopForward(it) }
    }

    companion object {
        private const val TAG = "SshPortForward"
        private const val LOCALHOST = "127.0.0.1"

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
    }
}
