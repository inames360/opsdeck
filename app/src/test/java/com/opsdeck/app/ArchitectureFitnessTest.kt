package com.opsdeck.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM architecture & security fitness tests (Phase 4).
 *
 * Enforces structural and security invariants established across 1.0.0-pre.10 through 1.0.0-pre.18
 * so future changes cannot silently reintroduce regressions.
 */
class ArchitectureFitnessTest {

    private val projectDir: File
        get() = File(System.getProperty("opsdeck.projectDir") ?: ".")

    private val appMainDir: File get() = File(projectDir, "app/src/main/java")
    private val coreCommonMainDir: File get() = File(projectDir, "core/common/src/main/kotlin")

    private fun allMainKotlinFiles(): List<File> =
        (appMainDir.walkTopDown().toList() + coreCommonMainDir.walkTopDown().toList())
            .filter { it.isFile && it.extension == "kt" }

    @Test
    fun trustAllX509TrustManager_isStrictlyIsolatedToTlsCertificateInspector() {
        val offenders = allMainKotlinFiles().filter { file ->
            val txt = file.readText()
            (txt.contains("object : X509TrustManager") || txt.contains("trustAllCerts")) &&
                file.name != "TlsCertificateInspector.kt"
        }.map { it.name }

        assertEquals(
            "Only TlsCertificateInspector.kt may construct an inspection-only trust-all X509TrustManager",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun keystoreFallback_remainsFailClosedWithSecretBlockingWrapper() {
        val secPrefs = File(appMainDir, "com/opsdeck/app/model/SecurityPreferences.kt").readText()
        assertTrue(
            "SecurityPreferences must wrap real-device fallback in SecretBlockingSharedPreferences",
            secPrefs.contains("SecretBlockingSharedPreferences(") && secPrefs.contains("isSecretWriteBlocked")
        )
    }

    @Test
    fun manifest_disablesBackupAndExportsOnlyApprovedEntryPoints() {
        val manifest = File(projectDir, "app/src/main/AndroidManifest.xml").readText()
        assertTrue("Manifest must keep android:allowBackup=\"false\"", manifest.contains("android:allowBackup=\"false\""))

        val exportedNames = Regex("""<(?:activity|service|receiver|provider)\b[^>]*android:name="([^"]+)"[^>]*android:exported="true"[^>]*>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(manifest)
            .map { it.groupValues[1] }
            .toSet()

        val approved = setOf(
            ".MainActivity",
            ".vpn.VpnQuickSettingsTileService",
            ".vpn.VpnBootReceiver",
            ".vpn.VpnStatusWidgetProvider"
        )
        assertEquals("Unexpected exported component in AndroidManifest.xml", approved, exportedNames)
    }

    @Test
    fun gsonInstantiation_isCentralizedInJsonCodecs() {
        val offenders = allMainKotlinFiles().filter { file ->
            if (file.name == "JsonCodecs.kt") return@filter false
            file.readLines().any { line ->
                val t = line.trim()
                !t.startsWith("//") && !t.startsWith("*") &&
                    (t.contains("Gson()") || t.contains("GsonBuilder()"))
            }
        }.map { it.name }

        assertEquals(
            "Use JsonCodecs.* instead of instantiating Gson()/GsonBuilder() directly",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun uiScreens_useLifecycleAwareFlowCollectionAndRespectViewModelBoundaries() {
        val uiDir = File(appMainDir, "com/opsdeck/app/ui")
        val rawCollectOffenders = uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                file.readLines().any { line ->
                    val t = line.trim()
                    !t.startsWith("//") && t.contains(".collectAsState(") && !t.contains("collectAsStateWithLifecycle")
                }
            }
            .map { it.name }
            .toList()
        assertEquals("Use collectAsStateWithLifecycle() instead of raw collectAsState()", emptyList<String>(), rawCollectOffenders)

        val sftpSheet = File(uiDir, "components/SftpExplorerSheet.kt").readText()
        assertTrue("SftpExplorerSheet must delegate SFTP calls to SftpExplorerViewModel", !sftpSheet.contains("SftpClient.") && !sftpSheet.contains("SshEngine."))

        val configScreen = File(uiDir, "screens/ConfigScreen.kt").readText()
        assertTrue("ConfigScreen must delegate repo/network probe calls to ConfigViewModel", !configScreen.contains("FleetDataRepository.") && !configScreen.contains("RealNetworkProbeEngine."))

        val maintenanceScreen = File(uiDir, "screens/QuickMaintenanceScreen.kt").readText()
        assertTrue("QuickMaintenanceScreen must delegate SSH/repo calls to MaintenanceViewModel", !maintenanceScreen.contains("FleetDataRepository.") && !maintenanceScreen.contains("SshEngine."))

        val nodeDetailSheet = File(uiDir, "components/NodeDetailSheet.kt").readText()
        assertTrue("NodeDetailSheet must delegate telemetry/SSH execution to NodeDetailViewModel", !nodeDetailSheet.contains("FleetDataRepository.") && !nodeDetailSheet.contains("SshEngine.executeCommand"))

        val actionsScreen = File(uiDir, "screens/ActionsScreen.kt").readText()
        assertTrue(
            "ActionsScreen must delegate terminal/SSH/repo calls to ActionsViewModel",
            !actionsScreen.contains("SshEngine.") && !actionsScreen.contains("SshConnectionManager.") && !actionsScreen.contains("FleetDataRepository.")
        )

        val metricsScreen = File(uiDir, "screens/MetricsScreen.kt").readText()
        assertTrue(
            "MetricsScreen must delegate network probes/repo calls to MetricsViewModel",
            !metricsScreen.contains("FleetDataRepository.") && !metricsScreen.contains("RealNetworkProbeEngine.")
        )

        val tailscaleAclSheet = File(uiDir, "components/TailscaleAclSheet.kt").readText()
        assertTrue(
            "TailscaleAclSheet must delegate Tailscale ACL API calls to TailscaleAclViewModel",
            !tailscaleAclSheet.contains("TailscaleAclClient.")
        )

        val mainScreen = File(uiDir, "MainScreen.kt").readText()
        assertTrue(
            "MainScreen must delegate SSH connection manager actions to FleetViewModel",
            !mainScreen.contains("SshConnectionManager.")
        )
    }

    @Test
    fun coreCommonModule_hasZeroAndroidImports() {
        val androidImports = coreCommonMainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                file.readLines().any { it.trim().startsWith("import android.") || it.trim().startsWith("import androidx.") }
            }
            .map { it.name }
            .toList()
        assertEquals(":core:common must remain pure Kotlin with zero android/androidx imports", emptyList<String>(), androidImports)
    }

    @Test
    fun mainSources_haveZeroSilentExceptionCatchesAcrossBackendAndUi() {
        val pattern = Regex("catch\\s*\\(\\s*_\\s*:\\s*(Exception|Throwable)")
        val offenders = allMainKotlinFiles()
            .filter { it.name != "SafeLog.kt" }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { idx, line ->
                    if (pattern.containsMatchIn(line)) "${file.name}:${idx + 1}" else null
                }
            }
        assertEquals(
            "Do not use silent catch (_: Exception/Throwable) in main sources — log via SafeLog.d or handle explicitly",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun releaseWorkflow_pinsAllThirdPartyActionsToCommitSha() {
        val workflowDir = File(projectDir, ".github/workflows")
        val unpinned = workflowDir.listFiles { f -> f.isFile && (f.extension == "yml" || f.extension == "yaml") }
            .orEmpty()
            .flatMap { wf ->
                Regex("uses:\\s+([^\\s#]+)")
                    .findAll(wf.readText())
                    .map { it.groupValues[1] }
                    // Our own workflows come with the same commit
                    .filterNot { it.startsWith("./.github/") }
                    .filterNot { Regex("@[0-9a-f]{40}$").containsMatchIn(it) }
                    .map { "${wf.name}: $it" }
                    .toList()
            }
        assertEquals("All third-party actions in .github/workflows/ must be pinned to 40-char commit SHAs", emptyList<String>(), unpinned)
    }
}
