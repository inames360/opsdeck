package com.opsdeck.app.ui

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.opsdeck.app.config.ConfigImportPlanner
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.ConfigSecretsPayload
import com.opsdeck.app.config.SecretsCodec
import com.opsdeck.app.config.SecuritySecret
import com.opsdeck.app.config.SshCredentialSecret
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.Base64Compat
import com.opsdeck.app.model.PasswordAead
import com.opsdeck.app.model.SshCredentialResolver
import com.opsdeck.app.model.SshCredentials
import com.opsdeck.app.ui.components.BlockScreenshots
import com.opsdeck.app.ui.components.SavedSecretField
import com.opsdeck.app.ui.theme.OpsDeckTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SavedSecretFieldTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var value by mutableStateOf("old-secret")

    private fun show(lines: IntRange = 1..1) = composeRule.setContent {
        OpsDeckTheme { SavedSecretField("Private key", "old-secret", value, { value = it }, lines = lines) }
    }

    private fun shows(text: String) = composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `a saved key is not shown, also not while it is replaced`() {
        show(lines = 3..5)
        assertFalse(shows("old-secret"))
        composeRule.onNodeWithContentDescription("Replace Private key").performClick()
        assertFalse(shows("old-secret"))
        composeRule.onNode(hasSetTextAction()).performTextInput("new-")
        composeRule.onNode(hasSetTextAction()).performTextInput("secret")
        assertEquals("new-secret", value)
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        assertEquals("an empty field keeps the saved one", "old-secret", value)
        assertFalse(shows("old-secret"))
        composeRule.onNodeWithText("Keep the saved one").performClick()
        composeRule.onNodeWithText("Saved").assertExists()
    }

    @Test
    fun `removing a key can be undone`() {
        show()
        composeRule.onNodeWithContentDescription("Remove Private key").performClick()
        assertEquals("", value)
        composeRule.onNodeWithText("Undo").performClick()
        assertEquals("old-secret", value)
        composeRule.onNodeWithText("Saved").assertExists()
    }

    @Test
    fun `the window opens up when the last page that needs it closed is gone`() {
        var isKeyPage by mutableStateOf(true)
        var isLocked by mutableStateOf(false)
        composeRule.setContent {
            if (isKeyPage) BlockScreenshots()
            BlockScreenshots(isOn = isLocked)
        }
        fun isBlocked(): Boolean {
            composeRule.waitForIdle()
            return composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        }
        assertTrue(isBlocked())
        isLocked = true
        assertTrue(isBlocked())
        isLocked = false
        assertTrue("the page with keys is still open", isBlocked())
        isKeyPage = false
        assertFalse(isBlocked())
    }

    @Test
    fun `a typed host gets the key and never the saved password`() {
        val resolver = SshCredentialResolver()
        val saved = SshCredentials(privateKey = "KEY", password = "fleet-password", passphrase = "phrase")
        assertEquals(saved, resolver.resolve("node", saved, null))
        assertEquals(saved.copy(password = ""), resolver.resolve("typed.example.net", saved, null, isTypedHost = true))
        assertThrows(IllegalStateException::class.java) {
            resolver.resolve("typed.example.net", saved.copy(privateKey = ""), null, isTypedHost = true)
        }
        resolver.setAdHocPassword("typed.example.net", "its-own")
        assertEquals("its-own", resolver.resolve("typed.example.net", saved, null, isTypedHost = true).password)
    }

    @Test
    fun `new files are harder to open and old files still open`() {
        val secrets = ConfigSecretsPayload(sshCredentials = SshCredentialSecret(password = "p"))
        assertThrows(IllegalArgumentException::class.java) { SecretsCodec.encrypt(secrets, "nine-char", "sha256:x") }
        val block = SecretsCodec.encrypt(secrets, "ten-chars!", "sha256:x")
        assertEquals(600_000, block.get("iterations").asInt)
        assertEquals("p", SecretsCodec.decode(block, "ten-chars!", "sha256:x").sshCredentials?.password)

        // As versions before 1.1.0-rc.17 wrote it, with a password of six characters
        val sealed = PasswordAead.seal("""{"ssh.credentials":{"password":"p"}}""".toByteArray(), "sixsix", "sha256:x".toByteArray(), 100_000)
        for (hasNumber in listOf(true, false)) {
            val old = block.deepCopy().apply {
                if (hasNumber) addProperty("iterations", 100_000) else remove("iterations")
                addProperty("salt", Base64Compat.encodeToString(sealed.salt))
                addProperty("iv", Base64Compat.encodeToString(sealed.iv))
                addProperty("ciphertext", Base64Compat.encodeToString(sealed.ciphertext))
            }
            assertEquals("p", SecretsCodec.decode(old, "sixsix", "sha256:x").sshCredentials?.password)
        }
    }

    @Test
    fun `the preview says that a file replaces the PIN`() {
        val pin = SecuritySecret(Base64Compat.encodeToString(ByteArray(32) { 1 }), Base64Compat.encodeToString(ByteArray(16) { 2 }), 6)
        val file = ConfigSecretsPayload(security = pin)
        assertTrue(ConfigImportPlanner.pinWarnings(ConfigSection.SECURITY, file).single().startsWith("Replaces your app PIN"))
        assertEquals(emptyList<String>(), ConfigImportPlanner.pinWarnings(ConfigSection.UI, file))
        assertEquals(emptyList<String>(), ConfigImportPlanner.pinWarnings(ConfigSection.SECURITY, ConfigSecretsPayload()))
    }

    @Test
    fun `a PIN counts as a try before it is checked`() {
        val prefs = AppContainer.get(composeRule.activity).securityPreferences
        prefs.resetPinLockout()
        assertEquals(1, prefs.countPinTry())
        assertEquals(1, prefs.pinFailedAttempts)
        assertEquals("the page counted more while the storage did not answer", 5, prefs.countPinTry(atLeast = 4))
        assertTrue("the wait starts before the check too", prefs.pinLockoutUntilMs > System.currentTimeMillis())
        prefs.resetPinLockout()
        assertEquals(0, prefs.pinFailedAttempts)
        assertEquals(0L, prefs.pinLockoutUntilMs)
    }
}
