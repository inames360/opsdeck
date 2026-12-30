package com.opsdeck.app.ui

import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.components.shouldShowFirstProbeBanner
import com.opsdeck.app.ui.components.summarizeFleet
import com.opsdeck.app.ui.screens.shouldShowPublicImportOnboarding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Pre82HomePagePolishTest {

    @Test
    fun publicImportOnboardingBannerFollowsFlavorAndDismissalFlags() {
        assertTrue(shouldShowPublicImportOnboarding(isPrivateFlavor = false, hasUserImported = false, isDismissed = false))
        assertFalse(shouldShowPublicImportOnboarding(isPrivateFlavor = true, hasUserImported = false, isDismissed = false))
        assertFalse(shouldShowPublicImportOnboarding(isPrivateFlavor = false, hasUserImported = true, isDismissed = false))
        assertFalse(shouldShowPublicImportOnboarding(isPrivateFlavor = false, hasUserImported = false, isDismissed = true))
    }

    @Test
    fun emptyFleetSummaryAndFirstProbeBannerAreSafe() {
        val emptySummary = summarizeFleet(emptyList())
        assertEquals(0, emptySummary.total)
        assertEquals(0, emptySummary.online)
        assertEquals(0, emptySummary.dnsTotal)
        assertEquals(0, emptySummary.containersTotal)
        assertFalse(shouldShowFirstProbeBanner(emptyList()))

        val unprobed = listOf(FleetNode(hostname = "n1", status = "unprobed"))
        assertTrue(shouldShowFirstProbeBanner(unprobed))
    }
}
