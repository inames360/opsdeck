package com.opsdeck.app.config

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.opsdeck.app.model.AesGcmWireFormat
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetInventory
import com.opsdeck.app.model.GcpCloudAccount
import com.opsdeck.app.model.KeystoreEncryptedPrefs
import com.opsdeck.app.model.PrefsCipherBackend
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.TailscaleAclClient
import com.opsdeck.app.model.TailscaleApiSettings
import com.opsdeck.app.ui.components.ErrorBoundaryController
import com.opsdeck.app.ui.components.olderLogEntriesText
import com.opsdeck.app.ui.config.CloudflarePage
import com.opsdeck.app.ui.config.SshSignInPage
import com.opsdeck.app.ui.config.gcpSavedMessage
import com.opsdeck.app.ui.config.incompleteExportText
import com.opsdeck.app.ui.config.removesOtherTailscaleSignIn
import com.opsdeck.app.ui.theme.OpsDeckTheme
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

/** Settings pages: removing a sign-in, replacing one, what a save or an export says, the node list import. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2400dp")
class SettingsFixesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context get() = composeRule.activity.applicationContext
    private lateinit var prefs: SecurityPreferences

    @Before
    fun setUp() {
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        prefs = AppContainer.get(context).securityPreferences
        prefs.invalidateCaches()
    }

    @After
    fun tearDown() {
        prefs.rawPrefs().edit().clear().commit()
        context.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
        prefs.invalidateCaches()
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
    }

    @Test
    fun emptySaveRemovesTheSshSignInAfterAQuestion() {
        prefs.sshPassword = "old-password"
        prefs.strictHostKeyChecking = true
        composeRule.setContent {
            OpsDeckTheme {
                SshSignInPage(prefs, onCfTokenChange = {}, onCfZoneIdChange = {}, errorBoundary = ErrorBoundaryController(), onCredentialsSaved = {})
            }
        }
        assertTrue("a saved password is not shown again", composeRule.onAllNodesWithText("old-password").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithContentDescription("Remove Password (if you use no key)").performClick()
        composeRule.onNodeWithText("Removed when you save").assertExists()
        composeRule.onNodeWithText("Save").performClick()
        composeRule.onNodeWithText("Remove the saved SSH sign-in?").assertExists()
        assertEquals("nothing is removed before the answer", "old-password", prefs.sshPassword)
        composeRule.onNodeWithText("Remove").performClick()
        composeRule.waitForIdle()
        assertEquals("", prefs.sshPassword)
        assertTrue("the switch for known hosts is not part of the sign-in", prefs.strictHostKeyChecking)
        composeRule.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun aSpaceBehindTheCloudflareTokenIsNoUnsavedChange() {
        var token by mutableStateOf("token-1 ")
        var zone by mutableStateOf("zone-1")
        var hasUnsaved = false
        composeRule.setContent {
            OpsDeckTheme {
                CloudflarePage(prefs, token, { token = it }, zone, { zone = it }, onSaved = {}, onUnsavedChange = { hasUnsaved = it })
            }
        }
        composeRule.waitForIdle()
        assertTrue(hasUnsaved)
        composeRule.onNodeWithText("Save").performClick()
        composeRule.waitForIdle()
        assertEquals("token-1", token)
        assertEquals("token-1", prefs.cloudflareApiToken)
        assertFalse(hasUnsaved)
    }

    @Test
    fun savingOneTailscaleSignInAsksWhenTheOtherIsStored() {
        val client = TailscaleApiSettings(oauthClientId = "id", oauthClientSecret = "secret")
        val token = TailscaleApiSettings(apiKey = "token")
        assertTrue(removesOtherTailscaleSignIn(saved = client, updated = token, useOAuthTab = false))
        assertTrue(removesOtherTailscaleSignIn(saved = token, updated = client, useOAuthTab = true))
        assertFalse(removesOtherTailscaleSignIn(saved = client, updated = client.copy(oauthClientSecret = "new"), useOAuthTab = true))
        assertFalse(removesOtherTailscaleSignIn(saved = TailscaleApiSettings(), updated = token, useOAuthTab = false))
        assertFalse("the user cleared this kind on its own tab", removesOtherTailscaleSignIn(saved = token, updated = TailscaleApiSettings(), useOAuthTab = false))
    }

    @Test
    fun aGoogleKeyWithoutAZoneIsNotCalledReady() {
        val key = """{"project_id":"demo","client_email":"a@example.com","private_key":"PRIVATE KEY"}"""
        assertEquals("Saved. The zone is still missing", gcpSavedMessage(GcpCloudAccount(key, "", "vm-1")))
        assertEquals("Saved. The instance name is still missing", gcpSavedMessage(GcpCloudAccount(key, "europe-west4-a", "")))
        assertEquals("Saved GCP key for project demo (europe-west4-a/vm-1)", gcpSavedMessage(GcpCloudAccount(key, "europe-west4-a", "vm-1")))
        assertTrue(gcpSavedMessage(GcpCloudAccount("no key", "europe-west4-a", "vm-1")).startsWith("Saved draft"))
    }

    @Test
    fun aFullExportIsNotTakenForANodeList() {
        listOf("""{"format":"opsdeck-config"}""", "no json at all").forEach { raw ->
            val message = FleetInventory.importFleetJson(raw).exceptionOrNull()?.message.orEmpty()
            assertTrue(message, message.startsWith("This is not a node list."))
        }
    }

    @Test
    fun theLogSaysHowManyEntriesAreNotShown() {
        assertNull(olderLogEntriesText(0))
        assertEquals("1 older entry is not shown here. Use Copy to see all.", olderLogEntriesText(1))
        assertEquals("210 older entries are not shown here. Use Copy to see all.", olderLogEntriesText(210))
    }

    @Test
    fun theRelayWithTheOldIpWinsAndARightOneIsNoFailure() {
        val policy = """
            { "derpMap": { "Regions": { "900": { "Nodes": [
              { "Name": "a", "HostName": "bravo.example.org", "IPv4": "192.0.2.1" },
              { "Name": "b", "HostName": "relay.example.net", "IPv4": "198.51.100.11" }
            ] } } } }
        """.trimIndent()
        val moved = TailscaleAclClient.replaceDerpMapIpv4(policy, oldIp = "198.51.100.11", newIp = "203.0.113.5", hostHints = listOf("bravo"))
        assertTrue(moved.updated)
        assertEquals("relay.example.net", moved.matchedHost)
        assertTrue(moved.newHujson.contains("192.0.2.1"))
        val again = TailscaleAclClient.replaceDerpMapIpv4(moved.newHujson, oldIp = "198.51.100.11", newIp = "203.0.113.5", hostHints = listOf("relay.example.net"))
        assertFalse(again.updated)
        assertTrue(again.isAlreadyCurrent)
        val unknown = TailscaleAclClient.replaceDerpMapIpv4(policy, oldIp = "198.51.100.99", newIp = "203.0.113.5", hostHints = listOf("charlie"))
        assertFalse(unknown.updated || unknown.isAlreadyCurrent)
    }

    @Test
    fun anExportNamesWhatCouldNotBeRead() {
        assertEquals(emptyList<String>(), ConfigExporter.unreadableKinds(context, withSecrets = true))
        var isBusy = false
        val backend = object : PrefsCipherBackend {
            override fun encrypt(plaintext: String): String = AesGcmWireFormat.PREFIX + plaintext.reversed()
            override fun decrypt(stored: String): String? {
                val plain = stored.removePrefix(AesGcmWireFormat.PREFIX).reversed()
                if (isBusy && plain.contains("busy-token")) throw java.security.ProviderException("Keystore does not answer")
                return plain
            }
        }
        val backing = context.getSharedPreferences("settings_fixes_keystore", Context.MODE_PRIVATE)
        val field = SecurityPreferences::class.java.getDeclaredField("prefs").apply { isAccessible = true }
        val original = field.get(prefs)
        try {
            field.set(prefs, KeystoreEncryptedPrefs(backing, backend))
            prefs.saveTailscaleApiSettings(TailscaleApiSettings(apiKey = "busy-token"))
            // A new process: nothing is in memory yet
            field.set(prefs, KeystoreEncryptedPrefs(backing, backend))
            prefs.invalidateCaches()
            isBusy = true
            ConfigExporter.export(context)
            assertEquals(listOf(ConfigSection.TAILSCALE.title), ConfigExporter.unreadableKinds(context, withSecrets = false))
            isBusy = false
            ConfigExporter.export(context)
            assertEquals(emptyList<String>(), ConfigExporter.unreadableKinds(context, withSecrets = false))
        } finally {
            backing.edit().clear().commit()
            field.set(prefs, original)
            prefs.invalidateCaches()
        }
    }

    @Test
    fun aFileWithoutSecretsDoesNotMissTheSecretsItNeverHolds() {
        val unreadable = setOf("ssh_password", "ssh_private_key", "user_pin_hash_v2", "xray_vpn_settings_json", ConfigDeviceBridge.KEY_IDS)
        assertEquals(listOf(ConfigSection.VPN.title), ConfigExporter.missingKinds(unreadable, withSecrets = false))
        assertEquals(listOf("PIN", "SSH sign-in", ConfigSection.VPN.title), ConfigExporter.missingKinds(unreadable, withSecrets = true))
        val text = incompleteExportText(listOf("PIN", "SSH sign-in"), isEncrypted = true)
        assertTrue(text, text.contains("Could not be read: PIN, SSH sign-in."))
    }
}
