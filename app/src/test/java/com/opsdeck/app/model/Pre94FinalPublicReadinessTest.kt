package com.opsdeck.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Pre94FinalPublicReadinessTest {

    private fun projectRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null && !File(dir, "app/build.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return dir ?: File(".")
    }

    @Test
    fun fetchLibv2rayScriptAndCiReleaseWiringArePinnedAndValid() {
        val root = projectRoot()
        val script = File(root, "scripts/fetch-libv2ray.sh")
        assertTrue("scripts/fetch-libv2ray.sh must exist", script.exists())
        val content = script.readText()
        assertFalse("scripts/fetch-libv2ray.sh must use LF line endings", content.contains("\r\n"))
        assertTrue(content.contains("https://github.com/2dust/AndroidLibXrayLite/releases/download/v26.11.9/libv2ray.aar"))
        assertTrue(content.contains("cdfef146218233a31a8b52c8b1016557730d3b63fc121d4c84cacea50e669155"))

        listOf(".github/workflows/android-ci.yml", ".github/workflows/release.yml").forEach { wf ->
            val wfText = File(root, wf).readText()
            assertTrue("$wf missing libv2ray cache key", wfText.contains("libv2ray-aar-v26.11.9-cdfef1462182"))
            assertTrue("$wf missing scripts/fetch-libv2ray.sh", wfText.contains("scripts/fetch-libv2ray.sh"))
        }
    }

    @Test
    fun obsoletePrivateDocsAndPersonalGithubHandleAreRemoved() {
        val root = projectRoot()
        assertFalse(File(root, "docs/release/README-private.md").exists())
        assertFalse(File(root, "docs/release").exists())
        assertFalse(File(root, "PROJECT_CONTEXT.json").readText().contains("github.com/"))
    }

    @Test
    fun incidentTriageEngine_usesDynamicDefaultHostInsteadOfHardcodedHost() {
        val emptyNodesBaseline = IncidentTriageEngine.rank(
            alerts = emptyList(),
            history = emptyMap(),
            certs = emptyList(),
            snoozedUntil = emptyMap(),
            nodes = emptyList()
        )
        assertEquals("fleet", emptyNodesBaseline.single().node)

        val customNodeBaseline = IncidentTriageEngine.rank(
            alerts = emptyList(),
            history = emptyMap(),
            certs = emptyList(),
            snoozedUntil = emptyMap(),
            nodes = listOf(FleetNode(hostname = "edge-alpha"))
        )
        assertEquals("edge-alpha", customNodeBaseline.single().node)
    }
}
