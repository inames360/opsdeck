package com.opsdeck.app.model

import com.opsdeck.app.config.CanonicalJson
import com.opsdeck.app.config.ConfigFormat
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class Pre93PublicReleaseCandidateAuditTest {

    @Test
    fun logRedactorAndCanonicalJsonPreserveSecurityAndDeterminism() {
        val redacted = LogRedactor.redact(
            "GET https://api.example.com/v1?token=secret123 Authorization: Bearer abcdef123456 " +
                "vless://11111111-2222-3333-4444-555555555555@vpn.example.com:443#test"
        )
        assertFalse(redacted.contains("secret123"))
        assertFalse(redacted.contains("abcdef123456"))
        assertFalse(redacted.contains("11111111-2222-3333-4444-555555555555"))

        val a = JsonParser.parseString("""{"b":1,"a":{"y":2,"x":3}}""")
        val b = JsonParser.parseString("""{"a":{"x":3,"y":2},"b":1}""")
        assertEquals(CanonicalJson.write(a), CanonicalJson.write(b))
        assertEquals(2, ConfigFormat.SCHEMA_VERSION)
    }
}
