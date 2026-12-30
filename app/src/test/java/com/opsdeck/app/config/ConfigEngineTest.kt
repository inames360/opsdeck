package com.opsdeck.app.config

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.CloudReIpSettings
import com.opsdeck.app.model.FleetDataRepository
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.GcpCloudAccount
import com.opsdeck.app.model.HostSshAuthMode
import com.opsdeck.app.model.HostSshOverride
import com.opsdeck.app.model.OciRegionAccount
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.SshAdHocBookmarkStore
import com.opsdeck.app.model.SshQuickConnectTarget
import com.opsdeck.app.model.SshSnippetStore
import com.opsdeck.app.model.TailscaleApiSettings
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConfigEngineTest {

    private lateinit var ctx: Context
    private lateinit var prefs: SecurityPreferences

    @Before
    fun setUp() {
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        ctx = ApplicationProvider.getApplicationContext()
        prefs = AppContainer.get(ctx).securityPreferences
        prefs.invalidateCaches()
        ConfigImporter.afterSectionHookForTests = null
    }

    @After
    fun tearDown() {
        ConfigImporter.afterSectionHookForTests = null
        // Leave no fake credentials behind in process-wide singletons used by later test classes
        wipeDevice()
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        prefs.invalidateCaches()
    }

    // ---------- fixtures (fake data only) ----------
    // A real (generated) key: imported global SSH keys are validated, a fake PEM would make the import roll back
    private val pemKey: String = TEST_KEY

    private fun populateDevice() {
        prefs.sshPrivateKey = pemKey
        prefs.sshPassword = "test-ssh-password"
        prefs.sshKeyPassphrase = "test-passphrase"
        prefs.routingMode = "public"
        prefs.sshIdleTimeoutMinutes = 60
        prefs.cloudflareApiToken = "test-cf-token"
        prefs.cloudflareZoneId = "test-zone"
        prefs.strictHostKeyChecking = true
        prefs.addKnownHostEntry("[alpha.opsdeck-node]:22 ssh-ed25519 AAAATEST1")
        prefs.addKnownHostEntry("[beta.opsdeck-node]:2222 ssh-rsa AAAATEST2")
        prefs.saveHostSshOverride("custom-a", HostSshOverride(HostSshAuthMode.KEY_AND_PASSWORD, password = "host-pw", privateKey = pemKey, keyPassphrase = "hp"))
        FleetDataRepository.saveCustomNode(
            ctx,
            FleetNode(
                hostname = "custom-a", tailscaleIp = "100.64.9.1", publicIp = "203.0.113.50", oraclePrivateIp = "10.9.9.9",
                region = "custom-region", architecture = "aarch64", kernel = "6.1", roles = listOf("web", "db"),
                sshPort = 2022, sshUser = "ops", provider = "hetzner", notes = "fake node",
                sshAuthMode = HostSshAuthMode.KEY_AND_PASSWORD.storageKey
            )
        )
        prefs.adHocSshBookmarksJson = SshAdHocBookmarkStore.encode(
            listOf(SshQuickConnectTarget("root", "198.51.100.7", 22), SshQuickConnectTarget("pi", "192.0.2.9", 2222))
        )
        prefs.hostStartupCommandsJson = """{"custom-a":"htop","mike":"__disabled__"}"""
        SshSnippetStore.addCustom(ctx, "Disk", "df -h", "space")
        SshSnippetStore.addCustom(ctx, "Wipe tmp", "rm -rf /tmp/x", "")
        prefs.updateVpnSettings { s ->
            s.copy(
                profiles = listOf(
                    VpnProfile("p-test-1", "Test One", "vless://11111111-2222-3333-4444-555555555555@vpn1.example.com:443?security=tls#1", nodeHostname = "custom-a", countryCode = "DE"),
                    VpnProfile("p-test-2", "Test Two", "trojan://secretpass@vpn2.example.com:8443#2", routingModeOverride = VpnRoutingMode.entries.last(), adBlockOverride = false, cdnAddressOverride = "104.16.0.1", cdnPortOverride = 2053)
                ),
                activeProfileId = "p-test-2",
                adBlockEnabled = false,
                customBlockedDomains = listOf("ads.example.com"),
                selectedAppPackages = listOf("com.example.app"),
                tunMtu = 1280
            )
        }
        prefs.saveCloudReIpSettings(
            CloudReIpSettings(
                ociAccounts = mapOf(
                    "eu-frankfurt-1" to OciRegionAccount("eu-frankfurt-1", "ocid1.tenancy.oc1..exampleexample", "ocid1.user.oc1..exampleexample", "aa:bb", pemKey, "")
                ),
                gcpAccount = GcpCloudAccount(serviceAccountJson = """{"type":"service_account","private_key":"TEST"}""", zone = "europe-west1-b", instanceName = "test-vm")
            )
        )
        prefs.saveTailscaleApiSettings(TailscaleApiSettings(tailnet = "example.org", oauthClientId = "cid", oauthClientSecret = "csecret", apiKey = "tskey-api-test"))
        prefs.isLockEnabled = false
        prefs.autoLockTimeoutSeconds = 300
        prefs.updatePin("1234", "908172")
        prefs.periodicSyncEnabled = false
        prefs.periodicSyncIntervalMinutes = 45
        prefs.periodicSyncWifiOnly = true
        prefs.backgroundNotificationsEnabled = false
        prefs.themeMode = "DARK"
        prefs.liveRefreshSeconds = 900
        prefs.terminalFontSizeSp = 15
    }

    private fun wipeDevice() {
        prefs.rawPrefs().edit().clear().commit()
        ctx.getSharedPreferences(SshSnippetStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.TELEMETRY, Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
        prefs.invalidateCaches()
        AppCatalog.reload(ctx)
    }

    private fun sectionsOf(json: String): JsonObject = JsonParser.parseString(json).asJsonObject.getAsJsonObject("sections")

    private fun importAll(raw: String, password: String?, mode: ImportMode = ImportMode.REPLACE): ImportSummary {
        val plan = ConfigImporter.prepare(raw, password)
        return ConfigImporter.apply(ctx, plan, plan.availableSections.associateWith { mode })
    }

    private fun rawState(): Map<String, Any?> =
        HashMap(prefs.rawPrefs().all).also { it.remove(ConfigDeviceBridge.KEY_LAST_IMPORT) } +
            ctx.getSharedPreferences(SshSnippetStore.PREFS_NAME, Context.MODE_PRIVATE).all.mapKeys { "snippets/" + it.key } +
            ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).all.mapKeys { "nonsecret/" + it.key }

    // ---------- round trip ----------
    @Test
    fun roundTrip_everySectionAndAllSecretsSurviveExportWipeImport() {
        populateDevice()
        val before = ConfigExporter.export(ctx, ConfigExporter.Options(ConfigExporter.SecretsMode.ENCRYPTED, "round-trip-pw"))
        val beforeSecrets = AppContainer.get(ctx).let { ConfigDeviceBridge(ctx).exportSecrets() }

        wipeDevice()
        assertFalse(prefs.sshPassword == "test-ssh-password")

        val summary = importAll(before, "round-trip-pw")
        assertEquals(ConfigSection.entries.size, summary.applied.size)

        val after = ConfigExporter.export(ctx, ConfigExporter.Options(ConfigExporter.SecretsMode.NONE))
        val a = sectionsOf(before)
        val b = sectionsOf(after)
        ConfigSection.entries.forEach { s ->
            assertEquals("section ${s.key} differs after round trip", CanonicalJson.write(a.get(s.key)), CanonicalJson.write(b.get(s.key)))
        }
        assertEquals(beforeSecrets, ConfigDeviceBridge(ctx).exportSecrets())
        assertTrue(prefs.verifyPin("908172"))
        assertEquals("tskey-api-test", prefs.loadTailscaleApiSettings().apiKey)
        assertEquals("host-pw", prefs.getHostSshOverride("custom-a")?.password)
        assertEquals(2, SshSnippetStore.loadCustom(ctx).size)
    }

    @Test
    fun plainExport_containsNoSecrets() {
        populateDevice()
        val plain = ConfigExporter.export(ctx)
        listOf(pemKey.lines()[1], "test-ssh-password", "test-cf-token", "host-pw", "csecret", "tskey-api-test", "secretpass",
            "11111111-2222-3333-4444-555555555555", "\"private_key\"", "test-passphrase").forEach {
            assertFalse("plain export leaked $it", plain.contains(it))
        }
        assertFalse(JsonParser.parseString(plain).asJsonObject.has("secrets"))
    }

    @Test
    fun importWithoutSecrets_keepsDeviceCredentials() {
        populateDevice()
        val plain = ConfigExporter.export(ctx)
        prefs.themeMode = "LIGHT"
        importAll(plain, password = null)
        assertEquals("DARK", prefs.themeMode)
        assertEquals("test-ssh-password", prefs.sshPassword)
        assertEquals(2, prefs.loadVpnSettings().profiles.size) // URIs kept from the device
        assertEquals("host-pw", prefs.getHostSshOverride("custom-a")?.password)
    }

    @Test
    fun emptyApp_exportImportWorks() {
        val raw = ConfigExporter.export(ctx, ConfigExporter.Options(ConfigExporter.SecretsMode.ENCRYPTED, "empty-pass"))
        ConfigParser.parse(raw)
        importAll(raw, "empty-pass")
        assertEquals(CanonicalJson.write(sectionsOf(raw)), CanonicalJson.write(sectionsOf(ConfigExporter.export(ctx))))
    }

    // ---------- fixtures ----------
    @Test
    fun v1Fixture_importsThroughMigration() {
        val raw = javaClass.classLoader!!.getResource("config/v1-fixture.json")!!.readText()
        val plan = ConfigImporter.prepare(raw, null)
        assertEquals(listOf("v1 -> v2"), plan.migrations)
        ConfigImporter.apply(ctx, plan, plan.defaultModes())
        assertEquals("DARK", prefs.themeMode)
        val alpha = FleetDataRepository.loadSavedNodes(ctx).first { it.hostname == "alpha" }
        assertEquals("203.0.113.10", alpha.publicIp)
        assertEquals(2222, alpha.sshPort)
        assertTrue(SshSnippetStore.loadCustom(ctx).any { it.command == "df -h" })
        // node_alpha has no URI in the file nor on the device -> skipped, reported
        val export = JsonParser.parseString(ConfigExporter.export(ctx)).asJsonObject
        assertEquals("opaque", export.getAsJsonObject("extensions").getAsJsonObject("org.example.tool").get("note").asString)
    }

    @Test
    fun futureVersionFile_unknownFieldsAndSectionsAreReExportedUntouched() {
        populateDevice()
        val base = JsonParser.parseString(ConfigExporter.export(ctx)).asJsonObject
        val sections = base.getAsJsonObject("sections")
        val nodes = sections.getAsJsonObject("fleet.nodes").getAsJsonObject("data")
        val custom = nodes.getAsJsonArray("items").first { it.asJsonObject.get("hostname").asString == "custom-a" }.asJsonObject
        custom.addProperty("gpuModel", "future-gpu")
        nodes.addProperty("clusterPolicy", "spread")
        sections.getAsJsonObject("ui").addProperty("version", 3)
        sections.getAsJsonObject("ui").getAsJsonObject("data").addProperty("hologram", true)
        sections.add("robots.fleet", JsonObject().apply { addProperty("version", 1); add("data", JsonParser.parseString("""{"r":[1]}""")) })
        base.addProperty("schemaVersion", 5)
        base.addProperty("futureTopLevel", "x")
        base.add("extensions", JsonParser.parseString("""{"vendor.tool":{"a":1}}"""))
        base.remove("checksum")
        val env = ConfigParser.parse(base.toString(), verifyChecksum = false).envelope
        val raw = env.copy(checksum = env.computeChecksum()).toJson()

        val plan = ConfigImporter.prepare(raw, null)
        assertTrue(plan.warnings.any { it.contains("robots.fleet") })
        ConfigImporter.apply(ctx, plan, plan.defaultModes())

        val out = JsonParser.parseString(ConfigExporter.export(ctx)).asJsonObject
        val outSections = out.getAsJsonObject("sections")
        val outCustom = outSections.getAsJsonObject("fleet.nodes").getAsJsonObject("data").getAsJsonArray("items")
            .first { it.asJsonObject.get("hostname").asString == "custom-a" }.asJsonObject
        assertEquals("future-gpu", outCustom.get("gpuModel").asString)
        assertEquals("spread", outSections.getAsJsonObject("fleet.nodes").getAsJsonObject("data").get("clusterPolicy").asString)
        assertTrue(outSections.getAsJsonObject("ui").getAsJsonObject("data").get("hologram").asBoolean)
        assertEquals(JsonParser.parseString("""{"r":[1]}"""), outSections.getAsJsonObject("robots.fleet").get("data"))
        assertEquals("x", out.get("futureTopLevel").asString)
        assertEquals(1, out.getAsJsonObject("extensions").getAsJsonObject("vendor.tool").get("a").asInt)
    }

    // ---------- failure paths: no partial writes ----------
    @Test
    fun corruptedFile_isRejectedWithoutAnyWrite() {
        populateDevice()
        val good = ConfigExporter.export(ctx, ConfigExporter.Options(ConfigExporter.SecretsMode.ENCRYPTED, "abcdef-ghijk"))
        val state = rawState()
        val corruptions = listOf(
            good.substring(0, good.length / 2),
            good.replace("\"DARK\"", "\"LIGHT\""),
            good.replace("\"sections\"", "\"sectionz\""),
            good.replaceFirst("\"ciphertext\": \"", "\"ciphertext\": \"AAAA"),
            "\u0000\u0001garbage"
        )
        corruptions.forEach { bad ->
            assertThrows(Exception::class.java) { importAll(bad, "abcdef-ghijk") }
            assertEquals(state, rawState())
        }
        // Semantically invalid section (duplicate hostnames) also fails in validation
        val obj = JsonParser.parseString(good).asJsonObject
        val items = obj.getAsJsonObject("sections").getAsJsonObject("fleet.nodes").getAsJsonObject("data").getAsJsonArray("items")
        items.add(items[0].deepCopy())
        obj.remove("checksum")
        obj.remove("secrets")
        assertThrows(ConfigFormatException::class.java) { importAll(obj.toString(), null) }
        assertEquals(state, rawState())
    }

    @Test
    fun wrongPassword_rejectedWithoutWrites() {
        populateDevice()
        val raw = ConfigExporter.export(ctx, ConfigExporter.Options(ConfigExporter.SecretsMode.ENCRYPTED, "right-password"))
        val state = rawState()
        assertThrows(SecretsCodec.WrongPasswordException::class.java) { importAll(raw, "wrong-password") }
        assertThrows(PasswordRequiredException::class.java) { importAll(raw, null) }
        assertEquals(state, rawState())
    }

    @Test
    fun midImportFailure_rollsBackEverything() {
        populateDevice()
        val raw = ConfigExporter.export(ctx, ConfigExporter.Options(ConfigExporter.SecretsMode.ENCRYPTED, "rollback-pw"))
        wipeDevice()
        prefs.themeMode = "LIGHT"
        prefs.sshPassword = "pre-import"
        val state = rawState()
        var applied = 0
        ConfigImporter.afterSectionHookForTests = { applied++; if (applied == 6) throw IllegalStateException("disk full (simulated)") }
        val err = assertThrows(ImportFailedException::class.java) { importAll(raw, "rollback-pw") }
        assertTrue(err.message.orEmpty().contains("rolled back"))
        assertEquals(state, rawState())
        assertEquals("pre-import", prefs.sshPassword)
        assertEquals("LIGHT", prefs.themeMode)
    }

    // ---------- modes / preview ----------
    @Test
    fun mergeKeepsLocalItems_replaceDropsThem_previewWritesNothing() {
        populateDevice()
        val raw = ConfigExporter.export(ctx)
        SshSnippetStore.addCustom(ctx, "Local only", "uptime")
        FleetDataRepository.saveCustomNode(ctx, FleetNode(hostname = "local-only", publicIp = "192.0.2.77"))
        val state = rawState()

        val plan = ConfigImporter.prepare(raw, null)
        val preview = ConfigImporter.preview(ctx, plan, plan.availableSections.associateWith { ImportMode.REPLACE })
        assertEquals(state, rawState())
        val snip = preview.sections.first { it.section == ConfigSection.SSH_SNIPPETS }
        assertEquals(listOf("Local only"), snip.removed)
        assertTrue(preview.sections.first { it.section == ConfigSection.FLEET_NODES }.removed.contains("local-only"))

        val mergePreview = ConfigImporter.preview(ctx, plan, plan.defaultModes())
        assertTrue(mergePreview.sections.first { it.section == ConfigSection.SSH_SNIPPETS }.removed.isEmpty())

        ConfigImporter.apply(ctx, plan, plan.defaultModes())
        assertTrue(SshSnippetStore.loadCustom(ctx).any { it.name == "Local only" })
        assertTrue(FleetDataRepository.loadSavedNodes(ctx).any { it.hostname == "local-only" })

        ConfigImporter.apply(ctx, plan, mapOf(ConfigSection.SSH_SNIPPETS to ImportMode.REPLACE, ConfigSection.FLEET_NODES to ImportMode.REPLACE))
        assertFalse(SshSnippetStore.loadCustom(ctx).any { it.name == "Local only" })
        assertFalse(FleetDataRepository.loadSavedNodes(ctx).any { it.hostname == "local-only" })
    }

    @Test
    fun selectiveImport_touchesOnlyChosenSections() {
        populateDevice()
        val raw = ConfigExporter.export(ctx)
        prefs.themeMode = "LIGHT"
        prefs.routingMode = "tailscale"
        val plan = ConfigImporter.prepare(raw, null)
        ConfigImporter.apply(ctx, plan, mapOf(ConfigSection.UI to ImportMode.REPLACE))
        assertEquals("DARK", prefs.themeMode)
        assertEquals("tailscale", prefs.routingMode)
    }

    // ---------- scale ----------
    @Test
    fun largeFleet_roundTripsWithinLimits() {
        val nodes = (1..1500).map { i ->
            FleetNode(hostname = "node-$i", publicIp = "198.51.100.${i % 250}", tailscaleIp = "100.64.${i / 250}.${i % 250}", sshPort = 22, sshUser = "u$i", roles = listOf("r$i"))
        }
        prefs.customNodesJson = FleetDataRepository.gson.toJson(nodes)
        val start = System.currentTimeMillis()
        val raw = ConfigExporter.export(ctx)
        wipeDevice()
        importAll(raw, null)
        val elapsed = System.currentTimeMillis() - start
        assertTrue("took $elapsed ms", elapsed < 60_000)
        val again = ConfigExporter.export(ctx)
        assertEquals(CanonicalJson.write(sectionsOf(raw).get("fleet.nodes")), CanonicalJson.write(sectionsOf(again).get("fleet.nodes")))
        assertTrue(FleetDataRepository.loadSavedNodes(ctx).size >= 1500)
    }

    companion object {
        val TEST_KEY: String by lazy {
            java.io.ByteArrayOutputStream().also { out ->
                com.jcraft.jsch.KeyPair.genKeyPair(com.jcraft.jsch.JSch(), com.jcraft.jsch.KeyPair.RSA, 2048).writePrivateKey(out)
            }.toString(Charsets.UTF_8.name())
        }
    }
}
