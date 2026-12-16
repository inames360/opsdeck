package com.opsdeck.app.config

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.work.FleetSyncWorker
import com.opsdeck.app.work.FleetWorkScheduler
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 1.0.0-rc.4 C2/C4/C5/C6/C8: config import side effects and normalization. */
@RunWith(RobolectricTestRunner::class)
class Rc4ConfigImportTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
    }

    private fun doc(sections: String) = """
        {
          "format": "opsdeck-config",
          "schemaVersion": 2,
          "sections": { $sections }
        }
    """.trimIndent()

    private fun import(json: String): ImportSummary {
        val plan = ConfigImporter.prepare(json, password = null)
        return ConfigImporter.apply(ctx, plan, plan.availableSections.associateWith { ImportMode.REPLACE })
    }

    @Test
    fun `UI-only and VPN-only imports keep SSH sessions, SSH imports reset them`() {
        val before = SshConnectionManager.generation
        import(doc(""""ui": { "version": 1, "data": { "themeMode": "DARK", "liveRefreshSeconds": 60, "terminalFontSizeSp": 15 } }"""))
        import(doc(""""vpn": { "version": 1, "data": { "settings": { "lowPowerBatteryMode": true } } }"""))
        assertEquals("non-SSH imports must not tear down SSH sessions", before, SshConnectionManager.generation)

        import(doc(""""ssh.settings": { "version": 1, "data": { "routingMode": "dual", "idleTimeoutMinutes": 30 } }"""))
        assertNotEquals("SSH settings import resets sessions", before, SshConnectionManager.generation)
    }

    @Test
    fun `VPN enum values are normalized case-insensitively`() {
        val summary = import(
            doc(
                """"vpn": { "version": 1, "data": { "settings": {
                    "tunnelMode": "proxy_only", "defaultRoutingMode": "bypass-lan-and-cn",
                    "perAppMode": "Only_Selected", "switchRule": "auto_best_ms" } } }"""
            )
        )
        val s = AppContainer.get(ctx).securityPreferences.loadVpnSettings()
        assertEquals(VpnTunnelMode.PROXY_ONLY, s.tunnelMode)
        assertEquals(VpnRoutingMode.BYPASS_LAN_AND_CN, s.defaultRoutingMode)
        assertEquals(PerAppProxyMode.ONLY_SELECTED, s.perAppMode)
        assertEquals(VpnServerSwitchRule.AUTO_BEST_MS, s.switchRule)
        assertTrue(summary.messages.none { it.contains("not recognized") })
    }

    @Test
    fun `unknown VPN enum value produces an import warning`() {
        val plan = ConfigImporter.prepare(doc(""""vpn": { "version": 1, "data": { "settings": { "tunnelMode": "warp_drive" } } }"""), password = null)
        assertTrue(plan.warnings.toString(), plan.warnings.any { it.contains("tunnelMode") && it.contains("warp_drive") })
    }

    @Test
    fun `core enum lists match the app enums`() {
        val expected = mapOf(
            "tunnelMode" to VpnTunnelMode.entries.map { it.name },
            "defaultRoutingMode" to VpnRoutingMode.entries.map { it.name },
            "perAppMode" to PerAppProxyMode.entries.map { it.name },
            "switchRule" to VpnServerSwitchRule.entries.map { it.name }
        )
        assertEquals(expected, SectionMigrations.VPN_SETTINGS_ENUMS.mapValues { it.value.first })
        val defaults = VpnSettings()
        assertEquals(defaults.tunnelMode.name, SectionMigrations.VPN_SETTINGS_ENUMS.getValue("tunnelMode").second)
        assertEquals(defaults.switchRule.name, SectionMigrations.VPN_SETTINGS_ENUMS.getValue("switchRule").second)
    }

    @Test
    fun `out of range MTU falls back to the documented 1400`() {
        val prefs = AppContainer.get(ctx).securityPreferences
        assertEquals(1400, prefs.sanitizeDecodedVpnSettings(VpnSettings(tunMtu = 9000)).tunMtu)
        assertEquals(1500, prefs.sanitizeDecodedVpnSettings(VpnSettings(tunMtu = 1500)).tunMtu)
    }

    @Test
    fun `import that turns on low power reschedules periodic fleet sync`() {
        val prefs = AppContainer.get(ctx).securityPreferences
        prefs.saveVpnSettings(VpnSettings(lowPowerBatteryMode = false))
        FleetWorkScheduler.schedulePeriodicFleetSync(ctx, intervalMinutes = 15L)
        fun interval(): Long? = WorkManager.getInstance(ctx)
            .getWorkInfosForUniqueWork(FleetSyncWorker.UNIQUE_PERIODIC_WORK_NAME).get()
            .firstOrNull { !it.state.isFinished }?.periodicityInfo?.repeatIntervalMillis
        assertEquals(TimeUnit.MINUTES.toMillis(15), interval())

        import(doc(""""vpn": { "version": 1, "data": { "settings": { "lowPowerBatteryMode": true } } }"""))
        assertTrue(prefs.loadVpnSettings().lowPowerBatteryMode)
        assertEquals(TimeUnit.MINUTES.toMillis(com.opsdeck.app.work.FleetSyncBatteryPolicy.LOW_POWER_MIN_INTERVAL_MINUTES), interval())
    }

    @Test
    fun `missing seed asset is looked up once per process`() {
        val prop = System.getProperty(AppCatalog.TEST_CATALOG_PROPERTY)
        try {
            System.clearProperty(AppCatalog.TEST_CATALOG_PROPERTY)
            AppContainer.get(ctx)
            AppCatalog.attach(ctx)
            BuiltInSeed.resetForTests()
            repeat(5) {
                assertTrue(com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES.isEmpty())
                assertTrue(BuiltInSeed.readSeed(ctx) == null)
            }
            assertEquals(1, BuiltInSeed.missingSeedLookups.get())
        } finally {
            if (prop != null) System.setProperty(AppCatalog.TEST_CATALOG_PROPERTY, prop)
            BuiltInSeed.resetForTests()
        }
    }
}
