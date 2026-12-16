package com.opsdeck.app.model

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SafeLogAndGeoIpTest {

    @Test
    fun safeLogRethrowsCancellationException() {
        SafeLog.clearForTests()
        try {
            SafeLog.w("TestTag", "cancelOp", CancellationException("cancelled"))
            fail("SafeLog.w must rethrow CancellationException")
        } catch (_: CancellationException) {
            // Expected
        }
        assertTrue(SafeLog.recentWarnings().isEmpty())
    }

    @Test
    fun safeLogCapsRingBufferAt250Entries() {
        SafeLog.clearForTests()
        for (i in 1..300) {
            SafeLog.w("TestTag", "op$i", IllegalStateException("err $i"))
        }
        val entries = SafeLog.recentWarnings(300)
        assertEquals(250, entries.size)
        assertTrue(entries.first().contains("op51"))
        assertTrue(entries.last().contains("op300"))
    }

    @Test
    fun parseLocalIpInfoSupportsBothLegacyAndHttpsIpWhoIs() {
        val legacy = RealNetworkProbeEngine.parseLocalIpInfoJson("""{"city":"Frankfurt","isp":"Cox"}""")
        assertEquals("Frankfurt" to "Cox", legacy)

        val ipWhoIs = RealNetworkProbeEngine.parseLocalIpInfoJson(
            """{"success":true,"city":"Paris","connection":{"isp":"Example ISP"}}"""
        )
        assertEquals("Paris" to "Example ISP", ipWhoIs)
    }

    @Test
    fun cloudflareDnsClientParsesRecordsAndIgnoresMalformedJson() {
        val parsed = CloudflareDnsClient.parseDnsRecordsJson(
            """{"success":true,"result":[{"name":"DELTA.example.net","content":"198.51.100.13"},{"name":"echo.example.net","content":"198.51.100.14"}]}"""
        )
        assertEquals("198.51.100.13", parsed["delta.example.net"])
        assertEquals("198.51.100.14", parsed["echo.example.net"])
        assertTrue(CloudflareDnsClient.parseDnsRecordsJson("{not-json").isEmpty())
    }
}
