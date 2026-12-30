package com.opsdeck.app.ui

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.DefaultFleetRepositoryGateway
import com.opsdeck.app.model.DefaultSshSessionGateway
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.FleetRepositoryGateway
import com.opsdeck.app.model.SshPool
import com.opsdeck.app.model.SshSessionGateway
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 1.1.0-rc.6: a refresh that was running when the server tools were hidden went on and opened new SSH sessions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HiddenToolsStopChecksTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val loginStarted = CountDownLatch(1)
    private val loginMayEnd = CountDownLatch(1)
    private val openSessions = CopyOnWriteArrayList<String>()
    private val logins = CopyOnWriteArrayList<String>()

    @Volatile
    private var sweeps = 0

    private val repo = object : FleetRepositoryGateway by DefaultFleetRepositoryGateway {
        override suspend fun refreshAllNodesLive(nodes: List<FleetNode>, onChecked: (FleetNode) -> Unit): List<FleetNode> {
            for (host in listOf("edge-1", "edge-2")) withContext(Dispatchers.IO) {
                // Like a login with JSch, which does not notice that it was cancelled
                withContext(NonCancellable) {
                    logins += host
                    loginStarted.countDown()
                    loginMayEnd.await(10, TimeUnit.SECONDS)
                    openSessions += host
                }
            }
            return nodes
        }
    }

    private val ssh = object : SshSessionGateway by DefaultSshSessionGateway(SshPool()) {
        override fun disconnectConnectedSessions(reason: String): Int {
            val closed = openSessions.size
            openSessions.clear()
            sweeps++
            return closed
        }
    }

    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        container = AppContainer(app, fleetRepository = repo, sshSession = ssh)
        AppContainer.setForTests(container)
        container.securityPreferences.showServerTools = true
    }

    @After
    fun tearDown() {
        loginMayEnd.countDown()
        AppContainer.resetForTests()
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            assertTrue("Timed out: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun `hiding the server tools ends a running refresh and the session it still opens`() {
        val fleet = FleetViewModel(app, container)
        fleet.refreshFleetLive()
        waitUntil("first login") { loginStarted.count == 0L }

        container.securityPreferences.showServerTools = false
        fleet.applyServerToolsChange()
        waitUntil("sessions closed at once") { sweeps == 1 }
        loginMayEnd.countDown()

        waitUntil("sessions closed again") { sweeps == 2 }
        waitUntil("refresh ended") { !fleet.isRefreshingFleet.value }
        assertEquals("no other server is contacted", listOf("edge-1"), logins.toList())
        assertEquals(emptyList<String>(), openSessions.toList())
    }

    @Test
    fun `a refresh works again after the tools were hidden and shown`() {
        loginMayEnd.countDown()
        val fleet = FleetViewModel(app, container)
        container.securityPreferences.showServerTools = false
        fleet.applyServerToolsChange()
        waitUntil("sessions closed") { sweeps >= 1 }

        container.securityPreferences.showServerTools = true
        fleet.applyServerToolsChange()
        fleet.refreshFleetLive()
        waitUntil("both servers") { logins.size == 2 && !fleet.isRefreshingFleet.value }
        assertEquals(listOf("edge-1", "edge-2"), openSessions.toList())
        assertFalse(fleet.isRefreshingFleet.value)
    }
}
