package com.opsdeck.app.config

import com.opsdeck.app.model.HostSshAuthMode
import com.opsdeck.app.model.HostSshOverride
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConfigFormatTest {

    private fun section(version: Int, data: String): JsonObject =
        JsonObject().apply {
            addProperty("version", version)
            add("data", JsonParser.parseString(data))
        }

    private fun envelopeJson(
        sections: JsonObject,
        schemaVersion: Int = 2,
        minReader: Int = 1,
        extra: (JsonObject) -> Unit = {}
    ): String {
        val env = ConfigEnvelope(
            schemaVersion = schemaVersion, minReaderVersion = minReader, appVersion = "test",
            exportedAt = "2026-12-01T00:00:00Z", sections = sections
        )
        val obj = env.toJsonObject()
        extra(obj)
        return obj.toString()
    }

    // ---------- canonical JSON / checksum ----------
    @Test
    fun canonicalJson_isKeyOrderAndWhitespaceIndependent() {
        val a = JsonParser.parseString("""{"b":1,"a":{"y":[1,2,{"z":true,"c":null}],"x":"q\"\n"}}""")
        val b = JsonParser.parseString("""{ "a" : { "x" : "q\"\n", "y" : [ 1 , 2 , { "c" : null , "z" : true } ] } , "b" : 1.0 }""")
        assertEquals(CanonicalJson.write(a), CanonicalJson.write(b))
        assertEquals("""{"a":{"x":"q\"\n","y":[1,2,{"z":true}]},"b":1}""", CanonicalJson.write(a))
        assertEquals(CanonicalJson.sha256Hex(a), CanonicalJson.sha256Hex(b))
    }

    @Test
    fun canonicalJson_normalizesNumbers() {
        assertEquals("0", CanonicalJson.normalizeNumber("-0.0"))
        assertEquals("-1", CanonicalJson.normalizeNumber("-1.0"))
        assertEquals("1.5", CanonicalJson.normalizeNumber("1.50"))
        assertEquals("1000", CanonicalJson.normalizeNumber("1e3"))
    }

    @Test
    fun checksum_detectsTampering() {
        val sections = JsonObject().apply { add("ui", section(1, """{"themeMode":"DARK"}""")) }
        val raw = envelopeJson(sections)
        ConfigParser.parse(raw) // valid
        val tampered = raw.replace("DARK", "LIGHT")
        val err = assertThrows(ConfigFormatException::class.java) { ConfigParser.parse(tampered) }
        assertTrue(err.message.orEmpty().contains("Checksum"))
    }

    // ---------- envelope validation ----------
    @Test
    fun parser_rejectsMalformedInputs() {
        val bad = listOf(
            "",
            "not json",
            "[1,2,3]",
            """{"format":"something-else","schemaVersion":2,"sections":{}}""",
            """{"format":"opsdeck-config","sections":{}}""",
            """{"format":"opsdeck-config","schemaVersion":"2","sections":{}}""",
            """{"format":"opsdeck-config","schemaVersion":2}""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{"ui":{"data":{}}}}""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{"ui":[]}}""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{},}""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{}} trailing""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{},"secrets":{"encoding":"rot13"}}""",
            """{"format":"opsdeck-config","schemaVersion":2,"sections":{},"secrets":{"encoding":"aes-256-gcm","salt":"AAAA","iv":"AAAA","ciphertext":"AAAA"}}"""
        )
        bad.forEach { input ->
            assertThrows("should reject: $input", ConfigFormatException::class.java) { ConfigParser.parse(input) }
        }
    }

    @Test
    fun parser_enforcesSizeAndDepthLimits() {
        val huge = "{\"format\":\"opsdeck-config\",\"pad\":\"" + "x".repeat(ConfigFormat.MAX_FILE_BYTES) + "\"}"
        assertThrows(ConfigFormatException::class.java) { ConfigParser.parse(huge) }
        val deep = "[".repeat(200) + "]".repeat(200)
        val deepDoc = """{"format":"opsdeck-config","schemaVersion":2,"sections":{},"extensions":{"d":$deep}}"""
        assertThrows(ConfigFormatException::class.java) { ConfigParser.parse(deepDoc) }
        val longList = (1..ConfigFormat.MAX_LIST_ITEMS + 1).joinToString(",", "[", "]")
        val listDoc = """{"format":"opsdeck-config","schemaVersion":2,"sections":{"ssh.knownHosts":{"version":1,"data":{"entries":$longList}}}}"""
        assertThrows(ConfigFormatException::class.java) { ConfigParser.parse(listDoc) }
    }

    @Test
    fun parser_rejectsFilesNeedingNewerReader() {
        val sections = JsonObject().apply { add("ui", section(1, "{}")) }
        val err = assertThrows(ConfigFormatException::class.java) {
            ConfigParser.parse(envelopeJson(sections, schemaVersion = 9, minReader = 3))
        }
        assertTrue(err.message.orEmpty().contains("newer"))
    }

    @Test
    fun parser_acceptsFutureVersionWithUnknownFieldsAndWarns() {
        val sections = JsonObject().apply {
            add("ui", section(4, """{"themeMode":"DARK","hologramMode":true}"""))
            add("teleport.gates", section(1, """{"items":[1,2]}"""))
        }
        val raw = envelopeJson(sections, schemaVersion = 7, minReader = 1) { it.addProperty("signature", "abc") }
        val parsed = ConfigParser.parse(raw)
        assertEquals(7, parsed.envelope.schemaVersion)
        assertTrue(parsed.warnings.any { it.contains("newer app") })
        assertTrue(parsed.warnings.any { it.contains("teleport.gates") })
        assertTrue(parsed.warnings.any { it.contains("signature") })
        // Round-trips unknown top-level fields and unknown sections untouched
        val again = JsonParser.parseString(parsed.envelope.toJson()).asJsonObject
        assertEquals("abc", again.get("signature").asString)
        assertEquals(sections, again.getAsJsonObject("sections"))
    }

    // ---------- secrets ----------
    private val sampleSecrets = ConfigSecretsPayload(
        sshCredentials = SshCredentialSecret(privateKey = "-----BEGIN TEST KEY-----\nabc\n-----END TEST KEY-----", password = "pw"),
        vpn = VpnSecret(mapOf("p1" to "vless://11111111-2222-3333-4444-555555555555@example.com:443")),
        tailscale = TailscaleSecret(apiKey = "tskey-api-test")
    )

    @Test
    fun secrets_roundTripAndWrongPassword() {
        val checksum = "sha256:" + "a".repeat(64)
        val block = SecretsCodec.encrypt(sampleSecrets, "correct horse", checksum)
        assertFalse(block.toString().contains("tskey-api-test"))
        assertEquals(sampleSecrets, SecretsCodec.decode(block, "correct horse", checksum))
        assertThrows(SecretsCodec.WrongPasswordException::class.java) { SecretsCodec.decode(block, "wrong horse", checksum) }
        // Bound to the sections checksum (AAD): moving the block onto other sections fails
        assertThrows(SecretsCodec.WrongPasswordException::class.java) { SecretsCodec.decode(block, "correct horse", "sha256:" + "b".repeat(64)) }
        assertThrows(IllegalArgumentException::class.java) { SecretsCodec.decode(block, null, checksum) }
        assertThrows(IllegalArgumentException::class.java) { SecretsCodec.encrypt(sampleSecrets, "short", checksum) }
    }

    @Test
    fun secrets_plaintextEncodingNeedsNoPassword() {
        val block = SecretsCodec.plaintext(sampleSecrets)
        assertEquals(sampleSecrets, SecretsCodec.decode(block, null, "ignored"))
    }

    // ---------- migration v1 -> v2 ----------
    @Test
    fun migration_v1FixtureGetsDeterministicUuids() {
        val raw = javaClass.classLoader!!.getResource("config/v1-fixture.json")!!.readText()
        val parsed = ConfigParser.parse(raw)
        assertEquals(1, parsed.envelope.schemaVersion)
        val result = ConfigMigrations.migrate(parsed.envelope)
        assertEquals(listOf("v1 -> v2"), result.applied)
        val env = result.envelope
        assertEquals(ConfigFormat.SCHEMA_VERSION, env.schemaVersion)
        assertEquals(env.computeChecksum(), env.checksum)
        val nodes = env.sectionData("fleet.nodes")!!.asJsonObject.getAsJsonArray("items")
        assertEquals(StableIds.forNode("alpha"), nodes[0].asJsonObject.get("uuid").asString)
        // An item that already had a uuid keeps it
        assertEquals("0f8fad5b-d9cb-469f-a165-70867728950e", nodes[1].asJsonObject.get("uuid").asString)
        val bookmarks = env.sectionData("ssh.bookmarks")!!.asJsonObject.getAsJsonArray("items")
        assertEquals(StableIds.forBookmark("root", "203.0.113.7", 22), bookmarks[0].asJsonObject.get("uuid").asString)
        val profiles = env.sectionData("vpn")!!.asJsonObject.getAsJsonArray("profiles")
        assertEquals(StableIds.forVpnProfile("node_alpha"), profiles[0].asJsonObject.get("uuid").asString)
        // Unknown fields survive the migration
        assertEquals("keep-me", nodes[0].asJsonObject.get("futureField").asString)
        // Deterministic: migrating twice yields identical sections
        assertEquals(env.sections, ConfigMigrations.migrate(ConfigParser.parse(raw).envelope).envelope.sections)
    }

    @Test
    fun stableIds_areStableAndRespectExistingUuids() {
        assertEquals(StableIds.forNode("Alpha"), StableIds.forNode(" alpha "))
        val real = "0f8fad5b-d9cb-469f-a165-70867728950e"
        assertEquals(real, StableIds.forSnippet(real))
        assertTrue(StableIds.isUuid(StableIds.forSnippet("custom_123")))
    }

    // ---------- forward-compat residue ----------
    @Test
    fun residue_preservesUnknownFieldsAtAnyDepthByIdentity() {
        val incoming = JsonParser.parseString(
            """{"items":[{"uuid":"u1","hostname":"a","gpu":"rtx","oci":{"shape":"x","rack":7}},{"uuid":"u2","hostname":"b"}],
               "newTopLevel":{"k":1}}"""
        )
        val residue = ConfigResidue.extract(ConfigSection.FLEET_NODES, incoming)!!
        // A later export (reordered, without unknowns, one item removed) gets the unknowns back on matching items
        val exported = JsonParser.parseString(
            """{"items":[{"uuid":"u2","hostname":"b"},{"uuid":"u1","hostname":"a","oci":{"shape":"y"}}],"tailscaleIpFixups":[]}"""
        )
        val restored = ConfigResidue.restore(exported, residue).asJsonObject
        val items = restored.getAsJsonArray("items")
        val a = items.first { it.asJsonObject.get("uuid").asString == "u1" }.asJsonObject
        assertEquals("rtx", a.get("gpu").asString)
        assertEquals("y", a.getAsJsonObject("oci").get("shape").asString) // known value from the app wins
        assertEquals(7, a.getAsJsonObject("oci").get("rack").asInt)
        assertEquals(1, restored.getAsJsonObject("newTopLevel").get("k").asInt)
        assertNull(ConfigResidue.extract(ConfigSection.UI, JsonParser.parseString("""{"themeMode":"DARK"}""")))
    }

    @Test
    fun residue_vpnSettingsUnknownKeysAreKeptButKnownOnesAreNot() {
        val incoming = JsonParser.parseString("""{"settings":{"tunMtu":1400,"quantumMode":"on"}}""")
        val residue = ConfigResidue.extract(ConfigSection.VPN, incoming)!!
        val restored = ConfigResidue.restore(JsonParser.parseString("""{"settings":{"tunMtu":1500}}"""), residue).asJsonObject
        assertEquals(1500, restored.getAsJsonObject("settings").get("tunMtu").asInt)
        assertEquals("on", restored.getAsJsonObject("settings").get("quantumMode").asString)
    }

    @Test
    fun residue_mapEntriesAreDataNotUnknownFields() {
        val incoming = JsonParser.parseString("""{"commands":{"h":"htop"},"quantumMode":"on"}""")
        val residue = ConfigResidue.extract(ConfigSection.SSH_STARTUP_COMMANDS, incoming)!!
        val restored = ConfigResidue.restore(JsonParser.parseString("""{"commands":{}}"""), residue).asJsonObject
        assertEquals("on", restored.get("quantumMode").asString)
        // A deleted map entry is not resurrected
        assertEquals(0, restored.getAsJsonObject("commands").size())
    }

    // ---------- docs stay in sync ----------
    @Test
    fun schemaAndDocsListEverySection() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "docs/config-format.md").exists() }
        val schema = JsonParser.parseString(File(root, "docs/schema/opsdeck-config.schema.json").readText()).asJsonObject
        val schemaSections = schema.getAsJsonObject("properties").getAsJsonObject("sections").getAsJsonObject("properties").keySet()
        val doc = File(root, "docs/config-format.md").readText()
        ConfigSection.entries.forEach { s ->
            assertTrue("schema misses ${s.key}", s.key in schemaSections)
            assertTrue("docs miss ${s.key}", doc.contains("`${s.key}`"))
        }
        SecretKeys.ALL.forEach { k -> assertTrue("docs miss secret key $k", doc.contains(k)) }
    }
}
