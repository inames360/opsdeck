package com.opsdeck.app.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.components.SftpExplorerUiState
import com.opsdeck.app.ui.components.SftpFileItem
import com.opsdeck.app.ui.components.SftpPathHelper
import com.opsdeck.app.ui.config.ConfigViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Unit tests for 1.0.0-pre.13 Phase 2.2 ViewModels ([ConfigViewModel], [SftpPathHelper], [SftpExplorerUiState]).
 */
@RunWith(RobolectricTestRunner::class)
class Pre13Phase2ViewModelsTest {

    @Test
    fun sftpPathHelper_normalizesJoinsAndBuildsBreadcrumbs() {
        assertEquals("/", SftpPathHelper.normalizePath(""))
        assertEquals("/", SftpPathHelper.normalizePath("///"))
        assertEquals("/etc/xray", SftpPathHelper.normalizePath("  //etc//xray/  "))
        assertEquals("/opt", SftpPathHelper.normalizePath("opt/"))

        assertEquals("/", SftpPathHelper.parentPath("/etc"))
        assertEquals("/etc", SftpPathHelper.parentPath("/etc/xray"))

        assertEquals("/config.json", SftpPathHelper.joinPath("/", "config.json"))
        assertEquals("/etc/xray/config.json", SftpPathHelper.joinPath("/etc/xray/", "/config.json"))

        assertEquals(
            listOf("/" to "/", "etc" to "/etc", "xray" to "/etc/xray"),
            SftpPathHelper.breadcrumbSegments("/etc/xray")
        )
    }

    @Test
    fun sftpPathHelper_formatsSizesQuickPathsAndSanitizesFilenames() {
        assertEquals("DIR", SftpPathHelper.formatEntrySize(isDir = true, sizeBytes = 4096))
        assertEquals("512 B", SftpPathHelper.formatEntrySize(isDir = false, sizeBytes = 512))
        assertEquals("2 KB", SftpPathHelper.formatEntrySize(isDir = false, sizeBytes = 2048))

        assertEquals(listOf("/", "/etc/xray", "/opt", "/root"), SftpPathHelper.quickPathsFor("root"))
        assertEquals(listOf("/", "/etc/xray", "/opt", "/home/ubuntu"), SftpPathHelper.quickPathsFor("ubuntu"))

        assertEquals("notes.txt", SftpPathHelper.sanitizeFileName("/tmp/dir/notes.txt"))
        assertEquals("file.bin", SftpPathHelper.sanitizeFileName("C:\\Users\\test\\file.bin"))
        assertEquals("fallback", SftpPathHelper.sanitizeFileName("///", fallback = "fallback"))
    }

    @Test
    fun sftpExplorerUiState_tracksSavingAndUnsavedEditsAccurately() {
        val item = SftpFileItem("config.json", "/etc/xray/config.json", "2 KB", false, 2048)
        val idle = SftpExplorerUiState()
        assertFalse(idle.isSaving)
        assertFalse(idle.hasUnsavedEdits)

        val editingClean = idle.copy(activeFileToEdit = item, fileContent = "abc", originalFileContent = "abc")
        assertFalse(editingClean.hasUnsavedEdits)
        assertFalse(editingClean.isSaving)

        val editingDirty = editingClean.copy(fileContent = "abcd", isLoading = true)
        assertTrue(editingDirty.hasUnsavedEdits)
        assertTrue(editingDirty.isSaving)
    }

    @Test
    fun configViewModel_hydratesUpdatesAndReloadsAfterRestore() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = AppContainer.get(app).securityPreferences
        prefs.periodicSyncIntervalMinutes = 30
        prefs.autoLockTimeoutSeconds = 120

        val vm = ConfigViewModel(app)
        assertEquals(30, vm.uiState.value.periodicIntervalMin)
        assertEquals(120, vm.uiState.value.autoLockSeconds)
        assertEquals(0, vm.uiState.value.backupRestoreVersion)

        vm.setPeriodicIntervalMin(60)
        vm.setWifiOnlySync(true)
        assertEquals(60, vm.uiState.value.periodicIntervalMin)
        assertTrue(vm.uiState.value.wifiOnlySync)

        // Simulate restore writing new values to SecurityPreferences
        prefs.periodicSyncIntervalMinutes = 120
        prefs.autoLockTimeoutSeconds = 600
        vm.reloadFromPrefsAfterRestore()

        assertEquals(120, vm.uiState.value.periodicIntervalMin)
        assertEquals(600, vm.uiState.value.autoLockSeconds)
        assertEquals(1, vm.uiState.value.backupRestoreVersion)
    }
}
