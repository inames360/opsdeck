package com.opsdeck.app.work

import androidx.work.NetworkType
import androidx.work.WorkInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetSyncWorkerTest {

    @Test
    fun `default constraints require connected network and battery not low`() {
        val constraints = FleetWorkScheduler.buildConstraints(
            requireUnmeteredWifi = false,
            requiresBatteryNotLow = true
        )
        assertEquals(NetworkType.CONNECTED, constraints.requiredNetworkType)
        assertTrue(constraints.requiresBatteryNotLow())
    }

    @Test
    fun `wifi only constraints require unmetered network`() {
        val constraints = FleetWorkScheduler.buildConstraints(
            requireUnmeteredWifi = true,
            requiresBatteryNotLow = false
        )
        assertEquals(NetworkType.UNMETERED, constraints.requiredNetworkType)
        assertFalse(constraints.requiresBatteryNotLow())
    }

    @Test
    fun `default FleetWorkUiState starts idle with null safe fields`() {
        val uiState = FleetWorkUiState()
        assertNull(uiState.state)
        assertFalse(uiState.isRunning)
        assertEquals(0, uiState.progressPercent)
        assertEquals("Idle", uiState.progressStage)
        assertNull(uiState.onlineCount)
        assertNull(uiState.lastError)
    }

    @Test
    fun `running FleetWorkUiState exposes progress and attempt count`() {
        val runningState = FleetWorkUiState(
            state = WorkInfo.State.RUNNING,
            isRunning = true,
            progressPercent = 65,
            progressStage = "Probing golf (6/10)...",
            onlineCount = 6,
            totalCount = 10,
            healthScore = 96,
            durationMs = 1420L,
            runAttemptCount = 1
        )
        assertEquals(WorkInfo.State.RUNNING, runningState.state)
        assertTrue(runningState.isRunning)
        assertEquals(65, runningState.progressPercent)
        assertEquals(96, runningState.healthScore)
        assertEquals(1, runningState.runAttemptCount)
    }
}
