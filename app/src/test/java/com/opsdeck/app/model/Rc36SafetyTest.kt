package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.ui.components.SftpExplorerViewModel
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** 1.0.0-rc.36: an IP change never touches another VM and can always be finished; SFTP deletes only what was chosen. */
@RunWith(RobolectricTestRunner::class)
class Rc36SafetyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val pending = PendingIpRotations(context)
    private val pem = newTestKeyPem()
    private val oci = OciRegionAccount("eu-frankfurt-1", "tenancy", "user", "11:22", pem)
    private val gcp = GcpCloudAccount(
        serviceAccountJson = """{"project_id":"p","client_email":"a@example.com","private_key":${FleetDataRepository.gson.toJson(pem)}}""",
        zone = "zone-a", instanceName = "vm-a"
    )
    private val sent = mutableListOf<String>()

    @After
    fun tearDown() {
        OciIpRotator.transportForTests = null
        GcpIpRotator.transportForTests = null
        AppContainer.resetForTests()
    }

    private fun natted(ip: String) = 200 to
        """{"networkInterfaces":[{"name":"nic0","accessConfigs":[${if (ip.isEmpty()) "" else """{"name":"nat","natIP":"$ip","networkTier":"PREMIUM"}"""}]}]}"""

    /** VM name to its address; a delete empties it and an add assigns [newIp]. */
    private fun fakeGcp(vms: MutableMap<String, String>, newIp: String = "192.0.2.99", canAdd: () -> Boolean = { true }) {
        GcpIpRotator.transportForTests = { method, url, _ ->
            val vm = url.substringAfter("/instances/").substringBefore("/").substringBefore("?")
            sent += "$method $vm ${url.substringAfterLast("/").substringBefore("?")}"
            when {
                vm !in vms -> 404 to "{}"
                method == "GET" -> natted(vms.getValue(vm))
                "deleteAccessConfig" in url -> { vms[vm] = ""; 200 to "{}" }
                canAdd() -> { vms[vm] = newIp; 200 to "{}" }
                else -> 400 to "quota"
            }
        }
    }

    @Test
    fun `Google Cloud replaces the address on the VM that has it`() = runBlocking {
        val vms = mutableMapOf("vm-a" to "192.0.2.1", "vm-b" to "192.0.2.2")
        fakeGcp(vms)
        val result = GcpIpRotator.rotateEphemeralPublicIp(gcp, listOf("vm-a", "vm-b"), "192.0.2.2", pending).getOrThrow()
        assertEquals("192.0.2.99", result.newPublicIp)
        assertEquals(mapOf("vm-a" to "192.0.2.1", "vm-b" to "192.0.2.99"), vms)
    }

    @Test
    fun `Google Cloud changes nothing when no VM has the address`() = runBlocking {
        val vms = mutableMapOf("vm-a" to "192.0.2.1", "vm-b" to "")
        fakeGcp(vms)
        val error = GcpIpRotator.rotateEphemeralPublicIp(gcp, listOf("vm-a", "vm-b", "vm-c"), "192.0.2.7", pending).exceptionOrNull()!!
        assertTrue(error.message, error.message!!.contains("vm-a has 192.0.2.1, vm-b has no public IP, vm-c does not exist"))
        assertTrue(sent.toString(), sent.all { it.startsWith("GET") })
    }

    @Test
    fun `Google Cloud finishes a change that stopped after the release`() = runBlocking {
        val vms = mutableMapOf("vm-a" to "192.0.2.1")
        var quota = false
        fakeGcp(vms) { quota }
        val first = GcpIpRotator.rotateEphemeralPublicIp(gcp, listOf("vm-a"), "192.0.2.1", pending).exceptionOrNull()
        assertTrue(first.toString(), first is CloudIpPartialFailureException)
        quota = true
        assertEquals("192.0.2.99", GcpIpRotator.rotateEphemeralPublicIp(gcp, listOf("vm-a"), "192.0.2.1", pending).getOrThrow().newPublicIp)
        // The node was not updated yet: asking again must not replace the new address
        val deletes = sent.count { "deleteAccessConfig" in it }
        assertEquals("192.0.2.99", GcpIpRotator.rotateEphemeralPublicIp(gcp, listOf("vm-a"), "192.0.2.1", pending).getOrThrow().newPublicIp)
        assertEquals(deletes, sent.count { "deleteAccessConfig" in it })
    }

    /** One Oracle VM. [loseDeleteAnswer]: the delete works, but its answer never arrives. */
    private inner class FakeOci(var ip: String, val loseDeleteAnswer: Boolean = false, var canCreate: Boolean = true) {
        init {
            OciIpRotator.transportForTests = { method, path, body ->
                sent += "$method $path"
                when {
                    path.endsWith("getByIpAddress") ->
                        if (ip.isNotEmpty() && ip in body.orEmpty()) 200 to """{"id":"pub1","privateIpId":"priv1","compartmentId":"c1","lifetime":"EPHEMERAL"}""" else 404 to "{}"
                    path.endsWith("getByPrivateIpId") -> if (ip.isEmpty()) 404 to "{}" else 200 to """{"ipAddress":"$ip","lifecycleState":"ASSIGNED"}"""
                    method == "DELETE" -> { ip = ""; if (loseDeleteAnswer) throw IOException("timeout") else 204 to "" }
                    canCreate -> { ip = "192.0.2.99"; 200 to """{"ipAddress":"$ip"}""" }
                    else -> 400 to "limit"
                }
            }
        }
    }

    @Test
    fun `Oracle Cloud finishes a change that stopped after the release`() = runBlocking {
        val cloud = FakeOci("192.0.2.1", canCreate = false)
        val first = OciIpRotator.rotateEphemeralPublicIp(oci, "192.0.2.1", pending).exceptionOrNull()
        assertTrue(first.toString(), first is CloudIpPartialFailureException)
        cloud.canCreate = true
        assertEquals("192.0.2.99", OciIpRotator.rotateEphemeralPublicIp(oci, "192.0.2.1", PendingIpRotations(context)).getOrThrow().newPublicIp)
        assertEquals("192.0.2.99", OciIpRotator.rotateEphemeralPublicIp(oci, "192.0.2.1", pending).getOrThrow().newPublicIp)
        assertEquals(1, sent.count { it.startsWith("DELETE") })
    }

    @Test
    fun `Oracle Cloud goes on when only the answer to the release was lost`() = runBlocking {
        FakeOci("192.0.2.1", loseDeleteAnswer = true)
        assertEquals("192.0.2.99", OciIpRotator.rotateEphemeralPublicIp(oci, "192.0.2.1", pending).getOrThrow().newPublicIp)
    }

    private val node = FleetNode(hostname = "node-a", publicIp = "192.0.2.1")
    private val options = IpChangeOptions(false, false, false, false)

    private fun repository() = object : FleetRepositoryGateway by DefaultFleetRepositoryGateway {
        override suspend fun migrateNodeIp(
            context: Context, node: FleetNode, newIpRaw: String, targetType: IpTargetType, updateCloudflareDns: Boolean,
            regenerateProxyConfig: Boolean, verifyRemoteConnectivity: Boolean, updateTailscaleDerpMap: Boolean,
            onStepProgress: (stepIndex: Int, stepName: String, success: Boolean, detail: String) -> Unit
        ) = NodeMigrationResult(true, node.copy(publicIp = newIpRaw), emptyList(), "ok")
    }

    @Test
    fun `an IP change goes on without the screen and keeps its result`() = runBlocking {
        val runner = IpChangeRunner(context, repository())
        val released = CompletableDeferred<Unit>()
        val screen = CoroutineScope(Dispatchers.Default)
        assertTrue(runner.rotate(node, options, false) { released.await(); Result.success(CloudIpRotationResult("192.0.2.99", "Cloud", "done")) })
        screen.cancel()
        assertFalse("one at a time", runner.migrate(node.copy(hostname = "node-b"), "192.0.2.5", IpTargetType.PUBLIC_IP, options))
        runner.forget(node.hostname)
        assertTrue("a running change is not forgotten", runner.state.value!!.isRunning)
        released.complete(Unit)
        val done = runner.state.first { it?.result != null }!!
        assertEquals("192.0.2.99", done.result!!.updatedNode.publicIp)
        runner.forget(node.hostname)
        assertNull(runner.state.value)
    }

    @Test
    fun `a provider that is unreachable without the VPN stops the change before it starts`() = runBlocking {
        val runner = IpChangeRunner(context, repository())
        runner.rotate(node, options, vpnRunsThroughNode = true) { Result.failure(IOException("timeout")) }
        val message = runner.state.first { it?.result != null }!!.result!!.summaryMessage
        assertTrue(message, message.contains("Nothing was changed. Connect to another server first."))
    }

    @Test
    fun `the server of the running VPN is recognised`() {
        fun profile(id: String, host: String, ip: String) = VpnProfile(id = id, name = id, nodeHostname = host, vlessUri = "vless://u@$ip:443?type=tcp#x")
        val settings = VpnSettings(profiles = listOf(profile("a", "", "192.0.2.1"), profile("b", "node-b", "192.0.2.2")))
        fun running(id: String) = VpnRuntimeSnapshot(state = VpnConnectionState.CONNECTED, activeProfileId = id)
        assertTrue(IpChangeRunner.vpnRunsThrough(node, settings, running("a")))
        assertFalse(IpChangeRunner.vpnRunsThrough(node, settings, running("b")))
        assertFalse(IpChangeRunner.vpnRunsThrough(node, settings, VpnRuntimeSnapshot(activeProfileId = "a")))
    }

    @Test
    fun `wildcards in a remote name are only characters`() {
        assertEquals("/x/foo\\*", RemoteFiles.literalPath("/x/foo*"))
        assertEquals("/x/a\\?\\\\b", RemoteFiles.literalPath("/x/a?\\b"))
        assertEquals("/x/plain.txt", RemoteFiles.literalPath("/x/plain.txt"))
    }

    @Test
    fun `a finished action on one host does not fill the file list of another`() = runBlocking {
        val deleting = CompletableDeferred<Unit>()
        val listed = mutableListOf<String>()
        val gateway = object : SftpGateway by DefaultSftpGateway(SshPool()) {
            override suspend fun listFiles(node: FleetNode, remotePath: String, context: Context): List<SftpDirectoryEntry> {
                listed += node.hostname
                return emptyList()
            }
            override suspend fun deletePath(node: FleetNode, remotePath: String, isDirectory: Boolean, context: Context): SftpResult {
                deleting.await()
                return SftpResult.Success
            }
        }
        val model = SftpExplorerViewModel(ApplicationProvider.getApplicationContext(), AppContainer(context, sftpGateway = gateway))
        var deleted = false
        fun open(host: String) = model.bindHost(node.copy(hostname = host), {}, {})
        open("a")
        model.deleteItem(node.copy(hostname = "a"), com.opsdeck.app.ui.components.SftpFileItem("f", "/f", "1 B", false), { deleted = true }, {}, {}, {})
        open("b")
        deleting.complete(Unit)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue(deleted)
        assertEquals("b", model.uiState.value.hostKey)
        assertEquals(listOf("a", "b"), listed)
    }

    @Test
    fun `saved SSH logins survive a Keystore that does not answer for a moment`() {
        val good = SoftwareAesGcmBackend(javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
        var busy = false
        val backend = object : PrefsCipherBackend {
            override fun encrypt(plaintext: String) = good.encrypt(plaintext)
            override fun decrypt(stored: String): String? = if (busy) throw java.security.UnrecoverableKeyException("busy") else good.decrypt(stored)
        }
        val backing = context.getSharedPreferences("rc36_keystore", Context.MODE_PRIVATE)
        fun password(value: String) = HostSshOverride(HostSshAuthMode.PASSWORD_ONLY, password = value)
        fun <T> newProcess(block: (SecurityPreferences) -> T): T {
            val prefs = SecurityPreferences(context)
            SecurityPreferences::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(prefs, KeystoreEncryptedPrefs(backing, backend))
            prefs.invalidateCaches()
            return block(prefs)
        }
        newProcess { prefs ->
            assertTrue(prefs.saveHostSshOverride("a", password("1")))
            assertTrue(prefs.saveHostSshOverride("b", password("2")))
        }
        newProcess { prefs ->
            busy = true
            assertNull(prefs.getHostSshOverride("a"))
            assertFalse(prefs.saveHostSshOverride("c", password("3")))
            assertFalse(prefs.saveHostSshOverride("c", password("3")))
            busy = false
            assertEquals("1", prefs.getHostSshOverride("a")?.password)
            assertTrue(prefs.saveHostSshOverride("c", password("3")))
        }
        newProcess { prefs -> assertEquals(setOf("a", "b", "c"), prefs.loadHostSshOverrides().keys) }
        SecurityPreferences(context).invalidateCaches()
    }
}
