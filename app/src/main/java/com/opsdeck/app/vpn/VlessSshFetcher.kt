package com.opsdeck.app.vpn

import android.content.Context
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.model.SshEngine

/**
 * Shared SSH extractor that reads live VLESS-REALITY / VLESS-XHTTP configs from both Docker-hosted Xray
 * (`/opt/vpn-stack`, `docker exec xray-proxy`) and systemd host Xray (`/etc/xray`, `/usr/local/etc/xray`).
 */
object VlessSshFetcher {

    suspend fun fetchLiveVlessUri(node: FleetNode, context: Context?): Result<String> {
        val cmd = SshCommandCatalog.extractXrayVlessUri(node.hostname, node.publicIp, com.opsdeck.app.config.AppCatalog.current.dnsDomain)
        val result = SshEngine.executeCommand(node, cmd, 8_000L, context)
        val vlessLine = result.lines().firstOrNull { it.trim().startsWith("vless://") }?.trim()
        return when {
            vlessLine != null -> Result.success(vlessLine)
            result.startsWith("ERROR:") -> Result.failure(IllegalStateException(result))
            else -> Result.failure(
                IllegalStateException("No active Xray config found on ${node.hostname}")
            )
        }
    }
}
