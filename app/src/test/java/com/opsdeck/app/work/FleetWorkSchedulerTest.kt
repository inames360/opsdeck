package com.opsdeck.app.work

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.model.AiGatewayStatus
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetCacheAndHistoryStore
import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.model.FleetNode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Work that is already planned, and data that is already saved, costs nothing again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FleetWorkSchedulerTest {

    private val context: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() = WorkManagerTestInitHelper.initializeTestWorkManager(context)

    @After
    fun tearDown() = AppContainer.resetForTests()

    private fun planned(name: String) =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get().single { !it.state.isFinished }

    @Test
    fun `opening the app does not start the wait of the background checks again`() {
        FleetWorkScheduler.schedulePeriodicFleetSync(context, intervalMinutes = 60L)
        FleetWorkScheduler.scheduleAiAndSslWork(context)
        val sync = planned(FleetSyncWorker.UNIQUE_PERIODIC_WORK_NAME)
        val ai = planned(FleetWorkScheduler.UNIQUE_AI_SSL_WORK_NAME)
        FleetWorkScheduler.schedulePeriodicFleetSync(context, intervalMinutes = 60L, replaceIfExists = false)
        FleetWorkScheduler.scheduleAiAndSslWork(context, replaceIfExists = false)
        assertEquals(sync.generation, planned(FleetSyncWorker.UNIQUE_PERIODIC_WORK_NAME).generation)
        assertEquals(ai.generation, planned(FleetWorkScheduler.UNIQUE_AI_SSL_WORK_NAME).generation)
        // A changed setting does
        FleetWorkScheduler.schedulePeriodicFleetSync(context, intervalMinutes = 120L)
        assertNotEquals(sync.generation, planned(FleetSyncWorker.UNIQUE_PERIODIC_WORK_NAME).generation)
    }

    @Test
    fun `an unchanged AI status is not written again`() {
        val saved = context.getSharedPreferences("ai_gateway_cache", android.content.Context.MODE_PRIVATE)
        val status = AiGatewayStatus()
        FleetCacheAndHistoryStore.saveAiGatewayCache(context, status)
        saved.edit().clear().commit()
        FleetCacheAndHistoryStore.saveAiGatewayCache(context, status.copy())
        assertEquals(emptyMap<String, Any?>(), saved.all)
    }

    @Test
    fun `history is still recorded after the clock of the phone went back`() {
        val node = FleetNode(hostname = "clock-back", status = "online")
        val now = System.currentTimeMillis()
        FleetMetricsHistory.record(context, listOf(node), nowMs = now)
        FleetMetricsHistory.record(context, listOf(node), nowMs = now - 86_400_000L)
        val samples = FleetMetricsHistory.nodeSamples(context, "clock-back")
        assertEquals(2, samples.size)
        assertEquals("the order stays", samples.map { it.timestampMs }.sorted(), samples.map { it.timestampMs })
    }
}
