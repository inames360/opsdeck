package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.buildXrayConfigJson
import com.google.gson.JsonParser
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchitectureAndSecurityUpgradeTest {

    @Test
    fun `SshCommandResult distinguishes exitCode 0 content starting with ERROR from command failure`() {
        val benignLogResult = SshCommandResult(
            exitCode = 0,
            stdout = "ERROR: benign kernel message in log file",
            stderr = ""
        )
        assertTrue(benignLogResult.isSuccess)

        val failedResult = SshCommandResult(
            exitCode = 7,
            stdout = "",
            stderr = "permission denied"
        )
        assertFalse(failedResult.isSuccess)
        assertTrue(failedResult.toLegacyString().startsWith("ERROR: Remote command exited 7"))
    }

    @Test
    fun `SecurityPreferences hashes custom 4-to-8 digit PINs with PBKDF2 and migrates legacy user_pin`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val fallbackPrefs = ctx.getSharedPreferences("opsdeck_sec_fallback", Context.MODE_PRIVATE)
        fallbackPrefs.edit().clear().commit()
        val sec = SecurityPreferences(ctx)
        try {
            // Fresh install defaults to 4-digit "1234"
            assertEquals(4, sec.pinLength)
            assertTrue(sec.verifyPin("1234"))
            assertFalse(sec.verifyPin("0000"))

            // Updating to 6-digit PIN stores PBKDF2 hash+salt without plaintext
            assertFalse(sec.updatePin("1234", "\uFF11\uFF12\uFF13\uFF14")) // reject non-ASCII Unicode digits
            assertTrue(sec.updatePin("1234", "654321"))
            assertEquals(6, sec.pinLength)
            assertTrue(sec.verifyPin("654321"))
            assertFalse(sec.verifyPin("1234"))
            assertFalse(fallbackPrefs.contains("user_pin"))
            assertTrue(fallbackPrefs.contains("user_pin_hash_v2"))
            assertTrue(fallbackPrefs.contains("user_pin_salt_v2"))

            // Legacy plaintext user_pin migrates transparently on verifyPin
            fallbackPrefs.edit()
                .remove("user_pin_hash_v2")
                .remove("user_pin_salt_v2")
                .remove("user_pin_len_v2")
                .putString("user_pin", "9876")
                .commit()
            assertTrue(sec.verifyPin("9876"))
            assertEquals(4, sec.pinLength)
            assertFalse(fallbackPrefs.contains("user_pin"))
            assertTrue(fallbackPrefs.contains("user_pin_hash_v2"))
        } finally {
            sec.resetPinToDefault()
        }
    }

    @Test
    fun `TofuHostKeyRepository pins unseen host on first visit and rejects key changes`() {
        // Initialize BouncyCastle EdDSA config in JSch
        SshCredentials("", "", "").createClient()
        val jsch = JSch()
        val kp1 = KeyPair.genKeyPair(jsch, KeyPair.ED25519)
        val kp2 = KeyPair.genKeyPair(jsch, KeyPair.ED25519)
        val blob1 = kp1.publicKeyBlob
        val blob2 = kp2.publicKeyBlob
        kp1.dispose()
        kp2.dispose()

        val pinnedLines = mutableListOf<String>()
        val tofuRepo = TofuHostKeyRepository(
            jsch = jsch,
            knownHostsLines = emptyList(),
            strictChecking = false,
            onTrustNewHost = { pinnedLines.add(it) }
        )

        assertEquals(HostKeyRepository.OK, tofuRepo.check("[10.0.0.1]:2222", blob1))
        assertEquals(1, pinnedLines.size)
        assertTrue(pinnedLines[0].startsWith("[10.0.0.1]:2222 "))

        // Same key succeeds without re-adding
        assertEquals(HostKeyRepository.OK, tofuRepo.check("[10.0.0.1]:2222", blob1))
        assertEquals(1, pinnedLines.size)

        // Different key for pinned host triggers CHANGED mismatch
        assertEquals(HostKeyRepository.CHANGED, tofuRepo.check("[10.0.0.1]:2222", blob2))

        // Strict mode rejects unknown host immediately
        val strictRepo = TofuHostKeyRepository(
            jsch = jsch,
            knownHostsLines = emptyList(),
            strictChecking = true
        )
        assertEquals(HostKeyRepository.NOT_INCLUDED, strictRepo.check("[10.0.0.2]:2222", blob1))
    }

    @Test
    fun `MetricsHistoryDatabase appendBatchAndPrune caps per-host rows and retains newest samples`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = MetricsHistoryDatabase.get(ctx)
        db.deleteHost("wal-test-host")

        val batch = (1..8).map { idx ->
            "wal-test-host" to MetricSample(
                timestampMs = idx * 1_000L,
                online = true,
                pingMs = 20 + idx,
                cpuPercent = idx * 5f,
                memPercent = 40f,
                diskPercent = 50f,
                rxBytesPerSec = idx * 100L,
                txBytesPerSec = idx * 50L,
                temperatureC = 42f
            )
        }
        db.appendBatchAndPrune(batch, maxPerNode = 5)
        val loaded = db.loadAll(maxPerNode = 120)["wal-test-host"]?.toList().orEmpty()
        assertEquals(5, loaded.size)
        assertEquals(listOf(4_000L, 5_000L, 6_000L, 7_000L, 8_000L), loaded.map { it.timestampMs })
    }

    @Test
    fun `XrayConfigBuilder emits authenticated loopback http-in in TUN_VPN mode and keeps default clean`() {
        val sampleUri =
            "vless://11111111-2222-3333-4444-555555555555@203.0.113.4:443?security=reality&sni=www.example.org&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&sid=1234#Test"

        val defaultJson = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = sampleUri,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockEnabled = false,
            lowPowerMode = true
        )
        val defaultHttpIn = JsonParser.parseString(defaultJson).asJsonObject
            .getAsJsonArray("inbounds").first { it.asJsonObject.get("tag").asString == "http-in" }.asJsonObject
        assertEquals(10809, defaultHttpIn.get("port").asInt)
        assertNull(defaultHttpIn.get("settings"))

        val authJson = XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = sampleUri,
            routingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
            adBlockEnabled = false,
            lowPowerMode = true,
            localHttpProxyPort = 28199,
            localHttpProxyUser = "sbx",
            localHttpProxyPassword = "secret-token"
        )
        val authHttpIn = JsonParser.parseString(authJson).asJsonObject
            .getAsJsonArray("inbounds").first { it.asJsonObject.get("tag").asString == "http-in" }.asJsonObject
        assertEquals(28199, authHttpIn.get("port").asInt)
        val acct = authHttpIn.getAsJsonObject("settings").getAsJsonArray("accounts")[0].asJsonObject
        assertEquals("sbx", acct.get("user").asString)
        assertEquals("secret-token", acct.get("pass").asString)
    }

    @Test
    fun `TerminalEmulator dirty-row cached render preserves ANSI styling and scrolls cleanly`() {
        val term = TerminalEmulator(40, 6)
        term.append("\u001B[32mOK\u001B[0m first\r\n")
        term.append("second line\r\n")
        val firstRender = term.render()
        assertTrue(firstRender.text.contains("OK first"))
        assertTrue(firstRender.text.contains("second line"))
        assertTrue(firstRender.spanStyles.any { it.item.color.value != 0UL })

        // Partial line overwrite + CSI erase line + scroll past 6 rows
        term.append("\u001B[2Kcleared")
        for (i in 3..10) {
            term.append("\r\nrow-$i")
        }
        val scrolledText = term.render().text
        assertTrue(scrolledText.contains("row-10"))
        assertFalse(scrolledText.contains("OK first"))
    }

    @Test
    fun `NodeProbeScriptBuilder uses zero-sleep delta on warm probe and guards counter reset`() {
        val node = FleetNode(hostname = "script-test-node", publicIp = "203.0.113.4")
        NodeProbeScriptBuilder.clearHost(node.hostname)

        val coldScript = NodeProbeScriptBuilder.buildProbeScript(node, warmSnapshot = null)
        assertTrue(coldScript.contains("sleep 0.25"))
        assertTrue(coldScript.contains("SAMPLE|"))

        val snap = HostCounterSnapshot(
            cpuStatLine = "cpu  100 0 50 850 0 0 0 0",
            netRxBytes = 10_000L,
            netTxBytes = 5_000L,
            capturedAtMs = 1_000L
        )
        val warmScript = NodeProbeScriptBuilder.buildProbeScript(node, warmSnapshot = snap)
        assertFalse(warmScript.contains("sleep "))
        assertTrue(warmScript.contains("SAMPLE|0||"))

        assertEquals(2_000L, NodeProbeScriptBuilder.computeNetRateBps(10_000L, 14_000L, 2_000L))
        // Counter reset after remote reboot returns 0 instead of negative delta
        assertEquals(0L, NodeProbeScriptBuilder.computeNetRateBps(50_000L, 1_200L, 2_000L))
    }
}
