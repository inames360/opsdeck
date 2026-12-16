package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Test

class BenchmarkProtocolTest {
    @Test
    fun `tagged completed download is converted from bytes per second to Mbps`() {
        assertEquals(
            80.0,
            BenchmarkProtocol.parseRemoteResult("Welcome\nSB_BENCH|200|5000000|10000000", 5_000_000),
            0.0001
        )
    }

    @Test(expected = IllegalStateException::class)
    fun `SSH timeout is not parsed as speed`() {
        BenchmarkProtocol.parseRemoteResult("ERROR: Command timed out after 35000ms", 5_000_000)
    }

    @Test(expected = IllegalStateException::class)
    fun `HTTP error is not a valid benchmark`() {
        BenchmarkProtocol.parseRemoteResult("SB_BENCH|503|5000000|10000000", 5_000_000)
    }

    @Test(expected = IllegalStateException::class)
    fun `partial payload is not a completed benchmark`() {
        BenchmarkProtocol.parseRemoteResult("SB_BENCH|200|5000|10000000", 5_000_000)
    }

    @Test(expected = IllegalStateException::class)
    fun `nonfinite speed is rejected`() {
        BenchmarkProtocol.parseRemoteResult("SB_BENCH|200|5000000|NaN", 5_000_000)
    }

    @Test
    fun `remote curl command fails explicitly and quotes its URL`() {
        val command = BenchmarkProtocol.remoteCommand(5_000_000)
        org.junit.Assert.assertTrue(command.contains("--fail"))
        org.junit.Assert.assertTrue(command.contains("'https://speed.cloudflare.com/__down?bytes=5000000'"))
    }
}
