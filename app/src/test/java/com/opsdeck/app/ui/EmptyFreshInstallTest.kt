package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.BuiltInSeed
import com.opsdeck.app.config.PersistedStoreRegistry
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetDataRepository
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.model.SshSnippetStore
import com.opsdeck.app.ui.theme.OpsDeckTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The public build bundles no data: a fresh install has zero nodes, zero VPN profiles and no bookmarks, and every
 * tab must render that empty state without crashing (and without any SSH connection attempt).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class EmptyFreshInstallTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var savedFixtureProperty: String? = null

    private fun resetCaches() {
        AppCatalog.resetForTests()
        BuiltInSeed.resetForTests()
    }

    @Before
    fun setUp() {
        // No test catalog either: behave exactly like a device without a bundled seed
        savedFixtureProperty = System.getProperty(AppCatalog.TEST_CATALOG_PROPERTY)
        System.clearProperty(AppCatalog.TEST_CATALOG_PROPERTY)
        val ctx = composeRule.activity.applicationContext
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        AppContainer.resetForTests()
        resetCaches()
        val prefs = AppContainer.get(ctx).securityPreferences
        prefs.rawPrefs().edit().clear().commit()
        ctx.getSharedPreferences(SshSnippetStore.PREFS_NAME, android.content.Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, android.content.Context.MODE_PRIVATE).edit().clear().commit()
        prefs.invalidateCaches()
        AppCatalog.attach(ctx)
        SshConnectionManager.resetTestHooks()
        SshConnectionManager.testAcquireInterceptor = { node, _ ->
            throw AssertionError("Unexpected automatic SSH connect to ${node.hostname}")
        }
    }

    @After
    fun tearDown() {
        SshConnectionManager.resetTestHooks()
        AppContainer.resetForTests()
        savedFixtureProperty?.let { System.setProperty(AppCatalog.TEST_CATALOG_PROPERTY, it) }
        resetCaches()
    }

    @Test
    fun `fresh public install has no bundled seed and starts with empty data`() {
        val ctx = composeRule.activity.applicationContext
        assertFalse(BuiltInSeed.isBundled(ctx))
        // Wipe anything the test host wrote during activity start-up so this is a true first launch
        AppContainer.get(ctx).securityPreferences.rawPrefs().edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, android.content.Context.MODE_PRIVATE).edit().clear().commit()
        AppContainer.resetForTests()
        AppContainer.get(ctx).securityPreferences.invalidateCaches()
        assertEquals(BuiltInSeed.Outcome.NoSeedBundled, BuiltInSeed.ensureApplied(ctx))
        assertTrue(FleetDataRepository.loadSavedNodes(ctx).isEmpty())
        val prefs = AppContainer.get(ctx).securityPreferences
        assertTrue(prefs.loadVpnSettings().profiles.isEmpty())
        assertTrue(BuiltInSeed.vpnProfiles().isEmpty())
        assertFalse(BuiltInSeed.defaultCredentials().hasAny)
        assertTrue(AppCatalog.current.baseNodes.isEmpty())
        assertTrue(AppCatalog.current.aiGateway.monitoredModels.isEmpty())
        assertTrue(AppCatalog.current.portForward.rules.isEmpty())
    }

    @Test
    fun `every tab renders with zero nodes and zero VPN profiles`() {
        LockTestSupport.useCustomPin(composeRule)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            OpsDeckTheme {
                MainScreen()
            }
        }
        composeRule.mainClock.advanceTimeBy(1_500)
        // rc.4: the default PIN would open the set-a-PIN dialog, so these tests unlock with a custom PIN
        LockTestSupport.unlock(composeRule)

        // Onboarding points to the import flow instead of showing sample data
        assertTrue(composeRule.onAllNodesWithText("Import config").fetchSemanticsNodes().isNotEmpty())

        NavTab.WITH_SERVER_TOOLS.forEach { tab ->
            val matchNodes = composeRule.onAllNodesWithText(tab.title)
            val count = matchNodes.fetchSemanticsNodes().size
            if (count > 0) matchNodes[count - 1].performClick()
            composeRule.mainClock.advanceTimeBy(1_000)
            composeRule.mainClock.advanceTimeBy(1_000)
            assertEquals("Zero SSH acquire calls expected on ${tab.title}", 0, SshConnectionManager.acquireCallCount())
        }
    }
}
