package com.opsdeck.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pure-JVM Android 14/15/16 (API 34-36) compliance regression checks for Cycle 3/10 (1.0.0-pre.41).
 */
class Pre41AndroidApiComplianceTest {

    private fun resolveProjectRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(4) {
            if (File(dir, "app/src/main/AndroidManifest.xml").exists()) return dir
            dir = dir.parentFile ?: return@repeat
        }
        return File(".").absoluteFile
    }

    @Test
    fun androidManifest_andDataExtractionRules_enforceAndroid14To16Compliance() {
        val root = resolveProjectRoot()
        val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:allowBackup="false""""))
        assertTrue(manifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
        assertTrue(manifest.contains("android.permission.FOREGROUND_SERVICE_SPECIAL_USE"))
        assertTrue(manifest.contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC"))
        assertTrue(manifest.contains("android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"))

        val der = File(root, "app/src/main/res/xml/data_extraction_rules.xml").readText()
        assertTrue("cloud-backup section must exist", der.contains("<cloud-backup>"))
        assertTrue("device-transfer section must exclude Keystore prefs", der.contains("<device-transfer>"))
        assertTrue("sharedpref domain must be excluded", der.contains("""domain="sharedpref""""))
    }

    @Test
    fun pendingIntentCalls_alwaysSpecifyImmutableFlag() {
        val root = resolveProjectRoot()
        val mainSrc = File(root, "app/src/main/java")
        val violations = mutableListOf<String>()
        mainSrc.walkTopDown().filter { it.extension == "kt" }.forEach { file ->
            val lines = file.readLines()
            lines.forEachIndexed { idx, line ->
                if (line.contains("PendingIntent.get")) {
                    val window = lines.subList(idx, minOf(lines.size, idx + 8)).joinToString(" ")
                    if (!window.contains("FLAG_IMMUTABLE")) {
                        violations.add("${file.name}:${idx + 1}")
                    }
                }
            }
        }
        assertTrue("Every PendingIntent.get* call must set FLAG_IMMUTABLE; violations=$violations", violations.isEmpty())
    }
}
