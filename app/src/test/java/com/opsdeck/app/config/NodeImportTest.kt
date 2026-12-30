package com.opsdeck.app.config

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.opsdeck.app.domain.HostStartupCommandPolicy
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.BenchmarkRecord
import com.opsdeck.app.model.FleetDataRepository
import com.opsdeck.app.model.FleetInventory
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.HostSshAuthMode
import com.opsdeck.app.model.HostSshOverride
import com.opsdeck.app.model.NodeImportPlan
import com.opsdeck.app.model.NodeResources
import com.opsdeck.app.model.OwnNodes
import com.opsdeck.app.model.SshServerAddresses
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A file knows each node by its ID; files of older versions know only the names. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NodeImportTest {

    private lateinit var context: Context
    private val prefs get() = AppContainer.get(context).securityPreferences

    @Before
    fun setUp() {
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        context = ApplicationProvider.getApplicationContext()
        wipe()
    }

    @After
    fun tearDown() {
        ConfigImporter.afterSectionHookForTests = null
        wipe()
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
    }

    private fun wipe() {
        prefs.rawPrefs().edit().clear().commit()
        listOf(PersistedStoreRegistry.NON_SECRET_SETTINGS, PersistedStoreRegistry.TELEMETRY).forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        prefs.invalidateCaches()
        AppCatalog.reload(context)
    }

    private fun save(name: String, ip: String = "192.0.2.1", notes: String = "") =
        FleetDataRepository.saveCustomNode(context, FleetNode(hostname = name, publicIp = ip, notes = notes))

    private fun own() = FleetDataRepository.loadSavedNodes(context).filterNot { FleetDataRepository.isBuiltInNode(it.hostname) }
    private fun byName() = own().associateBy { it.hostname }
    private fun startupCommands() = HostStartupCommandPolicy.decode(prefs.hostStartupCommandsJson)

    private fun import(file: String, mode: ImportMode, vararg sections: ConfigSection) {
        val plan = ConfigImporter.prepare(file, null)
        ConfigImporter.apply(context, plan, sections.ifEmpty { arrayOf(ConfigSection.FLEET_NODES) }.associateWith { mode })
    }

    private fun preview(file: String, mode: ImportMode): SectionPreview =
        ConfigImporter.preview(context, ConfigImporter.prepare(file, null), mapOf(ConfigSection.FLEET_NODES to mode)).sections.first { it.section == ConfigSection.FLEET_NODES }

    /** The file as 1.1.0-rc.17 writes it: the `uuid` is made from the name. */
    private fun fileOfRc17(vararg nodes: Pair<String, String>): String {
        val items = nodes.joinToString(",") { (name, ip) ->
            """{"uuid":"${StableIds.forNode(name)}","hostname":"$name","builtIn":false,"publicIp":"$ip","sshPort":22,"sshUser":"root","sshAuthMode":"global"}"""
        }
        return """{"format":"opsdeck-config","schemaVersion":2,"minReaderVersion":1,"sections":{"fleet.nodes":{"version":1,"data":{"items":[$items]}}}}"""
    }

    @Test
    fun `a file has the IDs, and on the next phone they are the same`() {
        val id = save("web").id
        val file = ConfigExporter.export(context)
        val item = JsonParser.parseString(file).asJsonObject.getAsJsonObject("sections").getAsJsonObject("fleet.nodes").getAsJsonObject("data")
            .getAsJsonArray("items").map { it.asJsonObject }.single { it.get("hostname").asString == "web" }
        assertEquals("the field that versions without IDs read too", id, item.get("uuid").asString)
        assertFalse("nothing new for them to stumble over", item.has("id"))
        listOf(ImportMode.MERGE, ImportMode.REPLACE).forEach { mode ->
            wipe()
            import(file, mode)
            assertEquals(mode.name, id, byName().getValue("web").id)
            import(file, mode)
            assertEquals("a second time", listOf(id), own().map { it.id })
        }
    }

    @Test
    fun `an old file finds its nodes by name in both modes, and they keep their ID`() {
        val file = fileOfRc17("Web" to "192.0.2.7", "new" to "192.0.2.7")
        listOf(ImportMode.MERGE, ImportMode.REPLACE).forEach { mode ->
            wipe()
            val id = save("web").id
            val local = save("local").id
            assertEquals(mode.name, listOf("new") to listOf("Web"), preview(file, mode).let { it.added to it.changed })
            import(file, mode)
            val nodes = byName()
            assertEquals(mode.name, id to "192.0.2.7", nodes.getValue("Web").let { it.id to it.publicIp })
            assertEquals(mode.name, if (mode == ImportMode.MERGE) local else null, nodes["local"]?.id)
            val newId = nodes.getValue("new").id
            assertNotEquals("the ID is not made from the name", StableIds.forNode("new"), newId)
            assertEquals("two nodes at one address are still two", nodes.size, nodes.values.map { it.id }.toSet().size)
            import(file, mode)
            assertEquals("no second one from a second import", newId, byName().getValue("new").id)
        }
    }

    @Test
    fun `a file without any IDs, and one of the first version, open too`() {
        val plain = """{"format":"opsdeck-config","schemaVersion":%d,"sections":{"fleet.nodes":{"version":1,"data":{"items":[{"hostname":"web","publicIp":"192.0.2.7"},{"hostname":"db","uuid":null}]}}}}"""
        listOf(1, 2).forEach { version ->
            wipe()
            import(plain.format(version), ImportMode.MERGE)
            assertEquals("schema $version", listOf("web", "db"), own().map { it.hostname })
            assertEquals(2, own().map { it.id }.filter { it.isNotEmpty() }.toSet().size)
        }
    }

    @Test
    fun `a node that got another name on the other phone takes everything along`() {
        val id = save("web", notes = "first").id
        save("web-new", ip = "192.0.2.9")
        prefs.sshServerAddresses.remember(SshServerAddresses.slotsOf(byName().getValue("web"), "192.0.2.1", 22), "192.0.2.1")
        FleetDataRepository.removeCustomNode(context, "web-new")
        OwnNodes.rename(context, byName().getValue("web"), byName().getValue("web").copy(hostname = "tokyo"))
        prefs.hostStartupCommandsJson = """{"tokyo":"uptime"}"""
        val file = ConfigExporter.export(context)

        listOf(ImportMode.MERGE, ImportMode.REPLACE).forEach { mode ->
            // This phone still has the old name
            OwnNodes.rename(context, own().single(), own().single().copy(hostname = "web"))
            prefs.hostStartupCommandsJson = """{"web":"htop"}"""
            assertTrue(prefs.saveHostSshOverride("web", HostSshOverride(HostSshAuthMode.PASSWORD_ONLY, password = "secret")))
            prefs.saveVpnSettings(VpnSettings(profiles = listOf(VpnProfile("ni-1", "Server", "vless://u@192.0.2.1:443?type=tcp#x", nodeHostname = "web"))))
            FleetDataRepository.saveBenchmarkRecord(context, "web", BenchmarkRecord(1L, 10.0, 20.0, 12, 3, "Test"))
            AppContainer.get(context).fleetStore.update { all -> all.map { if (it.id == id) it.copy(resources = NodeResources(load = 2.0, probedAtMs = 9L)) else it } }

            import(file, mode)
            val node = own().single()
            assertEquals(mode.name, Triple(id, "tokyo", 2.0), Triple(node.id, node.hostname, node.resources.load))
            assertEquals(mapOf("tokyo" to "htop"), startupCommands())
            assertEquals("secret" to null, prefs.getHostSshOverride("tokyo")?.password to prefs.getHostSshOverride("web"))
            assertEquals("tokyo", prefs.loadVpnSettings().profiles.single { it.id == "ni-1" }.nodeHostname)
            assertEquals("the charts of both rounds", (if (mode == ImportMode.MERGE) 1 else 2) to 0, FleetDataRepository.getBenchmarkHistory(context, "tokyo").size to FleetDataRepository.getBenchmarkHistory(context, "web").size)
            assertEquals("192.0.2.1", prefs.sshServerAddresses.previous(SshServerAddresses.slotsOf(node, "192.0.2.8", 22)))
        }
        // What the file says about it is newer
        import(file, ImportMode.MERGE, ConfigSection.FLEET_NODES, ConfigSection.SSH_STARTUP_COMMANDS)
        assertEquals(mapOf("tokyo" to "uptime"), startupCommands())
    }

    @Test
    fun `two nodes that changed names with each other are not mixed up`() {
        val (a, b) = save("a", "192.0.2.1") to save("b", "192.0.2.2")
        val before = ConfigExporter.export(context)
        val file = before.replace("\"hostname\": \"a\"", "\"hostname\": \"?\"").replace("\"hostname\": \"b\"", "\"hostname\": \"a\"")
            .replace("\"hostname\": \"?\"", "\"hostname\": \"b\"").let(::sealed)
        prefs.hostStartupCommandsJson = """{"a":"one","b":"two"}"""
        import(file, ImportMode.MERGE)
        assertEquals(mapOf("b" to a.id, "a" to b.id), own().associate { it.hostname to it.id })
        assertEquals(mapOf("b" to "one", "a" to "two"), startupCommands())
        assertEquals("192.0.2.1", byName().getValue("b").publicIp)
    }

    private fun sealed(json: String): String {
        val env = ConfigParser.parse(JsonParser.parseString(json).asJsonObject.apply { remove("checksum") }.toString(), verifyChecksum = false).envelope
        return env.copy(checksum = env.computeChecksum()).toJson()
    }

    @Test
    fun `a name that the file gives to another node leaves the one that had it here in place`() {
        val web = save("web", "192.0.2.1")
        val file = ConfigExporter.export(context).replace("\"hostname\": \"web\"", "\"hostname\": \"tokyo\"").let(::sealed)
        val tokyo = save("tokyo", "192.0.2.2")
        prefs.hostStartupCommandsJson = """{"web":"one","tokyo":"two"}"""
        import(file, ImportMode.MERGE)
        assertEquals(mapOf("tokyo" to web.id, "tokyo-2" to tokyo.id), own().associate { it.hostname to it.id })
        assertEquals("each command stays with its server", mapOf("tokyo" to "one", "tokyo-2" to "two"), startupCommands())
        assertEquals("192.0.2.2", byName().getValue("tokyo-2").publicIp)
    }

    @Test
    fun `a node that a file replaces does not leave its data to the next one with its name`() {
        val web = save("web", "192.0.2.1")
        val file = ConfigExporter.export(context).replace("\"hostname\": \"web\"", "\"hostname\": \"tokyo\"").let(::sealed)
        save("tokyo", "192.0.2.2")
        prefs.hostStartupCommandsJson = """{"tokyo":"reboot"}"""
        assertTrue(prefs.saveHostSshOverride("tokyo", HostSshOverride(HostSshAuthMode.PASSWORD_ONLY, password = "secret")))
        import(file, ImportMode.REPLACE)
        assertEquals(listOf(web.id to "tokyo"), own().map { it.id to it.hostname })
        assertEquals(emptyMap<String, String>(), startupCommands())
        assertNull(prefs.getHostSshOverride("tokyo"))
    }

    @Test
    fun `the first import from another phone takes its IDs, and the known addresses go along`() {
        val here = save("web")
        prefs.sshServerAddresses.remember(SshServerAddresses.slotsOf(here, "192.0.2.1", 22), "192.0.2.1")
        val file = ConfigExporter.export(context).replace(here.id, "0f8fad5b-d9cb-469f-a165-70867728950e").let(::sealed)
        val preview = preview(file, ImportMode.MERGE)
        assertFalse("another ID alone is nothing to tell the user", preview.hasChanges)
        import(file, ImportMode.MERGE)
        val node = own().single()
        assertEquals("0f8fad5b-d9cb-469f-a165-70867728950e", node.id)
        val addresses = prefs.sshServerAddresses
        assertEquals("192.0.2.1", addresses.previous(SshServerAddresses.slotsOf(node.copy(hostname = "other"), "192.0.2.8", 22)))
        assertNull(addresses.previous(SshServerAddresses.slotsOf(here.copy(hostname = "other"), "192.0.2.8", 22)))
    }

    @Test
    fun `an import that fails changes no name and no history`() {
        val id = save("web").id
        val file = ConfigExporter.export(context).replace("\"hostname\": \"web\"", "\"hostname\": \"tokyo\"").let(::sealed)
        prefs.hostStartupCommandsJson = """{"web":"htop"}"""
        FleetDataRepository.saveBenchmarkRecord(context, "web", BenchmarkRecord(1L, 10.0, 20.0, 12, 3, "Test"))
        ConfigImporter.afterSectionHookForTests = { throw IllegalStateException("disk full (simulated)") }
        assertThrows(ImportFailedException::class.java) { import(file, ImportMode.MERGE) }
        assertEquals(listOf(id to "web"), own().map { it.id to it.hostname })
        assertEquals(mapOf("web" to "htop"), startupCommands())
        assertEquals(1, FleetDataRepository.getBenchmarkHistory(context, "web").size)
    }

    @Test
    fun `the DNS section keeps the IDs`() {
        val id = save("web").id
        import(ConfigExporter.export(context), ImportMode.MERGE, ConfigSection.FLEET_DNS)
        assertEquals(id, own().single().id)
    }

    @Test
    fun `fields of a newer version follow the ID`() {
        val file = fileOfRc17("web" to "192.0.2.7").replace("\"sshUser\":\"root\"", "\"sshUser\":\"root\",\"rack\":\"B12\"")
        import(file, ImportMode.MERGE)
        OwnNodes.rename(context, own().single(), own().single().copy(hostname = "tokyo"))
        assertTrue("\"rack\": \"B12\"" in ConfigExporter.export(context))
        FleetDataRepository.removeCustomNode(context, "tokyo")
        save("web")
        assertFalse("another server with that name", "\"rack\"" in ConfigExporter.export(context))
    }

    // ---------- the list of nodes alone ----------

    @Test
    fun `the node list finds nodes by ID, then by name`() {
        val web = save("web", notes = "mine")
        val db = save("db")
        val list = FleetInventory.exportFleetJson(listOf(web.copy(hostname = "tokyo", publicIp = "192.0.2.5"), FleetNode(hostname = "DB", publicIp = "192.0.2.6"), FleetNode(hostname = "new")))
        repeat(2) { OwnNodes.importAll(context, FleetInventory.importFleetJson(list).getOrThrow()) }
        val nodes = byName()
        assertEquals(setOf("tokyo", "DB", "new"), nodes.keys)
        assertEquals(web.id to "192.0.2.5", nodes.getValue("tokyo").let { it.id to it.publicIp })
        assertEquals(db.id to "192.0.2.6", nodes.getValue("DB").let { it.id to it.publicIp })
        val live = own().map { it.id }.toSet()
        AppContainer.resetForTests()
        assertEquals("the same after a restart", live, own().map { it.id }.toSet())
    }

    @Test
    fun `a node list cannot rename a built-in node, but its settings stay after a restart`() {
        val builtIn = FleetInventory.INITIAL_NODES.first()
        OwnNodes.importAll(context, listOf(builtIn.copy(hostname = "other", publicIp = "192.0.2.5"), FleetNode(id = "x", hostname = "other")))
        AppContainer.get(context).fleetStore.save()
        AppContainer.resetForTests()
        val nodes = FleetDataRepository.loadSavedNodes(context)
        assertEquals(builtIn.id to "192.0.2.5", nodes.single { it.hostname == builtIn.hostname }.let { it.id to it.publicIp })
        assertEquals("x", nodes.single { it.hostname == "other" }.id)
        assertEquals(FleetInventory.INITIAL_NODES.size + 1, nodes.size)
    }

    @Test
    fun `no two nodes have the same name or ID after an import`() {
        fun known(id: String, name: String) = NodeImportPlan.Known(id, name)
        val plan = NodeImportPlan.of(
            phone = listOf(known("1", "a"), known("2", "b"), known("3", "b-2")),
            file = listOf(known("1", "b"), known("1", "c"), known("", "d"))
        )
        assertEquals(listOf(0, null, null), plan.arrivals.map { it.known })
        assertEquals("the second one with an ID gets its own", 3, plan.arrivals.map { it.id }.toSet().size)
        assertEquals(mapOf(1 to "b-3"), plan.moved)
    }
}
