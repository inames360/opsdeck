package com.opsdeck.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pure-JVM R8 / ProGuard release-build safety audit for Cycle 4/10 (1.0.0-pre.42).
 * Verifies ViewModel reflection constructors, @SerializedName fields, TypeToken generics,
 * WorkManager workers, and Android release entrypoints are all preserved by proguard-rules.pro.
 */
class Pre42ReleaseAndProguardAuditTest {

    private fun resolveProjectRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(4) {
            if (File(dir, "app/proguard-rules.pro").exists()) return dir
            dir = dir.parentFile ?: return@repeat
        }
        return File(".").absoluteFile
    }

    @Test
    fun proguardRules_retainsViewModelConstructorsSerializedNamesAndTypeTokens() {
        val root = resolveProjectRoot()
        val rules = File(root, "app/proguard-rules.pro").readText()
        listOf(
            "class * extends androidx.lifecycle.AndroidViewModel",
            "public <init>(android.app.Application);",
            "class * extends androidx.lifecycle.ViewModel",
            "@com.google.gson.annotations.SerializedName <fields>;",
            "class * extends com.google.gson.reflect.TypeToken",
            "class * extends androidx.work.CoroutineWorker",
            "com.opsdeck.app.vpn.VpnToggleActivity"
        ).forEach { expected ->
            assertTrue("proguard-rules.pro must include: $expected", rules.contains(expected))
        }
    }

    @Test
    fun allAndroidViewModels_exposePublicApplicationConstructorForComposeFactory() {
        val root = resolveProjectRoot()
        val mainSrc = File(root, "app/src/main/java")
        val vmFiles = mainSrc.walkTopDown()
            .filter { it.extension == "kt" && it.readText().contains(": AndroidViewModel(") }
            .toList()
        assertTrue("Expected at least 9 AndroidViewModel classes", vmFiles.size >= 9)
        vmFiles.forEach { file ->
            val txt = file.readText()
            val hasSingleArgCtor = txt.contains("constructor(application: Application)") ||
                Regex("""class\s+\w+\s*\(\s*application:\s*Application\s*\)\s*:\s*AndroidViewModel""").containsMatchIn(txt)
            assertTrue("${file.name} must expose public (application: Application) constructor for viewModel()", hasSingleArgCtor)
        }
    }
}
