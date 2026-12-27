package com.opsdeck.app.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.BuiltInSeed
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigDeviceBridge
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.ImportMode
import com.opsdeck.app.config.PersistedStoreRegistry
import com.opsdeck.app.config.SecuritySectionData
import com.opsdeck.app.config.UiSectionData
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.AppMode
import com.opsdeck.app.model.LockScope
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.vpn.VpnSetupState
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.work.FleetSyncWorker
import com.opsdeck.app.work.FleetWorkScheduler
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

/** 1.1.0-rc.3: the app is a VPN with ad blocking, and the tools for servers can be shown on top. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class VpnOnlyModeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val ctx: Context get() = composeRule.activity.applicationContext
    private val prefs: SecurityPreferences get() = AppContainer.get(ctx).securityPreferences
    private var savedFixtureProperty: String? = null
    private val server = VpnProfile(id = "jp", name = "Tokyo", vlessUri = "vless://11111111-2222-3333-4444-555555555555@a.example.net:443?security=tls&type=ws")

    @Before
    fun setUp() {
        savedFixtureProperty = System.getProperty(AppCatalog.TEST_CATALOG_PROPERTY)
        System.clearProperty(AppCatalog.TEST_CATALOG_PROPERTY)
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        wipe()
        AppCatalog.attach(ctx)
    }

    private fun wipe() {
        com.opsdeck.app.MainActivity.alertsRequested.value = false
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        BuiltInSeed.resetForTests()
        prefs.rawPrefs().edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
        prefs.invalidateCaches()
    }

    @After
    fun tearDown() {
        wipe()
        savedFixtureProperty?.let { System.setProperty(AppCatalog.TEST_CATALOG_PROPERTY, it) }
        AppCatalog.resetForTests()
    }

    private fun import(json: String) {
        val plan = ConfigImporter.prepare("""{"format":"opsdeck-config","schemaVersion":2,"sections":{$json}}""", password = null)
        ConfigImporter.apply(ctx, plan, plan.availableSections.associateWith { ImportMode.REPLACE })
    }

    private val oneNode = """"fleet.nodes":{"version":1,"data":{"items":[{"hostname":"edge-1","publicIp":"192.0.2.10"}]}}"""

    private fun periodicChecks() = WorkManager.getInstance(ctx)
        .getWorkInfosForUniqueWork(FleetSyncWorker.UNIQUE_PERIODIC_WORK_NAME).get().count { !it.state.isFinished }

    private fun show() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent { OpsDeckTheme { MainScreen() } }
        settle()
    }

    /** With the paused clock a click is drawn only after the UI thread was idle once. */
    private fun settle() = repeat(2) {
        composeRule.mainClock.advanceTimeBy(1_500)
        composeRule.waitForIdle()
    }

    private fun tap(tab: NavTab) {
        composeRule.onNodeWithTag("tab_${tab.name}").performClick()
        settle()
    }

    private fun texts(text: String, substring: Boolean = false) =
        composeRule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().size

    private fun tabs() = NavTab.entries.filter { composeRule.onAllNodesWithTag("tab_${it.name}").fetchSemanticsNodes().isNotEmpty() }

    // ---------- what an installation starts with ----------

    @Test
    fun `a new install is a VPN app without a lock and with the first steps`() {
        assertTrue(BuiltInSeed.isFreshInstall(ctx))
        AppMode.setUp(ctx, isFresh = true)
        assertFalse(prefs.showServerTools)
        assertFalse(prefs.isLockEnabled)
        assertEquals(LockScope.SERVER_TOOLS, prefs.lockScope)
        assertFalse(prefs.isVpnSetupDone)
    }

    @Test
    fun `an update keeps the tools of a phone with servers, and its lock`() {
        prefs.savedAppVersion = "1.1.0-rc.2"
        import(oneNode)
        prefs.rawPrefs().edit().commit()
        prefs.nonSecretStore.restore(prefs.nonSecretStore.snapshot() - "show_server_tools")
        assertFalse(BuiltInSeed.isFreshInstall(ctx))
        prefs.isLockEnabled = true
        AppMode.setUp(ctx, isFresh = false)
        assertTrue(prefs.showServerTools)
        assertTrue(prefs.isLockEnabled)
        assertEquals(LockScope.APP, prefs.lockScope)
    }

    @Test
    fun `an update without servers hides the tools but never opens a locked app`() {
        prefs.savedAppVersion = "1.1.0-rc.2"
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(server)))
        AppMode.setUp(ctx, isFresh = false)
        assertFalse(prefs.showServerTools)
        assertTrue("the lock is on by default in older versions", prefs.isLockEnabled)
        assertEquals(LockScope.APP, prefs.lockScope)
        assertTrue("a VPN user needs no first steps", prefs.isVpnSetupDone)
        prefs.showServerTools = true
        AppMode.setUp(ctx, isFresh = false)
        assertTrue("decided only once", prefs.showServerTools)
    }

    @Test
    fun `tools without saved nodes are tools too`() {
        prefs.savedAppVersion = "1.0.0"
        assertFalse(AppMode.managesServers(ctx, prefs))
        prefs.adHocSshBookmarksJson = """[{"host":"192.0.2.9","user":"root","port":22}]"""
        assertTrue(AppMode.managesServers(ctx, prefs))
        prefs.adHocSshBookmarksJson = "[]"
        assertFalse(AppMode.managesServers(ctx, prefs))
        import(""""aiGateway":{"version":1,"data":{"liteLlm":{"hostname":"ai-1","port":4000}}}""")
        assertTrue(AppMode.managesServers(ctx, prefs))
        assertTrue(prefs.showServerTools)
    }

    @Test
    fun `a seed with a PIN keeps its lock`() {
        assertTrue(prefs.setNewPin("2468"))
        AppMode.setUp(ctx, isFresh = true)
        assertTrue(prefs.isLockEnabled)
        assertEquals(LockScope.APP, prefs.lockScope)
    }

    // ---------- background ----------

    @Test
    fun `hidden tools rest and come back with the interval of the user`() {
        prefs.showServerTools = true
        FleetWorkScheduler.schedulePeriodicFleetSync(ctx, intervalMinutes = 60L)
        assertEquals(1, periodicChecks())

        prefs.showServerTools = false
        FleetWorkScheduler.applyServerChecks(ctx)
        assertEquals(0, periodicChecks())
        assertTrue("the switch of the user stays", prefs.periodicSyncEnabled)
        FleetWorkScheduler.schedulePeriodicFleetSync(ctx, intervalMinutes = 60L)
        assertEquals("nothing else starts them either", 0, periodicChecks())

        prefs.keepServerChecks = true
        FleetWorkScheduler.applyServerChecks(ctx)
        assertEquals(1, periodicChecks())

        prefs.keepServerChecks = false
        prefs.showServerTools = true
        FleetWorkScheduler.applyServerChecks(ctx)
        assertEquals(1, periodicChecks())
        assertEquals(60, prefs.periodicSyncIntervalMinutes)
    }

    @Test
    fun `a check that still waits is dropped with the tools, and none runs`() {
        prefs.showServerTools = true
        FleetWorkScheduler.triggerImmediateFleetSync(ctx)
        fun waiting() = WorkManager.getInstance(ctx).getWorkInfosForUniqueWork(FleetSyncWorker.UNIQUE_ONETIME_WORK_NAME).get().count { !it.state.isFinished }
        assertEquals(1, waiting())
        prefs.showServerTools = false
        FleetWorkScheduler.applyServerChecks(ctx)
        assertEquals(0, waiting())
        val worker = androidx.work.testing.TestListenableWorkerBuilder<FleetSyncWorker>(ctx).build()
        val result = kotlinx.coroutines.runBlocking { worker.doWork() }
        assertEquals("Skipped: the server tools are hidden", result.outputData.getString(FleetSyncWorker.KEY_ERROR_MESSAGE))
    }

    // ---------- screens ----------

    @Test
    fun `VPN only has three tabs and the switch brings the others`() {
        AppMode.setUp(ctx, isFresh = true)
        show()
        assertEquals(NavTab.VPN_ONLY.toSet(), tabs().toSet())
        assertEquals("first steps", 1, texts("Ready in 3 steps"))
        assertEquals("nothing about servers", 0, texts("online", substring = true))
        assertTrue(composeRule.onAllNodesWithContentDescription("Settings").fetchSemanticsNodes().isEmpty())

        tap(NavTab.ADBLOCK)
        assertEquals(1, texts("Blocked today"))
        tap(NavTab.SETTINGS)
        assertEquals(0, texts("Cloudflare DNS"))
        assertTrue("a tab has no way back", composeRule.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isEmpty())
        assertEquals(NavTab.VPN_ONLY.toSet(), tabs().toSet())

        // With a PIN of the user nothing asks for one
        LockTestSupport.useCustomPin(composeRule)
        composeRule.onNodeWithText("Show server tools").performClick()
        settle()
        assertTrue(prefs.showServerTools)
        assertTrue(composeRule.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isNotEmpty())
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertEquals(NavTab.WITH_SERVER_TOOLS.toSet(), tabs().toSet())
    }

    @Test
    fun `the lock of the server tools leaves the VPN open`() {
        LockTestSupport.useCustomPin(composeRule)
        prefs.isLockEnabled = true
        prefs.lockScope = LockScope.SERVER_TOOLS
        prefs.showServerTools = true
        show()
        assertEquals(0, texts("is locked", substring = true))
        composeRule.onNodeWithTag("tab_VPN").assertIsSelected()

        tap(NavTab.NODES)
        assertEquals(1, texts("OpsDeck is locked"))
        composeRule.onNodeWithText("Back to VPN").performClick()
        settle()
        assertEquals(0, texts("OpsDeck is locked"))

        tap(NavTab.NODES)
        LockTestSupport.unlock(composeRule)
        settle()
        assertEquals(0, texts("OpsDeck is locked"))
    }

    @Test
    fun `no server is on the screen behind the lock, also after it was open before`() {
        import(oneNode)
        LockTestSupport.useCustomPin(composeRule)
        prefs.isLockEnabled = true
        prefs.lockScope = LockScope.SERVER_TOOLS
        prefs.autoLockTimeoutSeconds = 0
        prefs.showServerTools = true
        show()
        val bell = { composeRule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Alerts", substring = true)).fetchSemanticsNodes().size }
        val nodeCards = { composeRule.onAllNodesWithText("edge-1", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size }
        assertEquals("alerts are about servers", 0, bell())
        tap(NavTab.NODES)
        LockTestSupport.unlock(composeRule)
        settle()
        assertTrue(nodeCards() > 0)
        tap(NavTab.VPN)
        assertEquals(1, bell())

        composeRule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        composeRule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        settle()
        assertEquals("the VPN stays open", 0, texts("OpsDeck is locked"))
        assertEquals(0, bell())
        tap(NavTab.NODES)
        assertEquals(1, texts("OpsDeck is locked"))
        composeRule.onNodeWithText("Back to VPN").performClick()
        // Every frame while the page of before fades out
        repeat(30) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            assertEquals("frame $it", 0, nodeCards())
        }
    }

    @Test
    fun `a notification about a server asks for the PIN and then opens the alerts`() {
        import(oneNode)
        LockTestSupport.useCustomPin(composeRule)
        prefs.isLockEnabled = true
        prefs.lockScope = LockScope.SERVER_TOOLS
        prefs.showServerTools = true
        com.opsdeck.app.MainActivity.alertsRequested.value = true
        show()
        assertEquals(1, texts("OpsDeck is locked"))
        composeRule.onNodeWithText("Back to VPN").performClick()
        settle()
        assertEquals("the way back works here too", 0, texts("OpsDeck is locked"))
        assertFalse(com.opsdeck.app.MainActivity.alertsRequested.value)
    }

    @Test
    fun `the lock of the whole app has no way around`() {
        LockTestSupport.useCustomPin(composeRule)
        prefs.isLockEnabled = true
        prefs.lockScope = LockScope.APP
        prefs.showServerTools = false
        show()
        assertEquals(1, texts("OpsDeck is locked"))
        assertEquals(0, texts("Back to VPN"))
    }

    @Test
    fun `the first steps need a server to connect and can be skipped`() {
        AppMode.setUp(ctx, isFresh = true)
        show()
        composeRule.onNodeWithText("Connect VPN").assertIsNotEnabled()
        composeRule.onNodeWithText("Skip").performClick()
        settle()
        assertEquals(0, texts("Ready in 3 steps"))
        assertTrue(prefs.isVpnSetupDone)
    }

    @Test
    fun `the first steps make room for a connection and its error, and end with one that works`() {
        val state = VpnSetupState(prefs.apply { isVpnSetupDone = false })
        assertTrue(state.isShown(VpnConnectionState.DISCONNECTED))
        listOf(VpnConnectionState.CONNECTING, VpnConnectionState.ERROR, VpnConnectionState.CONNECTED).forEach { assertFalse("$it", state.isShown(it)) }
        assertFalse("a failed connection is not the end", prefs.isVpnSetupDone)
        state.finish()
        assertFalse(state.isShown(VpnConnectionState.DISCONNECTED))
        assertTrue(prefs.isVpnSetupDone)
    }

    // ---------- export and import ----------

    private val oldLock = """"security":{"version":1,"data":{"lockEnabled":true,"autoLockTimeoutSeconds":60}}"""

    @Test
    fun `an old file cannot lock a new phone with a PIN nobody chose`() {
        AppMode.setUp(ctx, isFresh = true)
        import(oldLock)
        assertFalse(prefs.isLockEnabled)
        // Where the lock already was on, nothing changes
        prefs.isLockEnabled = true
        import(oldLock)
        assertTrue(prefs.isLockEnabled)
    }

    @Test
    fun `the lock of an old file covers the whole app as before`() {
        AppMode.setUp(ctx, isFresh = true)
        assertTrue(prefs.setNewPin("2468"))
        prefs.isLockEnabled = false
        prefs.lockScope = LockScope.SERVER_TOOLS
        import(oldLock)
        assertTrue(prefs.isLockEnabled)
        assertEquals(LockScope.APP, prefs.lockScope)
    }

    @Test
    fun `the preview warns when a file hides the tools`() {
        prefs.showServerTools = true
        val plan = ConfigImporter.prepare(
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{"ui":{"version":1,"data":{"showServerTools":false}}}}""", password = null
        )
        val preview = ConfigImporter.preview(ctx, plan, plan.availableSections.associateWith { ImportMode.MERGE })
        assertTrue(preview.toString().contains("Hides the server tools and stops the checks and alerts of your servers"))
    }

    @Test
    fun `the mode moves with the settings file`() {
        prefs.showServerTools = false
        prefs.keepServerChecks = true
        prefs.lockScope = LockScope.SERVER_TOOLS
        val bridge = ConfigDeviceBridge(ctx)
        val ui = bridge.exportSection(ConfigSection.UI) as UiSectionData
        assertEquals(false to true, ui.showServerTools to ui.keepServerChecks)
        assertEquals("SERVER_TOOLS", (bridge.exportSection(ConfigSection.SECURITY) as SecuritySectionData).lockScope)

        import(""""ui":{"version":1,"data":{"showServerTools":true,"keepServerChecks":false}},"security":{"version":1,"data":{"lockEnabled":true,"lockScope":"APP"}}""")
        assertTrue(prefs.showServerTools)
        assertFalse(prefs.keepServerChecks)
        assertEquals(LockScope.APP, prefs.lockScope)
    }

    @Test
    fun `an older file with servers shows the tools, one without leaves them alone`() {
        prefs.showServerTools = false
        import(""""ui":{"version":1,"data":{"themeMode":"DARK"}}""")
        assertFalse(prefs.showServerTools)
        import(oneNode)
        assertTrue(prefs.showServerTools)
    }

    @Test
    fun `the preview warns when a file opens the VPN without the lock`() {
        prefs.lockScope = LockScope.APP
        val plan = ConfigImporter.prepare(
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{"security":{"version":1,"data":{"lockEnabled":true,"lockScope":"SERVER_TOOLS"}}}}""",
            password = null
        )
        val preview = ConfigImporter.preview(ctx, plan, plan.availableSections.associateWith { ImportMode.REPLACE })
        assertTrue(preview.toString().contains("VPN and ad blocking open without the app lock"))
    }
}
