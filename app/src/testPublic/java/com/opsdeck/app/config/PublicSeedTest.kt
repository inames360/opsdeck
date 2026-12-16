package com.opsdeck.app.config

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.BuildConfig
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetDataRepository
import com.opsdeck.app.model.SshAdHocBookmarkStore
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
import java.io.File

/** PUBLIC flavor: no seed is bundled, so a fresh install starts empty and points the user at the import flow. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PublicSeedTest {

    private lateinit var ctx: Context
    private var savedFixtureProperty: String? = null

    @Before
    fun setUp() {
        // Behave like a device: no JVM test catalog either
        savedFixtureProperty = System.getProperty(AppCatalog.TEST_CATALOG_PROPERTY)
        System.clearProperty(AppCatalog.TEST_CATALOG_PROPERTY)
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        BuiltInSeed.resetForTests()
        ctx = ApplicationProvider.getApplicationContext()
        AppContainer.get(ctx).securityPreferences.apply {
            rawPrefs().edit().clear().commit()
            invalidateCaches()
        }
        AppCatalog.attach(ctx)
    }

    @After
    fun tearDown() {
        savedFixtureProperty?.let { System.setProperty(AppCatalog.TEST_CATALOG_PROPERTY, it) }
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        BuiltInSeed.resetForTests()
    }

    @Test
    fun publicFlavorIsNotPrivate() {
        assertFalse(BuildConfig.PRIVATE_DATA_FLAVOR)
        assertFalse(BuildConfig.APPLICATION_ID.endsWith(".private"))
    }

    @Test
    fun publicSourceSetBundlesNoSeed() {
        val root = File(System.getProperty("opsdeck.projectDir") ?: error("opsdeck.projectDir not set"))
        assertFalse("app/src/public must not ship a seed", File(root, "app/src/public/assets/${BuiltInSeed.ASSET_NAME}").exists())
        assertFalse(File(root, "app/src/main/assets/${BuiltInSeed.ASSET_NAME}").exists())
    }

    @Test
    fun freshInstallStartsEmpty() {
        assertNull(BuiltInSeed.readSeed(ctx))
        assertFalse(BuiltInSeed.isBundled(ctx))
        assertEquals(BuiltInSeed.Outcome.NoSeedBundled, BuiltInSeed.ensureApplied(ctx))
        // Still empty on the next launch, and "reset to built-in data" has nothing to restore
        assertEquals(BuiltInSeed.Outcome.NoSeedBundled, BuiltInSeed.ensureApplied(ctx))
        assertEquals(BuiltInSeed.Outcome.NoSeedBundled, BuiltInSeed.resetToBuiltIn(ctx))

        val prefs = AppContainer.get(ctx).securityPreferences
        assertTrue(FleetDataRepository.loadSavedNodes(ctx).isEmpty())
        assertTrue(prefs.loadVpnSettings().profiles.isEmpty())
        assertTrue(SshAdHocBookmarkStore.loadNodes(prefs).isEmpty())
        assertTrue(prefs.loadCloudReIpSettings().ociAccounts.isEmpty())
        assertEquals("", prefs.sshPassword)
        assertFalse(prefs.sshPrivateKey.contains("PRIVATE KEY"))
        assertTrue(AppCatalog.current.baseNodes.isEmpty())
        assertTrue(AppCatalog.current.regionRules.regions.isEmpty())
        assertTrue(AppCatalog.current.aiGateway.monitoredModels.isEmpty())
        assertEquals("", AppCatalog.current.dnsDomain)
    }

    @Test
    fun existingInstallIsNeverTouched() {
        val prefs = AppContainer.get(ctx).securityPreferences
        prefs.themeMode = "DARK"
        prefs.sshPassword = "kept-user-value"
        assertEquals(BuiltInSeed.Outcome.ExistingInstallKept, BuiltInSeed.ensureApplied(ctx))
        assertEquals("kept-user-value", prefs.sshPassword)
    }
}
