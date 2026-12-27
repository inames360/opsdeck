package com.opsdeck.app.vpn

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.atomic.AtomicReference

/** 1.0.0-rc.36: while a failed start waits for its next try, apps do not fall back to the normal network. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Rc36TrafficHoldTest {
    private val events = mutableListOf<String>()
    private var wantsVpn = true
    private val tracker = VpnStartRequestTracker(
        publish = { events += it.state.name }, syncSurfaces = {}, stopForegroundAndRemove = {}, stopSelfResult = {}, setUserWantsVpn = { wantsVpn = it }
    )

    private fun run(unattended: Boolean, failures: Int, newerRequest: Boolean = false, turnedOff: Boolean = false) = runTest {
        events.clear()
        wantsVpn = true
        var starts = 0
        val retry = VpnStartRetry(tracker, { wantsVpn && !turnedOff }, {}, { events += "hold" }, { events += "release" }, launch = { _, block -> launch { block() } })
        tracker.onStartCommand(1)
        if (newerRequest) tracker.onStartCommand(2)
        suspend fun start(attempt: VpnStartAttempt) {
            if (++starts > failures) return
            retry.onFailed(1, VpnRuntimeSnapshot(state = VpnConnectionState.ERROR), attempt, coreFailed = true) { start(it) }
        }
        launch { start(VpnStartAttempt(unattended)) }
        advanceUntilIdle()
    }

    @Test
    fun `traffic is held before every wait and released after the last try`() {
        run(unattended = true, failures = 1)
        assertEquals(listOf("hold", "CONNECTING"), events)
        run(unattended = true, failures = 9)
        assertEquals(VpnStartRetry.RETRY_DELAYS_MS.flatMap { listOf("hold", "CONNECTING") } + listOf("release", "ERROR"), events)
    }

    @Test
    fun `traffic is released when nothing is tried again`() {
        run(unattended = false, failures = 1)
        assertEquals(listOf("release", "ERROR"), events)
        run(unattended = true, failures = 9, turnedOff = true)
        assertEquals(listOf("hold", "CONNECTING", "release", "ERROR"), events)
    }

    @Test
    fun `a newer request takes the interface over`() {
        run(unattended = true, failures = 1, newerRequest = true)
        assertFalse(events.toString(), "release" in events || "hold" in events)
    }

    @Test
    fun `holding replaces the interface and closes the old one`() {
        fun pipe() = ParcelFileDescriptor.createPipe()[0]
        val old = pipe()
        val tun = AtomicReference<ParcelFileDescriptor?>(old)
        val hold = VpnTrafficHold(tun)
        val fresh = pipe()
        hold.open = { fresh }
        assertTrue(hold.hold())
        assertEquals(fresh, tun.get())
        assertFalse(old.fileDescriptor.valid())
        hold.open = { throw IllegalStateException("no app chosen") }
        assertFalse(hold.hold())
        assertNull(tun.get())
        assertFalse(fresh.fileDescriptor.valid())
    }

    class PlainService : Service() {
        override fun onBind(intent: Intent?): IBinder? = null
    }

    @Test
    fun `the notification does not claim a connection that is not there`() {
        val service = Robolectric.buildService(PlainService::class.java).create().get()
        VpnServiceRuntimeSupport.promoteWithoutConnection(service, "Trying again soon", "Not connected. Apps wait until the VPN is back")
        val shown = shadowOf(service).lastForegroundNotification
        assertNotNull(shown)
        assertEquals("Not connected. Apps wait until the VPN is back", shown.extras.getString("android.text"))
        val source = java.io.File("src/main/java/com/opsdeck/app/vpn/OpsDeckVpnService.kt").readText()
        assertFalse(source.contains("promoteToForeground(\"Connecting"))
    }
}
