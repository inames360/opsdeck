package com.opsdeck.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.0.0-rc.8 architecture step 4: the pure SSH and VPN code lives in the `:core:ssh` and `:core:vpn` Gradle modules.
 * They may depend on `:core:common` and plain libraries only, never on Android or on app types.
 */
class Rc8CoreModulesTest {

    private val projectDir: File get() = File(System.getProperty("opsdeck.projectDir") ?: ".")

    private val moved = mapOf(
        "core/ssh/src/main/kotlin/com/opsdeck/app/model" to listOf("SshRoutingPolicy.kt", "SshCommandCatalog.kt", "CommandLogFingerprint.kt"),
        "core/vpn/src/main/kotlin/com/opsdeck/app/vpn" to listOf("XrayConfigBuilder.kt", "XrayOutboundBuilder.kt", "ProxyUriCodec.kt", "VpnRoutingMode.kt")
    )

    private fun moduleFiles(module: String): List<File> =
        File(projectDir, "core/$module/src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test
    fun `settings include both core modules and the app depends on them`() {
        val settings = File(projectDir, "settings.gradle.kts").readText()
        assertTrue(settings.contains("\":core:ssh\""))
        assertTrue(settings.contains("\":core:vpn\""))
        val appBuild = File(projectDir, "app/build.gradle.kts").readText()
        assertTrue(appBuild.contains("implementation(project(\":core:ssh\"))"))
        assertTrue(appBuild.contains("implementation(project(\":core:vpn\"))"))
    }

    @Test
    fun `moved files live only in their core module`() {
        moved.forEach { (dir, names) ->
            names.forEach { name ->
                assertTrue("$name missing from $dir", File(projectDir, "$dir/$name").isFile)
                val inApp = File(projectDir, "app/src/main/java").walkTopDown().any { it.name == name }
                assertFalse("$name still exists under app/", inApp)
            }
        }
    }

    @Test
    fun `core modules have no android imports and no app-only references`() {
        val forbidden = listOf("import android.", "import androidx.", "SafeLog", "AppCatalog", "FleetNode", "SshEngine.", "Context")
        val offenders = (moduleFiles("ssh") + moduleFiles("vpn")).flatMap { file ->
            val code = file.readLines().filterNot { it.trim().startsWith("*") || it.trim().startsWith("//") }.joinToString("\n")
            forbidden.filter { code.contains(it) }.map { "${file.name}: $it" }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `quality gate scans every core module`() {
        val appBuild = File(projectDir, "app/build.gradle.kts").readText()
        assertTrue(appBuild.contains("listOf(\"common\", \"ssh\", \"vpn\")"))
    }

    @Test
    fun `app routes core logging to SafeLog`() {
        val app = File(projectDir, "app/src/main/java/com/opsdeck/app/OpsDeckApp.kt").readText()
        assertTrue(app.contains("CoreLog.debugSink = { tag, message -> SafeLog.d(tag, message) }"))
    }
}
