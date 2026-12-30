package com.opsdeck.app

import com.opsdeck.app.model.SshLoginException
import com.opsdeck.app.model.SshResult
import com.opsdeck.app.model.asSshFailure
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SshResultTest {

    @Test
    fun `what a command prints does not decide whether it worked`() {
        val log = SshResult.Output("ERROR: one line of a log")
        assertTrue(log.isSuccess)
        assertEquals("ERROR: one line of a log", log.asText())
        assertEquals("", log.problem)
        assertEquals("a warning", SshResult.Output("", "a warning").asText())
    }

    @Test
    fun `a command that fails shows its exit code and its complaint`() {
        val refused = SshResult.Output("half", "permission denied", 7)
        assertFalse(refused.isSuccess)
        assertEquals("ERROR: Remote command exited 7: permission denied", refused.asText())
        assertEquals("permission denied", refused.complaint)
        assertEquals("ERROR: Remote command exited 7: half", SshResult.Output("half", "", 7).asText())
        assertFalse("the server never told how it went", SshResult.Output("done", "", -1).isSuccess)
    }

    @Test
    fun `every failure is shown with the same prefix and has no output`() {
        val failures = listOf(
            SshResult.LoginRefused("why"),
            SshResult.LoginPaused("why", retryInMs = 5L, afterRefusal = true),
            SshResult.HostKeyChanged("why"),
            SshResult.NoRoute("why"),
            SshResult.TimedOut("why"),
            SshResult.Failed("why")
        )
        failures.forEach {
            assertFalse(it.isSuccess)
            assertEquals("ERROR: why", it.asText())
            assertEquals("why", it.problem)
            assertEquals("why", it.complaint)
            assertEquals("", it.stdout + it.stderr)
            assertEquals(-1, it.exitCode)
        }
    }

    @Test
    fun `an exception keeps its kind of failure`() {
        val refused = SshResult.LoginRefused("why")
        assertSame(refused, SshLoginException(refused).asSshFailure("other"))
        assertEquals(SshResult.Failed("broken pipe"), IOException("broken pipe").asSshFailure("other"))
        assertEquals(SshResult.Failed("other"), IOException().asSshFailure("other"))
    }
}
