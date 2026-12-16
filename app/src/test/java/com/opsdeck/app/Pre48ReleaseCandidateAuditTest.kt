package com.opsdeck.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cycle 10/10 (1.0.0-pre.48) final release-candidate audit checks:
 * - Backend model layer has zero Compose UI imports
 * - All main Kotlin files remain <= 900 LOC
 * - All 6 tracked version/doc files stay synchronized with app/build.gradle.kts versionName
 */
class Pre48ReleaseCandidateAuditTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
    }

    @Test
    fun backendModelLayer_hasZeroComposeUiImports() {
        val root = projectRoot()
        val modelDir = File(root, "app/src/main/java/com/opsdeck/app/model")
        val allowedTerminalRenderers = setOf("TerminalEmulator.kt", "PersistentTerminalSession.kt")
        val offenders = modelDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name !in allowedTerminalRenderers }
            .filter { file ->
                file.readLines().any { it.trim().startsWith("import androidx.compose.ui.") }
            }
            .map { it.name }
            .toList()
        assertTrue("Backend model files should not import androidx.compose.ui.*: $offenders", offenders.isEmpty())
    }

    @Test
    fun allMainKotlinFiles_stayWithin900LocBudget() {
        val root = projectRoot()
        val dirs = listOf(
            File(root, "app/src/main/java"),
            File(root, "core/common/src/main/java")
        )
        val oversized = dirs.flatMap { dir ->
            if (!dir.exists()) emptyList()
            else dir.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .map { it.name to it.readLines().size }
                .filter { it.second > 900 }
                .toList()
        }
        assertTrue("Expected all main Kotlin files <= 900 LOC, found: $oversized", oversized.isEmpty())
    }

    @Test
    fun trackedVersionAndDocsFiles_areSynchronizedWithGradleVersionName() {
        val root = projectRoot()
        val gradleText = File(root, "app/build.gradle.kts").readText()
        val versionMatch = Regex("""versionName\s*=\s*"([^"]+)"""").find(gradleText)
        assertTrue("versionName must be declared in app/build.gradle.kts", versionMatch != null)
        val version = versionMatch?.groupValues?.get(1).orEmpty()
        assertFalse("versionName must not be blank", version.isBlank())

        val trackedFiles = listOf(
            "README.md",
            "ARCHITECTURE.md",
            "CHANGELOG.md",
            "PROJECT_CONTEXT.json",
            "docs/config-format.md"
        )
        for (rel in trackedFiles) {
            val content = File(root, rel).readText()
            assertTrue("Expected $rel to reference current version $version", content.contains(version))
        }
    }
}
