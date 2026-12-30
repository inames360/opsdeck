package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.PersistedStoreRegistry
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Saved data the app cannot read, completely or in part, must never be lost to the next save. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SavedDataSafetyTest {

    private lateinit var ctx: Context
    private lateinit var prefs: SecurityPreferences

    @Before
    fun setUp() {
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        SavedJson.resetForTests()
        ctx = ApplicationProvider.getApplicationContext()
        prefs = AppContainer.get(ctx).securityPreferences
        clear()
    }

    @After
    fun tearDown() {
        clear()
        SavedJson.resetForTests()
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
    }

    private fun clear() {
        prefs.rawPrefs().edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
        prefs.invalidateCaches()
    }

    private fun store(key: String, text: String) {
        prefs.rawPrefs().edit().putString(key, text).putBoolean("vpn_builtin_9_seeded", true).commit()
        prefs.invalidateCaches()
    }

    private fun stored(key: String): String? = prefs.rawPrefs().getString(key, null)

    @Test
    fun oneBrokenServerDoesNotCostTheOthers() {
        val text = """{"profiles":[
            {"id":"a","name":"Alpha","vlessUri":"vless://a","nodeHostname":"","countryCode":"JP"},
            {"id":"b","name":"Bravo","vlessUri":"vless://b","lastRealDelayMs":{"not":"a number"}},
            "not a server"
        ],"activeProfileId":"b","tunMtu":"wide","killSwitch":true}"""
        store("xray_vpn_settings_json", text)
        val settings = prefs.loadVpnSettings()
        assertEquals(listOf("a", "b"), settings.profiles.map { it.id })
        assertEquals("b", settings.activeProfileId)
        assertEquals("the kept text has everything", text, stored("xray_vpn_settings_json_broken"))
        assertEquals(setOf("VPN settings"), SavedJson.damaged.value)
        prefs.updateVpnSettings { it.copy(activeProfileId = "a") }
        prefs.invalidateCaches()
        assertEquals(listOf("a", "b"), prefs.loadVpnSettings().profiles.map { it.id })
        assertEquals("a", prefs.loadVpnSettings().activeProfileId)
        assertEquals(text, stored("xray_vpn_settings_json_broken"))
    }

    @Test
    fun anAutomaticSaveLeavesLostVpnSettingsAlone() {
        val text = """{"profiles":[{"id":"a","vlessUri":"vless://a""""
        store("xray_vpn_settings_json", text)
        assertTrue(prefs.loadVpnSettings().profiles.none { it.id == "a" })
        prefs.updateVpnSettings { it.copy(adBlockLastUpdatedMs = 5L) }
        assertEquals(text, stored("xray_vpn_settings_json"))
        assertEquals(text, stored("xray_vpn_settings_json_broken"))
        // The user starts again: the new server counts, and the old text is still there
        prefs.updateVpnSettings { it.copy(profiles = listOf(VpnProfile(id = "n", name = "New", vlessUri = "vless://n"))) }
        prefs.updateVpnSettings { it.copy(profiles = emptyList()) }
        prefs.invalidateCaches()
        assertTrue(prefs.loadVpnSettings().profiles.isEmpty())
        assertEquals(text, stored("xray_vpn_settings_json_broken"))
    }

    @Test
    fun aHealthyValueLeavesNoCopy() {
        prefs.rawPrefs().edit().putBoolean("vpn_builtin_9_seeded", true).commit()
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(VpnProfile(id = "a", name = "Alpha", vlessUri = "vless://a"))))
        prefs.invalidateCaches()
        assertEquals("a", prefs.loadVpnSettings().profiles.single().id)
        assertNull(stored("xray_vpn_settings_json_broken"))
        assertTrue(SavedJson.damaged.value.isEmpty())
    }

    @Test
    fun oneBrokenLoginDoesNotCostTheOthers() {
        val text = """{"alpha":{"authMode":"PASSWORD_ONLY","password":"one"},"bravo":["not a login"]}"""
        store("host_ssh_overrides_json", text)
        assertEquals(setOf("alpha"), prefs.loadHostSshOverrides().keys)
        assertTrue(prefs.saveHostSshOverride("charlie", HostSshOverride(HostSshAuthMode.PASSWORD_ONLY, password = "three")))
        prefs.invalidateCaches()
        assertEquals("one", prefs.getHostSshOverride("alpha")?.password)
        assertEquals("three", prefs.getHostSshOverride("charlie")?.password)
        assertEquals(text, stored("host_ssh_overrides_json_broken"))
    }

    @Test
    fun cloudAndTailscaleSettingsKeepTheirText() {
        store("cloud_reip_settings_json", "{\"ociAccounts\":")
        store("tailscale_api_settings_json", """{"tailnet":"example.org","apiKey":{"a":1}}""")
        assertEquals(CloudReIpSettings(), prefs.loadCloudReIpSettings())
        assertEquals("example.org", prefs.loadTailscaleApiSettings().tailnet)
        prefs.saveCloudReIpSettings(CloudReIpSettings())
        prefs.saveTailscaleApiSettings(TailscaleApiSettings(apiKey = "new"))
        assertEquals("{\"ociAccounts\":", stored("cloud_reip_settings_json_broken"))
        assertEquals("""{"tailnet":"example.org","apiKey":{"a":1}}""", stored("tailscale_api_settings_json_broken"))
    }

    @Test
    fun oneBrokenNodeDoesNotCostTheOthers() {
        FleetDataRepository.saveCustomNode(ctx, FleetNode(hostname = "alpha", publicIp = "198.51.100.1"))
        FleetDataRepository.saveCustomNode(ctx, FleetNode(hostname = "bravo", publicIp = "198.51.100.2"))
        val text = prefs.customNodesJson.dropLast(1) + ""","not a node"]"""
        prefs.customNodesJson = text
        FleetDataRepository.saveCustomNode(ctx, FleetNode(hostname = "charlie", publicIp = "198.51.100.3"))
        val names = FleetDataRepository.loadSavedNodes(ctx).map { it.hostname }
        assertTrue(names.toString(), names.containsAll(listOf("alpha", "bravo", "charlie")))
        assertFalse("the saved list is healthy again", prefs.customNodesJson.contains("not a node"))
        assertEquals(setOf("nodes"), SavedJson.damaged.value)
    }

    @Test
    fun aLostNodeListComesBackFromTheLastRefresh() {
        val alpha = FleetNode(hostname = "alpha", publicIp = "198.51.100.1")
        prefs.cachedNodesJson = FleetDataRepository.gson.toJson(listOf(alpha))
        prefs.customNodesJson = "[{\"hostname\":\"al"
        assertNotNull(FleetDataRepository.loadSavedNodes(ctx).find { it.hostname == "alpha" })
        FleetDataRepository.saveCustomNode(ctx, FleetNode(hostname = "bravo", publicIp = "198.51.100.2"))
        val names = FleetDataRepository.loadSavedNodes(ctx).map { it.hostname }
        assertTrue(names.toString(), names.containsAll(listOf("alpha", "bravo")))
    }

    @Test
    fun nodesFromAFileReplaceTheOnesWithTheirName() {
        FleetDataRepository.saveCustomNode(ctx, FleetNode(hostname = "alpha", publicIp = "198.51.100.1"))
        OwnNodes.importAll(
            ctx, listOf(FleetNode(hostname = "Alpha", publicIp = "198.51.100.9"), FleetNode(hostname = "bravo", publicIp = "198.51.100.2"))
        )
        val nodes = FleetDataRepository.loadSavedNodes(ctx).associateBy { it.hostname.lowercase() }
        assertEquals("198.51.100.9", nodes["alpha"]?.publicIp)
        assertEquals("198.51.100.2", nodes["bravo"]?.publicIp)
    }
}
