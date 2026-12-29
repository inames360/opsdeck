package com.opsdeck.app.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Rc11AuditFixesTest {

    @Test
    fun `AdBlockListAttempts does not suppress retries when clock rolls back`() {
        val attempt = AdBlockListAttempts.Attempt(lastAttemptMs = 1_000_000L, failureCount = 1)
        assertTrue(AdBlockListAttempts.failedRecently(attempt, nowMs = 1_000_000L + 60_000L))
        assertFalse(AdBlockListAttempts.failedRecently(attempt, nowMs = 1_000_000L + AdBlockListAttempts.FAILURE_QUIET_MS))
        assertFalse(AdBlockListAttempts.failedRecently(attempt, nowMs = 500_000L))
    }

    @Test
    fun `CN built-in ad list does not block Umeng push relay hosts`() {
        assertFalse("umengacs.m.taobao.com" in AdBlockBuiltinDomains.CN)
        assertFalse("umengjmacs.m.taobao.com" in AdBlockBuiltinDomains.CN)
        assertTrue("umengacs.m.taobao.com" in AdBlockListSafety.PUSH_SERVICE_DOMAINS)
        assertTrue("umengjmacs.m.taobao.com" in AdBlockListSafety.PUSH_SERVICE_DOMAINS)
    }
}
