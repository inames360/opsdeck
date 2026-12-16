package com.opsdeck.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Release-readiness & R8/Manifest hygiene regression checks for Cycle 5 (1.0.0-pre.37).
 */
class Pre37ReleaseReadinessAndUiHygieneTest {

    private fun resolveProjectRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(4) {
            if (File(dir, "app/proguard-rules.pro").exists()) return dir
            dir = dir.parentFile ?: return@repeat
        }
        return File(".").absoluteFile
    }

    @Test
    fun androidManifest_enforcesNoBackupAndNetworkSecurityConfig() {
        val root = resolveProjectRoot()
        val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        assertTrue("allowBackup must remain false", manifest.contains("""android:allowBackup="false""""))
        assertTrue("networkSecurityConfig must be configured", manifest.contains("""android:networkSecurityConfig="@xml/network_security_config""""))
    }

    @Test
    fun proguardRules_preservesCriticalRuntimePackages() {
        val root = resolveProjectRoot()
        val rules = File(root, "app/proguard-rules.pro").readText()
        listOf(
            "libv2ray.**",
            "com.jcraft.jsch.**",
            "com.opsdeck.app.model.**",
            "com.opsdeck.app.vpn.**",
            "com.opsdeck.app.config.**",
            "com.opsdeck.app.domain.**",
            "com.opsdeck.app.work.**",
            "androidx.work.impl.WorkDatabase_Impl"
        ).forEach { expected ->
            assertTrue("proguard-rules.pro must retain $expected", rules.contains(expected))
        }
    }
}
