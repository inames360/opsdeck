package com.opsdeck.app.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RebootAndOfflineStateTest {

    @Test
    fun `offline or rebooting node does not trigger Kernel Reboot Required alert`() {
        val rebootingNode = FleetNode(
            hostname = "golf",
            status = "offline",
            resources = NodeResources(rebootRequired = true)
        )
        val alerts = FleetHealthMonitor.generateAlerts(listOf(rebootingNode))
        assertFalse(
            "Rebooting/offline node must not ask to reboot again",
            alerts.any { it.id == "reboot_golf" }
        )
    }

    @Test
    fun `online node with rebootRequired true still triggers Kernel Reboot Required alert`() {
        val onlineNode = FleetNode(
            hostname = "golf",
            status = "online",
            resources = NodeResources(rebootRequired = true)
        )
        val alerts = FleetHealthMonitor.generateAlerts(listOf(onlineNode))
        assertTrue(alerts.any { it.id == "reboot_golf" })
    }
}
