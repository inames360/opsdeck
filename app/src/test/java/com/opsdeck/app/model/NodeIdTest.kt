package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.AppCatalogData
import com.opsdeck.app.config.ConfigDeviceBridge
import com.opsdeck.app.config.NodeItem
import com.opsdeck.app.config.NodesSectionData
import com.opsdeck.app.config.PersistedStoreRegistry
import com.opsdeck.app.config.StableIds
import com.opsdeck.app.domain.HostStartupCommandPolicy
import com.opsdeck.app.vpn.VpnProfile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Each node has an ID that never changes, also the nodes that a version without IDs saved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NodeIdTest {

    private lateinit var context: Context
    private val prefs get() = AppContainer.get(context).securityPreferences

    @Before
    fun setUp() {
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        SavedJson.resetForTests()
        context = ApplicationProvider.getApplicationContext()
        clear()
    }

    @After
    fun tearDown() {
        clear()
        AppCatalog.reload(context)
        FleetCacheAndHistoryStore.saveAiGatewayCache(context, AiGatewayStatus())
        SavedJson.resetForTests()
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
    }

    private val stores: List<String>
        get() = (PersistedStoreRegistry.entries.map { it.store } + PersistedStoreRegistry.storeAliases.keys).distinct().filter { ':' !in it && !it.endsWith(".db") }

    private fun clear() {
        prefs.rawPrefs().edit().clear().commit()
        stores.forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        listOf("old-box", "new-box", "gone", "web").forEach { FleetMetricsHistory.removeHost(context, it) }
        prefs.invalidateCaches()
    }

    /** The app starts again with what is on the disk. */
    private fun restart() {
        AppContainer.get(context).fleetStore.save()
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
    }

    private fun nodes(): List<FleetNode> = FleetDataRepository.loadSavedNodes(context).filterNot { FleetDataRepository.isBuiltInNode(it.hostname) }
    private fun node(name: String): FleetNode = nodes().single { it.hostname == name }

    /** Every place in which [text] is saved, also inside of names. */
    private fun placesWith(text: String): List<String> = stores.flatMap { store ->
        context.getSharedPreferences(store, Context.MODE_PRIVATE).all
            .filter { (key, value) -> text in key.lowercase() || text in value.toString().lowercase() }.map { "$store/${it.key}" }
    } + prefs.rawPrefs().all.filter { text in it.value.toString().lowercase() }.map { "secure/${it.key}" } +
        MetricsHistoryDatabase.get(context).loadAll(120).keys.filter { text in it }.map { "database/$it" }

    // ---------- data of 1.1.0-rc.17 ----------

    private val savedByRc17 = """[
        {"hostname":"web","tailscaleIp":"100.64.0.5","publicIp":"192.0.2.1","oraclePrivateIp":"--","region":"custom-region","architecture":"--","kernel":"--",
         "roles":["custom-vps"],"sshPort":2222,"sshUser":"root",
         "resources":{"load":-1.0,"memoryAvailableMb":-1,"diskFree":"--","dockerContainers":0,"uptime":"--","swapUsedMb":-1,"swapTotalMb":-1,"failedServicesCount":0,
           "failedSshLogins":0,"rebootRequired":false,"cpuPercent":-1.0,"cpuCores":-1,"memoryTotalMb":-1,"diskUsedPercent":-1,"temperatureC":-1.0,
           "netRxBytesPerSec":-1,"netTxBytesPerSec":-1,"probedAtMs":0,"ufwStatus":"Inactive","ufwRules":[]},
         "networkSpeed":{"uploadSpeedMbS":0.0,"downloadSpeedMbS":0.0,"pingMs":-1,"hopCount":-1,"vpnStatus":"Saved (Unprobed)","proxyMode":"SSH Port 2222","lastMeasuredRoute":"Public IP"},
         "containers":[],"services":[],"cloudflareDns":{"status":"unverified","record":"web.example.net","dnsIp":"","proxied":false,"ttl":1},
         "status":"unprobed","provider":"custom","ociCloudInfo":{"shape":"","availabilityDomain":"","bandwidthGbps":-1.0,"freeTier":false},
         "sshAuthMode":"password","notes":"rack 4","wakeOnLanMac":"02:00:00:00:00:01"},
        {"hostname":"db","publicIp":"192.0.2.1","sshPort":22,"sshUser":"admin","roles":[],"notes":"same address as web"},
        {"hostname":"From-A-File","publicIp":"192.0.2.3","sshPort":22,"sshUser":"root"}
    ]"""

    @Test
    fun `nodes without an ID get one that stays, and everything else of them is as it was`() {
        prefs.customNodesJson = savedByRc17
        prefs.putConfigValue(ConfigDeviceBridge.KEY_IDS, """{"node:from-a-file":"0F8FAD5B-D9CB-469F-A165-70867728950E","bookmark:root@192.0.2.1:22":"b1"}""")
        prefs.cachedNodesJson = """[{"hostname":"web","publicIp":"192.0.2.1","tailscaleIp":"100.64.0.5","status":"online","resources":{"load":0.5,"memoryAvailableMb":7,"probedAtMs":9}}]"""

        val first = nodes()
        assertEquals(listOf("web", "db", "From-A-File"), first.map { it.hostname })
        assertEquals("no two share one, also not at the same address", 3, first.map { it.id }.filter { it.isNotEmpty() }.toSet().size)
        assertNotEquals(StableIds.forNode("web"), first[0].id)
        assertEquals("the one it got in an import", "0f8fad5b-d9cb-469f-a165-70867728950e", first[2].id)
        assertEquals("rack 4" to 7, first[0].notes to first[0].resources.memoryAvailableMb)

        restart()
        assertEquals(first.map { it.id }, nodes().map { it.id })
        restart()
        FleetDataRepository.saveCustomNode(context, node("db").copy(notes = "changed"))
        assertEquals(first.map { it.id }.toSet(), nodes().map { it.id }.toSet())
    }

    @Test
    fun `an older version can still read the nodes`() {
        prefs.customNodesJson = savedByRc17
        nodes()
        val before = JsonParser.parseString(savedByRc17).asJsonArray.map { it.asJsonObject }
        val after = JsonParser.parseString(prefs.customNodesJson).asJsonArray.map { it.asJsonObject }
        assertEquals(before.size, after.size)
        before.zip(after).forEach { (old, new) ->
            assertTrue(new.get("id").asString.isNotEmpty())
            old.entrySet().forEach { (key, value) -> assertEquals(key, value, new.get(key)) }
        }
        // It writes them without the IDs. What it knew by the name is still found
        val address = SshServerAddresses.slotsOf(FleetNode(hostname = "web", publicIp = "192.0.2.1"), "192.0.2.1", 2222)
        prefs.sshServerAddresses.remember(address, "[192.0.2.1]:2222")
        prefs.customNodesJson = savedByRc17
        restart()
        val again = node("web")
        assertTrue(again.id.isNotEmpty())
        assertEquals("[192.0.2.1]:2222", prefs.sshServerAddresses.previous(SshServerAddresses.slotsOf(again, "192.0.2.9", 2222)))
    }

    @Test
    fun `broken entries cost nothing but themselves`() {
        val text = """[{"hostname":"web","publicIp":"192.0.2.1"},null,{"publicIp":"192.0.2.2"},{"hostname":"db","id":null,"notes":null}]"""
        prefs.customNodesJson = text
        assertEquals(listOf("web", "db"), nodes().map { it.hostname })
        assertEquals("the text with the unnamed node is kept", text, prefs[AppSettings.BROKEN_NODES])
        val ids = nodes().map { it.id }
        restart()
        assertEquals(ids, nodes().map { it.id })
    }

    @Test
    fun `a list that cannot be read completely is not saved over, and the IDs still stay`() {
        val text = """[{"hostname":"web","publicIp":"192.0.2.1"},"not a node"]"""
        prefs.customNodesJson = text
        val id = node("web").id
        assertEquals(text, prefs.customNodesJson)
        restart()
        assertEquals(id, node("web").id)
        FleetDataRepository.saveCustomNode(context, FleetNode(hostname = "db"))
        restart()
        assertEquals("also once the list is healthy again", id, node("web").id)
        assertEquals(text, prefs[AppSettings.BROKEN_NODES])
    }

    @Test
    fun `two nodes never have the same ID`() {
        prefs.customNodesJson = """[{"hostname":"a"},{"hostname":"b","id":"x1"},{"hostname":"c","id":"X1"},{"hostname":"d","id":"  "}]"""
        prefs.putConfigValue(ConfigDeviceBridge.KEY_IDS, """{"node:a":"x1"}""")
        val found = nodes()
        assertEquals("the first that has it keeps it", "x1", found[1].id)
        assertEquals(4, found.map { it.id }.toSet().size)
        assertTrue(found.none { it.id.isBlank() })
    }

    @Test
    fun `a built-in node has the ID of its definition`() {
        fun catalog(vararg items: NodeItem) = AppCatalogData(nodes = NodesSectionData(items = items.toList())).baseNodes.map { it.id }
        val plain = NodeItem(hostname = "Edge", builtIn = true, publicIp = "192.0.2.1")
        assertEquals(listOf(StableIds.forNode("edge")), catalog(plain))
        assertEquals("a new version of the app changes its address", catalog(plain), catalog(plain.copy(publicIp = "192.0.2.2")))
        assertEquals(listOf("u1", StableIds.forNode("b")), catalog(plain.copy(uuid = "u1"), NodeItem(uuid = "u1", hostname = "b", builtIn = true)))

        val builtIn = FleetInventory.INITIAL_NODES.first()
        prefs.customNodesJson = """[{"hostname":"${builtIn.hostname.uppercase()}","publicIp":"192.0.2.44","id":"another"}]"""
        val found = FleetDataRepository.loadSavedNodes(context).filter { it.hostname.equals(builtIn.hostname, ignoreCase = true) }
        assertEquals("the settings of the user, but no second node", listOf(builtIn.id to "192.0.2.44"), found.map { it.id to it.publicIp })
    }

    // ---------- a new name, a removal ----------

    /** Something in every place. */
    private fun fill(name: String): FleetNode {
        val server = FleetNode(hostname = name, publicIp = "192.0.2.1", status = "online", resources = NodeResources(load = 0.5, probedAtMs = 5L))
        FleetDataRepository.saveCustomNode(context, server)
        val node = node(name)
        FleetMetricsHistory.record(context, listOf(node), forcePersist = true)
        FleetDataRepository.saveBenchmarkRecord(context, name, BenchmarkRecord(1L, 10.0, 20.0, 12, 3, "Test"))
        prefs.hostStartupCommandsJson = HostStartupCommandPolicy.encode(mapOf(name to "htop", "other" to "top"))
        assertTrue(prefs.saveHostSshOverride(name, HostSshOverride(HostSshAuthMode.PASSWORD_ONLY, password = "secret")))
        prefs.sshServerAddresses.remember(SshServerAddresses.slotsOf(node, "192.0.2.1", 22), "192.0.2.1")
        prefs.updateVpnSettings { it.copy(profiles = it.profiles + VpnProfile("ni-1", "Server", "vless://u@192.0.2.1:443?type=tcp#x", nodeHostname = name)) }
        prefs.dismissedAlertsJson = """["offline_$name@4102444800000","$name|Low Disk Space@4102444800000","offline_other@4102444800000"]"""
        prefs.lastCriticalAlertFingerprint = "offline_$name,offline_other"
        prefs.putConfigValue(AppCatalog.KEY_AI_GATEWAY, """{"liteLlm":{"hostname":"$name","port":4000,"fallbackHosts":["192.0.2.1","192.0.2.9"]}}""")
        prefs.putConfigValue(AppCatalog.KEY_PORT_FORWARD, """{"rules":[{"label":"Web","remotePort":80,"hostnames":["$name","other"]}]}""")
        prefs.putConfigValue(AppCatalog.KEY_REGION_RULES, """{"domainHostAliases":{"www":"$name","mail":"other"}}""")
        prefs.putConfigValue(AppCatalog.KEY_GCP, """{"nodeHostnames":["$name"]}""")
        prefs.putConfigValue(
            AppCatalog.KEY_FLEET,
            """{"nodes":{"tailscalePort22FallbackHosts":["$name"],"routingProbeHostname":"$name","tailscaleIpFixups":[{"hostname":"$name"}]}}"""
        )
        prefs.putConfigValue(ConfigDeviceBridge.KEY_IDS, """{"node:$name":"x","bookmark:b":"y"}""")
        prefs.putConfigValue(
            ConfigDeviceBridge.KEY_PASSTHROUGH,
            """{"residue":{"fleet.dns":{"fields":{"records":{"items":{"hostname:$name":{"unknown":{"future":1}}}}}}}}"""
        )
        AppCatalog.reload(context)
        FleetCacheAndHistoryStore.saveAiGatewayCache(context, AiGatewayStatus(liteLlmHost = "$name:4000", ollamaHost = "", lastCheckTimestamp = 5L))
        AppContainer.get(context).pendingIpRotations.remember(PendingIpRotation("192.0.2.1", "gcp", "zone", "vm", node = name))
        TerminalTabLayoutStore.save(context, TerminalTabLayoutStore.Layout(tabs = listOf(TerminalTabLayoutStore.SavedTab("tab-1", name, true))))
        return node
    }

    @Test
    fun `after a rename nothing has the old name, and all of it is there under the new one`() {
        val node = fill("old-box")
        assertTrue("the search finds something: ${placesWith("old-box")}", placesWith("old-box").size >= 15)

        OwnNodes.rename(context, node, node.copy(hostname = "New-Box"))
        AppContainer.get(context).fleetStore.save()

        assertEquals(emptyList<String>(), placesWith("old-box"))
        assertEquals("the same node", node.id, node("New-Box").id)
        assertEquals(1, FleetMetricsHistory.nodeSamples(context, "new-box").size)
        assertEquals(1, FleetDataRepository.getBenchmarkHistory(context, "New-Box").size)
        assertEquals("htop", HostStartupCommandPolicy.decode(prefs.hostStartupCommandsJson)["new-box"])
        assertEquals("secret", prefs.getHostSshOverride("new-box")?.password)
        assertEquals("New-Box", prefs.loadVpnSettings().profiles.single { it.id == "ni-1" }.nodeHostname)
        assertTrue(prefs.dismissedAlertsJson, "offline_New-Box@" in prefs.dismissedAlertsJson && "offline_other@" in prefs.dismissedAlertsJson)
        assertEquals("offline_New-Box,offline_other", prefs.lastCriticalAlertFingerprint)
        val catalog = AppCatalog.current
        assertEquals("New-Box", catalog.aiGateway.liteLlm.hostname)
        assertEquals("New-Box:4000" to 5L, FleetCacheAndHistoryStore.getAiGatewayCache(context).let { it.liteLlmHost to it.lastCheckTimestamp })
        assertEquals(listOf("New-Box", "other"), catalog.portForward.rules.single().hostnames)
        assertEquals(mapOf("www" to "New-Box", "mail" to "other"), catalog.regionRules.domainHostAliases)
        assertEquals(listOf("New-Box") to "New-Box", catalog.nodes.tailscalePort22FallbackHosts to catalog.nodes.routingProbeHostname)
        assertEquals("New-Box", AppContainer.get(context).pendingIpRotations.find("192.0.2.1")?.node)
        assertEquals("New-Box", TerminalTabLayoutStore.load(context)?.tabs?.single()?.host)
        assertTrue("hostname:new-box" in prefs.getConfigValue(ConfigDeviceBridge.KEY_PASSTHROUGH).orEmpty())
    }

    @Test
    fun `after a removal nothing has the name or the ID`() {
        val node = fill("gone")
        FleetDataRepository.removeCustomNode(context, "GONE")
        assertEquals(emptyList<String>(), placesWith("gone"))
        assertEquals(emptyList<String>(), placesWith(node.id))
        assertEquals("the other address of the gateway stays", listOf("192.0.2.9"), AppCatalog.current.aiGateway.liteLlm.fallbackHosts)
        assertEquals("other nodes keep theirs", mapOf("other" to "top"), HostStartupCommandPolicy.decode(prefs.hostStartupCommandsJson))
        assertEquals("offline_other", prefs.lastCriticalAlertFingerprint)

        FleetDataRepository.saveCustomNode(context, FleetNode(hostname = "gone", publicIp = "192.0.2.1"))
        assertNotEquals("a new server with this name is another one", node.id, node("gone").id)
        assertEquals(null, prefs.getHostSshOverride("gone"))
    }

    @Test
    fun `nodes can change names with each other`() {
        val names = NodeData.oneAfterTheOther(listOf("a" to "b", "b" to "a", "c" to "d"))
        val places = mutableMapOf("a" to 1, "b" to 2, "c" to 3)
        names.forEach { (from, to) -> places.remove(from)?.let { places[to] = it } }
        assertEquals(mapOf("b" to 1, "a" to 2, "d" to 3), places)
        assertEquals(listOf("a" to "b"), NodeData.oneAfterTheOther(listOf("a" to "b")))
    }

    @Test
    fun `a check that ends after a rename finds its node, and not a new one with the old name`() {
        val store = AppContainer.get(context).fleetStore
        FleetDataRepository.saveCustomNode(context, FleetNode(hostname = "web", publicIp = "192.0.2.1"))
        val asked = node("web")
        fun answer(load: Double) = asked.copy(status = "online", resources = NodeResources(load = load, probedAtMs = 100L + load.toLong()))
        OwnNodes.rename(context, asked, asked.copy(hostname = "new-box"))
        store.applyChecks(listOf(answer(1.0)))
        assertEquals("online" to 1.0, node("new-box").let { it.status to it.resources.load })
        assertEquals("new-box", store.currentName(asked))
        store.recordCheck(answer(1.0))
        assertEquals(1 to 0, FleetMetricsHistory.nodeSamples(context, "new-box").size to FleetMetricsHistory.nodeSamples(context, "web").size)

        FleetDataRepository.removeCustomNode(context, "new-box")
        FleetDataRepository.saveCustomNode(context, FleetNode(hostname = "web", publicIp = "192.0.2.1"))
        store.applyChecks(listOf(answer(2.0)))
        assertEquals("numbers of another server", "unprobed", node("web").status)
        assertEquals(null, store.currentName(asked))
        store.recordCheck(answer(2.0))
        assertTrue("nor its charts", FleetMetricsHistory.nodeSamples(context, "web").isEmpty())
    }

    @Test
    fun `an IP change that ends after a rename does not bring the old name back`() {
        FleetDataRepository.saveCustomNode(context, FleetNode(hostname = "web", publicIp = "192.0.2.1"))
        val old = node("web")
        OwnNodes.rename(context, old, old.copy(hostname = "new-box"))
        val saved = OwnNodes.put(context, old.copy(publicIp = "192.0.2.7"))
        assertEquals("new-box", saved.hostname)
        assertEquals(listOf("new-box" to "192.0.2.7"), nodes().map { it.hostname to it.publicIp })
    }

    @Test
    fun `numbers of a check never replace what the user typed`() {
        FleetDataRepository.saveCustomNode(context, FleetNode(hostname = "web", publicIp = "192.0.2.1", notes = "typed", region = "r1"))
        val node = node("web")
        prefs.cachedNodesJson = JsonCodecs.default.toJson(
            listOf(node.copy(hostname = "old", notes = "older", publicIp = "192.0.2.8", region = "r0", resources = NodeResources(load = 3.0, probedAtMs = 7L)))
        )
        val read = OwnNodes.readSaved(context).single { it.id == node.id }
        assertEquals(listOf("web", "typed", "192.0.2.1", "r1"), listOf(read.hostname, read.notes, read.publicIp, read.region))
        assertEquals(3.0, read.resources.load, 0.0)

        val builtIn = FleetInventory.INITIAL_NODES.first()
        prefs.cachedNodesJson = JsonCodecs.default.toJson(listOf(builtIn.copy(publicIp = "192.0.2.8", resources = NodeResources(load = 4.0, probedAtMs = 7L))))
        val catalogNode = OwnNodes.readSaved(context).single { it.id == builtIn.id }
        assertEquals("the catalog says where it is", builtIn.publicIp to 4.0, catalogNode.publicIp to catalogNode.resources.load)
    }

    // ---------- the SSH key of a server ----------

    private fun blob(): ByteArray {
        SshCredentials("", "", "").createClient()
        val pair = KeyPair.genKeyPair(JSch(), KeyPair.ED25519)
        return pair.publicKeyBlob.also { pair.dispose() }
    }

    /** Whether [node] is trusted at [host] when it shows [key], and if so, logs in. */
    private fun login(node: FleetNode, host: String, key: ByteArray): Boolean {
        val repo = TofuHostKeyRepository(JSch(), prefs.getKnownHostEntries(), strictChecking = false) { prefs.addKnownHostEntry(it) }
        repo.server = prefs.sshServerAddresses.knownServer(node, host, 22)
        return (repo.check(host, key) == HostKeyRepository.OK).also { if (it) repo.onLoggedIn() }
    }

    @Test
    fun `a known server has to show its key at a new address, also under a new name`() {
        prefs.clearKnownHostEntries()
        val (key, otherKey) = blob() to blob()
        prefs.customNodesJson = """[{"hostname":"web","publicIp":"192.0.2.1"}]"""
        // The last login was with a version without IDs
        prefs[AppSettings.SERVER_ADDRESSES] = """{"web|public|22":"192.0.2.1"}"""
        prefs.addKnownHostEntry(HostKey("192.0.2.1", key).let { "${it.host} ${it.type} ${it.key}" })

        val web = node("web")
        assertFalse(login(web.copy(publicIp = "192.0.2.2"), "192.0.2.2", otherKey))
        OwnNodes.rename(context, web, web.copy(hostname = "new-box", publicIp = "192.0.2.2"))
        val renamed = node("new-box")
        assertFalse(login(renamed, "192.0.2.2", otherKey))
        assertTrue(login(renamed, "192.0.2.2", key))
        assertFalse("and at the next one", login(renamed.copy(publicIp = "192.0.2.3"), "192.0.2.3", otherKey))
        assertFalse("a form that was opened under another name", login(renamed.copy(hostname = "typo", publicIp = "192.0.2.3"), "192.0.2.3", otherKey))

        FleetDataRepository.saveCustomNode(context, FleetNode(hostname = "web", publicIp = "192.0.2.4"))
        assertTrue("the old name says nothing about a new server", login(node("web"), "192.0.2.4", otherKey))
        assertFalse("an address with a saved key keeps it, whoever is there now", login(node("web").copy(publicIp = "192.0.2.1"), "192.0.2.1", otherKey))
        prefs.clearKnownHostEntries()
    }
}
