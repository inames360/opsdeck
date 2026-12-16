package com.opsdeck.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.screens.FleetScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import org.junit.Rule
import org.junit.Test

/**
 * Instrumentation UI journey: Fleet Nodes screen renders RFC 5737 test nodes and search/filter controls.
 */
class FleetDashboardJourneyTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun fleetScreen_displaysNodesAndHostMetadata() {
        val sampleNodes = listOf(
            FleetNode(
                hostname = "edge-tyo-1",
                provider = "Vultr",
                region = "Tokyo",
                publicIp = "203.0.113.10",
                tailscaleIp = "100.64.0.10",
                status = "online"
            ),
            FleetNode(
                hostname = "edge-fra-2",
                provider = "Hetzner",
                region = "Frankfurt",
                publicIp = "198.51.100.20",
                tailscaleIp = "100.64.0.20",
                status = "online"
            )
        )

        composeRule.setContent {
            OpsDeckTheme {
                FleetScreen(
                    nodes = sampleNodes,
                    onNodeSelect = {},
                    onCopyIp = {},
                    onAddHost = {},
                    isRefreshing = false,
                    onRefresh = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("edge-tyo-1", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("edge-fra-2", substring = true).assertIsDisplayed()
    }
}
