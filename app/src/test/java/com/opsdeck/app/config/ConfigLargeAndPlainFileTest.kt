package com.opsdeck.app.config

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Exports with many servers, and plain exports that name servers without their links. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConfigLargeAndPlainFileTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val prefs: SecurityPreferences get() = AppContainer.get(ctx).securityPreferences
    private val password = "test-password"

    private fun server(id: String, extra: String = "") = VpnProfile(
        id = id, name = "Server $id",
        vlessUri = "vless://11111111-2222-3333-4444-555555555555@$id.example.net:443?encryption=none&security=tls&sni=$id.example.net&type=tcp$extra#$id"
    )

    private fun export(encrypted: Boolean) =
        ConfigExporter.export(ctx, if (encrypted) ConfigExporter.Options(ConfigExporter.SecretsMode.ENCRYPTED, password) else ConfigExporter.Options())

    private fun import(json: String, mode: ImportMode, password: String? = null) =
        ConfigImporter.apply(ctx, ConfigImporter.prepare(json, password), mapOf(ConfigSection.VPN to mode))

    @Before
    @After
    fun reset() = prefs.saveVpnSettings(VpnSettings())

    @Test
    fun `an encrypted export with a thousand servers can be imported`() {
        val servers = (1..1000).map { server("s$it", extra = "&path=%2F" + "p".repeat(250)) }
        prefs.saveVpnSettings(VpnSettings(profiles = servers, activeProfileId = "s1"))
        val file = export(encrypted = true)
        prefs.saveVpnSettings(VpnSettings())
        import(file, ImportMode.REPLACE, password)
        assertEquals(servers.map { it.vlessUri }, prefs.loadVpnSettings().profiles.map { it.vlessUri })
    }

    @Test
    fun `replacing with a plain file keeps the servers of this phone`() {
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(server("a1")), activeProfileId = "a1", tunMtu = 1280))
        val plain = export(encrypted = false)
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(server("b1"), server("b2")), activeProfileId = "b2", tunMtu = 1400))

        val preview = ConfigImporter.preview(ctx, ConfigImporter.prepare(plain, null), mapOf(ConfigSection.VPN to ImportMode.REPLACE))
            .sections.first { it.section == ConfigSection.VPN }
        assertEquals(emptyList<String>(), preview.removed)
        assertEquals(listOf("Server a1"), preview.skippedServers)

        import(plain, ImportMode.REPLACE)
        val after = prefs.loadVpnSettings()
        assertEquals(listOf("b1", "b2"), after.profiles.map { it.id })
        assertEquals("b2", after.activeProfileId)
        assertEquals("the other settings are replaced", 1280, after.tunMtu)
    }

    @Test
    fun `logins and tokens in list addresses are only in the encrypted part`() {
        val private = listOf("https://user:SECRETLOGIN@lists.example.net/a.txt", "https://lists.example.net/b.txt?token=SECRETTOKEN")
        val public = "https://lists.example.net/c.txt?format=hosts"
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(server("a1")), activeProfileId = "a1", customAdBlockListUrls = private + public))
        val plain = export(encrypted = false)
        val encrypted = export(encrypted = true)
        listOf(plain, encrypted).forEach { assertFalse("SECRET" in it); assertTrue("c.txt" in it) }

        import(plain, ImportMode.REPLACE)
        assertEquals("a plain file does not take them away", (private + public).toSet(), prefs.loadVpnSettings().customAdBlockListUrls.toSet())

        listOf(ImportMode.MERGE, ImportMode.REPLACE).forEach { mode ->
            prefs.saveVpnSettings(VpnSettings())
            import(encrypted, mode, password)
            assertEquals("$mode", (private + public).toSet(), prefs.loadVpnSettings().customAdBlockListUrls.toSet())
        }
    }
}
