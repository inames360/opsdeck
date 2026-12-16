package com.opsdeck.app.model

import com.opsdeck.app.vpn.XrayCoreBridge
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Pre9HardeningTest {

    @After
    fun tearDown() {
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.stop()
    }

    @Test
    fun `updateXrayRealitySni uses privileged restore without unprivileged redirects and secures temp file`() {
        val script = SshCommandCatalog.updateXrayRealitySni("www.example.com")
        assertNotNull(script)
        val s = script!!

        // Privileged in-place write & restore inside sudo sh -c (preserving Docker bind-mount inode)
        assertTrue(s.contains("""sudo -n sh -c 'cat "$1" > "$2"' _ "$1" "$2""""))
        // Must NOT perform unprivileged login-shell input redirects on root-only files
        assertFalse(s.contains("""< "${'$'}TARGET.bak""""))
        assertFalse(s.contains("""< "${'$'}TMP_OUT""""))
        // Temp file must be 0600 and cleaned up on every exit path
        assertTrue(s.contains("""chmod 600 "${'$'}TMP_OUT""""))
        assertTrue(s.contains("""trap 'rm -f "${'$'}TMP_OUT"' EXIT"""))
        // Must surface rollback failure explicitly instead of claiming backup was restored
        assertTrue(s.contains("rollback failed, manual fix needed:"))
        assertTrue(s.contains("Failed creating backup"))
    }

    @Test
    fun `XrayCoreBridge suppresses measureDelay WARN within 10s post-switch quiet window`() {
        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success {} }
        assertTrue(XrayCoreBridge.start("{}", 0).isSuccess)
        val gen = XrayCoreBridge.currentGeneration()
        val now = System.currentTimeMillis()

        // Within 10s of session switch -> suppressed (DEBUG only)
        assertTrue(
            XrayCoreBridge.shouldSuppressMeasureDelayWarning(
                genBefore = gen,
                expectedGeneration = gen,
                nowMs = now + 2_000L
            )
        )
        // After 10s quiet window -> genuine mid-session WARN is allowed
        assertFalse(
            XrayCoreBridge.shouldSuppressMeasureDelayWarning(
                genBefore = gen,
                expectedGeneration = gen,
                nowMs = now + XrayCoreBridge.POST_SWITCH_QUIET_WINDOW_MS + 1_000L
            )
        )
    }

    @Test
    fun `SERVER_SIDE_KEEPALIVE_COMMAND removes drop-in file if sshd config validation fails`() {
        val cmd = SshConnectionManager.SERVER_SIDE_KEEPALIVE_COMMAND
        assertTrue(cmd.contains("sudo sshd -t || { sudo rm -f /etc/ssh/sshd_config.d/99-opsdeck-keepalive.conf; exit 1; }"))
    }
}
