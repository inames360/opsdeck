package com.opsdeck.app.model

import com.opsdeck.app.config.CanonicalJson
import com.opsdeck.app.config.ConfigFormat
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Pre93PublicReleaseCandidateAuditTest {

    private fun projectRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null && !File(dir, "app/build.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return dir ?: File(".")
    }

    @Test
    fun publicRepoHygieneAndVersionDocsAreAlignedAtPre93() {
        val root = projectRoot()
        val gitignore = File(root, ".gitignore").readText()
        listOf(
            "app/src/private/",
            "app/libs/libv2ray.aar",
            "my-config*.json",
            "opsdeck-config*.json"
        ).forEach { pattern ->
            assertTrue("Missing .gitignore pattern: $pattern", gitignore.contains(pattern))
        }

        val gradle = File(root, "app/build.gradle.kts").readText()
        assertTrue(gradle.contains("versionCode = 10_000_200"))
        assertTrue(gradle.contains("""versionName = "1.0.0""""))

        listOf("README.md", "ARCHITECTURE.md", "CHANGELOG.md", "PROJECT_CONTEXT.json", "docs/config-format.md").forEach { rel ->
            val text = File(root, rel).readText()
            assertTrue("Missing 1.0.0 in $rel", Regex("""1\.0\.0(?!-)""").containsMatchIn(text))
        }

        listOf("CONTRIBUTING.md", "SECURITY.md", ".github/workflows/android-ci.yml", ".github/workflows/release.yml").forEach { rel ->
            assertTrue("Missing required public repo file: $rel", File(root, rel).exists())
        }
    }

    @Test
    fun logRedactorAndCanonicalJsonPreserveSecurityAndDeterminism() {
        val redacted = LogRedactor.redact(
            "GET https://api.example.com/v1?token=secret123 Authorization: Bearer abcdef123456 " +
                "vless://11111111-2222-3333-4444-555555555555@vpn.example.com:443#test"
        )
        assertFalse(redacted.contains("secret123"))
        assertFalse(redacted.contains("abcdef123456"))
        assertFalse(redacted.contains("11111111-2222-3333-4444-555555555555"))

        val a = JsonParser.parseString("""{"b":1,"a":{"y":2,"x":3}}""")
        val b = JsonParser.parseString("""{"a":{"x":3,"y":2},"b":1}""")
        assertEquals(CanonicalJson.write(a), CanonicalJson.write(b))
        assertEquals(2, ConfigFormat.SCHEMA_VERSION)
    }
}
