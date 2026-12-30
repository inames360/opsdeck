package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.PersistedStoreRegistry
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.changedFrom
import java.lang.reflect.Modifier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A server test must not encrypt and save all servers again, and two writers must not undo each other. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VpnSettingsStoreTest {

    private val key = "xray_vpn_settings_json"
    private lateinit var prefs: SecurityPreferences

    @Before
    fun setUp() {
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        prefs = AppContainer.get(ApplicationProvider.getApplicationContext()).securityPreferences
        clear()
    }

    @After
    fun tearDown() {
        clear()
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
    }

    private fun clear() {
        prefs.rawPrefs().edit().clear().putBoolean("vpn_builtin_9_seeded", true).commit()
        ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
        prefs.invalidateCaches()
    }

    private fun server(id: String) = VpnProfile(id = id, name = id, vlessUri = "vless://$id")
    private fun stored() = prefs.rawPrefs().getString(key, null)
    private fun restart() = prefs.invalidateCaches()
    private fun tested(id: String, ms: Long, at: Long) = prefs.updateVpnSettings { s ->
        s.copy(profiles = s.profiles.map { if (it.id == id) it.copy(lastRealDelayMs = ms, lastDelayCheckedAtMs = at) else it })
    }

    @Test
    fun `a test result does not touch the encrypted settings`() {
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(server("a"), server("b")), activeProfileId = "a"))
        val before = stored()
        prefs.rawPrefs().edit().putString(key, "$before ").commit()
        val version = SecurityPreferences.vpnSettingsVersion.value
        tested("b", 42L, 1_000L)
        assertEquals("not written again", "$before ", stored())
        assertNotEquals("but the pages hear about it", version, SecurityPreferences.vpnSettingsVersion.value)
        restart()
        assertEquals(42L, prefs.loadVpnSettings().profiles[1].lastRealDelayMs)
        assertEquals(1_000L, prefs.loadVpnSettings().profiles[1].lastDelayCheckedAtMs)
        assertFalse("\"lastRealDelayMs\":42" in stored().orEmpty())
    }

    @Test
    fun `a change that changes nothing is not saved`() {
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(server("a"))))
        val version = SecurityPreferences.vpnSettingsVersion.value
        prefs.updateVpnSettings { it.copy(profiles = it.profiles.toList()) }
        assertEquals(version, SecurityPreferences.vpnSettingsVersion.value)
    }

    @Test
    fun `results saved by an older version are kept and move out with the next change`() {
        prefs.rawPrefs().edit().putString(
            key, """{"profiles":[{"id":"a","name":"A","vlessUri":"vless://a","lastRealDelayMs":77,"lastDelayCheckedAtMs":500}],"activeProfileId":"a"}"""
        ).commit()
        restart()
        assertEquals(77L, prefs.loadVpnSettings().profiles.single().lastRealDelayMs)
        prefs.updateVpnSettings { it.copy(tunMtu = 1280) }
        assertFalse("\"lastRealDelayMs\":77" in stored().orEmpty())
        restart()
        assertEquals(77L, prefs.loadVpnSettings().profiles.single().lastRealDelayMs)
        assertEquals(1280, prefs.loadVpnSettings().tunMtu)
    }

    @Test
    fun `a result does not count for a server with another link`() {
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(server("a"))))
        tested("a", 42L, 1_000L)
        prefs.rawPrefs().edit().putString(key, stored()?.replace("vless://a", "vless://z")).commit()
        restart()
        assertEquals(VpnServerSwitchEngine.DELAY_UNTESTED, prefs.loadVpnSettings().profiles.single().lastRealDelayMs)
    }

    @Test
    fun `a switch on the screen keeps what the service saved meanwhile`() {
        val shown = VpnSettings(profiles = listOf(server("a"), server("b")), activeProfileId = "a", switchRule = VpnServerSwitchRule.AUTO_BEST_MS)
        prefs.saveVpnSettings(shown)
        prefs.updateVpnSettings { it.copy(activeProfileId = "b") }
        tested("b", 30L, 2_000L)
        val saved = prefs.changeVpnSettings(base = shown, changed = shown.copy(lowPowerBatteryMode = false))
        assertEquals("b", saved.activeProfileId)
        assertFalse(saved.lowPowerBatteryMode)
        assertEquals(30L, saved.profiles[1].lastRealDelayMs)
        // The user renames a server that was tested meanwhile
        val renamed = prefs.changeVpnSettings(shown, shown.copy(profiles = shown.profiles.map { it.copy(name = "new ${it.name}") }))
        assertEquals(listOf("new a", "new b"), renamed.profiles.map { it.name })
        assertEquals(30L, renamed.profiles[1].lastRealDelayMs)
        restart()
        assertEquals(renamed, prefs.loadVpnSettings())
    }

    /** Each setting, one after the other: a change of the user counts, and a change of the service stays. */
    @Test
    fun `no setting is forgotten when two changes are put together`() {
        val base = VpnSettings()
        val fields = VpnSettings::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.onEach { it.isAccessible = true }
        assertTrue(fields.size > 40)
        for (field in fields) {
            val changed = base.copy()
            val now = field.get(base)
            field.set(changed, when (field.type) {
                Boolean::class.javaPrimitiveType -> !(now as Boolean)
                java.lang.Boolean::class.java -> !(now as Boolean)
                Int::class.javaPrimitiveType -> now as Int + 1
                Long::class.javaPrimitiveType -> now as Long + 1L
                String::class.java -> "${now}x"
                List::class.java -> when (field.name) {
                    "profiles" -> listOf(server("a"))
                    "customPerAppPresets" -> listOf(com.opsdeck.app.vpn.CustomPerAppPreset("p", "P"))
                    "trafficRoutes" -> listOf(com.opsdeck.app.vpn.TrafficRoute(com.opsdeck.app.vpn.TrafficKind.AI, "JP"))
                    "placeRoutes" -> emptyList<Any>()
                    else -> listOf("x")
                }
                else -> field.type.enumConstants.first { it != now }
            })
            assertNotEquals(field.name, base, changed)
            assertEquals("the user changed ${field.name}", changed, changed.changedFrom(base, onto = base.copy(tunMtu = base.tunMtu)))
            val other = if (field.name == "tunMtu") base.copy(allowLanProxy = true) else base.copy(tunMtu = 1280)
            val both = changed.changedFrom(base, onto = other)
            assertEquals("the user changed ${field.name}", field.get(changed), field.get(both))
            assertEquals("the service changed ${field.name}", changed, other.let { user ->
                val merged = user.changedFrom(base, onto = changed)
                if (field.name == "tunMtu") merged.copy(allowLanProxy = false) else merged.copy(tunMtu = base.tunMtu)
            })
        }
    }
}
