package com.opsdeck.app.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeCapabilitiesTest {

    private fun node(hostname: String, roles: List<String>, publicIp: String = "198.51.100.10") = FleetNode(
        hostname = hostname,
        tailscaleIp = "100.64.1.1",
        publicIp = publicIp,
        roles = roles,
        sshPort = 22,
        sshUser = "admin"
    )

    @Test
    fun `non-proxy nodes hide Xray proxy capabilities`() {
        listOf(node("web-1", listOf("nginx")), node("db-1", listOf("postgres"))).forEach { n ->
            val caps = NodeCapabilities.forNode(n)
            assertFalse("${n.hostname} should not advertise Xray proxy", caps.hasXrayProxy)
            assertFalse("${n.hostname} should not advertise REALITY Xray", caps.hasRealityXray)
        }
    }

    @Test
    fun `proxy nodes distinguish REALITY vs XHTTP-CF accurately`() {
        val reality = NodeCapabilities.forNode(node("node-a", listOf("vless-reality-docker-xray")))
        assertTrue(reality.hasXrayProxy)
        assertTrue(reality.hasRealityXray)
        val xhttp = NodeCapabilities.forNode(node("node-b", listOf("vless-xhttp-cf-node")))
        assertTrue(xhttp.hasXrayProxy)
        assertFalse("XHTTP-CF should not advertise REALITY SNI", xhttp.hasRealityXray)
    }

    @Test
    fun `role-specific services map exclusively to the nodes that declare them`() {
        val ai = NodeCapabilities.forNode(node("node-c", listOf("ollama-ai-host")))
        assertTrue(ai.hasOllama)
        assertFalse(ai.hasLiteLlm)
        assertTrue(ai.hasAiServices)
        assertTrue("an Ollama host runs containers", ai.hasDocker)
        assertFalse(ai.hasCertbot)

        val gateway = NodeCapabilities.forNode(node("node-d", listOf("litellm-gateway")))
        assertTrue(gateway.hasLiteLlm)
        assertFalse(gateway.hasOllama)

        val relay = NodeCapabilities.forNode(node("node-e", listOf("tailscale-derp-relay", "certbot")))
        assertTrue(relay.hasCertbot)
        assertTrue(relay.hasTailscaleRelayOrDerp)
        assertFalse(relay.hasXrayProxy)
    }

    @Test
    fun `hostnames never imply capabilities`() {
        // A host whose NAME looks like a storage, AI or relay box gets nothing special without matching roles
        listOf("storage-1", "ollama-box", "relay-1", "litellm").forEach { name ->
            val caps = NodeCapabilities.forNode(node(name, emptyList()))
            assertFalse(caps.hasOllama || caps.hasLiteLlm || caps.hasTailscaleRelayOrDerp || caps.hasXrayProxy)
            assertTrue("every SSH-reachable node supports generic systemd actions", caps.hasSystemd)
        }
    }

    @Test
    fun `firewall actions follow probed ufw state or a declared role`() {
        assertFalse(NodeCapabilities.forNode(node("web-1", listOf("nginx"))).hasUfwFirewall)
        val probed = node("web-1", listOf("nginx")).copy(resources = NodeResources(ufwStatus = "Active"))
        assertTrue(NodeCapabilities.forNode(probed).hasUfwFirewall)
        assertTrue(NodeCapabilities.forNode(node("web-2", listOf("ufw"))).hasUfwFirewall)
    }

    @Test
    fun `live probed containers dynamically unlock capabilities on any node`() {
        val withXray = node("web-1", listOf("nginx")).copy(
            containers = listOf(
                DockerContainer("abc123", "xray-reality", "ghcr.io/xtls/xray-core:latest", "Up 2 days", "443/tcp", "0.2%", "24MiB")
            )
        )
        val caps = NodeCapabilities.forNode(withXray)
        assertTrue("Live xray container should unlock hasXrayProxy", caps.hasXrayProxy)
        assertTrue(caps.hasDocker)
    }

    @Test
    fun `nodes without an SSH route expose no SSH actions`() {
        val unreachable = node("web-1", listOf("nginx"), publicIp = "").copy(tailscaleIp = "")
        val caps = NodeCapabilities.forNode(unreachable)
        assertFalse(caps.supportsSsh)
        assertFalse(caps.hasSystemd)
        assertFalse(caps.hasReIp)
    }
}
