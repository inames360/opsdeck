package com.opsdeck.app.model

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The phone's secure storage does not answer when the app starts, and does a little later. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecureStorageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val real: SharedPreferences = context.getSharedPreferences("real_secure_storage", Context.MODE_PRIVATE)
    private val opened = SecureStorage::class.java.getDeclaredField("opened").apply { isAccessible = true }

    @Before
    fun startWithoutKeystore() {
        SecureStorage.open(context)
        opened.set(null, SecureStorage.createWithRetry(context, isTestEnvironment = false) { throw IOException("busy") })
        VpnSettingsStore.forget()
        SshLoginStore.forget()
        CloudAccountStore.forget()
    }

    @After
    fun tearDown() {
        opened.set(null, null)
        SecureStorage.open(context)
        VpnSettingsStore.forget()
        SshLoginStore.forget()
        CloudAccountStore.forget()
    }

    @Test
    fun `saved servers, logins and accounts are back without a new start of the app`() {
        val saved = VpnSettings(profiles = listOf(VpnProfile(id = "mine", name = "Mine", vlessUri = "vless://a@example.org:443")), tunMtu = 1400)
        real.edit().putBoolean("vpn_builtin_9_seeded", true)
            .putString(VpnSettingsStore.KEY, FleetDataRepository.gson.toJson(saved))
            .putString("host_ssh_overrides_json", """{"web":{"authMode":"PASSWORD_ONLY","password":"p"}}""")
            .putString("tailscale_api_settings_json", """{"tailnet":"example.org","apiKey":"k"}""")
            .putString("ssh_password", "secret").commit()
        val prefs = SecurityPreferences(context)
        assertTrue(prefs.areSecretsUnreadable())
        assertTrue(prefs.loadVpnSettings().profiles.none { it.id == "mine" })
        assertTrue(prefs.loadHostSshOverrides().isEmpty())
        assertFalse(prefs.loadTailscaleApiSettings().isConfigured)

        assertFalse(SecureStorage.retry(context) { throw IOException("still busy") })
        assertTrue(SecurityPreferences.isSecretWriteBlocked)
        assertTrue(SecureStorage.retry(context) { real })

        assertFalse(SecurityPreferences.isSecretWriteBlocked)
        assertFalse(SecurityPreferences.isPlaintextFallbackActive)
        assertEquals(listOf("mine"), prefs.loadVpnSettings().profiles.map { it.id })
        // A change now is made to the real settings, not to the defaults from before
        assertEquals(1400, prefs.updateVpnSettings { it.copy(allowLanProxy = true) }.tunMtu)
        assertEquals(setOf("web"), prefs.loadHostSshOverrides().keys)
        assertEquals("k", prefs.loadTailscaleApiSettings().apiKey)
        assertEquals("secret", prefs.sshPassword)
    }

    @Test
    fun `nothing secret is saved while the storage does not answer`() {
        val prefs = SecurityPreferences(context)
        prefs.sshPassword = "secret"
        assertEquals("", prefs.sshPassword)
        assertFalse(prefs.setNewPin("2468"))
        assertFalse(prefs.saveHostSshOverride("web", HostSshOverride(authMode = HostSshAuthMode.PASSWORD_ONLY, password = "p")))
        assertTrue(SecureStorage.retry(context) { real })
        assertTrue(prefs.setNewPin("2468"))
        assertTrue(prefs.verifyPin("2468"))
        assertNull(context.getSharedPreferences("opsdeck_sec_fallback", Context.MODE_PRIVATE).getString("ssh_password", null))
        prefs.resetPinToDefault()
    }

    @Test
    fun `the catalog moves out of the encrypted storage, and the old copy stays`() {
        real.edit().putString(AppCatalog.KEY_DNS_DOMAIN, "example.org").commit()
        val prefs = SecurityPreferences(context)
        assertNull("not known yet, and not saved as empty", prefs.getConfigValue(AppCatalog.KEY_DNS_DOMAIN))
        assertTrue(SecureStorage.retry(context) { real })
        assertEquals("example.org", prefs.getConfigValue(AppCatalog.KEY_DNS_DOMAIN))
        prefs.putConfigValue(AppCatalog.KEY_DNS_DOMAIN, "example.net")
        assertEquals("example.net", prefs.getConfigValue(AppCatalog.KEY_DNS_DOMAIN))
        assertEquals("example.org", real.getString(AppCatalog.KEY_DNS_DOMAIN, null))
    }
}
