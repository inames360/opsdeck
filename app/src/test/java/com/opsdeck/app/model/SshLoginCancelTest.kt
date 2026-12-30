package com.opsdeck.app.model

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A server that takes the connection and then says nothing, like one behind a firewall that drops SSH. */
class SshLoginCancelTest {

    private lateinit var silent: ServerSocket
    private lateinit var node: FleetNode
    private val accepted = CopyOnWriteArrayList<Socket>()

    @Before
    fun start() {
        silent = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!silent.isClosed) accepted += runCatching { silent.accept() }.getOrNull() ?: break
        }
        SshConnectionManager.resetForTests()
        SshEngine.appContext = null
        SshEngine.configureCredentials("", "test-password", "")
        node = FleetNode(hostname = "silent", publicIp = "127.0.0.1", tailscaleIp = "", sshUser = "test-user", sshPort = silent.localPort)
    }

    @After
    fun stop() {
        silent.close()
        accepted.forEach { it.close() }
        SshEngine.configureCredentials("", "", "")
        SshConnectionManager.resetForTests()
    }

    private suspend fun awaitConnections(count: Int) = withTimeout(5_000) { while (accepted.size < count) delay(10) }

    private fun elapsedMs(startedNanos: Long) = (System.nanoTime() - startedNanos) / 1_000_000

    /** True once the app has closed its end. */
    private fun isClosedByApp(socket: Socket): Boolean {
        socket.soTimeout = 2_000
        val input = socket.getInputStream()
        return runCatching { while (input.read() >= 0) Unit }.exceptionOrNull() !is java.net.SocketTimeoutException
    }

    @Test
    fun `cancelling a login that hangs returns at once and frees the server`() = runBlocking {
        repeat(3) { round ->
            val login = launch(Dispatchers.IO) { SshEngine.getSession(node) }
            awaitConnections(round + 1)
            val started = System.nanoTime()
            login.cancelAndJoin()
            assertTrue("took ${elapsedMs(started)}ms", elapsedMs(started) < 1_000)
            assertTrue("the socket is closed", isClosedByApp(accepted[round]))
        }
        withTimeout(1_000) { while (SshEngine.connectionStatus(node)?.state != SshConnectionState.IDLE) delay(10) }
        assertFalse("a cancelled login is no failure", SshConnectionManager.isHostInBackoff(node))
    }

    @Test
    fun `a login goes on while somebody still waits for it`() = runBlocking {
        val first = launch(Dispatchers.IO) { SshEngine.getSession(node) }
        awaitConnections(1)
        val second = async(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { runCatching { SshEngine.getSession(node) } }
        delay(200)
        first.cancelAndJoin()
        delay(300)
        assertEquals("the second caller needs no login of its own", 1, accepted.size)
        assertFalse(second.isCompleted)
        second.cancelAndJoin()
        assertTrue(isClosedByApp(accepted.single()))
    }

    @Test
    fun `an address that never answers does not hold up a cancel either`() = runBlocking {
        SshVpnDialer.connectDirect = { socket, _, timeoutMs ->
            // A connect that is lost on the way: only closing the socket ends it
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
            while (!socket.isClosed && System.nanoTime() < deadline) Thread.sleep(10)
            throw java.net.SocketException("Socket closed")
        }
        try {
            repeat(6) {
                val login = launch(Dispatchers.IO) { SshEngine.getSession(node) }
                delay(100)
                val started = System.nanoTime()
                login.cancelAndJoin()
                assertTrue(elapsedMs(started) < 1_000)
            }
            withTimeout(1_000) { while (SshEngine.connectionStatus(node)?.state != SshConnectionState.IDLE) delay(10) }
            assertFalse("the server saw no login, so none is used up", SshConnectionManager.isHostInBackoff(node))
        } finally {
            SshVpnDialer.resetForTests()
        }
    }
}
