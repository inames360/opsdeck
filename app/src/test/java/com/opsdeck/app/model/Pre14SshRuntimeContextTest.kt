package com.opsdeck.app.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure-JVM unit tests for 1.0.0-pre.14 Phase 2.3 [SshRuntimeContext].
 */
class Pre14SshRuntimeContextTest {

    @After
    fun tearDown() {
        SshRuntimeContext.resetForTesting()
    }

    @Test
    fun normalizeRoutingMode_mapsValidAndLegacyValuesCleanly() {
        assertEquals("public", SshRuntimeContext.normalizeRoutingMode("public"))
        assertEquals("public", SshRuntimeContext.normalizeRoutingMode("  PUBLIC "))
        assertEquals("tailscale", SshRuntimeContext.normalizeRoutingMode("tailscale"))
        assertEquals("dual", SshRuntimeContext.normalizeRoutingMode("dual"))
        assertEquals("dual", SshRuntimeContext.normalizeRoutingMode("auto"))
        assertEquals("dual", SshRuntimeContext.normalizeRoutingMode(""))
        assertEquals("dual", SshRuntimeContext.normalizeRoutingMode(null))
        assertEquals("dual", SshRuntimeContext.normalizeRoutingMode("unknown"))
    }

    @Test
    fun sshEngineRoutingMode_delegatesAndEmitsOnFlow() {
        SshRuntimeContext.routingMode = "tailscale"
        assertEquals("tailscale", SshRuntimeContext.routingMode)
        assertEquals("tailscale", SshRuntimeContext.routingModeFlow.value)

        SshRuntimeContext.routingMode = "auto"
        assertEquals("dual", SshRuntimeContext.routingMode)
        assertEquals("dual", SshRuntimeContext.routingModeFlow.value)
    }

    @Test
    fun withRoutingMode_isolatesConcurrentCoroutinesWithoutClobberingGlobalState() = runBlocking {
        SshRuntimeContext.routingMode = "dual"

        val results = listOf(
            async(Dispatchers.Default) {
                SshRuntimeContext.withRoutingMode("public") {
                    delay(20)
                    val m1 = SshRuntimeContext.routingMode
                    delay(20)
                    val m2 = SshRuntimeContext.routingMode
                    m1 to m2
                }
            },
            async(Dispatchers.Default) {
                SshRuntimeContext.withRoutingMode("tailscale") {
                    delay(15)
                    val m1 = SshRuntimeContext.routingMode
                    delay(25)
                    val m2 = SshRuntimeContext.routingMode
                    m1 to m2
                }
            }
        ).awaitAll()

        assertEquals("public" to "public", results[0])
        assertEquals("tailscale" to "tailscale", results[1])
        assertEquals("dual", SshRuntimeContext.routingMode)
        assertEquals("dual", SshRuntimeContext.routingModeFlow.value)
    }

    @Test
    fun withRoutingMode_restoresCleanlyAfterException() = runBlocking {
        SshRuntimeContext.routingMode = "dual"
        try {
            SshRuntimeContext.withRoutingMode("public") {
                assertEquals("public", SshRuntimeContext.routingMode)
                throw IllegalStateException("boom")
            }
            fail("Expected exception")
        } catch (_: IllegalStateException) {
            // Expected
        }
        assertEquals("dual", SshRuntimeContext.routingMode)
    }
}
