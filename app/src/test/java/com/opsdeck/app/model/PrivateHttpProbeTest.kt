package com.opsdeck.app.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** The direct check of LiteLLM and Ollama speaks HTTP itself, so it has to read every kind of answer they give. */
class PrivateHttpProbeTest {
    private val loopback = InetAddress.getByName("127.0.0.1")

    private fun read(answer: String) = PrivateHttpProbe.readAnswer(answer.toByteArray().inputStream())

    @Test
    fun `an answer with a length is read to its end`() {
        val answer = read("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 11\r\n\r\n{\"data\":[]}and more")
        assertEquals(200, answer.code)
        assertEquals("{\"data\":[]}", answer.body)
    }

    @Test
    fun `an answer in chunks is put together`() {
        val answer = read("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\n{\"mod\r\n8;x=y\r\nels\":[]}\r\n0\r\n\r\n")
        assertEquals("{\"models\":[]}", answer.body)
    }

    @Test
    fun `an answer without a length ends with the connection`() {
        assertEquals("pong", read("HTTP/1.0 200 OK\n\npong").body)
        assertEquals(401, read("HTTP/1.1 401 Unauthorized\r\n\r\n").code)
    }

    @Test
    fun `something else than HTTP is no answer`() {
        assertThrows(IOException::class.java) { read("SSH-2.0-OpenSSH_9.6\r\n") }
        assertThrows(IOException::class.java) { read("") }
    }

    @Test
    fun `the request names the server and the page`() = ServerSocket(0, 1, loopback).use { server ->
        val request = AtomicReference("")
        val answering = thread(isDaemon = true) {
            server.accept().use { socket ->
                val lines = socket.getInputStream().bufferedReader()
                request.set(generateSequence { lines.readLine()?.takeIf { it.isNotEmpty() } }.joinToString("\n"))
                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}".toByteArray())
            }
        }
        val answer = runBlocking(Dispatchers.IO) { PrivateHttpProbe.get("127.0.0.1", server.localPort, "/v1/models", 5_000) }
        answering.join(5_000)
        assertEquals("{}", answer.body)
        assertTrue(request.get(), request.get().startsWith("GET /v1/models HTTP/1.1\nHost: 127.0.0.1:${server.localPort}\n"))
    }

    @Test
    fun `a server that never answers does not outlast the limit of the caller`() = ServerSocket(0, 1, loopback).use { server ->
        val startNs = System.nanoTime()
        val answer = runBlocking {
            withTimeoutOrNull(300L) { withContext(Dispatchers.IO) { PrivateHttpProbe.get("127.0.0.1", server.localPort, "/", 20_000) } }
        }
        assertNull(answer)
        assertTrue((System.nanoTime() - startNs) / 1_000_000 < 10_000)
    }
}
