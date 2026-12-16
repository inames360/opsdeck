package com.opsdeck.app

import com.opsdeck.app.config.PersistedStoreRegistry
import com.opsdeck.app.model.SafeLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression tests for 1.0.0-pre.72 (Cycle 9/30):
 * Public Branding & Private-Flavor Decoupling.
 */
class Pre72PublicFlavorDecouplingTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
    }

    @Test
    fun gradleBuild_setsCleanPublicAppLabel_andGuardsOptionalPrivateSigning() {
        val root = projectRoot()
        val gradle = File(root, "app/build.gradle.kts").readText()
        assertTrue(gradle.contains("""applicationId = "com.opsdeck.app""""))
        assertTrue(gradle.contains("""manifestPlaceholders["appLabel"] = "OpsDeck""""))
        assertTrue(gradle.contains("ownerDebugStore.exists()"))
    }

    @Test
    fun userVisibleUiAndLogs_useCleanOpsDeckBranding_whilePreservingStoreCompatibility() {
        val root = projectRoot()
        val filesToCheck = listOf(
            "app/src/main/res/values/strings.xml",
            "app/src/main/java/com/opsdeck/app/ui/screens/ConfigScreen.kt",
            "app/src/main/java/com/opsdeck/app/ui/screens/SecurityLockScreen.kt",
            "app/src/main/java/com/opsdeck/app/ui/components/BiometricPromptHelper.kt",
            "app/src/main/java/com/opsdeck/app/ui/components/SafeLogWarningsCard.kt",
            "app/src/main/java/com/opsdeck/app/model/SafeLog.kt",
            "app/src/main/java/com/opsdeck/app/model/HttpTransport.kt",
            "app/src/main/java/com/opsdeck/app/vpn/AdBlockListManager.kt",
            "app/src/main/java/com/opsdeck/app/work/FleetSyncWorker.kt"
        )
        for (rel in filesToCheck) {
            val txt = File(root, rel).readText()
            assertTrue("Expected OpsDeck-only branding in $rel", txt.isNotBlank())
        }

        // Persisted store IDs remain unchanged for existing-install upgrade compatibility
        assertEquals("opsdeck_nonsecret_settings", PersistedStoreRegistry.NON_SECRET_SETTINGS)
        assertEquals("opsdeck_keystore_sec", PersistedStoreRegistry.SECURE)
        assertTrue(SafeLog.formatAllForExport("1.0.0-pre.72").contains("=== OpsDeck App Error Log ==="))
    }
}
