package com.opsdeck.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.ConfigDeviceBridge
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.ImportMode
import com.opsdeck.app.config.ImportPreview
import com.opsdeck.app.config.ImportSource
import com.opsdeck.app.config.SectionPreview
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.config.BulkImportPreset
import com.opsdeck.app.ui.config.applyBulkImportPreset
import com.opsdeck.app.ui.config.formatSectionDiffSummary
import com.opsdeck.app.ui.screens.shouldShowPublicImportOnboarding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for 1.0.0-pre.70 (Cycle 7/30):
 * Import Preview Diff Clarity & Public First-Run "Import My Config" Onboarding UX.
 */
@RunWith(RobolectricTestRunner::class)
class Pre70ImportPreviewAndOnboardingTest {

    @Test
    fun bulkImportPresetAndDiffSummary_behaveAccurately() {
        val changedSection = SectionPreview(
            section = ConfigSection.FLEET_NODES,
            mode = ImportMode.MERGE,
            added = listOf("edge-1", "edge-2", "edge-3"),
            removed = listOf("old-1"),
            changed = listOf("core-1"),
            unchangedCount = 1,
            changedFields = listOf("defaultSshPort"),
            updatesSecrets = true
        )
        val unchangedSection = SectionPreview(
            section = ConfigSection.UI,
            mode = ImportMode.MERGE,
            added = emptyList(),
            removed = emptyList(),
            changed = emptyList(),
            unchangedCount = 1,
            changedFields = emptyList(),
            updatesSecrets = false
        )
        val preview = ImportPreview(listOf(changedSection, unchangedSection), warnings = emptyList())
        val modes = mutableMapOf(
            ConfigSection.FLEET_NODES to ImportMode.MERGE,
            ConfigSection.UI to ImportMode.MERGE
        )

        applyBulkImportPreset(modes, preview, BulkImportPreset.SKIP_UNCHANGED)
        assertEquals(ImportMode.MERGE, modes[ConfigSection.FLEET_NODES])
        assertEquals(ImportMode.SKIP, modes[ConfigSection.UI])

        applyBulkImportPreset(modes, preview, BulkImportPreset.REPLACE_ALL)
        assertEquals(ImportMode.REPLACE, modes[ConfigSection.FLEET_NODES])
        assertEquals(ImportMode.REPLACE, modes[ConfigSection.UI])

        val replaceSummary = formatSectionDiffSummary(changedSection, ImportMode.REPLACE)
        assertTrue(replaceSummary.contains("+3 new (edge-1, edge-2)"))
        assertTrue(replaceSummary.contains("~1 changed (core-1)"))
        assertTrue(replaceSummary.contains("-1 removed"))
        assertTrue(replaceSummary.contains("fields: defaultSshPort"))
        assertTrue(replaceSummary.contains("credentials"))
        assertEquals("skipped", formatSectionDiffSummary(unchangedSection, ImportMode.SKIP))

        applyBulkImportPreset(modes, preview, BulkImportPreset.MERGE_ALL)
        assertEquals(ImportMode.MERGE, modes[ConfigSection.FLEET_NODES])
        assertEquals(ImportMode.MERGE, modes[ConfigSection.UI])
    }

    @Test
    fun publicImportOnboarding_showsOnlyOnPublicInstallBeforeUserImportOrDismiss() {
        assertTrue(shouldShowPublicImportOnboarding(isPrivateFlavor = false, hasUserImported = false, isDismissed = false))
        assertFalse(shouldShowPublicImportOnboarding(isPrivateFlavor = true, hasUserImported = false, isDismissed = false))
        assertFalse(shouldShowPublicImportOnboarding(isPrivateFlavor = false, hasUserImported = true, isDismissed = false))
        assertFalse(shouldShowPublicImportOnboarding(isPrivateFlavor = false, hasUserImported = false, isDismissed = true))
    }

    @Test
    fun configImporterApply_setsUserImportDoneOnlyForNonSeedImports() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = AppContainer.get(context).securityPreferences
        prefs.rawPrefs().edit().remove(ConfigDeviceBridge.KEY_USER_IMPORT_DONE).commit()

        val uiJson = """
            {
              "format": "opsdeck-config",
              "schemaVersion": 2,
              "sections": { "ui": { "version": 1, "data": { "themeMode": "DARK" } } }
            }
        """.trimIndent()

        val seedPlan = ConfigImporter.prepare(uiJson, password = null, source = ImportSource.BUILT_IN_SEED)
        ConfigImporter.apply(context, seedPlan, mapOf(ConfigSection.UI to ImportMode.REPLACE))
        assertNull(prefs.getConfigValue(ConfigDeviceBridge.KEY_USER_IMPORT_DONE))

        val userPlan = ConfigImporter.prepare(uiJson, password = null, source = ImportSource.CONFIG_FILE)
        ConfigImporter.apply(context, userPlan, mapOf(ConfigSection.UI to ImportMode.REPLACE))
        assertEquals("true", prefs.getConfigValue(ConfigDeviceBridge.KEY_USER_IMPORT_DONE))
    }
}
