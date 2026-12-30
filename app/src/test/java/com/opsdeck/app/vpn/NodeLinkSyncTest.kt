package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshCommandResult
import com.opsdeck.app.model.SshCommandRunner
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A link that a node gives, and the servers in the app that belong to the node. */
@RunWith(RobolectricTestRunner::class)
class NodeLinkSyncTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val node = FleetNode(hostname = "charlie", tailscaleIp = "100.64.0.3", publicIp = "198.51.100.12")
    private val id = "00000000-0000-4000-8000-000000000305"
    private val key = "FakeRealityPublicKeyForUnitTestsOnly0000000"
    private fun reality(sni: String = "www.example.com", port: Int = 443, pbk: String = "&pbk=$key") =
        "vless://$id@198.51.100.12:$port?type=tcp&security=reality&sni=$sni&fp=chrome&sid=01$pbk&flow=xtls-rprx-vision#charlie"
    private val cdn = "vless://$id@cdn.example.com:443?type=xhttp&security=tls&sni=cdn.example.com&host=cdn.example.com&path=/x#cdn"

    /** Answers one command after the other. */
    private fun ssh(vararg answers: SshCommandResult) = object : SshCommandRunner {
        val left = ArrayDeque(answers.toList())
        override suspend fun run(node: FleetNode, command: String, timeoutMs: Long, context: Context?, idempotent: Boolean) = left.removeFirst()
    }

    private val prefs get() = AppContainer.get(context).securityPreferences

    @After
    fun tearDown() = AppContainer.resetForTests()

    @Test
    fun `a link that cannot connect does not count as found`() = runTest {
        suspend fun fetch(out: String) = VlessSshFetcher.fetchLiveVlessUri(node, context, ssh(SshCommandResult(0, out, "")))
        assertEquals(reality(), fetch(reality()).getOrNull())
        assertTrue(fetch(reality(pbk = "")).exceptionOrNull()?.message.orEmpty().contains("pbk"))
        assertTrue(fetch("vless://$id@:443?type=tcp&security=none").isFailure)
    }

    @Test
    fun `a node gives its link only to the server of that kind`() {
        val direct = VpnProfile("a", "Direct", reality(), nodeHostname = "charlie")
        val behindCdn = VpnProfile("b", "CDN", cdn, nodeHostname = "charlie")
        val second = VpnProfile("c", "Second port", reality(port = 8443), nodeHostname = "charlie")
        assertEquals("a", VlessSshFetcher.profileForLink(listOf(behindCdn, direct), reality(sni = "www.example.net"))?.id)
        assertEquals("b", VlessSshFetcher.profileForLink(listOf(direct, behindCdn), cdn)?.id)
        assertEquals("c", VlessSshFetcher.profileForLink(listOf(direct, second), reality(port = 8443))?.id)
        assertEquals("the only one is always updated", "b", VlessSshFetcher.profileForLink(listOf(behindCdn), reality())?.id)
        assertEquals(null, VlessSshFetcher.profileForLink(listOf(behindCdn, behindCdn.copy(id = "d")), reality()))
    }

    @Test
    fun `an SNI change whose answer got lost is still saved in the app`() = runTest {
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(VpnProfile("a", "Direct", reality(), nodeHostname = "charlie"))))
        val lost = SshCommandResult(-1, "", "", "ERROR: session is down")
        val result = RealitySniServerUpdater.updateServerAndAppSni(
            context, node, "www.example.net", sshRunner = ssh(lost, lost, SshCommandResult(0, reality(sni = "www.example.net", pbk = ""), ""))
        )
        assertTrue(result.isSuccess)
        assertTrue(prefs.loadVpnSettings().profiles.single().vlessUri.contains("sni=www.example.net"))
    }

    @Test
    fun `an SNI change that failed leaves the app alone`() = runTest {
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(VpnProfile("a", "Direct", reality(), nodeHostname = "charlie"))))
        val refused = SshCommandResult(1, "ERROR: Failed restarting xray systemd service (restored backup)", "")
        assertTrue(RealitySniServerUpdater.updateServerAndAppSni(context, node, "www.example.net", sshRunner = ssh(refused)).isFailure)
        val lost = SshCommandResult(-1, "", "", "ERROR: session is down")
        val unchanged = SshCommandResult(0, reality(), "")
        assertTrue(RealitySniServerUpdater.updateServerAndAppSni(context, node, "www.example.net", sshRunner = ssh(lost, unchanged)).isFailure)
        assertTrue(prefs.loadVpnSettings().profiles.single().vlessUri.contains("sni=www.example.com"))
    }

    @Test
    fun `an SNI change finds an imported server by its address`() = runTest {
        val ok = SshCommandResult(0, "OK: Updated", "")
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(VpnProfile("a", "Imported", reality()))))
        val found = RealitySniServerUpdater.updateServerAndAppSni(context, node, "www.example.net", sshRunner = ssh(ok)).getOrThrow()
        assertTrue(found, "server + app" in found)
        assertTrue(prefs.loadVpnSettings().profiles.single().vlessUri.contains("sni=www.example.net"))
        prefs.saveVpnSettings(VpnSettings(profiles = listOf(VpnProfile("b", "Other", cdn))))
        val none = RealitySniServerUpdater.updateServerAndAppSni(context, node, "www.example.net", sshRunner = ssh(ok)).getOrThrow()
        assertTrue(none, "No saved VPN server" in none)
    }
}
