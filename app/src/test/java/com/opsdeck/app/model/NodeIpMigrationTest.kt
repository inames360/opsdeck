package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NodeIpMigrationTest {

    private lateinit var context: Context
    private lateinit var targetNode: FleetNode

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        SshConnectionManager.resetTestHooks()
        targetNode = FleetDataRepository.getInitialNodes().first()
        SshConnectionManager.recordActivity(targetNode)
    }

    @Test
    fun `IpAddressValidator strictly validates IPv4 and IPv6 literal formats`() {
        assertTrue(IpAddressValidator.isValidIpv4("198.51.100.10"))
        assertTrue(IpAddressValidator.isValidIpv4("100.64.1.1"))
        assertTrue(IpAddressValidator.isValidIpv4("127.0.0.1"))
        assertTrue(IpAddressValidator.isValidIpv4("192.168.50.10"))

        assertFalse(IpAddressValidator.isValidIpv4("999.999.999.999"))
        assertFalse(IpAddressValidator.isValidIpv4("256.1.1.1"))
        assertFalse(IpAddressValidator.isValidIpv4("abc.def.ghi.jkl"))
        assertFalse(IpAddressValidator.isValidIpv4(""))
        assertFalse(IpAddressValidator.isValidIpv4("1.2.3"))

        assertTrue(IpAddressValidator.isValidIp("2001:0db8:85a3:0000:0000:8a2e:0370:7334"))
        assertTrue(IpAddressValidator.isValidIp("::1"))
        assertTrue(IpAddressValidator.isValidIp("198.51.100.10"))
        assertFalse(IpAddressValidator.isValidIp("not-an-ip-address"))
    }

    @Test
    fun `migrateNodeIp updates public IP, evicts old SSH session, and persists changes`() = runBlocking {
        val oldPublicIp = targetNode.publicIp
        val newPublicIp = "203.0.113.100"

        val recordedSteps = mutableListOf<MigrationStepResult>()
        val result = FleetDataRepository.migrateNodeIp(
            context = context,
            node = targetNode,
            newIpRaw = newPublicIp,
            targetType = IpTargetType.PUBLIC_IP,
            updateCloudflareDns = false,
            regenerateProxyConfig = false,
            verifyRemoteConnectivity = false,
            onStepProgress = { idx, name, ok, detail ->
                recordedSteps.add(MigrationStepResult(idx, name, ok, detail))
            }
        )

        assertTrue(result.success)
        assertEquals(newPublicIp, result.updatedNode.publicIp)
        assertEquals(oldPublicIp, targetNode.publicIp) // Original node immutable

        // Verify local state persisted in repository
        val loaded = FleetDataRepository.loadSavedNodes(context)
        val migratedInRepo = loaded.find { it.hostname.equals(targetNode.hostname, ignoreCase = true) }
        assertEquals(newPublicIp, migratedInRepo?.publicIp)

        // Verify SSH session eviction step recorded in migration result
        val evictionStep = recordedSteps.find { it.stepName == "SSH Session Eviction & State Update" }
        assertTrue(evictionStep != null && evictionStep.success)

        // Verify metric history saved for migrated node
        val history = FleetMetricsHistory.nodeSamples(context, targetNode.hostname)
        assertTrue(history.isNotEmpty())
    }

    @Test
    fun `migrateNodeIp updates Tailscale overlay IP cleanly`() = runBlocking {
        val newTailscaleIp = "100.64.1.250"

        val result = FleetDataRepository.migrateNodeIp(
            context = context,
            node = targetNode,
            newIpRaw = newTailscaleIp,
            targetType = IpTargetType.TAILSCALE_IP,
            updateCloudflareDns = false,
            verifyRemoteConnectivity = false
        )

        assertTrue(result.success)
        assertEquals(newTailscaleIp, result.updatedNode.tailscaleIp)

        val loaded = FleetDataRepository.loadSavedNodes(context)
        val migratedInRepo = loaded.find { it.hostname.equals(targetNode.hostname, ignoreCase = true) }
        assertEquals(newTailscaleIp, migratedInRepo?.tailscaleIp)
        assertEquals(targetNode.publicIp, migratedInRepo?.publicIp) // Public IP untouched
    }

    @Test
    fun `migrateNodeIp rejects invalid IP address format without mutating state`() = runBlocking {
        val invalidIp = "999.888.777.666"

        val result = FleetDataRepository.migrateNodeIp(
            context = context,
            node = targetNode,
            newIpRaw = invalidIp,
            targetType = IpTargetType.PUBLIC_IP,
            verifyRemoteConnectivity = false
        )

        assertFalse(result.success)
        assertEquals("Migration aborted: Invalid IP format.", result.summaryMessage)

        val loaded = FleetDataRepository.loadSavedNodes(context)
        val inRepo = loaded.find { it.hostname.equals(targetNode.hostname, ignoreCase = true) }
        assertEquals(targetNode.publicIp, inRepo?.publicIp) // State unmodified
    }

    @Test
    fun `migrateNodeIp rejects migration when new IP is identical to current IP`() = runBlocking {
        val sameIp = targetNode.publicIp

        val result = FleetDataRepository.migrateNodeIp(
            context = context,
            node = targetNode,
            newIpRaw = sameIp,
            targetType = IpTargetType.PUBLIC_IP,
            verifyRemoteConnectivity = false
        )

        assertFalse(result.success)
        assertEquals("Migration aborted: IP address unchanged.", result.summaryMessage)
    }

    @Test
    fun `replaceHostInProxyUri updates matching IP and leaves domain-backed URIs untouched`() {
        val realityUri = "vless://00000000-0000-4000-8000-000000000302@198.51.100.12:443?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.example.com&fp=firefox&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&sid=fedcba9876543210&type=tcp&headerType=none#charlie-reality"
        val updated = FleetDataRepository.replaceHostInProxyUri(realityUri, "198.51.100.12", "203.0.113.200")
        assertTrue(updated != null)
        assertTrue(updated?.contains("@203.0.113.200:443?") == true)
        assertTrue(updated?.contains("sni=www.example.com") == true)
        assertTrue(updated?.contains("pbk=FakeRealityPublicKeyForUnitTestsOnly0000000") == true)

        val domainUri = "vless://00000000-0000-4000-8000-000000000303@alpha.example.net:443?encryption=none&security=tls&sni=alpha.example.net&type=xhttp&host=alpha.example.net&path=%2Fxhttp#alpha-xhttp"
        val untouched = FleetDataRepository.replaceHostInProxyUri(domainUri, "198.51.100.12", "203.0.113.200")
        assertEquals(null, untouched)
    }

    @Test
    fun `migrateNodeIp syncs saved VPN profile URI and prevents customNodesJson shadowing`() = runBlocking {
        val charlie = FleetDataRepository.getInitialNodes().first { it.hostname.equals("charlie", ignoreCase = true) }
        val oldIp = charlie.publicIp
        val newIp = "203.0.113.77"

        // Seed a stale customNodesJson entry for a built-in node to verify shadowing is eliminated
        FleetDataRepository.saveCustomNode(context, charlie)

        val result = FleetDataRepository.migrateNodeIp(
            context = context,
            node = charlie,
            newIpRaw = newIp,
            targetType = IpTargetType.PUBLIC_IP,
            updateCloudflareDns = false,
            regenerateProxyConfig = true,
            verifyRemoteConnectivity = false
        )

        assertTrue(result.success)
        assertEquals(newIp, result.updatedNode.publicIp)
        assertEquals(-1, result.updatedNode.networkSpeed.pingMs)

        // Reloading from repository must return the new IP (not shadowed by stale customNodesJson)
        val reloaded = FleetDataRepository.loadSavedNodes(context)
            .first { it.hostname.equals("charlie", ignoreCase = true) }
        assertEquals(newIp, reloaded.publicIp)

        // Linked VPN profile in SecurityPreferences must now dial newIp
        val vpnSettings = AppContainer.get(context).securityPreferences.loadVpnSettings()
        val maxProfile = vpnSettings.profiles.first { it.nodeHostname.equals("charlie", ignoreCase = true) }
        assertTrue(maxProfile.vlessUri.contains("@$newIp:"))
        assertFalse(maxProfile.vlessUri.contains("@$oldIp:"))
        assertEquals(com.opsdeck.app.vpn.VpnServerSwitchEngine.DELAY_UNTESTED, maxProfile.lastRealDelayMs)
    }
}
