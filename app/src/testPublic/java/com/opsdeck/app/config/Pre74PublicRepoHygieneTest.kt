package com.opsdeck.app.config

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Pre74PublicRepoHygieneTest {

    private val root: File = File(System.getProperty("opsdeck.projectDir") ?: error("opsdeck.projectDir not set"))

    @Test
    fun gitignoreExcludesPrivateAndSecretArtifactsWithoutOverride() {
        val lines = File(root, ".gitignore").readLines().map { it.trim() }
        assertFalse("Must not re-include app/src/private/", lines.any { it.startsWith("!app/src/private") })
        val required = listOf(
            "app/src/private/",
            "app/libs/libv2ray.aar",
            "my-config*.json",
            "opsdeck-config*.json",
            "*-key",
            "*.pem",
            "*.key",
            "keystore.properties",
            "*.jks",
            "*.keystore",
            "!keystore.properties.example"
        )
        required.forEach { entry ->
            assertTrue(".gitignore missing '$entry'", entry in lines)
        }
    }

    @Test
    fun gitattributesHasExportIgnoreAndLfRules() {
        val text = File(root, ".gitattributes").readText()
        assertTrue(text.contains("app/libs/libv2ray.aar export-ignore"))
        assertTrue(text.contains("app/src/private/ export-ignore"))
        assertTrue(text.contains("*.sh text eol=lf"))
        assertTrue(text.contains("gradlew text eol=lf"))
    }

    @Test
    fun gitleaksConfigUsesDefaultRulesWithoutPreReleaseWording() {
        val text = File(root, ".gitleaks.toml").readText()
        assertTrue(text.contains("useDefault = true"))
        assertFalse(text.contains("PRE-RELEASE MUST RULE"))
    }

    @Test
    fun githubWorkflowsSupportStandalonePublicRepo() {
        val ci = File(root, ".github/workflows/android-ci.yml").readText()
        assertTrue(ci.contains("GITLEAKS_ENABLE_UPLOAD_ARTIFACT: false"))
        assertTrue(ci.contains("*universal*.apk"))
        assertTrue(ci.contains("retention-days: 1"))
        assertTrue(ci.contains("Prune older CI artifacts"))

        val release = File(root, ".github/workflows/release.yml").readText()
        assertTrue(release.contains("branches: [ main, master ]"))
        assertTrue(release.contains("workflow_dispatch:"))
        assertTrue(release.contains("group: release-opsdeck-pre"))
        assertTrue(release.contains("RELEASE_TAG: OpsDeck-pre"))
        assertTrue(release.contains("RELEASE_TITLE: \"OpsDeck pre\""))
        assertTrue(release.contains("HAS_RELEASE_KEY != 'true'"))
        assertFalse(release.contains("Nothing to release: app/src/private/ is missing"))
        assertTrue(release.contains("--exclude='app/libs/libv2ray.aar'"))
        assertTrue(release.contains("--exclude='app/src/private/'"))
        assertTrue(release.contains("git tag -fa \"\${RELEASE_TAG}\""))
    }
}
