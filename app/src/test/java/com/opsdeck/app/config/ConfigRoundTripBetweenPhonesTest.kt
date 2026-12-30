package com.opsdeck.app.config

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.domain.HostStartupCommandPolicy
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.CloudReIpSettings
import com.opsdeck.app.model.OciRegionAccount
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.TailscaleApiSettings
import com.opsdeck.app.vpn.CustomPerAppPreset
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Moves a configuration from one phone (A) to another (B); both are this device, rewritten in between. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConfigRoundTripBetweenPhonesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs: SecurityPreferences get() = AppContainer.get(context).securityPreferences
    private val password = "test-password"

    private fun link(host: String, name: String = host) =
        "vless://11111111-1111-1111-1111-111111111111@$host:443?encryption=none&security=tls&sni=$host&type=tcp#$name"

    private fun server(id: String, host: String) = VpnProfile(id = id, name = "Server $id", vlessUri = link(host))

    @Before
    @After
    fun reset() {
        prefs.saveVpnSettings(VpnSettings())
        prefs.saveTailscaleApiSettings(TailscaleApiSettings())
        prefs.saveCloudReIpSettings(CloudReIpSettings())
        prefs.sshPassword = ""
        prefs.cloudflareZoneId = ""
        prefs.isLockEnabled = false
        prefs.hostStartupCommandsJson = ""
    }

    private fun export(withSecrets: Boolean = true): String = ConfigExporter.export(
        context,
        if (withSecrets) ConfigExporter.Options(ConfigExporter.SecretsMode.ENCRYPTED, password) else ConfigExporter.Options()
    )

    private fun plan(json: String) = ConfigImporter.prepare(json, password)

    private fun import(json: String, mode: ImportMode, vararg sections: ConfigSection): ImportSummary {
        val plan = plan(json)
        val chosen = if (sections.isEmpty()) plan.availableSections else sections.toList()
        return ConfigImporter.apply(context, plan, chosen.associateWith { mode })
    }

    private fun previewVpn(json: String, mode: ImportMode): SectionPreview =
        ConfigImporter.preview(context, plan(json), mapOf(ConfigSection.VPN to mode)).sections.first { it.section == ConfigSection.VPN }

    @Test
    fun `credentials missing in the file stay on the phone in both modes`() {
        val fromEmptyPhone = export()
        listOf(ImportMode.MERGE, ImportMode.REPLACE).forEach { mode ->
            prefs.sshPassword = "device-password"
            prefs.saveTailscaleApiSettings(TailscaleApiSettings(tailnet = "example.net", oauthClientId = "id", oauthClientSecret = "secret", apiKey = "key"))
            import(fromEmptyPhone, mode)
            assertEquals(mode.name, "device-password", prefs.sshPassword)
            assertEquals(mode.name, "secret", prefs.loadTailscaleApiSettings().oauthClientSecret)
            assertEquals(mode.name, "key", prefs.loadTailscaleApiSettings().apiKey)
        }
    }

    @Test
    fun `merge does not blank out filled-in fields`() {
        val fromEmptyPhone = export()
        prefs.cloudflareZoneId = "zone-1"
        prefs.saveTailscaleApiSettings(TailscaleApiSettings(tailnet = "example.net", oauthClientId = "id"))
        import(fromEmptyPhone, ImportMode.MERGE)
        assertEquals("zone-1", prefs.cloudflareZoneId)
        assertEquals("example.net", prefs.loadTailscaleApiSettings().tailnet)
        assertEquals("id", prefs.loadTailscaleApiSettings().oauthClientId)
    }

    @Test
    fun `an OCI account without its key in the file keeps the key saved here`() {
        prefs.saveCloudReIpSettings(CloudReIpSettings(ociAccounts = mapOf("r1" to OciRegionAccount(region = "r1", privateKeyPem = ""))))
        val file = export()
        prefs.saveCloudReIpSettings(CloudReIpSettings(ociAccounts = mapOf("r1" to OciRegionAccount(region = "r1", privateKeyPem = "device-pem"))))
        import(file, ImportMode.REPLACE, ConfigSection.CLOUD_RE_IP)
        assertEquals("device-pem", prefs.loadCloudReIpSettings().ociAccounts.getValue("r1").privateKeyPem)
    }

    @Test
    fun `the same server from another phone is not added twice`() {
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(server("a1", "one.example.net"), server("a2", "two.example.net")), activeProfileId = "a1"))
        val fromPhoneA = export()
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(server("b1", "one.example.net"), server("b9", "nine.example.net")), activeProfileId = "b9"))

        val preview = previewVpn(fromPhoneA, ImportMode.MERGE)
        assertEquals(listOf("Server a2"), preview.added)
        assertTrue(preview.removed.isEmpty())

        import(fromPhoneA, ImportMode.MERGE, ConfigSection.VPN)
        val result = prefs.loadVpnSettings()
        assertEquals(setOf("b1", "b9", "a2"), result.profiles.map { it.id }.toSet())
        assertEquals("the file's choice, under this phone's id", "b1", result.activeProfileId)
        // A second import of the same file changes nothing
        import(fromPhoneA, ImportMode.MERGE, ConfigSection.VPN)
        assertEquals(result.profiles.map { it.id }, prefs.loadVpnSettings().profiles.map { it.id })
    }

    @Test
    fun `merge joins the site lists and the file decides conflicts`() {
        prefs.saveVpnSettings(
            VpnSettings(
                customBlockedDomains = listOf("x.example.net", "both.example.net"), customAllowedDomains = listOf("y.example.net"),
                customPerAppPresets = listOf(CustomPerAppPreset("p1", "File", packages = listOf("a.b")))
            )
        )
        val file = export()
        prefs.saveVpnSettings(
            VpnSettings(
                customBlockedDomains = listOf("mine.example.net"), customAllowedDomains = listOf("x.example.net", "ok.example.net"),
                customPerAppPresets = listOf(CustomPerAppPreset("p1", "Old", packages = listOf("a.b")), CustomPerAppPreset("p2", "Mine", packages = listOf("c.d")))
            )
        )
        import(file, ImportMode.MERGE, ConfigSection.VPN)
        val s = prefs.loadVpnSettings()
        assertEquals(listOf("mine.example.net", "x.example.net", "both.example.net"), s.customBlockedDomains)
        assertEquals(listOf("ok.example.net", "y.example.net"), s.customAllowedDomains)
        assertEquals(setOf("Mine", "File"), s.customPerAppPresets.map { it.name }.toSet())
    }

    @Test
    fun `a file without links says which servers it cannot restore`() {
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(server("a1", "one.example.net")), activeProfileId = "a1"))
        val plain = export(withSecrets = false)
        assertFalse("one.example.net#" in plain || "11111111-1111" in plain)
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(server("b1", "b.example.net"), server("b2", "c.example.net")), activeProfileId = "b2"))

        val preview = previewVpn(plain, ImportMode.MERGE)
        assertEquals(listOf("Server a1"), preview.skippedServers)
        assertTrue(preview.added.isEmpty())

        val summary = import(plain, ImportMode.MERGE, ConfigSection.VPN)
        assertTrue(summary.isIncomplete)
        assertTrue("Server a1" in summary.describe())
        assertEquals("the selected server stays selected", "b2", prefs.loadVpnSettings().activeProfileId)
        assertFalse(import(export(), ImportMode.MERGE, ConfigSection.VPN).isIncomplete)
    }

    @Test
    fun `the preview names changed VPN settings and warns about lower protection`() {
        prefs.saveVpnSettings(VpnSettings(allowLanProxy = true, customBlockedDomains = listOf("x.example.net")))
        val file = export()
        prefs.saveVpnSettings(VpnSettings())
        prefs.isLockEnabled = true
        val preview = ConfigImporter.preview(context, plan(file), plan(file).defaultModes()).sections.associateBy { it.section }
        val vpn = preview.getValue(ConfigSection.VPN)
        assertEquals(setOf("LAN sharing", "blocked sites"), vpn.changedFields.toSet())
        assertEquals(1, vpn.warnings.size)
        assertEquals(1, preview.getValue(ConfigSection.SECURITY).warnings.size)
    }

    private fun startupWarnings(file: String, mode: ImportMode = ImportMode.MERGE): List<String> =
        ConfigImporter.preview(context, plan(file), mapOf(ConfigSection.SSH_STARTUP_COMMANDS to mode))
            .sections.first { it.section == ConfigSection.SSH_STARTUP_COMMANDS }.warnings

    private fun saveStartupCommands(vararg commands: Pair<String, String>) {
        prefs.hostStartupCommandsJson = HostStartupCommandPolicy.encode(mapOf(*commands))
    }

    @Test
    fun `the preview shows each new or changed startup command`() {
        saveStartupCommands("alpha" to "htop", "beta" to "tmux new -A -s main", "gamma" to "uptime")
        val file = export()
        assertTrue("nothing changes on the same phone", startupWarnings(file).isEmpty())
        saveStartupCommands("alpha" to "htop", "beta" to "ls")
        val expected = listOf(
            "Runs on beta each time its terminal opens: tmux new -A -s main",
            "Runs on gamma each time its terminal opens: uptime"
        )
        listOf(ImportMode.MERGE, ImportMode.REPLACE).forEach { mode -> assertEquals(mode.name, expected, startupWarnings(file, mode).sorted()) }
        assertTrue("a skipped section changes nothing", startupWarnings(file, ImportMode.SKIP).isEmpty())
    }

    @Test
    fun `a startup command cannot hide its end in the preview`() {
        saveStartupCommands("alpha" to "htop" + " ".repeat(400) + "; reboot \u202Etxt", "beta" to "echo " + "a".repeat(400))
        val file = export()
        saveStartupCommands()
        val warnings = startupWarnings(file).sorted()
        assertEquals("Runs on alpha each time its terminal opens: htop ; reboot \\u202etxt", warnings[0])
        assertTrue(warnings[1], warnings[1].endsWith("… (105 more characters)"))
    }

    @Test
    fun `many startup commands end in a count`() {
        saveStartupCommands(*Array(13) { "host$it" to "uptime" })
        val file = export()
        saveStartupCommands()
        val warnings = startupWarnings(file)
        assertEquals(11, warnings.size)
        assertEquals("Adds or changes 3 more startup commands", warnings.last())
    }

    @Test
    fun `a VPN setting of the wrong type is an error, not a silent loss`() {
        val broken = ConfigExporter.sectionTree(ConfigDeviceBridge(context).exportSection(ConfigSection.VPN)).asJsonObject
        broken.getAsJsonObject("settings").addProperty("tunMtu", "wide")
        val error = assertThrows(ConfigFormatException::class.java) { ConfigImporter.validateSection(ConfigSection.VPN, broken) }
        assertTrue(error.message.orEmpty(), "tunMtu" in error.message.orEmpty())
    }

    @Test
    fun `nothing asks for a reconnect while the VPN is off`() {
        prefs.saveVpnSettings(VpnSettings(customBlockedDomains = listOf("x.example.net")))
        val file = export()
        prefs.saveVpnSettings(VpnSettings())
        assertFalse(import(file, ImportMode.MERGE, ConfigSection.VPN).messages.any { "Reconnect" in it })
        assertNull(plan(export(withSecrets = false)).secrets)
    }
}
