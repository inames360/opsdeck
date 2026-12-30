package com.opsdeck.app.model

import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import org.junit.Assert.assertEquals
import org.junit.Test

/** Only bytes from the server show that a connection is alive. */
class ServerPulseTest {

    @Test
    fun `an answer is told once`() {
        val pulse = ServerPulse(answerTimeoutMs = 10_000L)
        assertEquals(ServerPulse.State.QUIET, pulse.look(0L, 500L))
        pulse.asked(1_000L, 500L)
        assertEquals(ServerPulse.State.WAITING, pulse.look(1_100L, 500L))
        assertEquals(ServerPulse.State.ANSWERED, pulse.look(1_200L, 540L))
        assertEquals(ServerPulse.State.QUIET, pulse.look(1_300L, 540L))
    }

    @Test
    fun `no answer in time means lost, even when the question is asked again`() {
        val pulse = ServerPulse(answerTimeoutMs = 10_000L)
        pulse.asked(0L, 500L)
        for (now in 1_000L..9_000L step 1_000L) {
            assertEquals(ServerPulse.State.WAITING, pulse.look(now, 500L))
            pulse.asked(now, 500L)
        }
        assertEquals(ServerPulse.State.LOST, pulse.look(10_000L, 500L))
    }

    @Test
    fun `time in which the app was frozen is not held against the server`() {
        val pulse = ServerPulse(answerTimeoutMs = 10_000L)
        pulse.asked(0L, 500L)
        assertEquals("the answer is not read yet", ServerPulse.State.WAITING, pulse.look(600_000L, 500L))
        assertEquals(ServerPulse.State.ANSWERED, pulse.look(600_100L, 520L))
    }

    @Test
    fun `the socket of a session counts what it reads`() {
        ServerSocket(0).use { server ->
            val sockets = SshSessionPolicyHelper.TcpSocketFactory(3_000)
            val socket: Socket = sockets.createSocket("127.0.0.1", server.localPort)
            server.accept().use { remote ->
                remote.getOutputStream().apply {
                    write("SSH-2.0-test\r\n".toByteArray())
                    flush()
                }
                val input: InputStream = sockets.getInputStream(socket)
                assertEquals(0L, sockets.receivedBytes)
                input.read()
                assertEquals(1L, sockets.receivedBytes)
                val read = input.read(ByteArray(64), 0, 64)
                assertEquals(1L + read, sockets.receivedBytes)
                sockets.getOutputStream(socket).write(1)
                assertEquals("what the phone sends is no answer", 1L + read, sockets.receivedBytes)
            }
            socket.close()
        }
    }
}
