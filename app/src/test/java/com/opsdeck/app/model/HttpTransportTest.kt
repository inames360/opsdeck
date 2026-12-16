package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpTransportTest {

    @Test
    fun encodePathSegment_encodesSpacesAsPercent20() {
        assertEquals("External%20NAT", HttpTransport.encodePathSegment("External NAT"))
        assertEquals("-", HttpTransport.encodePathSegment("-"))
    }

    @Test
    fun extractJsonError_handlesMessageNestedErrorAndPlainText() {
        assertEquals(
            "invalid token",
            HttpTransport.extractJsonError("""{"message":"invalid token"}""")
        )
        assertEquals(
            "quota exceeded",
            HttpTransport.extractJsonError("""{"error":{"code":429,"message":"quota exceeded"}}""")
        )
        assertEquals(
            "invalid_client",
            HttpTransport.extractJsonError("""{"error":"invalid_client"}""")
        )
        assertEquals(
            "Service Unavailable",
            HttpTransport.extractJsonError("Service Unavailable")
        )
        assertEquals("Empty response", HttpTransport.extractJsonError("   "))
    }

    @Test
    fun httpResponse_isSuccessfulChecks2xxRange() {
        assertTrue(HttpTransport.HttpResponse(200, "ok").isSuccessful)
        assertTrue(HttpTransport.HttpResponse(204, "").isSuccessful)
        assertFalse(HttpTransport.HttpResponse(401, "unauth").isSuccessful)
        assertFalse(HttpTransport.HttpResponse(500, "err").isSuccessful)
    }
}
