package com.opsdeck.app.model

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a lost terminal comes back, on a clock and a network of the test. */
@OptIn(ExperimentalCoroutinesApi::class)
class ShellReconnectTest {

    private val online = MutableStateFlow(true)
    private val foreground = MutableStateFlow(true)
    private val stop = ShellStop()
    private val steps = mutableListOf<String>()
    /** The time of each try to open a shell, in seconds. */
    private val tries = mutableListOf<Long>()

    private fun TestScope.reconnect(shell: suspend (attempt: Int) -> ShellEnd) = ShellReconnect(
        isOnline = online,
        isInForeground = foreground,
        isStopped = stop.isSet,
        maxAttempts = 5,
        pauseMs = SshInteractiveShellController.Companion::reconnectBackoffMs,
        tell = { step ->
            steps += when (step) {
                is ShellStep.WaitsForNetwork -> "wait"
                is ShellStep.TriesAgain -> "try ${step.attempt}" + if (step.isWaitingForBudget) " in ${step.pauseMs / 1000}s" else ""
                is ShellStep.GivesUp -> "give up after ${step.attempts}"
            }
        },
        runShell = { attempt ->
            tries += currentTime / 1000
            shell(attempt)
        }
    )

    private val lost = ShellEnd("heartbeat_timeout", wasConnected = true)
    private val noAnswer = ShellEnd("connect timed out", wasConnected = false)
    private val left = ShellEnd("remote_exit_0", wasConnected = true, isFinal = true)

    @Test
    fun `sixty seconds without network cost no try and the shell comes back`() = runTest {
        var opened = 0
        val job = launch {
            reconnect {
                opened++
                if (opened == 1) {
                    online.value = false
                    lost
                } else {
                    delay(1_000)
                    left
                }
            }.run()
        }
        runCurrent()
        assertEquals(listOf("wait"), steps)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("nothing is tried while there is no network", listOf(0L), tries)
        online.value = true
        job.join()
        assertEquals(listOf("wait", "try 1"), steps)
        assertEquals("at once when the network is back", listOf(0L, 60L), tries)
    }

    @Test
    fun `disconnect while it waits for the network ends it at once`() = runTest {
        val job = launch {
            reconnect {
                online.value = false
                lost
            }.run()
        }
        advanceTimeBy(5_000)
        runCurrent()
        stop.set(true)
        runCurrent()
        assertTrue(job.isCompleted)
        online.value = true
        advanceTimeBy(60_000)
        assertEquals(1, tries.size)
    }

    @Test
    fun `disconnect during a pause ends it at once`() = runTest {
        val job = launch { reconnect { if (it == 0) lost else noAnswer }.run() }
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals("the first try after a second, now the pause before the second", listOf("try 1", "try 2"), steps)
        stop.set(true)
        runCurrent()
        assertTrue(job.isCompleted)
        assertEquals(2, tries.size)
    }

    @Test
    fun `cancelling ends the wait too`() = runTest {
        val job = launch {
            reconnect {
                online.value = false
                lost
            }.run()
        }
        runCurrent()
        job.cancel()
        runCurrent()
        assertTrue(job.isCompleted)
    }

    @Test
    fun `a dead server gets a few tries with growing pauses`() = runTest {
        val end = reconnect { if (it == 0) lost else noAnswer }.run()
        assertEquals("connect timed out", end.reason)
        assertEquals(listOf("try 1", "try 2", "try 3", "try 4", "try 5", "give up after 5"), steps)
        assertEquals("after 1, 2, 3, 5 and 10 seconds", listOf(0L, 1L, 3L, 6L, 11L, 21L), tries)
    }

    @Test
    fun `the tries start over after a time without network`() = runTest {
        val job = launch { reconnect { if (it == 0) lost else noAnswer }.run() }
        advanceTimeBy(4_000)
        online.value = false
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals("wait", steps.last())
        val before = tries.size
        online.value = true
        job.join()
        assertEquals(5, tries.size - before)
        assertEquals("give up after 5", steps.last())
    }

    @Test
    fun `in the background a returned network waits for the user`() = runTest {
        val job = launch {
            reconnect {
                if (it == 0) {
                    online.value = false
                    foreground.value = false
                    lost
                } else {
                    left
                }
            }.run()
        }
        runCurrent()
        online.value = true
        advanceTimeBy(600_000)
        assertFalse(job.isCompleted)
        assertEquals(1, tries.size)
        foreground.value = true
        job.join()
        assertEquals(2, tries.size)
    }

    @Test
    fun `the login budget sets the pause`() = runTest {
        val end = reconnect { attempt ->
            when (attempt) {
                0 -> lost
                1 -> ShellEnd("paused", wasConnected = false, retryInMs = 200_000L)
                else -> left
            }
        }.run()
        assertTrue(end.isFinal)
        assertEquals(listOf("try 1", "try 2 in 200s"), steps)
        assertEquals(listOf(0L, 1L, 201L), tries)
    }

    @Test
    fun `a refused login, a first failure and a normal end are final`() = runTest {
        val refused = ShellEnd("Auth fail", wasConnected = false, isFinal = true)
        reconnect { if (it == 0) lost else refused }.run()
        assertEquals(listOf("try 1"), steps)
        steps.clear()
        reconnect { noAnswer }.run()
        reconnect { left }.run()
        reconnect { lost }.run(isAutomatic = false)
        assertEquals(emptyList<String>(), steps)
    }

    @Test
    fun `a shell that came back has all its tries again`() = runTest {
        val ends = ArrayDeque(listOf(lost, noAnswer, noAnswer, lost, noAnswer, left))
        reconnect { ends.removeFirst() }.run()
        assertEquals(listOf("try 1", "try 2", "try 3", "try 1", "try 2"), steps)
    }
}
