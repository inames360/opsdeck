package com.opsdeck.app.work

import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.opsdeck.app.config.VpnImportSignal
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.vpn.AdBlockListAttempts
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnSettings
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 1.0.0-rc.4 C1: a permanently failing AdBlock list no longer re-downloads every list on each launch. */
@RunWith(RobolectricTestRunner::class)
class Rc4AdBlockRetryTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val urlA = "https://lists.example.net/rc4-a.txt"
    private val urlB = "https://lists.example.net/rc4-b.txt"
    private val idA = AdBlockListManager.customListId(urlA)
    private val idB = AdBlockListManager.customListId(urlB)
    private val fetched = CopyOnWriteArrayList<String>()
    private val oneTimeName = "${AdBlockRefreshWorker.UNIQUE_WORK_NAME}_FormatUpgrade"

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        fetched.clear()
        AdBlockListManager.downloadOverride = { url ->
            fetched += url
            if (url == urlA) throw IllegalStateException("HTTP 404") else "0.0.0.0 ads.example.net\n"
        }
    }

    @After
    fun tearDown() {
        AdBlockListManager.downloadOverride = null
    }

    private fun saveSettings(urls: List<String>, lastUpdatedMs: Long = 0L) {
        AppContainer.get(ctx).securityPreferences.saveVpnSettings(
            VpnSettings(
                adBlockEnabled = true,
                enabledAdBlockListIds = emptyList(),
                customAdBlockListUrls = urls,
                adBlockLastUpdatedMs = lastUpdatedMs
            )
        )
    }

    private fun oneTimeWork(): List<WorkInfo> =
        WorkManager.getInstance(ctx).getWorkInfosForUniqueWork(oneTimeName).get().filter { !it.state.isFinished }

    @Test
    fun `a list that failed recently is not missing and queues no launch-time download`() {
        saveSettings(listOf(urlA))
        assertTrue("never attempted counts as missing", AdBlockListManager.hasMissingRemoteCache(ctx, emptyList(), listOf(urlA)))
        val now = System.currentTimeMillis()
        AdBlockListAttempts.record(ctx, mapOf(idA to false), nowMs = now - 3600_000L)
        assertFalse(AdBlockListManager.hasMissingRemoteCache(ctx, emptyList(), listOf(urlA), nowMs = now))

        FleetWorkScheduler.scheduleAdBlockRefresh(ctx, enabled = true)
        assertTrue("no one-time download for a list that failed 1 h ago", oneTimeWork().isEmpty())
    }

    @Test
    fun `missing list after an old failure waits for unmetered network`() {
        saveSettings(listOf(urlA))
        AdBlockListAttempts.record(ctx, mapOf(idA to false), nowMs = System.currentTimeMillis() - 13 * 3600_000L)
        FleetWorkScheduler.scheduleAdBlockRefresh(ctx, enabled = true)
        val work = oneTimeWork()
        assertEquals(1, work.size)
        assertEquals(NetworkType.UNMETERED, work.single().constraints.requiredNetworkType)
    }

    @Test
    fun `brand new list is fetched on any connection`() {
        saveSettings(listOf(urlB))
        FleetWorkScheduler.scheduleAdBlockRefresh(ctx, enabled = true)
        val work = oneTimeWork()
        assertEquals(1, work.size)
        assertEquals(NetworkType.CONNECTED, work.single().constraints.requiredNetworkType)
    }

    @Test
    fun `missing list that failed before keeps the power-save and freshness gates`() = runBlocking {
        saveSettings(listOf(urlA), lastUpdatedMs = System.currentTimeMillis() - 3600_000L)
        AdBlockListAttempts.record(ctx, mapOf(idA to false), nowMs = System.currentTimeMillis() - 13 * 3600_000L)
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(pm).setIsPowerSaveMode(true)
        val worker = TestListenableWorkerBuilder<AdBlockRefreshWorker>(ctx)
            .setInputData(workDataOf(AdBlockRefreshWorker.KEY_ONLY_MISSING to true))
            .build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
        assertTrue("no download in power-save for a list that already failed", fetched.isEmpty())
    }

    @Test
    fun `on a new install the lists that loaded count although one failed`() = runBlocking {
        saveSettings(listOf(urlA, urlB))
        val field = OpsDeckVpnService::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val live = field.get(null) as MutableStateFlow<VpnRuntimeSnapshot>
        live.value = VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = "a", adBlockEnabled = true, sessionId = 5L)
        try {
            val worker = TestListenableWorkerBuilder<AdBlockRefreshWorker>(ctx)
                .setInputData(workDataOf(AdBlockRefreshWorker.KEY_ONLY_MISSING to true))
                .build()
            assertEquals(ListenableWorker.Result.retry(), worker.doWork())
            assertTrue(AppContainer.get(ctx).securityPreferences.loadVpnSettings().adBlockLastUpdatedMs > 0L)
            assertEquals("the running tunnel needs a reconnect for them", 5L, VpnImportSignal.changedDuringSession.value)
        } finally {
            OpsDeckVpnService.resetStateForTests()
            VpnImportSignal.clear()
            AdBlockRefreshWorker.waitingSessionId = 0L
        }
    }

    @Test
    fun `a retry downloads only the lists that failed`() = runBlocking {
        saveSettings(listOf(urlA, urlB))
        val first = TestListenableWorkerBuilder<AdBlockRefreshWorker>(ctx).build()
        assertEquals(ListenableWorker.Result.retry(), first.doWork())
        assertEquals(setOf(urlA, urlB), fetched.toSet())
        assertEquals(1, AdBlockListAttempts.read(ctx).getValue(idA).failureCount)
        assertEquals(0, AdBlockListAttempts.read(ctx).getValue(idB).failureCount)

        fetched.clear()
        val retry = TestListenableWorkerBuilder<AdBlockRefreshWorker>(ctx).setRunAttemptCount(1).build()
        retry.doWork()
        assertEquals(listOf(urlA), fetched.toList())
        assertEquals(2, AdBlockListAttempts.read(ctx).getValue(idA).failureCount)
    }
}
