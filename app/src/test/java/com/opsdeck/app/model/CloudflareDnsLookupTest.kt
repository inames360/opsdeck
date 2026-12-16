package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareDnsLookupTest {

    @Test
    fun `lookup with records returns Found with all matches`() {
        val body = """
            {"success":true,"result":[
              {"id":"rec1","type":"A","name":"charlie.example.net","content":"203.0.113.4","ttl":300},
              {"id":"rec2","type":"A","name":"charlie.example.net","content":"203.0.113.8","ttl":1}
            ]}
        """.trimIndent()
        val res = CloudflareDnsClient.parseLookupResponse(200, body)
        assertTrue(res is CloudflareDnsClient.DnsLookupResult.Found)
        val found = res as CloudflareDnsClient.DnsLookupResult.Found
        assertEquals(2, found.records.size)
        assertEquals("rec1", found.records[0].id)
        assertEquals(300, found.records[0].ttl)
        assertEquals("203.0.113.4", found.records[0].content)
    }

    @Test
    fun `empty result array is NotFound`() {
        val res = CloudflareDnsClient.parseLookupResponse(200, """{"success":true,"result":[]}""")
        assertEquals(CloudflareDnsClient.DnsLookupResult.NotFound, res)
    }

    @Test
    fun `errors are Failed and never NotFound`() {
        assertTrue(
            CloudflareDnsClient.parseLookupResponse(403, """{"success":false,"errors":[{"message":"denied"}]}""")
                is CloudflareDnsClient.DnsLookupResult.Failed
        )
        assertTrue(
            CloudflareDnsClient.parseLookupResponse(200, """{"success":false,"result":null}""")
                is CloudflareDnsClient.DnsLookupResult.Failed
        )
        assertTrue(CloudflareDnsClient.parseLookupResponse(200, "{not-json") is CloudflareDnsClient.DnsLookupResult.Failed)
        assertTrue(CloudflareDnsClient.parseLookupResponse(200, """{"success":true}""") is CloudflareDnsClient.DnsLookupResult.Failed)
        assertTrue(CloudflareDnsClient.parseLookupResponse(500, "") is CloudflareDnsClient.DnsLookupResult.Failed)
    }

    @Test
    fun `upsert result success flag`() {
        assertTrue(CloudflareDnsClient.DnsUpsertResult.Success(created = false, duplicateCount = 1).isSuccess)
        assertTrue(!CloudflareDnsClient.DnsUpsertResult.Failed("x").isSuccess)
    }

    @Test
    fun `partial failure exception carries actionable message`() {
        val ex = CloudIpPartialFailureException("Oracle Cloud (eu-frankfurt-1)", "203.0.113.4", "HTTP 500")
        assertTrue(ex.oldIpReleased)
        assertTrue(ex.message!!.contains("Old IP 203.0.113.4 released; new IP not assigned"))
        assertTrue(ex.message!!.contains("retry Re-IP"))
    }
}
