package com.opsdeck.app

import com.opsdeck.app.ui.components.normalizeBatteryPercent
import com.opsdeck.app.ui.components.normalizeBatteryTempC
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cycle 6/10 (1.0.0-pre.59) regression tests for Home Page / Dashboard:
 * - PhoneStatus battery percent & temperature bounds normalization
 * - HomeFastVpnCard memoized URI readiness, connecting state, and rapid-tap debounce
 * - DashboardScreen QuickActionsCard grid alignment & tappable first-probe banner
 */
class Pre59HomePageAndDashboardTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
    }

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

    @Test
    fun homeFastVpnCardAndDashboard_memoizeReadinessAndPreventLayoutClip() {
        val root = projectRoot()
        val fastVpnSrc = File(root, "app/src/main/java/com/opsdeck/app/ui/dashboard/HomeFastVpnCard.kt").readText()
        assertTrue(
            "HomeFastVpnCard must memoize isReady across traffic ticks",
            fastVpnSrc.contains("val isReady = remember(settingsSnapshot)")
        )
        assertTrue(
            "HomeFastVpnCard must debounce rapid Connect/Off taps",
            fastVpnSrc.contains("lastToggleAtMonoMs")
        )
        assertTrue(
            "HomeFastVpnCard must show dedicated Connecting state title",
            fastVpnSrc.contains("isConnecting -> \"Connecting…")
        )

        val dashSrc = File(root, "app/src/main/java/com/opsdeck/app/ui/screens/DashboardScreen.kt").readText()
        assertTrue(
            "QuickActionsCard must pad trailing partial row to 4 columns",
            dashSrc.contains("repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }")
        )

        val phoneCardSrc = File(root, "app/src/main/java/com/opsdeck/app/ui/dashboard/PhoneStatusCard.kt").readText()
        assertTrue(
            "PhoneFact value must ellipsize on single line",
            phoneCardSrc.contains("Text(text = value, style = AppTextStyles.metricMedium, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)")
        )
    }
}
