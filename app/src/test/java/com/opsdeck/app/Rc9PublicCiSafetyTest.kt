package com.opsdeck.app

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.0.0-rc.9: the workflows are safe for a public repository.
 * Workflows run on GitHub-hosted ubuntu-latest runners (never self-hosted), and the public release never ships a private APK.
 */
class Rc9PublicCiSafetyTest {

    private val projectDir: File get() = File(System.getProperty("opsdeck.projectDir") ?: ".")

    @Test
    fun `CI and release workflows use GitHub-hosted ubuntu-latest runners`() {
        val ci = File(projectDir, ".github/workflows/android-ci.yml").readText()
        val release = File(projectDir, ".github/workflows/release.yml").readText()
        assertFalse("CI must not use self-hosted runners", ci.contains("self-hosted"))
        assertFalse("release must not use self-hosted runners", release.contains("self-hosted"))
        assertTrue("CI must run on ubuntu-latest", ci.contains("runs-on: ubuntu-latest"))
        assertTrue("release must run on ubuntu-latest", release.contains("runs-on: ubuntu-latest"))
    }

    @Test
    fun `release workflow builds no private APK and refuses one in dist`() {
        val release = File(projectDir, ".github/workflows/release.yml").readText()
        assertFalse(release.contains("assemblePrivateRelease"))
        assertFalse(release.contains("HAS_PRIVATE"))
        assertFalse(release.contains("-PRIVATE-"))
        assertFalse("release must not run on pull requests", release.contains("pull_request"))
        assertTrue(release.contains("Refuse private APKs in the public release"))
        assertTrue(
            "the refusal must run before the publish step",
            release.indexOf("Refuse private APKs in the public release") <
                release.indexOf("Force-update rolling tag and publish GitHub release")
        )
    }

    @Test
    fun `cleaning up after CI leaves the files of a running release alone`() {
        val handedOver = Regex("""gh run download .* -n (\S+)""").find(File(projectDir, ".github/workflows/release.yml").readText())!!.groupValues[1]
        val cleanup = File(projectDir, ".github/workflows/android-ci.yml").readLines().single { it.contains("--jq") && it.contains(".artifacts[]") }
        assertTrue(cleanup, cleanup.contains(".name != \\\"$handedOver\\\""))
    }

    @Test
    fun `nothing is published before every check has passed`() {
        val release = File(projectDir, ".github/workflows/release.yml").readText()
        val publish = release.substringAfter("\n  publish:\n")
        assertTrue(publish, publish.contains("needs: [ checks, build, start-release-apk ]"))
        assertTrue("only from main", publish.contains("if: github.ref == 'refs/heads/main' || github.ref == 'refs/heads/master'"))
        assertTrue(release.contains("uses: ./.github/workflows/android-ci.yml"))
        assertTrue("the published files are the ones that were opened", release.contains("artifact: release-dist"))
        // android-ci.yml leaves its own start test out by this name
        assertTrue(release.startsWith("name: Release\n"))
    }
}
