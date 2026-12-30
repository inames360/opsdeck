package com.opsdeck.app.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch

class SshLoginBudgetTest {

    private val second = 1_000_000_000L

    @Test
    fun `logins that failed or broke are capped at five`() {
        val budget = SshLoginBudget()
        repeat(5) {
            assertNull(budget.refusal(false, it * second))
            budget.loginStarts(false, it * second)
        }
        assertEquals(5, budget.refusal(false, 10 * second)?.limit)
        assertNull("a shell has its own budget", budget.refusal(true, 10 * second))
        assertNull("the first ones are out of the window", budget.refusal(false, 301 * second))
    }

    @Test
    fun `sessions the app closed itself do not use up the strict limit`() {
        val budget = SshLoginBudget()
        repeat(20) {
            assertNull("login ${it + 1}", budget.refusal(false, it * second))
            budget.loginStarts(false, it * second)
            budget.sessionEndedWell()
        }
        assertEquals("there is still an end", 20, budget.refusal(false, 30 * second)?.limit)
    }

    @Test
    fun `a session that ended well does not excuse older failures`() {
        val budget = SshLoginBudget()
        repeat(5) { budget.loginStarts(false, it * second) }
        budget.sessionEndedWell()
        budget.sessionEndedWell()
        assertNull(budget.refusal(false, 6 * second))
        budget.loginStarts(false, 6 * second)
        assertNotNull(budget.refusal(false, 7 * second))
    }

    @Test
    fun `a server that cannot be reached saw no login`() {
        val budget = SshLoginBudget()
        repeat(30) {
            budget.loginStarts(false, it * second)
            budget.serverNotReached()
        }
        assertNull(budget.refusal(false, 31 * second))
        assertTrue(SshSessionPolicyHelper.neverReachedServer(RuntimeException("x", ConnectException("Connection refused"))))
        assertTrue(!SshSessionPolicyHelper.neverReachedServer(RuntimeException("x", SocketTimeoutException("timed out"))))
    }

    @Test
    fun `a time limit ends a read while every IO thread is taken`() = runBlocking(Dispatchers.Default) {
        val release = CountDownLatch(1)
        val blockers = (1..maxOf(64, Runtime.getRuntime().availableProcessors())).map { launch(Dispatchers.IO) { release.await() } }
        try {
            val read = CountDownLatch(1)
            val readers = Dispatchers.IO.limitedParallelism(4)
            val result = withTimeoutOrNull(300) {
                SshStreamExecutor.runWithCancelCleanup(onCancel = { read.countDown() }) {
                    withContext(readers) { read.await() }
                }
            }
            assertNull(result)
        } finally {
            release.countDown()
            blockers.forEach { it.join() }
        }
    }

    @Test
    fun `link targets are read from one answer`() {
        // A regular file, a folder and a name with a space
        val targets = SftpClient.parseLinkTargets("81a4 120 ./cert.pem\n41ed 4096 ./dir\n81a4 7 ./my file\nbroken line\n")
        assertEquals(setOf("cert.pem", "dir", "my file"), targets.keys)
        assertEquals(0x81a4 to 120L, targets["cert.pem"])
        assertEquals(0x41ed to 4096L, targets["dir"])
    }
}
