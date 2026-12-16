package com.opsdeck.app

import com.opsdeck.app.model.FakeAppClock
import com.opsdeck.app.model.InMemoryKeyValueStore
import com.opsdeck.app.model.JsonCodecs
import com.opsdeck.app.model.SftpResult
import com.opsdeck.app.work.FleetSyncBatteryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fast pure-JVM tests running directly inside `:core:common:test` with zero Android SDK boot time.
 */
class CoreCommonModuleTest {

    @Test
    fun inMemoryKeyValueStore_andFakeAppClock_workWithoutAndroidRuntime() {
        val store = InMemoryKeyValueStore()
        store.putString("k", "v")
        store.putInt("n", 7)
        store.putBoolean("b", true)
        assertEquals("v", store.getString("k"))
        assertEquals(7, store.getInt("n"))
        assertTrue(store.getBoolean("b"))
        store.remove("k")
        assertEquals("fallback", store.getString("k", "fallback"))

        val clock = FakeAppClock(initialEpochMs = 1_000L, initialNanos = 0L)
        clock.advanceMs(500L)
        assertEquals(1_500L, clock.epochMs())
        assertEquals(500_000_000L, clock.elapsedNanos())
    }

    @Test
    fun jsonCodecs_andSftpResult_andBatteryPolicy_availableFromCoreCommon() {
        assertTrue(SftpResult.Success.isSuccess)
        assertFalse(SftpResult.Failure("err").isSuccess)
        assertEquals("err", SftpResult.Failure("err").errorOrNull)
        assertEquals("{\"a\":\"x&y\"}", JsonCodecs.compact.toJson(mapOf("a" to "x&y")))
        assertEquals(60L, FleetSyncBatteryPolicy.effectiveIntervalMinutes(15L, lowPower = true))
    }
}
