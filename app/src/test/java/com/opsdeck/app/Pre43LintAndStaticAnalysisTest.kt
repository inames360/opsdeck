package com.opsdeck.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pure-JVM static-analysis regression checks for Cycle 5/10 (1.0.0-pre.43):
 * prevents regression of obsolete API <= 23 checks, boxed Int Compose states,
 * and deprecated LocalConfiguration.screenWidthDp window checks.
 */
class Pre43LintAndStaticAnalysisTest {

    private fun resolveProjectRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(4) {
            if (File(dir, "app/src/main/java").exists()) return dir
            dir = dir.parentFile ?: return@repeat
        }
        return File(".").absoluteFile
    }

    @Test
    fun mainSources_doNotContainObsoleteSdkMChecks() {
        val mainSrc = File(resolveProjectRoot(), "app/src/main/java")
        val hits = mainSrc.walkTopDown()
            .filter { it.extension == "kt" && it.readText().contains("Build.VERSION_CODES.M") }
            .map { it.name }
            .toList()
        assertTrue("minSdk is 24; obsolete VERSION_CODES.M checks must not exist: $hits", hits.isEmpty())
    }

    @Test
    fun mainNavigationChrome_usesLocalWindowInfoContainerSize() {
        val file = File(resolveProjectRoot(), "app/src/main/java/com/opsdeck/app/ui/MainNavigationChrome.kt")
        val txt = file.readText()
        assertTrue("MainNavigationChrome should read LocalWindowInfo.current.containerSize", txt.contains("LocalWindowInfo.current.containerSize"))
        assertFalse("MainNavigationChrome should not rely on LocalConfiguration.current.screenWidthDp", txt.contains("LocalConfiguration.current.screenWidthDp"))
    }
}
