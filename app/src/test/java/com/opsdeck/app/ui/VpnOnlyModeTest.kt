package com.opsdeck.app.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.MainActivity
import com.google.gson.JsonObject
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.BuiltInSeed
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigDeviceBridge
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.ImportMode
import com.opsdeck.app.config.PersistedStoreRegistry
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.AppMode
import com.opsdeck.app.model.LockScope
import com.opsdeck.app.model.SecureStorage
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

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
        MainActivity.requestedPage.value = null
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
    fun `a notification about a server asks for the PIN, and the way back drops it`() {
        import(oneNode)
        LockTestSupport.useCustomPin(composeRule)
        prefs.isLockEnabled = true
        prefs.lockScope = LockScope.SERVER_TOOLS
        prefs.showServerTools = true
        MainActivity.requestedPage.value = MainActivity.ServerPage.ALERTS
        show()
        assertEquals(1, texts("OpsDeck is locked"))
        composeRule.onNodeWithText("Back to VPN").performClick()
        settle()
        assertEquals("the way back works here too", 0, texts("OpsDeck is locked"))
        assertNull(MainActivity.requestedPage.value)
        assertEquals(0, texts("Alerts"))
    }

    private fun lockedToolsWithRequest(page: MainActivity.ServerPage) {
        import(oneNode)
        LockTestSupport.useCustomPin(composeRule)
        prefs.isLockEnabled = true
        prefs.lockScope = LockScope.SERVER_TOOLS
        prefs.showServerTools = true
        MainActivity.requestedPage.value = page
        show()
        assertEquals(1, texts("OpsDeck is locked"))
        LockTestSupport.unlock(composeRule)
        settle()
        assertNull(MainActivity.requestedPage.value)
    }

    @Test
    fun `after the PIN a notification about a server opens the alerts`() {
        lockedToolsWithRequest(MainActivity.ServerPage.ALERTS)
        assertEquals(1, texts("Alerts"))
    }

    @Test
    fun `after the PIN the notification about the AI gateway opens the services`() {
        lockedToolsWithRequest(MainActivity.ServerPage.SERVICES)
        composeRule.onNodeWithTag("tab_SERVICES").assertIsSelected()
        assertEquals("the alerts say nothing about it", 0, texts("Alerts"))
    }

    // ---------- two sheets above the pages ----------

    /** The tools are only on the sheet of a node. */
    private fun isNodeOpen() = texts("REALITY server name") + texts("Network check") > 0

    /** Back, in the window that opened last. */
    private fun back() {
        composeRule.runOnUiThread { (ShadowDialog.getShownDialogs().last { it.isShowing } as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        settle()
    }

    private fun openNodeThenAlerts() {
        tap(NavTab.NODES)
        composeRule.onAllNodesWithText("edge-1", substring = true)[0].performClick()
        settle()
        assertTrue(isNodeOpen())
        MainActivity.requestedPage.value = MainActivity.ServerPage.ALERTS
        settle()
        assertEquals("the alerts are above it", 1, texts("Alerts"))
        assertTrue(isNodeOpen())
    }

    @Test
    fun `back closes the sheet on top, also after the phone was turned`() {
        import(oneNode)
        prefs.isLockEnabled = false
        prefs.showServerTools = true
        composeRule.mainClock.autoAdvance = false
        val screen = StateRestorationTester(composeRule)
        screen.setContent { OpsDeckTheme { MainScreen() } }
        settle()
        openNodeThenAlerts()

        screen.emulateSavedInstanceStateRestore()
        settle()
        assertEquals(1, texts("Alerts"))
        assertTrue(isNodeOpen())
        back()
        assertEquals("the alerts are closed first", 0, texts("Alerts"))
        assertTrue("the node is still open", isNodeOpen())
        back()
        assertFalse(isNodeOpen())
        composeRule.onNodeWithTag("tab_NODES").assertIsSelected()
    }

    @Test
    fun `no open sheet is on the screen behind the lock, and it is back after the PIN`() {
        import(oneNode)
        LockTestSupport.useCustomPin(composeRule)
        prefs.isLockEnabled = true
        prefs.lockScope = LockScope.SERVER_TOOLS
        prefs.autoLockTimeoutSeconds = 0
        prefs.showServerTools = true
        show()
        tap(NavTab.NODES)
        LockTestSupport.unlock(composeRule)
        settle()
        openNodeThenAlerts()

        composeRule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        composeRule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        settle()
        assertEquals(1, texts("OpsDeck is locked"))
        assertEquals(0, texts("Alerts"))
        assertFalse(isNodeOpen())
        LockTestSupport.unlock(composeRule)
        settle()
        assertEquals(1, texts("Alerts"))
        assertTrue(isNodeOpen())
    }

    @Test
    fun `a notification counts once, and not again when Android restores the app`() {
        fun open(page: MainActivity.ServerPage, flags: Int = 0, state: android.os.Bundle? = null): MainActivity.ServerPage? {
            MainActivity.requestedPage.value = null
            val intent = MainActivity.pageIntent(ctx, page).addFlags(flags)
            val controller = org.robolectric.Robolectric.buildActivity(MainActivity::class.java, intent).create(state)
            return MainActivity.requestedPage.value.also {
                MainActivity.requestedPage.value = null
                controller.destroy()
            }
        }
        assertEquals(MainActivity.ServerPage.ALERTS, open(MainActivity.ServerPage.ALERTS))
        assertEquals(MainActivity.ServerPage.SERVICES, open(MainActivity.ServerPage.SERVICES))
        assertNull(open(MainActivity.ServerPage.ALERTS, state = android.os.Bundle()))
        assertNull(open(MainActivity.ServerPage.ALERTS, flags = android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
    }

    @Test
    fun `a message that names a server waits behind the lock`() {
        import(oneNode)
        LockTestSupport.useCustomPin(composeRule)
        prefs.isLockEnabled = true
        prefs.lockScope = LockScope.SERVER_TOOLS
        prefs.showServerTools = true
        show()
        val fleet = androidx.lifecycle.ViewModelProvider(composeRule.activity)[FleetViewModel::class.java]
        @Suppress("UNCHECKED_CAST")
        val events = FleetViewModel::class.java.getDeclaredField("_events").apply { isAccessible = true }.get(fleet) as kotlinx.coroutines.channels.Channel<FleetEvent>
        assertTrue(events.trySend(FleetEvent.Feedback("Speed test finished for edge-1", com.opsdeck.app.ui.components.FeedbackLevel.SUCCESS)).isSuccess)
        settle()
        assertEquals(0, texts("edge-1", substring = true))
        tap(NavTab.NODES)
        LockTestSupport.unlock(composeRule)
        settle()
        assertEquals(1, texts("Speed test finished for edge-1"))
    }

    @Test
    fun `servers on the screen are worth a lock, also when a file brought them`() {
        prefs.isLockEnabled = false
        assertEquals(PinSetupReason.ENABLE_LOCK, AppLockSetupFlow.onServerToolsShown(prefs))
        prefs.isLockEnabled = true
        assertNull(AppLockSetupFlow.onServerToolsShown(prefs))
        prefs.isLockEnabled = false
        assertTrue(prefs.setNewPin("2468"))
        assertNull("the user has a PIN and left the lock off", AppLockSetupFlow.onServerToolsShown(prefs))
    }

    @Test
    fun `the switch does not say that checks end when they go on`() {
        prefs.showServerTools = true
        prefs.isLockEnabled = false
        prefs.periodicSyncEnabled = true
        prefs.keepServerChecks = true
        show()
        composeRule.onNodeWithContentDescription("Settings").performClick()
        settle()
        assertEquals(1, texts("Show server tools"))
        assertEquals(0, texts("nothing is checked", substring = true))
    }

    // ---------- secrets that cannot be read ----------

    /** Storage of an installation with an SSH key, which the phone does not decrypt while [isBusy]. */
    private fun withKeystore(isBusy: () -> Boolean, block: (SecurityPreferences) -> Unit) {
        val good = com.opsdeck.app.model.SoftwareAesGcmBackend(javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
        val backend = object : com.opsdeck.app.model.PrefsCipherBackend {
            override fun encrypt(plaintext: String) = good.encrypt(plaintext)
            override fun decrypt(stored: String): String? = if (isBusy()) throw java.security.UnrecoverableKeyException("busy") else good.decrypt(stored)
        }
        val backing = ctx.getSharedPreferences("vpn_only_keystore", Context.MODE_PRIVATE)
        com.opsdeck.app.model.KeystoreEncryptedPrefs(backing, backend).edit().putString("ssh_private_key", "key").commit()
        val field = SecurityPreferences::class.java.getDeclaredField("prefs").apply { isAccessible = true }
        val before = field.get(prefs)
        field.set(prefs, com.opsdeck.app.model.KeystoreEncryptedPrefs(backing, backend))
        try {
            block(prefs)
        } finally {
            field.set(prefs, before)
            backing.edit().clear().commit()
        }
    }

    @Test
    fun `nothing is decided while a saved login cannot be read`() {
        var isBusy = true
        withKeystore({ isBusy }) { prefs ->
            assertTrue(prefs.areSecretsUnreadable())
            AppMode.setUp(ctx, isFresh = false)
            assertTrue("the tabs stay", prefs.showServerTools)
            assertFalse(prefs.nonSecretStore.contains("show_server_tools"))
            isBusy = false
            assertFalse(prefs.areSecretsUnreadable())
            AppMode.setUp(ctx, isFresh = false)
            assertTrue("the key means servers", prefs.showServerTools)
            assertTrue(prefs.nonSecretStore.contains("show_server_tools"))
        }
    }

    @Test
    fun `a new phone without a working Keystore starts without a lock, one with saved secrets keeps it`() {
        fun set(value: Boolean) = SecureStorage::class.java.getDeclaredField("isWriteBlocked").apply { isAccessible = true }.setBoolean(null, value)
        val secure = ctx.getSharedPreferences(PersistedStoreRegistry.SECURE, Context.MODE_PRIVATE)
        try {
            set(true)
            secure.edit().putString("ssh_private_key", "sealed").commit()
            AppMode.setUp(ctx, isFresh = true)
            assertTrue("an old installation looks new then", prefs.isLockEnabled)
            assertFalse(prefs.nonSecretStore.contains("show_server_tools"))
            secure.edit().clear().commit()
            AppMode.setUp(ctx, isFresh = true)
            assertFalse(prefs.isLockEnabled)
            assertFalse(prefs.showServerTools)
        } finally {
            set(false)
            secure.edit().clear().commit()
        }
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
        val ui = bridge.exportSection(ConfigSection.UI) as JsonObject
        assertEquals(false to true, ui["showServerTools"].asBoolean to ui["keepServerChecks"].asBoolean)
        assertEquals("SERVER_TOOLS", (bridge.exportSection(ConfigSection.SECURITY) as JsonObject)["lockScope"].asString)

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
