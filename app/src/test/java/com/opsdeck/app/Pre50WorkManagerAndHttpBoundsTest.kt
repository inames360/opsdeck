package com.opsdeck.app

import com.opsdeck.app.model.HttpTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.0.0-pre.50 regression tests for WorkManager Activity-context leak prevention
 * and bounded default HTTP response reads.
 */
class Pre50WorkManagerAndHttpBoundsTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
    }

    @Test
    fun fleetWorkScheduler_normalizesApplicationContextInFlowObservers() {
        val scheduler = File(
            projectRoot(),
            "app/src/main/java/com/opsdeck/app/work/FleetWorkScheduler.kt"
        ).readText()
        assertTrue(
            "observeFleetWorkStatus must use appContext inside .map to avoid capturing Activity Context",
            scheduler.contains("AppContainer.get(appContext).securityPreferences.lastWorkSyncTimestamp")
        )
        assertTrue(
            "observeFleetWorkStatus fallback must explicitly parenthesize if/else before ?:",
            scheduler.contains("?: (if (latestTerminalStale) periodicInfo else latestTerminal)")
        )
    }

    @Test
    fun httpTransport_enforcesBoundedDefaultResponseRead() {
        val transport = File(
            projectRoot(),
            "app/src/main/java/com/opsdeck/app/model/HttpTransport.kt"
        ).readText()
        assertTrue(
            "HttpTransport must define DEFAULT_MAX_RESPONSE_BYTES ceiling",
            transport.contains("DEFAULT_MAX_RESPONSE_BYTES")
        )
        assertTrue(
            "HttpTransport.readResponse must not use unbounded resp.body?.string()",
            !transport.contains("resp.body?.string()")
        )
        assertEquals(55_000L, HttpTransport.callTimeoutMsFor(10_000, 15_000))
    }
}
