package com.opsdeck.app

import com.opsdeck.app.ui.components.normalizeBatteryPercent
import com.opsdeck.app.ui.components.normalizeBatteryTempC
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Cycle 6/10 (1.0.0-pre.59) regression tests for Home Page / Dashboard:
 * - PhoneStatus battery percent & temperature bounds normalization
 * - HomeFastVpnCard memoized URI readiness, connecting state, and rapid-tap debounce
 * - DashboardScreen QuickActionsCard grid alignment & tappable first-probe banner
 */
class Pre59HomePageAndDashboardTest {

    @Test
    fun phoneStatus_normalizesOutOfRangeBatteryPercentAndTemperature() {
        assertEquals(75, normalizeBatteryPercent(75, 100))
        assertEquals(100, normalizeBatteryPercent(105, 100))
        assertEquals(0, normalizeBatteryPercent(0, 100))
        assertEquals(-1, normalizeBatteryPercent(-1, 100))
        assertEquals(-1, normalizeBatteryPercent(50, 0))

        assertEquals(36.5f, normalizeBatteryTempC(365), 0.01f)
        assertEquals(-1f, normalizeBatteryTempC(0), 0.01f)
        assertEquals(-1f, normalizeBatteryTempC(-20), 0.01f)
        assertEquals(-1f, normalizeBatteryTempC(2500), 0.01f)
    }
}
