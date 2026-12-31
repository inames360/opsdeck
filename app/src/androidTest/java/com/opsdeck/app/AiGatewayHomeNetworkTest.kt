package com.opsdeck.app

import android.os.SystemClock
import com.opsdeck.app.model.HttpTransport
import com.opsdeck.app.model.PrivateHttpProbe
import com.opsdeck.app.vpn.VpnLanShareHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.UnknownServiceException
import kotlin.concurrent.thread

/**
 * Android itself refuses plain HTTP to every address but the phone's own loopback, which no JVM test shows. The check of
 * LiteLLM and Ollama has to reach a server in the home network all the same.
 */
class AiGatewayHomeNetworkTest {
    /** An emulator that has just started may still be waiting for its network. */
    private fun homeAddress(): String {
        val end = SystemClock.elapsedRealtime() + 60_000L
        while (true) {
            VpnLanShareHelper.discoverShareableAddresses().firstOrNull()?.let { return it.ip }
            check(SystemClock.elapsedRealtime() < end) { "The emulator has no network" }
            SystemClock.sleep(500L)
        }
    }

    @Test
    fun theCheckReachesAServerInTheHomeNetwork() {
        val address = homeAddress()
        ServerSocket(0, 5, InetAddress.getByName(address)).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) server.accept().use {
                        it.getInputStream().read(ByteArray(2_048))
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 11\r\n\r\n{\"data\":[]}".toByteArray())
                    }
                }
            }
            assertThrows(UnknownServiceException::class.java) {
                HttpTransport.execute("GET", "http://$address:${server.localPort}/v1/models")
            }
            val answer = runBlocking(Dispatchers.IO) { PrivateHttpProbe.get(address, server.localPort, "/v1/models", 5_000) }
            assertEquals(200, answer.code)
            assertEquals("{\"data\":[]}", answer.body)
        }
    }
}
