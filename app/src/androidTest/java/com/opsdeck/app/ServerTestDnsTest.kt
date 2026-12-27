package com.opsdeck.app

import android.app.ActivityManager
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.opsdeck.app.vpn.XrayCoreBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * With the real core: direct traffic finds a name that only the DNS of the running core knows, before and after a
 * server test. A test in the same process would move those lookups to the DNS of the phone.
 */
class ServerTestDnsTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val loopback = InetAddress.getByName("127.0.0.1")

    @After
    fun tearDown() = XrayCoreBridge.stop()

    @Test
    fun directTrafficKeepsTheDnsOfTheVpnAfterAServerTest() = ServerSocket(0, 5, loopback).use { site ->
        thread(isDaemon = true) {
            runCatching {
                while (true) site.accept().use {
                    it.getInputStream().read(ByteArray(2_048))
                    // A delay of 0 ms counts as failed
                    Thread.sleep(50)
                    it.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
        }
        val proxyPort = ServerSocket(0, 1, loopback).use { it.localPort }
        val direct = """{"protocol":"freedom","settings":{"finalRules":[{"action":"allow"}]},"streamSettings":{"sockopt":{"domainStrategy":"UseIPv4"}}}"""
        XrayCoreBridge.initCoreEnv(context.filesDir.absolutePath)
        val started = XrayCoreBridge.start(
            """{"log":{"loglevel":"error"},"dns":{"hosts":{"full:only-the-vpn.example.net":"127.0.0.1"},"servers":["127.0.0.1"],"queryStrategy":"UseIPv4"},
                "inbounds":[{"listen":"127.0.0.1","port":$proxyPort,"protocol":"http"}],"outbounds":[$direct]}""",
            0
        )
        assertTrue("$started", started.isSuccess)
        assertEquals("HTTP/1.1 204 No Content", answer(proxyPort, site.localPort))

        repeat(2) {
            val (delayMs, error) = XrayCoreBridge.measureOutboundRealDelayDetailed(
                """{"log":{"loglevel":"error"},"inbounds":[],"outbounds":[$direct]}""", "http://127.0.0.1:${site.localPort}/"
            )
            assertTrue("server test failed: $error", delayMs > 0L)
        }
        assertEquals("HTTP/1.1 204 No Content", answer(proxyPort, site.localPort))

        assertTrue("the test process runs", hasTestProcess())
        val endsAt = System.currentTimeMillis() + 45_000L
        while (hasTestProcess() && System.currentTimeMillis() < endsAt) Thread.sleep(1_000)
        assertTrue("the test process ends by itself", !hasTestProcess())
        assertEquals("HTTP/1.1 204 No Content", answer(proxyPort, site.localPort))
    }

    private fun answer(proxyPort: Int, sitePort: Int): String? = Socket(loopback, proxyPort).use { socket ->
        socket.soTimeout = 15_000
        val host = "only-the-vpn.example.net:$sitePort"
        socket.getOutputStream().write("GET http://$host/ HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
        socket.getInputStream().bufferedReader().readLine()
    }

    private fun hasTestProcess(): Boolean = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
        .runningAppProcesses.any { it.processName.endsWith(":servertest") }
}
