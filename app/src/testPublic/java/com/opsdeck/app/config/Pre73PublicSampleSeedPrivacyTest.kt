package com.opsdeck.app.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Public-repository privacy rules: the public build ships no seed, the JVM test catalog is small and synthetic, and no
 * deployment-shaped hostnames (country/region prefix + size tier, e.g. a "<cc><tier>a" naming scheme) exist anywhere.
 */
class Pre73PublicSampleSeedPrivacyTest {

    private val root: File = File(System.getProperty("opsdeck.projectDir") ?: error("opsdeck.projectDir not set"))

    // Built from fragments so this file never contains the patterns it searches for
    private val regionPrefixes = listOf("u" + "s", "j" + "p", "k" + "r", "h" + "k", "s" + "g")
    private val sizeTiers = listOf("li" + "te", "ma" + "x", "ed" + "ge", "we" + "st")
    private val deploymentHostname = Regex(
        "\\b(" + regionPrefixes.joinToString("|") + ")[-_]?(" + sizeTiers.joinToString("|") + ")[a-z0-9]*\\b",
        RegexOption.IGNORE_CASE
    )

    private val scannedRoots = listOf(
        "app/src/main", "app/src/test", "app/src/testPublic", "app/src/androidTest", "core", "docs",
        "README.md", "ARCHITECTURE.md", "CHANGELOG.md", "PROJECT_CONTEXT.json", "CONTRIBUTING.md", "SECURITY.md"
    )

    private fun textFiles(): List<File> = scannedRoots.map { File(root, it) }.filter { it.exists() }.flatMap { f ->
        if (f.isFile) listOf(f) else f.walkTopDown().filter { file ->
            file.isFile && file.extension in setOf("kt", "kts", "json", "md", "xml", "txt") &&
                !file.path.contains("${File.separator}build${File.separator}")
        }.toList()
    }

    @Test
    fun noPublicSeedIsBundled() {
        assertTrue(File(root, "app/src/main").isDirectory)
        assertEquals(false, File(root, "app/src/public/assets/${BuiltInSeed.ASSET_NAME}").exists())
    }

    @Test
    fun testCatalogFixtureIsSmallSyntheticAndValid() {
        val fixture = File(System.getProperty(AppCatalog.TEST_CATALOG_PROPERTY) ?: error("test catalog property not set"))
        assertTrue(fixture.path.replace('\\', '/').contains("app/src/test/resources/"))
        val raw = fixture.readText()
        assertTrue(PublicDataScanner.findings(raw, fixture.name).isEmpty())
        val plan = ConfigImporter.prepare(raw, password = null, source = ImportSource.BUILT_IN_SEED, verifyChecksum = true)
        val catalog = AppCatalog.fromConfigJson(raw)
        assertTrue("fixture must stay small", catalog.baseNodes.size in 1..8)
        catalog.baseNodes.forEach { n ->
            assertTrue(n.publicIp.isEmpty() || n.publicIp.startsWith("198.51.100.") || n.publicIp.startsWith("203.0.113.") || n.publicIp.startsWith("192.0.2."))
            assertTrue(n.tailscaleIp.isEmpty() || n.tailscaleIp.startsWith("100.64."))
        }
        assertTrue(plan.availableSections.isNotEmpty())
        assertTrue(PublicDataScanner.denyList(null).isEmpty())
    }

    @Test
    fun noDeploymentShapedHostnamesAnywhere() {
        val hits = textFiles().flatMap { f ->
            f.readLines(Charsets.UTF_8).mapIndexedNotNull { i, line ->
                deploymentHostname.find(line)?.let { "${f.relativeTo(root).path}:${i + 1}: ${it.value}" }
            }
        }
        assertTrue("Deployment-shaped hostnames found:\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test
    fun publicDataScannerDetectsSecretsJwtsTokensAndRealIps() {
        val syntheticJwt = listOf("eyJ" + "a".repeat(12), "eyJ" + "b".repeat(12), "c".repeat(12)).joinToString(".")
        val syntheticGhp = "ghp_" + "a".repeat(36)
        val syntheticAws = "AKIA" + "1234567890ABCDEF"
        val syntheticSk = "sk-proj-" + "b".repeat(28)
        val syntheticIp = listOf(203, 100, 50, 10).joinToString(".")

        val dirty = """
            jwt=$syntheticJwt
            gh=$syntheticGhp
            aws=$syntheticAws
            api=$syntheticSk
            ip=$syntheticIp
        """.trimIndent()

        val rules = PublicDataScanner.findings(dirty, "synthetic-test").map { it.rule }.toSet()
        assertTrue("Expected JWT token detection, got $rules", "JWT token" in rules)
        assertTrue("Expected GitHub token detection, got $rules", "GitHub token" in rules)
        assertTrue("Expected AWS access key detection, got $rules", "AWS access key" in rules)
        assertTrue("Expected Provider API key detection, got $rules", "Provider API key" in rules)
        assertTrue("Expected public IPv4 literal detection, got $rules", "public IPv4 literal" in rules)

        val realUuid = listOf("3f2b9c1e", "7d4a", "4e21", "9b8c", "5a6d7e8f9012").joinToString("-")
        val uuidRules = PublicDataScanner.findings("vless://$realUuid@198.51.100.10:443", "synthetic-uuid").map { it.rule }
        assertTrue("Expected proxy UUID detection, got $uuidRules", "real-looking proxy UUID" in uuidRules)

        val clean = "vless://00000000-0000-4000-8000-000000000001@198.51.100.10:443 ip=198.51.100.10 cgnat=100.64.1.8 ocid=ocid1.tenancy.oc1..aaaaaaaaexample1234567890"
        assertTrue(PublicDataScanner.findings(clean, "clean-test").isEmpty())
    }
}
