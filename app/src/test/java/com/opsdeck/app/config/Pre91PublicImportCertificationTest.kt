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
import com.opsdeck.app.ui.screens.shouldShowPublicImportOnboarding
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnSettings
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Pre91PublicImportCertificationTest {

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
        wipeDevice()
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        prefs.invalidateCaches()
    }

    private fun wipeDevice() {
        prefs.rawPrefs().edit().clear().commit()
        ctx.getSharedPreferences(SshSnippetStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.TELEMETRY, Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
        prefs.invalidateCaches()
        AppCatalog.reload(ctx)
    }

    private fun startFreshPublicInstall() {
        wipeDevice()
        // The JVM test catalog is not an APK asset: like the public build, a fresh install bundles no seed
        val outcome = BuiltInSeed.ensureApplied(ctx)
        assertTrue("Expected BuiltInSeed.Outcome.NoSeedBundled on a fresh public install, got $outcome", outcome is BuiltInSeed.Outcome.NoSeedBundled)
        val userImportDone = prefs.getConfigValue(ConfigDeviceBridge.KEY_USER_IMPORT_DONE) == "true"
        assertFalse(userImportDone)
        assertTrue(shouldShowPublicImportOnboarding(isPrivateFlavor = false, hasUserImported = userImportDone, isDismissed = false))
    }

    private fun populateAll17SectionsAndAll7Secrets() {
        prefs.sshPrivateKey = TEST_KEY
        prefs.sshPassword = "cert-ssh-password"
        prefs.sshKeyPassphrase = "cert-passphrase"
        prefs.routingMode = "public"
        prefs.sshIdleTimeoutMinutes = 45
        prefs.cloudflareApiToken = "cert-cf-token"
        prefs.cloudflareZoneId = "cert-cf-zone"
        prefs.strictHostKeyChecking = true
        prefs.addKnownHostEntry("[cert-a.example.com]:22 ssh-ed25519 AAAACERT1")
        prefs.saveHostSshOverride(
            "cert-a",
            HostSshOverride(HostSshAuthMode.KEY_AND_PASSWORD, password = "host-pw", privateKey = TEST_KEY, keyPassphrase = "hp")
        )
        FleetDataRepository.saveCustomNode(
            ctx,
            FleetNode(
                hostname = "cert-a",
                tailscaleIp = "100.64.10.1",
                publicIp = "203.0.113.99",
                oraclePrivateIp = "10.0.10.1",
                region = "ap-east-1",
                architecture = "aarch64",
                kernel = "6.6",
                roles = listOf("gateway", "vpn"),
                sshPort = 2222,
                sshUser = "ops",
                provider = "oci",
                notes = "certification node",
                sshAuthMode = HostSshAuthMode.KEY_AND_PASSWORD.storageKey
            )
        )
        prefs.adHocSshBookmarksJson = SshAdHocBookmarkStore.encode(
            listOf(SshQuickConnectTarget("admin", "198.51.100.42", 2022))
        )
        prefs.hostStartupCommandsJson = """{"cert-a":"tmux new -A -s main"}"""
        SshSnippetStore.addCustom(ctx, "CertCheck", "uname -a", "kernel")
        prefs.updateVpnSettings { s ->
            s.copy(
                profiles = listOf(
                    VpnProfile(
                        id = "cert-vpn-1",
                        name = "Cert Node",
                        vlessUri = "vless://11111111-2222-3333-4444-555555555555@vpn.example.com:443?security=tls#cert",
                        nodeHostname = "cert-a",
                        countryCode = "FR",
                        routingModeOverride = VpnRoutingMode.entries.last()
                    )
                ),
                activeProfileId = "cert-vpn-1",
                adBlockEnabled = true,
                customBlockedDomains = listOf("ads.cert.example"),
                selectedAppPackages = listOf("com.example.cert"),
                tunMtu = 1400
            )
        }
        prefs.saveCloudReIpSettings(
            CloudReIpSettings(
                ociAccounts = mapOf(
                    "ap-singapore-1" to OciRegionAccount(
                        "ap-singapore-1",
                        "ocid1.tenancy.oc1..cert",
                        "ocid1.user.oc1..cert",
                        "aa:bb:cc",
                        TEST_KEY,
                        ""
                    )
                ),
                gcpAccount = GcpCloudAccount(
                    serviceAccountJson = """{"type":"service_account","project_id":"cert-proj","private_key":"TEST"}""",
                    zone = "asia-east2-a",
                    instanceName = "cert-vm"
                )
            )
        )
        prefs.saveTailscaleApiSettings(
            TailscaleApiSettings(
                tailnet = "cert.example.org",
                oauthClientId = "cert-cid",
                oauthClientSecret = "cert-csecret",
                apiKey = "tskey-api-cert"
            )
        )
        prefs.isLockEnabled = true
        prefs.autoLockTimeoutSeconds = 120
        prefs.updatePin("1234", "654321")
        prefs.periodicSyncEnabled = true
        prefs.periodicSyncIntervalMinutes = 30
        prefs.periodicSyncWifiOnly = true
        prefs.backgroundNotificationsEnabled = true
        prefs.themeMode = "DARK"
        prefs.liveRefreshSeconds = 300
        prefs.terminalFontSizeSp = 15
    }

    @Test
    fun b_schemaV1EnvelopeWithMissingUuidsNormalizesCleanly() {
        startFreshPublicInstall()
        val v1Json = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 1,
              "minReaderVersion": 1,
              "sections": {
                "fleet.nodes": {
                  "version": 1,
                  "data": {
                    "defaultSshUser": "ubuntu",
                    "defaultSshPort": 2222,
                    "items": [
                      { "hostname": "v1-node", "publicIp": "203.0.113.55", "sshPort": 2222 }
                    ]
                  }
                },
                "ssh.settings": {
                  "version": 1,
                  "data": {
                    "routingMode": "public",
                    "idleTimeoutMinutes": 15
                  }
                }
              }
            }
        """.trimIndent()

        val plan = ConfigImporter.prepare(v1Json, password = null)
        assertTrue(ConfigSection.FLEET_NODES in plan.availableSections)
        ConfigImporter.apply(ctx, plan, plan.availableSections.associateWith { ImportMode.REPLACE })

        val node = FleetDataRepository.loadSavedNodes(ctx).firstOrNull { it.hostname == "v1-node" }
        assertNotNull(node)
        assertEquals(2222, node?.sshPort)
        assertEquals("public", prefs.routingMode)
        assertEquals(15, prefs.sshIdleTimeoutMinutes)
    }

    @Test
    fun c_and_d_schemaV2All17SectionsAndAll7SecretsPlaintextAndEncryptedRoundTrip() {
        startFreshPublicInstall()
        populateAll17SectionsAndAll7Secrets()

        val plainExport = ConfigExporter.export(
            ctx,
            ConfigExporter.Options(secretsMode = ConfigExporter.SecretsMode.PLAINTEXT_SEED_ONLY)
        )
        val plainObj = JsonParser.parseString(plainExport).asJsonObject
        assertEquals(ConfigFormat.SCHEMA_VERSION, plainObj.get("schemaVersion").asInt)
        val sectionsObj = plainObj.getAsJsonObject("sections")
        val secretsObj = plainObj.getAsJsonObject("secrets")
        val secretsData = secretsObj.getAsJsonObject("data")

        // All 17 ConfigSections and all 7 SecretKeys present
        ConfigSection.entries.forEach { sec ->
            assertTrue("Missing section ${sec.key} in export", sectionsObj.has(sec.key))
        }
        SecretKeys.ALL.forEach { secKey ->
            assertTrue("Missing secret $secKey in export", secretsData.has(secKey))
        }

        // Wipe and re-seed fresh public install before importing
        startFreshPublicInstall()
        val plan = ConfigImporter.prepare(plainExport, password = null)
        assertEquals(17, plan.availableSections.size)
        ConfigImporter.apply(ctx, plan, plan.availableSections.associateWith { ImportMode.REPLACE })

        // Verify onboarding cleared + every store populated
        assertEquals("true", prefs.getConfigValue(ConfigDeviceBridge.KEY_USER_IMPORT_DONE))
        assertFalse(shouldShowPublicImportOnboarding(isPrivateFlavor = false, hasUserImported = true, isDismissed = false))
        assertEquals("cert-ssh-password", prefs.sshPassword)
        assertEquals("cert-cf-token", prefs.cloudflareApiToken)
        assertEquals("cert-cf-zone", prefs.cloudflareZoneId)
        assertEquals("ops", FleetDataRepository.loadSavedNodes(ctx).first { it.hostname == "cert-a" }.sshUser)
        assertEquals("host-pw", prefs.getHostSshOverride("cert-a")?.password)
        assertEquals("cert-vpn-1", prefs.loadVpnSettings().activeProfileId)
        assertEquals("cert-vm", prefs.loadCloudReIpSettings().gcpAccount.instanceName)
        assertEquals("tskey-api-cert", prefs.loadTailscaleApiSettings().apiKey)
        assertTrue(prefs.verifyPin("654321"))
        assertTrue(SshSnippetStore.loadCustom(ctx).any { it.name == "CertCheck" })
        assertEquals(1, SshAdHocBookmarkStore.decode(prefs.adHocSshBookmarksJson).size)
        assertEquals("DARK", prefs.themeMode)

        // (d) Encrypted portable export round-trip
        val encExport = ConfigExporter.export(
            ctx,
            ConfigExporter.Options(secretsMode = ConfigExporter.SecretsMode.ENCRYPTED, password = "cert-pass-123!")
        )
        startFreshPublicInstall()
        val encPlan = ConfigImporter.prepare(encExport, "cert-pass-123!")
        ConfigImporter.apply(ctx, encPlan, encPlan.availableSections.associateWith { ImportMode.REPLACE })

        val reExport = ConfigExporter.export(
            ctx,
            ConfigExporter.Options(secretsMode = ConfigExporter.SecretsMode.PLAINTEXT_SEED_ONLY)
        )
        val reObj = JsonParser.parseString(reExport).asJsonObject
        assertEquals(sectionsObj, reObj.getAsJsonObject("sections"))
        assertEquals(secretsObj, reObj.getAsJsonObject("secrets"))
    }

    @Test
    fun e_handEditedUtf8BomCrlfOmittedChecksumImportsCleanly() {
        startFreshPublicInstall()
        val handEdited = "\uFEFF" + """
            {
              "format": "opsdeck-config",
              "schemaVersion": 2,
              "sections": {
                "ui": {
                  "version": 1,
                  "data": {
                    "themeMode": "LIGHT",
                    "liveRefreshSeconds": 120,
                    "terminalFontSizeSp": 16
                  }
                }
              }
            }
        """.trimIndent().replace("\n", "\r\n")

        val plan = ConfigImporter.prepare(handEdited, password = null)
        assertEquals(listOf(ConfigSection.UI), plan.availableSections)
        ConfigImporter.apply(ctx, plan, mapOf(ConfigSection.UI to ImportMode.MERGE))

        assertEquals("LIGHT", prefs.themeMode)
        assertEquals(120, prefs.liveRefreshSeconds)
        assertEquals(16, prefs.terminalFontSizeSp)
    }

    @Test
    fun f_futureSchemaV99PreservesUnknownSectionsAndFieldsLosslessly() {
        startFreshPublicInstall()
        val futureV99 = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 99,
              "minReaderVersion": 1,
              "futureTop": { "nested": 42 },
              "futureMeta": "keep-me",
              "sections": {
                "ui": {
                  "version": 7,
                  "wrapperNote": "keep-wrapper",
                  "data": {
                    "themeMode": "DARK",
                    "futureExt": true
                  }
                },
                "fleet.nodes": {
                  "version": 7,
                  "data": {
                    "items": [
                      {
                        "uuid": "node-v99-1",
                        "hostname": "future-host",
                        "publicIp": "203.0.113.77",
                        "sshPort": 22,
                        "futureTag": "v99-item"
                      }
                    ]
                  }
                },
                "quantum.grid": {
                  "version": 3,
                  "data": {
                    "qubits": 1024
                  }
                }
              }
            }
        """.trimIndent()

        val plan = ConfigImporter.prepare(futureV99, password = null)
        ConfigImporter.apply(ctx, plan, plan.availableSections.associateWith { ImportMode.MERGE })

        // Local device edit should not clobber future fields
        prefs.themeMode = "LIGHT"
        val exported = ConfigExporter.export(
            ctx,
            ConfigExporter.Options(secretsMode = ConfigExporter.SecretsMode.NONE)
        )
        val root: JsonObject = JsonParser.parseString(exported).asJsonObject
        assertEquals("keep-me", root.get("futureMeta").asString)
        assertEquals(42, root.getAsJsonObject("futureTop").get("nested").asInt)
        val sections = root.getAsJsonObject("sections")
        assertTrue(sections.has("quantum.grid"))
        assertEquals(1024, sections.getAsJsonObject("quantum.grid").getAsJsonObject("data").get("qubits").asInt)
        val uiWrapper = sections.getAsJsonObject("ui")
        assertEquals("keep-wrapper", uiWrapper.get("wrapperNote").asString)
        assertEquals(7, uiWrapper.get("version").asInt)
        val uiObj = uiWrapper.getAsJsonObject("data")
        assertTrue(uiObj.get("futureExt").asBoolean)
        assertEquals("LIGHT", uiObj.get("themeMode").asString)
        val nodeItems = sections.getAsJsonObject("fleet.nodes").getAsJsonObject("data").getAsJsonArray("items")
        val futureNode = nodeItems.first { it.asJsonObject.get("hostname").asString == "future-host" }.asJsonObject
        assertEquals("v99-item", futureNode.get("futureTag").asString)

        // Re-importing back into current build succeeds cleanly
        val rePlan = ConfigImporter.prepare(exported, password = null)
        assertTrue(ConfigSection.UI in rePlan.availableSections)
        assertTrue(ConfigSection.FLEET_NODES in rePlan.availableSections)
    }

    companion object {
        private val TEST_KEY: String by lazy {
            val gen = java.security.KeyPairGenerator.getInstance("RSA")
            gen.initialize(2048)
            val pair = gen.generateKeyPair()
            val b64 = java.util.Base64.getMimeEncoder(64, byteArrayOf('\n'.code.toByte())).encodeToString(pair.private.encoded)
            "-----BEGIN PRIVATE KEY-----\n$b64\n-----END PRIVATE KEY-----"
        }
    }
}
