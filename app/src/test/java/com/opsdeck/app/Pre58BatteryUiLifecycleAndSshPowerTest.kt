package com.opsdeck.app

import com.opsdeck.app.ui.effectiveForegroundRefreshDelayMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cycle 5/10 (1.0.0-pre.58) regression tests for foreground battery efficiency:
 * - Lifecycle-gated infinite Compose animations (StatusDot & ShimmerBox pause when stopped)
 * - Unchanged AI Gateway / SSL cache writes skipped to avoid redundant flash I/O
 * - OS Battery Saver backoff on optional foreground auto-refresh
 */
class Pre58BatteryUiLifecycleAndSshPowerTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
    }

    @Test
    fun foregroundRefreshDelay_backsOffDuringOsPowerSaveMode() {
        assertEquals(30_000L, effectiveForegroundRefreshDelayMs(30, isPowerSaveMode = false))
        assertEquals(60_000L, effectiveForegroundRefreshDelayMs(30, isPowerSaveMode = true))
        assertEquals(60_000L, effectiveForegroundRefreshDelayMs(15, isPowerSaveMode = true))
        assertEquals(120_000L, effectiveForegroundRefreshDelayMs(60, isPowerSaveMode = true))
    }

    @Test
    fun designKitAndCacheStore_gateInfiniteAnimationsAndSkipUnchangedDiskWrites() {
        val root = projectRoot()
        val dkSrc = File(root, "app/src/main/java/com/opsdeck/app/ui/components/DesignKit.kt").readText()
        assertTrue(
            "StatusDot must gate rememberInfiniteTransition on Lifecycle.State.STARTED",
            dkSrc.contains("if (pulse && isLifecycleStarted())")
        )
        assertTrue(
            "ShimmerBox must gate rememberInfiniteTransition on Lifecycle.State.STARTED",
            dkSrc.contains("if (!isLifecycleStarted())")
        )

        val cacheSrc = File(root, "app/src/main/java/com/opsdeck/app/model/FleetCacheAndHistoryStore.kt").readText()
        assertTrue(
            "saveAiGatewayCache must skip disk write when cached status is unchanged",
            cacheSrc.contains("if (aiCachePersisted && cachedAiGateway == status) return")
        )
        assertTrue(
            "saveSslCertificatesCache must skip disk write when cached cert list is unchanged",
            cacheSrc.contains("if (sslCachePersisted && cachedSslCerts == certs) return")
        )
    }
}
