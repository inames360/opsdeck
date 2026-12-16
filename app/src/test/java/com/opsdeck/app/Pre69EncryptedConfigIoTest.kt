package com.opsdeck.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.ConfigExporter
import com.opsdeck.app.config.ConfigFormatException
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.ConfigSecretsPayload
import com.opsdeck.app.config.DnsSecret
import com.opsdeck.app.config.ImportMode
import com.opsdeck.app.config.SecretsCodec
import com.opsdeck.app.config.SshCredentialSecret
import com.opsdeck.app.config.TailscaleSecret
import com.opsdeck.app.config.VpnSecret
import com.opsdeck.app.model.AppContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for 1.0.0-pre.69 (Cycle 6/30):
 * Encrypted Export/Backup & Portable Secret Management.
 */
@RunWith(RobolectricTestRunner::class)
class Pre69EncryptedConfigIoTest {

    @Test
    fun secretsCodec_rejectWhitespaceOnlyPasswords_andClarifyAadChecksumError() {
        val sample = ConfigSecretsPayload(dns = DnsSecret("tok-demo"))
        val checksum = "sha256:" + "c".repeat(64)

        assertThrows(IllegalArgumentException::class.java) {
            SecretsCodec.encrypt(sample, "      ", checksum)
        }

        val sealed = SecretsCodec.encrypt(sample, "strong-passphrase", checksum)
        val missingChecksumErr = assertThrows(ConfigFormatException::class.java) {
            SecretsCodec.decode(sealed, "strong-passphrase", "")
        }
        assertTrue(missingChecksumErr.message.orEmpty().contains("checksum", ignoreCase = true))

        assertThrows(SecretsCodec.WrongPasswordException::class.java) {
            SecretsCodec.decode(sealed, "wrong-passphrase", checksum)
        }
    }

    @Test
    fun partialSectionEncryptedExport_strictlyFiltersSecretsToSelectedSections() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = AppContainer.get(context).securityPreferences
        prefs.sshPassword = "secret-ssh-password"
        prefs.cloudflareApiToken = "secret-cf-token"
        prefs.updatePin("1234", "5678")

        val vpnImport = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 2,
              "sections": {
                "vpn": {
                  "version": 1,
                  "data": { "profiles": [{ "id": "p-only", "name": "Only VPN" }], "activeProfileId": "p-only" }
                }
              },
              "secrets": {
                "encoding": "plaintext",
                "data": {
                  "vpn": { "profileUris": { "p-only": "vless://11111111-2222-3333-4444-555555555555@vpn.example.com:443#Only" } }
                }
              }
            }
        """.trimIndent()
        val planIn = ConfigImporter.prepare(vpnImport, password = null)
        ConfigImporter.apply(context, planIn, mapOf(ConfigSection.VPN to ImportMode.REPLACE))

        val partialExport = ConfigExporter.export(
            context,
            ConfigExporter.Options(
                secretsMode = ConfigExporter.SecretsMode.ENCRYPTED,
                password = "export-password",
                sections = setOf(ConfigSection.VPN)
            )
        )
        assertFalse(partialExport.contains("secret-ssh-password"))
        assertFalse(partialExport.contains("secret-cf-token"))

        val partialPlan = ConfigImporter.prepare(partialExport, password = "export-password")
        assertNotNull(partialPlan.secrets?.vpn)
        assertNull(partialPlan.secrets?.sshCredentials)
        assertNull(partialPlan.secrets?.dns)
        assertNull(partialPlan.secrets?.security)
    }

    @Test
    fun filterSecrets_preservesAll7BlocksWhenAllSectionsSelected() {
        val all = ConfigSecretsPayload(
            sshCredentials = SshCredentialSecret(password = "p"),
            hostOverrides = mapOf("h1" to SshCredentialSecret(password = "hp")),
            dns = DnsSecret("cf"),
            vpn = VpnSecret(mapOf("v1" to "vless://11111111-2222-3333-4444-555555555555@example.com:443")),
            tailscale = TailscaleSecret(apiKey = "tskey-api-demo")
        )
        val filtered = ConfigExporter.filterSecrets(all, ConfigSection.entries.toSet())
        assertEquals(all, filtered)
    }
}
