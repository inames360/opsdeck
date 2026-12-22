package com.opsdeck.app.vpn

import android.content.Context
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.model.SshCommandRunner
import com.opsdeck.app.model.SshEngineCommandRunner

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
        val runner = sshRunner ?: context?.let { AppContainer.get(it).sshCommandRunner } ?: SshEngineCommandRunner
        val res = runner.run(node = node, command = cmd, timeoutMs = 8_000L, context = context, idempotent = true)
        val output = if (res.isSuccess) res.stdout else (res.error ?: res.stderr.ifBlank { res.stdout })
        val vlessLine = output.lines().firstOrNull { it.trim().startsWith("vless://") }?.trim()
        return when {
            vlessLine != null -> Result.success(vlessLine)
            output.startsWith("ERROR:") -> Result.failure(IllegalStateException(output))
            !res.isSuccess -> Result.failure(IllegalStateException(output.ifBlank { "SSH fetch failed on ${node.hostname}" }))
            else -> Result.failure(
                IllegalStateException("No active Xray config found on ${node.hostname}")
            )
        }
    }
}
