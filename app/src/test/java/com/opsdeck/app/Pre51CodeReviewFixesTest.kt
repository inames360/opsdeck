package com.opsdeck.app

import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.0.0-pre.51 regression tests for senior code review fixes:
 * - NodeDetailViewModel.refreshNode catches unexpected exceptions without crashing viewModelScope
 * - SftpExplorerViewModel guards double-save, host switches, and reload isLoading handoff
 * - VpnServerSwitchEngine.inferCountryCode uses hoisted Regex constants and preserves country detection
 * - ShareUtils guards width <= 0 || height <= 0 before Bitmap.createBitmap
 */
class Pre51CodeReviewFixesTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
    }

    @Test
    fun inferCountryCode_usesOnlyTheExplicitFieldOrAFlagEmoji() {
        assertEquals("DE", VpnServerSwitchEngine.inferCountryCode(VpnProfile(vlessUri = "", id = "1", name = "\uD83C\uDDE9\uD83C\uDDEA Edge Node")))
        assertEquals("GB", VpnServerSwitchEngine.inferCountryCode(VpnProfile(vlessUri = "", id = "2", name = "Relay \uD83C\uDDEC\uD83C\uDDE7 01")))
        assertEquals("FR", VpnServerSwitchEngine.inferCountryCode(VpnProfile(vlessUri = "", id = "3", name = "Custom", countryCode = "fr")))
        // Hostnames and plain-text tokens never imply a country
        assertEquals("OTHER", VpnServerSwitchEngine.inferCountryCode(VpnProfile(vlessUri = "", id = "4", name = "Frankfurt DE", nodeHostname = "de-node")))
        assertEquals("OTHER", VpnServerSwitchEngine.inferCountryCode(VpnProfile(vlessUri = "", id = "5", name = "Custom Node")))
        assertEquals("\uD83C\uDDE9\uD83C\uDDEA DE", VpnServerSwitchEngine.countryDisplayLabel("de"))
        assertTrue(VpnServerSwitchEngine.availableCountries(emptyList()).isEmpty())
    }

    @Test
    fun nodeDetailSftpAndShareUtils_includeCrashAndStateGuards() {
        val root = projectRoot()
        val nodeVmSrc = File(root, "app/src/main/java/com/opsdeck/app/ui/components/NodeDetailViewModel.kt").readText()
        assertTrue(
            "NodeDetailViewModel.refreshNode must catch Exception to prevent uncaught coroutine crash",
            nodeVmSrc.contains("refreshNode failed for")
        )

        val sftpVmSrc = File(root, "app/src/main/java/com/opsdeck/app/ui/components/SftpExplorerViewModel.kt").readText()
        assertTrue(
            "SftpExplorerViewModel.saveActiveFile must guard reloadStarted in finally",
            sftpVmSrc.contains("if (!reloadStarted && isSameHost(expectedHost))")
        )

        val shareSrc = File(root, "app/src/main/java/com/opsdeck/app/ui/components/ShareUtils.kt").readText()
        assertTrue(
            "ShareUtils must guard view.width <= 0 || view.height <= 0",
            shareSrc.contains("if (view.width <= 0 || view.height <= 0) return false")
        )
    }
}
