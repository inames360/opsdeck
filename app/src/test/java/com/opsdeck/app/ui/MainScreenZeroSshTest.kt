package com.opsdeck.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.work.testing.WorkManagerTestInitHelper
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.model.SshPool
import com.opsdeck.app.ui.theme.OpsDeckTheme
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies Invariant 1 (Zero automatic SSH on launch, unlock, or tab switch):
 * mounts [MainScreen] with a fake [SshConnectionManager] interceptor and asserts zero
 * SSH connection attempts across cold launch, PIN unlock, and switching through every [NavTab].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class MainScreenZeroSshTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val fakeConnectCalls = AtomicInteger(0)
    private lateinit var pool: SshPool
    private var callsBefore = 0

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(composeRule.activity.applicationContext)
        // AppContainer is a process-wide singleton: clear node caches other tests in this JVM may have saved,
        // so this test always starts from a never-probed fleet
        com.opsdeck.app.model.AppContainer.get(composeRule.activity.applicationContext).securityPreferences.apply {
            cachedNodesJson = "[]"
            customNodesJson = "[]"
        }
        fakeConnectCalls.set(0)
        pool = AppContainer.get(composeRule.activity).ssh
        callsBefore = pool.sessions.acquireCallCount()
        pool.sessions.testAcquireInterceptor = { node, _ ->
            fakeConnectCalls.incrementAndGet()
            throw AssertionError("Unexpected automatic SSH connect to ${node.hostname}")
        }
    }

    @After
    fun tearDown() {
        pool.sessions.testAcquireInterceptor = null
    }

    @Test
    fun `MainScreen makes zero SSH connect calls across launch, unlock, and switching through every tab`() {
        LockTestSupport.useCustomPin(composeRule)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            OpsDeckTheme {
                MainScreen()
            }
        }
        composeRule.mainClock.advanceTimeBy(1_500)

        // 1. Cold launch on SecurityLockScreen: zero SSH connection attempts
        assertEquals(0, fakeConnectCalls.get())
        assertEquals(callsBefore, pool.sessions.acquireCallCount())

        // 2. Unlock with a 4-digit PIN: zero SSH connection attempts
        // With the paused test clock the lock screen and the post-unlock dashboard need several frames to settle;
        // let them go idle so taps land on laid-out keys and assertions see the dashboard
        // rc.4: the default PIN would open the set-a-PIN dialog, so these tests unlock with a custom PIN
        LockTestSupport.unlock(composeRule)
        assertEquals(0, fakeConnectCalls.get())
        assertEquals(callsBefore, pool.sessions.acquireCallCount())

        // 3. Verify ISSUE-01 first-probe banner is visible on Dashboard when all nodes are unprobed, with zero SSH calls
        composeRule.onNodeWithText("Check your nodes for the first time").assertExists()
        assertEquals(0, fakeConnectCalls.get())

        // 4. Switch through every bottom navigation tab (Home, Nodes, Services, Terminal, Tools)
        NavTab.WITH_SERVER_TOOLS.forEach { tab ->
            val matchNodes = composeRule.onAllNodesWithText(tab.title)
            val count = matchNodes.fetchSemanticsNodes().size
            if (count > 0) {
                matchNodes[count - 1].performClick()
            }
            composeRule.mainClock.advanceTimeBy(1_000)
            composeRule.mainClock.advanceTimeBy(1_000)
            if (tab == NavTab.DASHBOARD || tab == NavTab.NODES) {
                composeRule.onNodeWithText("Check your nodes for the first time").assertExists()
            }
            assertEquals("Zero SSH connects expected after switching to ${tab.title}", 0, fakeConnectCalls.get())
            assertEquals("Zero acquire calls expected after switching to ${tab.title}", callsBefore, pool.sessions.acquireCallCount())
        }
    }
}
