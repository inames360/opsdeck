package com.opsdeck.app.vpn

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Closing the page of a test ends the test at once, also while a server takes the connection and then says nothing. */
class EdgeTesterCancelTest {

    private val silent = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val accepted = LinkedBlockingQueue<Socket>()
    private val accepting = thread(isDaemon = true) {
        runCatching { while (true) accepted.add(silent.accept()) }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        silent.close()
        accepted.forEach { it.close() }
        accepting.interrupt()
    }

    private fun endsAtOnce(test: suspend () -> Unit) = runBlocking {
        val job = scope.launch { test() }
        assertNotNull("the test connects", accepted.poll(10, TimeUnit.SECONDS))
        val start = System.nanoTime()
        withTimeout(8_000L) { job.cancelAndJoin() }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("took $ms ms", ms < 3_000L)
    }

    @Test
    fun `the test of Cloudflare addresses`() = endsAtOnce {
        CloudflareEdgeTester.probeSingleEdge("127.0.0.1", silent.localPort, sniHost = "speed.example.net", timeoutMs = 10_000)
    }

    @Test
    fun `the test of a borrowed site name`() = endsAtOnce {
        RealitySniTester.probeSingle("127.0.0.1", silent.localPort, timeoutMs = 10_000)
    }
}
