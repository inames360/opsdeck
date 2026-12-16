package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Pre81VpnUiAndWidgetsTest {

    @Test
    fun xrayCoreBridgeHandlesCoreAvailabilityAndVersionGracefully() {
        val available = XrayCoreBridge.isCoreAvailable()
        val version = XrayCoreBridge.coreVersion()
        assertTrue("coreVersion() must always return a non-blank string", version.isNotBlank())
        if (!available) {
            assertTrue(version.contains("not bundled", ignoreCase = true) || version.contains("error", ignoreCase = true))
        }
    }

    @Test
    fun widgetFormattingAndMissingCoreToggleHandleCleanly() {
        val (discTitle, _) = VpnStatusWidgetProvider.formatWidgetStatus(
            VpnRuntimeSnapshot(state = VpnConnectionState.DISCONNECTED),
            fallbackProfileName = ""
        )
        assertEquals("VPN Off", discTitle)

        val (connTitle, connSub) = VpnStatusWidgetProvider.formatWidgetStatus(
            VpnRuntimeSnapshot(
                state = VpnConnectionState.CONNECTED,
                health = VpnHealth.OK,
                activeProfileName = "Edge-1",
                lastDelayMs = 45L
            ),
            fallbackProfileName = "Edge-1"
        )
        assertEquals("VPN Protected", connTitle)
        assertTrue(connSub.contains("Edge-1"))

        val ctx: Context = ApplicationProvider.getApplicationContext()
        VpnStatusWidgetProvider.handleToggleInternal(ctx, VpnToggleActivity.SOURCE_WIDGET)
    }

    @Test
    fun bootReceiverHandlesEmptyProfilesAndPermissionStates() {
        val emptySettings = VpnSettings(
            profiles = emptyList(),
            autoConnectOnBoot = true,
            adBlockOnlyMode = false
        )
        assertFalse(VpnBootReceiver.shouldAutoStartOnBoot(emptySettings, vpnPermissionGranted = true))

        val adBlockSettings = emptySettings.copy(adBlockOnlyMode = true)
        assertFalse(VpnBootReceiver.shouldAutoStartOnBoot(adBlockSettings, vpnPermissionGranted = false))
        assertTrue(VpnBootReceiver.shouldAutoStartOnBoot(adBlockSettings, vpnPermissionGranted = true))
    }

    @Test
    fun allPendingIntentsInMainSourcesSpecifyFlagImmutable() {
        val root = File(System.getProperty("opsdeck.projectDir") ?: return)
        val pendingRegex = Regex("""PendingIntent\.(?:getActivity|getBroadcast|getService|getForegroundService)\s*\(""")
        val missing = mutableListOf<String>()
        File(root, "app/src/main").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val text = file.readText(Charsets.UTF_8)
                pendingRegex.findAll(text).forEach { m ->
                    val window = text.substring(m.range.first, minOf(text.length, m.range.first + 450))
                    if (!window.contains("FLAG_IMMUTABLE")) {
                        missing += "${file.relativeTo(root).path}: ${window.take(60)}"
                    }
                }
            }
        assertTrue("PendingIntent calls missing FLAG_IMMUTABLE: $missing", missing.isEmpty())
    }
}
