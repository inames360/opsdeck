package com.opsdeck.app.config

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.vpn.VpnNotificationFactory
import com.opsdeck.app.work.AdBlockRefreshWorker
import com.opsdeck.app.work.FleetSyncWorker
import com.opsdeck.app.work.FleetWorkScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Pre96AppIdAndPackageMigrationTest {

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        ctx = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
    }

    private fun projectRoot(): File {
        var dir: File? = File(System.getProperty("opsdeck.projectDir") ?: System.getProperty("user.dir") ?: ".")
        while (dir != null && !File(dir, "app/build.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return dir ?: File(".")
    }

    @Test
    fun gradleBuildAndManifestUseOpsDeckAppIdNamespaceThemeAndService() {
        val root = projectRoot()
        val appGradle = File(root, "app/build.gradle.kts").readText()
        assertTrue(appGradle.contains("""namespace = "com.opsdeck.app""""))
        assertTrue(appGradle.contains("""applicationId = "com.opsdeck.app""""))
        assertTrue(appGradle.contains("""applicationIdSuffix = ".private""""))
        assertTrue(appGradle.contains("opsdeck.projectDir"))
        assertTrue(appGradle.contains("opsdeck.testCatalogSeed"))

        val commonGradle = File(root, "core/common/build.gradle.kts").readText()
        assertTrue(commonGradle.contains("""namespace = "com.opsdeck.app.core.common""""))

        val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:theme="@style/Theme.OpsDeck""""))
        assertTrue(manifest.contains("""android:name=".vpn.OpsDeckVpnService""""))
        assertTrue(manifest.contains("""android:label="OpsDeck VPN""""))
        assertTrue(manifest.contains("""android:authorities="${'$'}{applicationId}.fileprovider""""))

        val themes = File(root, "app/src/main/res/values/themes.xml").readText()
        val nightThemes = File(root, "app/src/main/res/values-night/themes.xml").readText()
        assertTrue(themes.contains("Theme.OpsDeck"))
        assertTrue(nightThemes.contains("Theme.OpsDeck"))
    }

    @Test
    fun persistedStoresWorkersChannelsAndProguardUseOpsDeckIdentifiers() {
        val root = projectRoot()
        assertEquals("opsdeck_keystore_sec", PersistedStoreRegistry.SECURE)
        assertEquals("opsdeck_sec_fallback", PersistedStoreRegistry.SECURE_FALLBACK)
        assertEquals("opsdeck_telemetry_cache", PersistedStoreRegistry.TELEMETRY)
        assertEquals("opsdeck_snippets", PersistedStoreRegistry.SNIPPETS)
        assertEquals("opsdeck_nonsecret_settings", PersistedStoreRegistry.NON_SECRET_SETTINGS)
        val keystoreSrc = File(root, "app/src/main/java/com/opsdeck/app/model/KeystoreEncryptedPrefs.kt").readText()
        assertTrue(keystoreSrc.contains("opsdeck_aes256_gcm_master"))
        assertEquals("opsdeck_xray_vpn_channel", VpnNotificationFactory.CHANNEL_ID)
        assertEquals("opsdeck_periodic_fleet_sync", FleetSyncWorker.UNIQUE_PERIODIC_WORK_NAME)
        assertEquals("opsdeck_onetime_fleet_sync", FleetSyncWorker.UNIQUE_ONETIME_WORK_NAME)
        assertEquals("OpsDeckAiAndSslPeriodicWork", FleetWorkScheduler.UNIQUE_AI_SSL_WORK_NAME)
        assertEquals("OpsDeckAdBlockRefreshWork", AdBlockRefreshWorker.UNIQUE_WORK_NAME)

        val proguard = File(root, "app/proguard-rules.pro").readText()
        assertTrue(proguard.contains("com.opsdeck.app.vpn.OpsDeckVpnService"))

        for (base in listOf("app/src/main/java/com", "app/src/test/java/com", "core/common/src/main/kotlin/com")) {
            val dirs = File(root, base).listFiles()?.filter { it.isDirectory }?.map { it.name }.orEmpty()
            assertEquals("Only the com.opsdeck package tree may exist under $base", listOf("opsdeck"), dirs)
        }
    }

    @Test
    fun configFormatIsOpsDeckOnlyAndStableIdsUseTheOpsDeckNamespace() {
        assertEquals("opsdeck-config", ConfigFormat.FORMAT)
        assertEquals(setOf("opsdeck-config"), ConfigFormat.ACCEPTED_FORMATS)

        val root = projectRoot()
        val v1Fixture = File(root, "app/src/test/resources/config/v1-fixture.json").readText()
        val v1Plan = ConfigImporter.prepare(v1Fixture, password = null)
        assertTrue(v1Plan.availableSections.isNotEmpty())

        assertEquals(
            java.util.UUID.nameUUIDFromBytes("opsdeck:node:edge-1".toByteArray(Charsets.UTF_8)).toString(),
            StableIds.forNode("edge-1")
        )
    }
}
