package com.opsdeck.app.domain

import com.opsdeck.app.model.HostSshAuthMode
import com.opsdeck.app.model.HostSshOverride
import com.opsdeck.app.model.SshCredentialResolver
import com.opsdeck.app.model.SshCredentials
import com.opsdeck.app.ui.ActiveModal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1To4ArchitectureTest {

    @Test
    fun sshCredentialResolverEnforcesAdHocOverHostOverrideOverGlobal() {
        val resolver = SshCredentialResolver()
        val global = SshCredentials(privateKey = "GLOBAL_KEY", password = "global_pw", passphrase = "")
        val override = HostSshOverride(authMode = HostSshAuthMode.PASSWORD_ONLY, password = "host_pw")

        // Without ad-hoc password -> host override wins
        val resolvedOverride = resolver.resolve("alpha", global, override)
        assertEquals("host_pw", resolvedOverride.password)
        assertEquals("", resolvedOverride.privateKey)

        // With ad-hoc password -> ephemeral ad-hoc password wins
        resolver.setAdHocPassword("alpha", "ephemeral_pw")
        val resolvedAdHoc = resolver.resolve("alpha", global, override)
        assertEquals("ephemeral_pw", resolvedAdHoc.password)
        assertEquals("GLOBAL_KEY", resolvedAdHoc.privateKey)

        // Clear restores normal precedence
        resolver.clearAdHocPassword("alpha")
        assertEquals("host_pw", resolver.resolve("alpha", global, override).password)
    }

    @Test
    fun hostStartupCommandPolicyHasNoBuiltInDefaultsAndPersistsCustomOverrides() {
        val empty = emptyMap<String, String>()
        assertNull(HostStartupCommandPolicy.resolveForHost("node-a", empty))
        assertNull(HostStartupCommandPolicy.resolveForHost("node-b", empty))

        var overrides = HostStartupCommandPolicy.updateForHost(empty, "node-a", "htop")
        overrides = HostStartupCommandPolicy.updateForHost(overrides, "node-b", HostStartupCommandPolicy.DEFAULT_TMUX_ATTACH_COMMAND)
        val roundTripped = HostStartupCommandPolicy.decode(HostStartupCommandPolicy.encode(overrides))
        assertEquals("htop", HostStartupCommandPolicy.resolveForHost("node-a", roundTripped))
        assertEquals(HostStartupCommandPolicy.DEFAULT_TMUX_ATTACH_COMMAND, HostStartupCommandPolicy.resolveForHost("node-b", roundTripped))

        // Clearing a command removes the override entirely (no sentinel needed without built-in defaults)
        val cleared = HostStartupCommandPolicy.updateForHost(roundTripped, "node-b", "")
        assertFalse(cleared.containsKey("node-b"))
        assertNull(HostStartupCommandPolicy.resolveForHost("node-b", cleared))
    }

    @Test
    fun dockerComposeCommandBuilderParsesStacksAndQuotesSafely() {
        val raw = """
            media-stack|running(3)|/srv/media/docker-compose.yml
            ai'gw|exited(1)|/opt/ai'gw/compose.yml
            ERROR: ignored line
        """.trimIndent()
        val stacks = DockerComposeCommandBuilder.parseStacks(raw)
        assertEquals(2, stacks.size)
        assertEquals("media-stack", stacks[0].name)
        assertEquals("running(3)", stacks[0].status)

        val pullCmd = DockerComposeCommandBuilder.buildPullAndUpCommand(stacks[0])
        assertTrue(pullCmd.contains("docker compose -f '/srv/media/docker-compose.yml' -p 'media-stack' pull"))
        assertTrue(pullCmd.contains("up -d"))

        val logsCmd = DockerComposeCommandBuilder.buildLogsCommand(stacks[1], tailLines = 150)
        assertTrue(logsCmd.contains("'ai'\\''gw'"))
        assertTrue(logsCmd.contains("--tail 150"))

        val multiFileStack = ComposeStackInfo(
            name = "edge-stack",
            status = "running(2)",
            configFiles = "/srv/edge/compose.yml, /srv/edge/compose.prod's.yml"
        )
        val multiPull = DockerComposeCommandBuilder.buildPullAndUpCommand(multiFileStack)
        assertTrue(multiPull.contains("-f '/srv/edge/compose.yml' -f '/srv/edge/compose.prod'\\''s.yml' -p 'edge-stack' pull"))
    }

    @Test
    fun activeModalSealedHierarchyCarriesTypedTargets() {
        val detail: ActiveModal = ActiveModal.NodeDetail("lima")
        val sftp: ActiveModal = ActiveModal.SftpExplorer("alpha")
        assertEquals("lima", (detail as ActiveModal.NodeDetail).hostname)
        assertEquals("alpha", (sftp as ActiveModal.SftpExplorer).hostname)
    }
}
