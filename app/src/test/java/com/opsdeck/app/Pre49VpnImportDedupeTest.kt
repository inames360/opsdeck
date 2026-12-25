package com.opsdeck.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.ui.vpn.VpnViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.0.0-pre.49 regression tests for canonical VPN URI deduplication and existing-profile
 * selection when re-importing a server whose #remark label changed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Pre49VpnImportDedupeTest {

    @Test
    fun quickImportVlessAndBulk_deduplicateAndSelectExistingProfileWhenOnlyRemarkChanges() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        // The view model observes WorkManager; without this its failure surfaces in whichever test runs next
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val vm = VpnViewModel(app)

        val uriOriginal = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?encryption=none&security=tls&type=tcp#Edge-DE-10GB"
        val uriRenamed = "vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?encryption=none&security=tls&type=tcp#Edge-DE-99GB"

        val first = vm.quickImportVless(uriOriginal)
        assertNotNull("Initial import should succeed", first)
        val countAfterFirst = vm.uiState.value.settings.profiles.size

        // Re-importing the same endpoint with a new #remark must return & select the existing profile
        val second = vm.quickImportVless(uriRenamed)
        assertNotNull("Re-import with changed #remark must still resolve existing profile", second)
        assertEquals(first?.id, second?.id)
        assertEquals(countAfterFirst, vm.uiState.value.settings.profiles.size)

        // Choosing a saved server by pasting its link means VPN, also when Ads only was the saved mode
        vm.persistSettings(vm.uiState.value.settings.copy(adBlockOnlyMode = true))
        assertEquals(first?.id, vm.quickImportVless(uriRenamed)?.id)
        assertEquals(false, vm.uiState.value.settings.adBlockOnlyMode)
        assertEquals(first?.id, vm.uiState.value.settings.activeProfileId)

        // Bulk import with changed #remark must not append a duplicate
        val bulkAdded = vm.quickImportBulk(uriRenamed)
        assertEquals(0, bulkAdded)
        assertEquals(countAfterFirst, vm.uiState.value.settings.profiles.size)
    }
}
