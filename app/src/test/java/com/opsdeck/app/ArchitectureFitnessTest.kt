package com.opsdeck.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rules for the whole code, which the compiler cannot check. A rule here must hold for every file: what one screen or
 * class does is checked by running it, because a check of its text blocks each change and still passes when it breaks.
 * Size and `!!` are checked by `verifyQualityGate`, screens and engines by `Rc5UiEngineBoundaryTest`.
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
        val secPrefs = File(appMainDir, "com/opsdeck/app/model/SecureStorage.kt").readText()
        assertTrue(
            "SecureStorage must wrap real-device fallback in SecretBlockingSharedPreferences",
            secPrefs.contains("SecretBlockingSharedPreferences(") && secPrefs.contains("isWriteBlocked")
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
    fun uiScreens_useLifecycleAwareFlowCollection() {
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
    }

    private fun filesThatName(packageName: String, among: List<File>): List<String> = among.filter { file ->
        file.readLines().map { it.trim() }.filterNot { it.startsWith("*") || it.startsWith("//") || it.startsWith("/*") }.any { packageName in it }
    }.map { it.name }

    @Test
    fun theLowerParts_doNotKnowTheScreens() {
        val files = listOf("model", "vpn", "config", "domain", "work").flatMap { part ->
            File(appMainDir, "com/opsdeck/app/$part").walkTopDown().filter { it.extension == "kt" }.toList()
        }
        assertEquals(emptyList<String>(), filesThatName("com.opsdeck.app.ui.", files))
    }

    @Test
    fun webRequestsSshAndTheLog_askOwnVpnAndNotTheVpnService() {
        val files = File(appMainDir, "com/opsdeck/app/model").listFiles().orEmpty().filter { file ->
            file.name in setOf("HttpTransport.kt", "SafeLog.kt", "OutagePolicy.kt") || file.name.startsWith("Ssh") || file.name.startsWith("Sftp")
        }
        assertTrue(files.size > 10)
        assertEquals(emptyList<String>(), filesThatName("com.opsdeck.app.vpn.", files))
    }

    @Test
    fun coreModules_arePlainKotlinWithoutAppTypes() {
        val forbidden = Regex("""^import androidx?\.|\b(SafeLog|AppCatalog|FleetNode|SshEngine|SshPool|Context)\b""")
        val offenders = listOf("common", "ssh", "ops", "vpn").flatMap { module ->
            File(projectDir, "core/$module/src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }
                .filter { file ->
                    file.readLines().map { it.trim() }.filterNot { it.startsWith("*") || it.startsWith("//") || it.startsWith("/*") }
                        .any(forbidden::containsMatchIn)
                }.map { "$module/${it.name}" }.toList()
        }
        assertEquals("The core modules hold pure rules", emptyList<String>(), offenders)
    }

    @Test
    fun modelLayer_drawsNothing() {
        val offenders = File(appMainDir, "com/opsdeck/app/model").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file -> file.readLines().any { it.startsWith("import androidx.compose.ui.") } }.map { it.name }.toList()
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun androidViewModels_canBeMadeByCompose() {
        val models = File(appMainDir, "com/opsdeck/app").walkTopDown()
            .filter { it.isFile && it.extension == "kt" && ": AndroidViewModel(" in it.readText() }.toList()
        assertTrue(models.size >= 9)
        val plain = Regex("""class\s+\w+\s*\(\s*application:\s*Application\s*\)\s*:\s*AndroidViewModel""")
        val offenders = models.filterNot { file -> file.readText().let { "constructor(application: Application)" in it || plain.containsMatchIn(it) } }
        assertEquals("viewModel() needs a public (application: Application) constructor", emptyList<String>(), offenders.map { it.name })
    }

    @Test
    fun androidVersionChecks_areNotOlderThanTheMinimum() {
        val offenders = allMainKotlinFiles().filter { Regex("""VERSION_CODES\.M\b""").containsMatchIn(it.readText()) }.map { it.name }
        assertEquals("minSdk is 24", emptyList<String>(), offenders)
    }

    @Test
    fun manifest_keepsDataOnThePhoneAndTheNetworkRules() {
        val manifest = File(projectDir, "app/src/main/AndroidManifest.xml").readText()
        listOf("android:dataExtractionRules=", "android:networkSecurityConfig=", "PROPERTY_SPECIAL_USE_FGS_SUBTYPE")
            .forEach { assertTrue(it, it in manifest) }
        val rules = File(projectDir, "app/src/main/res/xml/data_extraction_rules.xml").readText()
        listOf("<cloud-backup>", "<device-transfer>", "domain=\"sharedpref\"").forEach { assertTrue(it, it in rules) }
    }

    @Test
    fun gitignore_keepsPrivateFilesOutOfThePublicRepository() {
        val ignored = File(projectDir, ".gitignore").readText()
        listOf("app/src/private/", "app/libs/libv2ray.aar", "my-config*.json", "opsdeck-config*.json")
            .forEach { assertTrue(it, it in ignored) }
    }

    @Test
    fun changelog_startsWithTheVersionOfTheBuild() {
        val build = File(projectDir, "app/build.gradle.kts").readText()
        val name = Regex("""versionName\s*=\s*"([^"]+)"""").find(build)?.groupValues?.get(1).orEmpty()
        val code = Regex("""versionCode\s*=\s*([\d_]+)""").find(build)?.groupValues?.get(1).orEmpty().replace("_", "")
        val newest = File(projectDir, "CHANGELOG.md").readLines().first { it.startsWith("## ") }
        assertTrue("The release notes come from there: $newest", newest.startsWith("## $name (versionCode $code)"))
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
