package com.opsdeck.app.config

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * CI gate for the PUBLIC flavor and the public repository. Fails on real-looking IPs, OCIDs, private key material,
 * provider tokens, JWTs, deny-listed personal values (env OPSDECK_DENYLIST / app/src/private/denylist.txt), private
 * key files outside app/src/private/, and on any private-flavor asset inside a built public APK.
 */
class PublicReleaseScanTest {

    private val root: File = File(System.getProperty("opsdeck.projectDir") ?: error("opsdeck.projectDir not set"))
    private val deny = PublicDataScanner.denyList(root)

    private val publishedPaths = listOf(
        "app/src/main", "app/src/test", "app/src/testPublic", "app/src/testPrivate", "app/src/androidTest",
        "core", "scripts", "docs", ".github", "README.md", "CHANGELOG.md", "ARCHITECTURE.md", "PROJECT_CONTEXT.json",
        "SECURITY.md", "LICENSE", "THIRD_PARTY_NOTICES.md", "build.gradle.kts", "settings.gradle.kts", "gradle.properties",
        "app/build.gradle.kts", "app/proguard-rules.pro", "build_release.ps1", "keystore.properties.example", ".gitignore"
    )
    private val textExtensions = setOf("kt", "kts", "java", "xml", "json", "md", "txt", "yml", "yaml", "properties", "ps1", "sh", "pro", "gitignore", "")

    private fun publishedFiles(): List<File> = publishedPaths.map { File(root, it) }.filter { it.exists() }.flatMap { f ->
        if (f.isFile) listOf(f) else f.walkTopDown().filter { it.isFile && !it.path.contains("${File.separator}build${File.separator}") }.toList()
    }

    @Test
    fun publishedSourcesContainNoPersonalData() {
        val findings = publishedFiles()
            .filter { it.extension.lowercase() in textExtensions && it.length() < 4_000_000 }
            .flatMap { f -> PublicDataScanner.findings(f.readText(Charsets.UTF_8), f.relativeTo(root).path, deny) }
        if (findings.isNotEmpty()) fail("Personal data / secrets in publishable files:\n" + findings.joinToString("\n"))
    }

    @Test
    fun noKeyFilesOutsidePrivateFolder() {
        val bad = root.walkTopDown()
            .onEnter { d -> d.name !in setOf(".git", ".gradle", "build", ".idea", ".kotlin") && !d.path.replace('\\', '/').endsWith("app/src/private") }
            .filter { it.isFile }
            .filter { f ->
                val n = f.name.lowercase()
                n.endsWith(".pem") || n.endsWith("-key") || n.endsWith(".key") ||
                    n.endsWith(".jks") || n.endsWith(".keystore") || n == "keystore.properties" ||
                    (n.startsWith("opsdeck-config-") && n.endsWith(".json"))
            }.map { it.relativeTo(root).path }.toList()
        if (bad.isNotEmpty()) fail("Secret/key files outside app/src/private/: $bad")
    }

    @Test
    fun builtPublicApksContainNoPrivateData() {
        val apkDir = File(root, "app/build/outputs/apk/public")
        val apks = apkDir.takeIf { it.isDirectory }?.walkTopDown()?.filter { it.extension == "apk" }?.toList().orEmpty()
        val findings = mutableListOf<String>()
        apks.forEach { apk ->
            ZipFile(apk).use { zip ->
                zip.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
                    val name = e.name
                    if (name.contains("denylist") || name == "assets/" + BuiltInSeed.ASSET_NAME) {
                        findings += "${apk.name}: private/seed file $name (the public build bundles no data)"
                    }
                    val scan = name.startsWith("assets/") || name.endsWith(".dex") || name.startsWith("res/") || name == "resources.arsc"
                    if (scan && e.size in 1..60_000_000) {
                        val bytes = zip.getInputStream(e).use { it.readBytes() }
                        val text = String(bytes, Charsets.ISO_8859_1)
                        PublicDataScanner.findings(text, "${apk.name}!$name", deny, checkIps = !name.endsWith(".dex")).forEach { findings += it.toString() }
                    }
                }
            }
        }
        if (findings.isNotEmpty()) fail("Public APK check failed:\n" + findings.distinct().joinToString("\n"))
        assertTrue(true)
    }
}
