package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The tile and the widget say that the VPN waits or ends instead of guessing. */
@RunWith(RobolectricTestRunner::class)
class VpnPhaseTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val running = VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileName = "Tokyo", health = VpnHealth.OK, lastDelayMs = 40L)

    @Test
    fun `waiting and stopping have titles of their own`() {
        val waiting = running.copy(state = VpnConnectionState.CONNECTING, phase = VpnPhase.WAITING)
        assertEquals("Trying again soon…" to "Tokyo", VpnStatusWidgetProvider.formatWidgetStatus(waiting, ""))
        assertEquals("Disconnecting…" to "Tokyo", VpnStatusWidgetProvider.formatWidgetStatus(running.copy(phase = VpnPhase.STOPPING), ""))
        assertEquals("Tokyo", VpnQuickSettingsTileService.formatTileSubtitle(running.copy(phase = VpnPhase.STOPPING), ""))
        assertEquals("Tokyo · 40ms", VpnQuickSettingsTileService.formatTileSubtitle(running, ""))
        assertEquals(listOf(null, "Trying again soon…", "Disconnecting…"), VpnPhase.entries.map { phase -> phaseTitleRes(phase)?.let { context.getString(it) } })
    }

    @Test
    fun `a VPN that ends does not say what it carries`() {
        val onlyAi = running.copy(vpnOnlyFor = listOf(TrafficKind.AI))
        assertEquals(context.getString(onlyTitleRes(listOf(TrafficKind.AI))), onlyAi.onlyTexts(context)?.first)
        assertNull(onlyAi.copy(phase = VpnPhase.STOPPING).onlyTexts(context))
    }
}
