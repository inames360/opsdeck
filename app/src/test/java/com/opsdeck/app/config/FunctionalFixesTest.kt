package com.opsdeck.app.config

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.domain.DockerComposeCommandBuilder
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetDataRepository
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.IncidentTriageEngine
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.SshSnippetStore
import com.opsdeck.app.ui.FleetConsoleStateHolder
import com.opsdeck.app.vpn.VpnSettings
import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Regression tests for the functional bugs fixed in the 1.0.0-pre.1 QA pass. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FunctionalFixesTest {

    private lateinit var ctx: Context
    private lateinit var prefs: SecurityPreferences

    @Before
    fun setUp() {
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        ctx = ApplicationProvider.getApplicationContext()
        prefs = AppContainer.get(ctx).securityPreferences
        prefs.invalidateCaches()
    }

    @After
    fun tearDown() {
        prefs.rawPrefs().edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences(SshSnippetStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        prefs.invalidateCaches()
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
    }

    @Test
    fun snoozedAlertExpiryTimerIsScheduled() {
        val until = System.currentTimeMillis() + 60_000L
        prefs.dismissedAlertsJson = FleetDataRepository.gson.toJson(listOf(IncidentTriageEngine.encodeSnoozeEntry("cpu_alpha", until)))
        val holder = FleetConsoleStateHolder(prefs)
        val delay = holder.nextSnoozeExpiryDelayMs()
        assertNotNull("a snooze entry must schedule its expiry", delay)
        assertTrue(delay!! in 1_000L..60_000L)
    }

    @Test
    fun invalidImportedSshKeyRollsBackWholeImport() {
        prefs.themeMode = "LIGHT"
        val raw = ConfigExporter.export(ctx)
        val obj = JsonParser.parseString(raw).asJsonObject
        obj.getAsJsonObject("sections").getAsJsonObject("ui").getAsJsonObject("data").addProperty("themeMode", "DARK")
        obj.remove("checksum")
        val env = ConfigParser.parse(obj.toString(), verifyChecksum = false).envelope
        val sealed = env.copy(checksum = env.computeChecksum())
        val withBadKey = sealed.copy(
            secrets = SecretsCodec.plaintext(
                ConfigSecretsPayload(sshCredentials = SshCredentialSecret(privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nnot-a-key\n-----END OPENSSH PRIVATE KEY-----"))
            )
        ).toJson()
        val plan = ConfigImporter.prepare(withBadKey, null)
        assertThrows(ImportFailedException::class.java) { ConfigImporter.apply(ctx, plan, plan.availableSections.associateWith { ImportMode.REPLACE }) }
        assertEquals("LIGHT", prefs.themeMode) // nothing from the file was applied
        assertEquals("", prefs.sshPrivateKey)
    }

    @Test
    fun emptyFleetHasNoInitialNodeCrashPath() {
        AppCatalog.fallbackProvider = { AppCatalogData() }
        try {
            AppCatalog.resetForTests()
            assertNull(FleetDataRepository.getInitialNodes().firstOrNull())
            assertEquals(emptyList<String>(), AppCatalog.regionOrder())
        } finally {
            AppCatalog.resetForTests()
            AppCatalog.fallbackProvider = {
                System.getProperty(AppCatalog.TEST_CATALOG_PROPERTY)?.let { runCatching { AppCatalog.fromConfigJson(java.io.File(it).readText()) }.getOrNull() } ?: AppCatalogData()
            }
        }
    }

    @Test
    fun composeStacksParseJsonOutputIncludingStopped() {
        val out = """[{"Name":"web","Status":"running(2)","ConfigFiles":"/srv/web/compose.yml"},{"Name":"old","Status":"exited(1)","ConfigFiles":"/srv/old/docker-compose.yml"}]"""
        val stacks = DockerComposeCommandBuilder.parseStacks(out)
        assertEquals(listOf("web", "old"), stacks.map { it.name })
        assertEquals("exited(1)", stacks[1].status)
        assertTrue(DockerComposeCommandBuilder.LIST_STACKS_COMMAND.contains("ls -a --format json"))
    }

    @Test
    fun wakeOnLanMacRoundTripsThroughConfig() {
        FleetDataRepository.saveCustomNode(ctx, FleetNode(hostname = "nas-x", publicIp = "198.51.100.9", wakeOnLanMac = "AA:BB:CC:11:22:33"))
        val raw = ConfigExporter.export(ctx)
        prefs.rawPrefs().edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
        prefs.invalidateCaches()
        AppCatalog.reload(ctx)
        val plan = ConfigImporter.prepare(raw, null)
        ConfigImporter.apply(ctx, plan, plan.availableSections.associateWith { ImportMode.REPLACE })
        assertEquals("AA:BB:CC:11:22:33", FleetDataRepository.loadSavedNodes(ctx).first { it.hostname == "nas-x" }.wakeOnLanMac)
    }

    // ---------- code-review fixes ----------
    @Test
    fun fleetJsonImportAcceptsFilesWithoutNewerFields() {
        val legacy = """[{"hostname":"old-node","publicIp":"198.51.100.40","sshPort":22,"sshUser":"root"}]"""
        val imported = com.opsdeck.app.model.FleetInventory.importFleetJson(legacy).getOrThrow()
        assertEquals("old-node", imported.single().hostname)
        assertEquals("", imported.single().wakeOnLanMac)
    }

    @Test
    fun vpnImportSurvivesUnknownEnumAndNullProfile() {
        val data = ConfigJson.compact.fromJson(
            """{"profiles":[null,{"id":"p1","name":"One"}],"activeProfileId":"p1","settings":{"switchRule":"FROM_THE_FUTURE","tunnelMode":null}}""",
            VpnSectionData::class.java
        )
        val res = SectionMappers.sectionToVpn(data, VpnSecret(mapOf("p1" to "vless://11111111-2222-3333-4444-555555555555@vpn.example.com:443")), VpnSettings()) {
            prefs.sanitizeDecodedVpnSettings(it)
        }
        assertEquals(listOf("p1"), res.settings.profiles.map { it.id })
        assertNotNull(res.settings.switchRule)
        assertNotNull(res.settings.tunnelMode)
    }

    @Test
    fun oneCorruptBookmarkDoesNotWipeTheOthers() {
        val json = """[{"user":"root","host":null,"port":22},{"user":"pi","host":"198.51.100.7","port":2222}]"""
        val list = com.opsdeck.app.model.SshAdHocBookmarkStore.decode(json)
        assertEquals(listOf("198.51.100.7"), list.map { it.host })
    }

    @Test
    fun benchmarkRecordsWithoutCityAreRepaired() {
        prefs.benchmarkHistoryJson = """{"alpha":[{"timestamp":1,"appToServerMbps":1.0,"serverToAppMbps":2.0,"pingMs":10,"hopCount":3}]}"""
        val records = FleetDataRepository.getBenchmarkHistory(ctx, "alpha")
        assertEquals("Unknown", records.single().city)
        assertEquals("Unknown", FleetDataRepository.getAllBenchmarkHistory(ctx).getValue("alpha").single().city)
    }
}
