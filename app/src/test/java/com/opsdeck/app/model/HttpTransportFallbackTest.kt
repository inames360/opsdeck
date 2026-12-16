package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException

class HttpTransportFallbackTest {

    @Test
    fun `connect-phase failures allow direct fallback for any method`() {
        val connectRefused = ConnectException("Failed to connect to /127.0.0.1:10809")
        val connectTimeout = SocketTimeoutException("connect timed out")
        val tunnelRefused = IOException("Unexpected response code for CONNECT: 502")
        val proxyAuth = java.net.ProtocolException("Failed to authenticate with proxy")
        val wrapped = IOException("outer", ConnectException("Connection refused"))
        for (err in listOf(connectRefused, connectTimeout, tunnelRefused, proxyAuth, wrapped)) {
            assertTrue("POST should fall back on ${err.message}", HttpTransport.shouldFallbackDirect("POST", err))
            assertTrue("PATCH should fall back on ${err.message}", HttpTransport.shouldFallbackDirect("PATCH", err))
            assertTrue("GET should fall back on ${err.message}", HttpTransport.shouldFallbackDirect("GET", err))
        }
    }

    @Test
    fun `non-connect failures never re-send non-idempotent requests`() {
        val readTimeout = SocketTimeoutException("timeout")
        val readTimedOut = SocketTimeoutException("Read timed out")
        val callTimeout = InterruptedIOException("timeout")
        val reset = java.net.SocketException("Connection reset")
        val eof = IOException("unexpected end of stream on https://api.cloudflare.com/...")
        for (err in listOf(readTimeout, readTimedOut, callTimeout, reset, eof)) {
            for (method in listOf("POST", "PUT", "PATCH", "DELETE")) {
                assertFalse("$method must not be re-sent after '${err.message}'", HttpTransport.shouldFallbackDirect(method, err))
            }
            assertTrue("GET is idempotent and may fall back", HttpTransport.shouldFallbackDirect("GET", err))
            assertTrue("HEAD is idempotent and may fall back", HttpTransport.shouldFallbackDirect("head", err))
        }
    }

    @Test
    fun `fallback disabled, cancellation, and non-IO errors never fall back`() {
        val connectRefused = ConnectException("Failed to connect")
        assertFalse(HttpTransport.shouldFallbackDirect("GET", connectRefused, allowDirectFallback = false))
        assertFalse(HttpTransport.shouldFallbackDirect("GET", IOException("Canceled")))
        assertFalse(HttpTransport.shouldFallbackDirect("GET", kotlinx.coroutines.CancellationException("job cancelled")))
        assertFalse(HttpTransport.shouldFallbackDirect("GET", IllegalStateException("boom")))
    }

    @Test
    fun `connect-phase classification distinguishes connect vs read timeouts`() {
        assertTrue(HttpTransport.isConnectPhaseFailure(SocketTimeoutException("connect timed out")))
        assertFalse(HttpTransport.isConnectPhaseFailure(SocketTimeoutException("Read timed out")))
        assertFalse(HttpTransport.isConnectPhaseFailure(SocketTimeoutException("timeout")))
    }

    @Test
    fun `idempotent methods and call timeout bound`() {
        assertTrue(HttpTransport.isIdempotentMethod("GET"))
        assertTrue(HttpTransport.isIdempotentMethod("options"))
        assertFalse(HttpTransport.isIdempotentMethod("POST"))
        assertFalse(HttpTransport.isIdempotentMethod("DELETE"))
        assertEquals(10_000L + 45_000L, HttpTransport.callTimeoutMsFor(10_000, 15_000))
        assertEquals(5_000L, HttpTransport.callTimeoutMsFor(500, 500))
        assertEquals(120_000L, HttpTransport.callTimeoutMsFor(60_000, 60_000))
    }
}
