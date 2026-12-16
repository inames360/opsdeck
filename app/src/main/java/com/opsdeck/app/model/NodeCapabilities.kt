package com.opsdeck.app.model

/**
 * Capability matrix derived from a [FleetNode]'s declared roles, provider,
 * and live-probed containers/services/resources.
 *
 * Used by both **Tool > Maintain** (`QuickMaintenanceScreen`) and **Node Details**
 * (`NodeDetailSheet`) so every server only exposes actions it actually supports.
 */
data class NodeCapabilities(
    val supportsSsh: Boolean,
    val hasXrayProxy: Boolean,
    val hasRealityXray: Boolean,
    val hasDocker: Boolean,
    val hasOllama: Boolean,
    val hasLiteLlm: Boolean,
    val hasCertbot: Boolean,
    val hasTailscale: Boolean,
    val hasTailscaleRelayOrDerp: Boolean,
    val hasUfwFirewall: Boolean,
    val hasSystemd: Boolean,
    val hasReIp: Boolean
) {
    val hasAiServices: Boolean get() = hasOllama || hasLiteLlm

    companion object {
        fun forNode(node: FleetNode): NodeCapabilities {
            val rolesLower = node.roles.map { it.trim().lowercase() }
            val containerTokens = node.containers.flatMap { listOf(it.name.lowercase(), it.image.lowercase()) }
            val serviceTokens = node.services.map { it.name.lowercase() }

            fun hasToken(vararg needles: String): Boolean =
                needles.any { needle ->
                    rolesLower.any { it.contains(needle) } ||
                        containerTokens.any { it.contains(needle) } ||
                        serviceTokens.any { it.contains(needle) }
                }

            val hasXrayProxy = hasToken("vless", "xray", "v2ray")

            val hasRealityXray = rolesLower.any { it.contains("reality") } ||
                (hasXrayProxy && !rolesLower.any { it.contains("xhttp-cf") })

            val hasOllama = hasToken("ollama")
            val hasLiteLlm = hasToken("litellm")
            val hasCertbot = hasToken("certbot", "acme")
            val hasTailscale = node.tailscaleIp.isNotBlank() || hasToken("tailscale")
            val hasTailscaleRelayOrDerp = hasToken("relay", "derp", "exit-node")

            val hasDocker = node.resources.dockerContainers > 0 ||
                node.containers.isNotEmpty() ||
                hasToken("docker", "ollama", "litellm")

            val hasUfwFirewall = node.resources.ufwStatus.equals("Active", ignoreCase = true) ||
                node.resources.ufwRules.isNotEmpty() ||
                hasToken("ufw", "firewall")

            val hasReIp = node.publicIp.isNotBlank() || node.tailscaleIp.isNotBlank()
            val supportsSsh = node.sshUser.isNotBlank() &&
                node.sshPort in 1..65535 &&
                (node.tailscaleIp.isNotBlank() || node.publicIp.isNotBlank())

            return NodeCapabilities(
                supportsSsh = supportsSsh,
                hasXrayProxy = hasXrayProxy,
                hasRealityXray = hasRealityXray,
                hasDocker = hasDocker,
                hasOllama = hasOllama,
                hasLiteLlm = hasLiteLlm,
                hasCertbot = hasCertbot,
                hasTailscale = hasTailscale,
                hasTailscaleRelayOrDerp = hasTailscaleRelayOrDerp,
                hasUfwFirewall = hasUfwFirewall,
                hasSystemd = supportsSsh,
                hasReIp = hasReIp
            )
        }
    }
}
