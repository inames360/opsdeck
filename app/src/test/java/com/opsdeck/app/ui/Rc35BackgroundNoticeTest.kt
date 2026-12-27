package com.opsdeck.app.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.vpn.VpnBackgroundNotice
import com.opsdeck.app.ui.vpn.VpnRecoverySheet
import com.opsdeck.app.vpn.VpnEventKind
import com.opsdeck.app.vpn.VpnEventTimeline
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2400dp")
class Rc35BackgroundNoticeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @After
    fun tearDown() = VpnEventTimeline.restartForTests(null)

    private fun count(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test
    fun theNoticeAppearsAfterAndroidEndedTheVpnAndCanBeHidden() {
        VpnEventTimeline.restartForTests(null)
        composeRule.setContent { OpsDeckTheme { VpnBackgroundNotice() } }
        assertEquals(0, count("Android ended the VPN"))
        VpnEventTimeline.record(VpnEventKind.APP_ENDED, detail = "memory was low")
        composeRule.waitForIdle()
        assertEquals(1, count("Android ended the VPN"))
        composeRule.onNodeWithText("Open settings").performClick()
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, shadowOf(composeRule.activity).nextStartedActivity?.action)
        composeRule.onNodeWithText("Hide").performClick()
        composeRule.waitForIdle()
        assertEquals(0, count("Android ended the VPN"))
    }

    @Test
    fun theReportIsSharedAsAFile() {
        composeRule.setContent { OpsDeckTheme { VpnRecoverySheet("JP", "https://example.com", {}, {}, {}, {}) } }
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Share report"))
        composeRule.onNodeWithText("Share report").performClick()
        var chooser: Intent? = null
        composeRule.waitUntil(10_000) {
            chooser = chooser ?: shadowOf(composeRule.activity).nextStartedActivity
            chooser != null
        }
        @Suppress("DEPRECATION")
        val send = chooser?.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        @Suppress("DEPRECATION")
        val uri = send?.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
        assertNotNull(uri)
        val context: Context = composeRule.activity
        val text = java.io.File(context.cacheDir, "shared").listFiles().orEmpty().single { it.name.startsWith("opsdeck-vpn-report-") }.readText()
        assertTrue(text, text.startsWith("OpsDeck VPN report"))
    }
}
