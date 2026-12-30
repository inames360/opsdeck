package com.opsdeck.app.config

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Pre75PublicDocsConsistencyTest {

    private val root: File = File(System.getProperty("opsdeck.projectDir") ?: error("opsdeck.projectDir not set"))

    private val docFiles = listOf(
        "README.md",
        "CONTRIBUTING.md",
        "ARCHITECTURE.md",
        "SECURITY.md",
        "docs/config-format.md"
    )

    @Test
    fun allCoreOpenSourceDocsExist() {
        docFiles.forEach { path ->
            val f = File(root, path)
            assertTrue("Missing doc file: $path", f.exists() && f.length() > 100)
        }
    }

    @Test
    fun docsContainNoOutdatedPrivateRepoAssumptions() {
        docFiles.forEach { path ->
            val text = File(root, path).readText(Charsets.UTF_8)
            assertFalse("$path contains outdated private pre-release repo wording", text.contains("private pre-release repository", ignoreCase = true))
            assertFalse("$path contains outdated MUST RULE wording", text.contains("PRE-RELEASE MUST RULE", ignoreCase = true))
        }
    }

    @Test
    fun markdownDocsHaveNoBrokenLocalLinks() {
        val linkRegex = Regex("""\[[^\]]+]\(([^)]+)\)""")
        val broken = mutableListOf<String>()
        docFiles.forEach { path ->
            val file = File(root, path)
            val text = file.readText(Charsets.UTF_8)
            linkRegex.findAll(text).forEach { m ->
                val rawTarget = m.groupValues[1].substringBefore("#").trim()
                if (rawTarget.isNotEmpty() &&
                    !rawTarget.startsWith("http://") &&
                    !rawTarget.startsWith("https://") &&
                    !rawTarget.startsWith("mailto:")
                ) {
                    val resolved = File(file.parentFile, rawTarget).canonicalFile
                    if (!resolved.exists()) {
                        broken += "$path -> $rawTarget"
                    }
                }
            }
        }
        assertTrue("Broken local markdown links found: $broken", broken.isEmpty())
    }
}
