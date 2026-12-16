package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 1.0.0-pre.98: PTY stability fixes (leases, recovery budget, known-hosts reload, off-main output). */
class Pre98PtyLifecycleTest {

    private val window = 300_000L * 1_000_000L

    @Test
    fun `budget allows starts under the limit`() {
        val starts = ArrayDeque(listOf(1L, 2L))
        assertNull(SshSessionPolicyHelper.budgetWaitMs(starts, 3L, window, 5))
    }

    @Test
    fun `budget returns wait until the oldest start leaves the window`() {
        val starts = ArrayDeque(List(5) { 0L })
        val wait = SshSessionPolicyHelper.budgetWaitMs(starts, 60_000L * 1_000_000L, window, 5)
        assertEquals(240_000L, wait)
    }

    @Test
    fun `budget drops expired starts`() {
        val starts = ArrayDeque(List(5) { 0L })
        assertNull(SshSessionPolicyHelper.budgetWaitMs(starts, window, window, 5))
        assertTrue(starts.isEmpty())
    }

    @Test
    fun `known hosts change alone keeps the same identity`() {
        val a = SshCredentials("key", "pw", "pp", emptyList())
        assertTrue(SshCredentials.sameIdentity(a, a.copy(knownHostsLines = listOf("[192.0.2.10]:22 ssh-ed25519 AAAA"))))
        assertFalse(SshCredentials.sameIdentity(a, a.copy(password = "other")))
        assertFalse(SshCredentials.sameIdentity(a, a.copy(privateKey = "other")))
    }

    private fun src(path: String): String {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        return File(root, path).readText()
    }

    @Test
    fun `pty leases are separate from channel counts`() {
        val s = src("app/src/main/java/com/opsdeck/app/model/SshConnectionManager.kt")
        assertTrue(s.contains("ptyLeases"))
        assertFalse(s.contains("activePtyShells"))
        assertTrue(s.contains("PTY_RECOVERY_BUDGET"))
    }

    @Test
    fun `terminal output is not hopped to the main thread`() {
        val s = src("app/src/main/java/com/opsdeck/app/model/SshInteractiveShellController.kt")
        assertFalse(s.contains("withContext(Dispatchers.Main) { onOutput("))
    }

    @Test
    fun `configuration change does not background the app`() {
        val s = src("app/src/main/java/com/opsdeck/app/ui/MainLockLifecycleEffect.kt")
        assertTrue(s.contains("isChangingConfigurations"))
    }
}
