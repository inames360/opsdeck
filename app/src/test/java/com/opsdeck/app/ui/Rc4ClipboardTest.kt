package com.opsdeck.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.components.ErrorBoundaryController
import com.opsdeck.app.ui.components.ShareUtils
import com.opsdeck.app.ui.config.ConfigSshCredentialsCard
import com.opsdeck.app.ui.theme.OpsDeckTheme
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 1.0.0-rc.4 S13: sensitive clips are cleared after 45 s; the SSH private key has no copy button. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Rc4ClipboardTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val ctx: Context get() = composeRule.activity
    private val clipboard: ClipboardManager get() = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun clipText(): String? = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    @Test
    fun `sensitive clip is cleared after 45 seconds`() {
        assertTrue(ShareUtils.copyToClipboard(ctx, "tskey-api-0000000000", "Tailscale API key", showLegacyToast = false))
        idleFor(ShareUtils.SENSITIVE_CLIP_CLEAR_MS - 1_000L)
        assertEquals("tskey-api-0000000000", clipText())
        idleFor(2_000L)
        assertTrue("sensitive clip must be gone", clipText().isNullOrEmpty())
    }

    @Test
    fun `a clip the user copied afterwards is never cleared`() {
        ShareUtils.copyToClipboard(ctx, "vless://00000000-0000-4000-8000-000000000001@203.0.113.10:443#alpha", "Proxy URI", showLegacyToast = false)
        clipboard.setPrimaryClip(ClipData.newPlainText("note", "user text"))
        idleFor(ShareUtils.SENSITIVE_CLIP_CLEAR_MS + 1_000L)
        assertEquals("user text", clipText())
    }

    @Test
    fun `non sensitive clip stays`() {
        ShareUtils.copyToClipboard(ctx, "203.0.113.10", "IP", showLegacyToast = false)
        idleFor(ShareUtils.SENSITIVE_CLIP_CLEAR_MS + 1_000L)
        assertEquals("203.0.113.10", clipText())
    }

    @Test
    fun `SSH private key card has no copy button`() {
        val prefs = AppContainer.get(ctx).securityPreferences
        composeRule.setContent {
            OpsDeckTheme {
                ConfigSshCredentialsCard(
                    securityPrefs = prefs,
                    cfTokenInput = "",
                    onCfTokenChange = {},
                    cfZoneIdInput = "",
                    onCfZoneIdChange = {},
                    isTokenMasked = true,
                    onToggleTokenMask = {},
                    isZoneMasked = true,
                    onToggleZoneMask = {},
                    errorBoundary = ErrorBoundaryController(),
                    onCredentialsSaved = {}
                )
            }
        }
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("SSH authentication & private key").fetchSemanticsNodes().isNotEmpty())
        assertFalse(composeRule.onAllNodesWithContentDescription("Copy SSH Key").fetchSemanticsNodes().isNotEmpty())
    }
}
