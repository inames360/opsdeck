package com.opsdeck.app.vpn

import android.content.Context
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.PooledCommandRunner
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.model.SshCommandRunner
import com.opsdeck.app.model.SshEngine
import com.opsdeck.app.model.SshResult

/** The node answered, but no VPN server runs on it. */
class NoVpnServerOnNodeException(message: String) : IllegalStateException(message)

/**
 * Shared SSH extractor that reads live VLESS-REALITY / VLESS-XHTTP configs from both Docker-hosted Xray
 * (`/opt/vpn-stack`, `docker exec xray-proxy`) and systemd host Xray (`/etc/xray`, `/usr/local/etc/xray`).
 */
object VlessSshFetcher {

    suspend fun fetchLiveVlessUri(
        node: FleetNode,
        context: Context?,
        sshRunner: SshCommandRunner? = null
    ): Result<String> {
        val cmd = SshCommandCatalog.extractXrayVlessUri(node.hostname, node.publicIp, com.opsdeck.app.config.AppCatalog.current.dnsDomain)
        val runner = sshRunner ?: context?.let { AppContainer.get(it).sshCommandRunner } ?: PooledCommandRunner(SshEngine.pool)
        val res = runner.run(node = node, command = cmd, timeoutMs = 8_000L, context = context, idempotent = true)
        val output = if (res is SshResult.Failure) res.asText() else if (res.isSuccess) res.stdout else res.stderr.ifBlank { res.stdout }
        val vlessLine = output.lines().firstOrNull { it.trim().startsWith("vless://") }?.trim()
        return when {
            vlessLine != null -> refusalReason(vlessLine)
                ?.let { Result.failure(IllegalStateException("The link found on ${node.hostname} cannot connect: $it")) }
                ?: Result.success(vlessLine)
            !res.isSuccess -> Result.failure(IllegalStateException(output.ifBlank { "SSH fetch failed on ${node.hostname}" }))
            else -> Result.failure(NoVpnServerOnNodeException("No active Xray config found on ${node.hostname}"))
        }
    }

    /** A node that does not tell its public key or address still prints a link. Saved, it would replace one that works. */
    private fun refusalReason(uri: String): String? {
        val parsed = XrayConfigBuilder.parseProxyUri(uri) ?: return "it is incomplete"
        return XrayConfigBuilder.validateProfileConfig(parsed)
    }

    /**
     * Which of the servers saved for one node ([linked]) the link of that node belongs to. A node gives one link only, but
     * can have several servers, such as a direct one and one behind a CDN. The others must keep theirs.
     */
    fun profileForLink(linked: List<VpnProfile>, uri: String): VpnProfile? {
        if (linked.size <= 1) return linked.firstOrNull()
        val found = XrayConfigBuilder.parseProxyUri(uri) ?: return null
        val sameKind = linked.filter { profile -> XrayConfigBuilder.parseProxyUri(profile.vlessUri)?.let { kindOf(it) == kindOf(found) } == true }
        return sameKind.firstOrNull { profile ->
            XrayConfigBuilder.parseProxyUri(profile.vlessUri)?.let { it.port == found.port && it.address.equals(found.address, ignoreCase = true) } == true
        } ?: sameKind.firstOrNull() ?: linked.firstOrNull { it.vlessUri.isBlank() }
    }

    private fun kindOf(link: ParsedVlessConfig): List<String> = listOf(
        link.protocol.lowercase(),
        link.network.lowercase().let { if (it.isEmpty() || it == "raw") "tcp" else if (it == "splithttp") "xhttp" else it },
        link.security.lowercase().ifEmpty { "none" }
    )
}
