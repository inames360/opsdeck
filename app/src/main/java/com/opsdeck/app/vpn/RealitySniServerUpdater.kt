package com.opsdeck.app.vpn

import android.content.Context
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.model.SshResult
import com.opsdeck.app.model.knownPublicIp
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Coordinates atomic REALITY SNI updates across BOTH the remote VPS Xray-core server
 * (`realitySettings.dest` + `serverNames` + Xray restart over SSH) and the local app `VpnProfile`.
 */
object RealitySniServerUpdater {

    private val VALID_SNI_REGEX = Regex("^[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)+$")

    fun isValidSniDomain(domain: String): Boolean =
        VALID_SNI_REGEX.matches(domain.trim())

    /** Returns a copy of [rawUri] with its `sni` updated to [newSni], preserving all other fields. */
    fun replaceSniInUri(rawUri: String, newSni: String): String? {
        val cleanSni = newSni.trim().lowercase()
        if (!isValidSniDomain(cleanSni)) return null
        val parsed = XrayConfigBuilder.parseProxyUri(rawUri) ?: return null
        return XrayConfigBuilder.buildProxyUri(parsed.copy(sni = cleanSni))
    }

    /**
     * Pushes [newSni] to [node]'s remote Xray `config.json` via SSH, restarts Xray, and updates
     * any matching app `VpnProfile` in [SecurityPreferences] atomically. Closing the screen does not stop it halfway:
     * the server and the app would then use different names and the VPN could not connect.
     */
    suspend fun updateServerAndAppSni(
        context: Context,
        node: FleetNode,
        newSni: String,
        profileId: String? = null,
        sshRunner: com.opsdeck.app.model.SshCommandRunner = com.opsdeck.app.model.AppContainer.get(context).sshCommandRunner
    ): Result<String> = withContext(NonCancellable) { updateBoth(context, node, newSni, profileId, sshRunner) }

    private suspend fun updateBoth(
        context: Context,
        node: FleetNode,
        newSni: String,
        profileId: String?,
        sshRunner: com.opsdeck.app.model.SshCommandRunner
    ): Result<String> {
        val cleanSni = newSni.trim().lowercase()
        if (!isValidSniDomain(cleanSni)) {
            return Result.failure(IllegalArgumentException("Invalid SNI domain: $newSni"))
        }
        val cmd = SshCommandCatalog.updateXrayRealitySni(cleanSni)
            ?: return Result.failure(IllegalArgumentException("Rejected unsafe SNI domain: $newSni"))

        val res = sshRunner.run(
            node = node,
            command = cmd,
            timeoutMs = 20_000L,
            context = context,
            idempotent = false
        )
        // Restarting Xray also cuts an SSH connection that runs through this server's VPN, so the answer can be lost on the way
        val isRefused = res.exitCode > 0
        val isDone = res.isSuccess && res.stdout.contains("OK:") ||
            (!isRefused && serverHasSni(context, node, cleanSni, sshRunner))
        if (!isDone) {
            val reason = if (res is SshResult.Failure) res.asText() else res.stderr.ifBlank { res.stdout.ifBlank { "SSH update failed" } }
            SafeLog.w("RealitySniSync", "Failed updating SNI on ${node.hostname}: $reason")
            return Result.failure(IllegalStateException("Server SNI update failed on ${node.hostname}: ${reason.take(120)}"))
        }

        // Sync matching app profile(s) atomically
        val prefs = AppContainer.get(context).securityPreferences
        val updatedProfileIds = mutableSetOf<String>()
        prefs.updateVpnSettings { settings ->
            settings.copy(
                profiles = settings.profiles.map { p ->
                    val matches = (profileId != null && p.id == profileId) ||
                        (p.vlessUri.contains("security=reality", ignoreCase = true) && runsOn(node, p))
                    if (matches) {
                        updatedProfileIds.add(p.id)
                        val nextUri = replaceSniInUri(p.vlessUri, cleanSni) ?: p.vlessUri
                        p.copy(
                            vlessUri = nextUri,
                            lastRealDelayMs = VpnServerSwitchEngine.DELAY_UNTESTED,
                            lastDelayCheckedAtMs = 0L
                        )
                    } else {
                        p
                    }
                }
            )
        }
        val activeSnapshot = OpsDeckVpnService.state.value
        val activeProfileId = activeSnapshot.activeProfileId
        if ((activeSnapshot.state == VpnConnectionState.CONNECTED || activeSnapshot.state == VpnConnectionState.CONNECTING) &&
            activeProfileId != null &&
            activeProfileId in updatedProfileIds
        ) {
            runCatching {
                OpsDeckVpnService.startVpn(context, activeProfileId, honorSwitchRule = false)
            }
        }
        if (updatedProfileIds.isEmpty()) {
            return Result.success("Updated ${node.hostname} to $cleanSni. No saved VPN server belongs to it, so change the SNI of yours by hand")
        }
        SafeLog.i("RealitySniSync", "Updated REALITY SNI on ${node.hostname} + app profile to $cleanSni")
        return Result.success("Updated ${node.hostname} server + app SNI to $cleanSni")
    }

    /** An imported server has no node name, but its address is that of the node. */
    private fun runsOn(node: FleetNode, profile: VpnProfile): Boolean {
        if (profile.nodeHostname.isNotBlank()) return profile.nodeHostname.equals(node.hostname, ignoreCase = true)
        val address = XrayConfigBuilder.parseProxyUri(profile.vlessUri)?.address?.trim().orEmpty()
        return address.isNotEmpty() && listOf(node.publicIp, node.knownPublicIp, node.tailscaleIp).any { address.equals(it.trim(), ignoreCase = true) }
    }

    /** Asks the server over a new connection which name it uses now. */
    private suspend fun serverHasSni(context: Context, node: FleetNode, sni: String, sshRunner: com.opsdeck.app.model.SshCommandRunner): Boolean {
        val command = SshCommandCatalog.extractXrayVlessUri(node.hostname, node.publicIp, "")
        repeat(2) {
            delay(RESTART_WAIT_MS)
            val res = sshRunner.run(node = node, command = command, timeoutMs = 10_000L, context = context, idempotent = true)
            LINK_SNI_REGEX.find(res.stdout)?.let { return it.groupValues[1].equals(sni, ignoreCase = true) }
        }
        return false
    }

    private const val RESTART_WAIT_MS = 3_000L
    private val LINK_SNI_REGEX = Regex("vless://\\S*[?&]sni=([^&#\\s]+)")
}
