package com.opsdeck.app.ui

import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.screens.DashboardAction
import com.opsdeck.app.ui.screens.ToolsSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which sheets and which page are open: one object each, without a screen. */
class OpenSheetsTest {

    private val one = FleetNode(id = "1", hostname = "edge-1", publicIp = "192.0.2.10")

    @Test
    fun everySheetIsRestoredAsItWas() {
        val all = listOf(
            Sheet.Alerts, Sheet.NocWall, Sheet.Certificates, Sheet.Dns, Sheet.ChangePin,
            Sheet.Diagnostics(null), Sheet.Diagnostics("edge-1"),
            Sheet.Node("a name with spaces"), Sheet.VpnLink("edge-1"), Sheet.Files("edge-1"), Sheet.Logs("edge-1"), Sheet.Reboot("edge-1")
        ) + PinSetupReason.entries.map { Sheet.SetUpPin(it) } + DashboardAction.entries.map { Sheet.PickNode(it) }
        all.forEach { assertEquals(it, sheetOf(it.toText())) }
        assertEquals("two kinds must not share a name", all.map { it::class }.distinct().size, all.map { it.toText().substringBefore(' ') }.distinct().size)
        assertNull(sheetOf("something of a newer version"))
        assertNull(sheetOf("set_up_pin SOMETHING"))
    }

    @Test
    fun theLastOneOpenedIsOnTopAndEachKindIsOpenOnce() {
        val sheets = OpenSheets()
        sheets.open(Sheet.Node("edge-1"))
        sheets.open(Sheet.Alerts)
        sheets.open(Sheet.Node("edge-2"))
        assertEquals(listOf(Sheet.Alerts, Sheet.Node("edge-2")), sheets.all)
        sheets.close(Sheet.Node("edge-1"))
        assertEquals("that one is not open any more", 2, sheets.all.size)
        sheets.closeKind<Sheet.Node>()
        assertEquals(listOf<Sheet>(Sheet.Alerts), sheets.all)
        assertTrue(sheets.isOpen<Sheet.Alerts>())
        assertFalse(sheets.isOpen<Sheet.Dns>())
    }

    @Test
    fun theSheetsOfANodeGoWithIt() {
        val sheets = OpenSheets(listOf(Sheet.Node("1"), Sheet.Logs("2"), Sheet.Dns))
        assertEquals("no node has the other ID", listOf(Sheet.Node("1"), Sheet.Dns), sheets.visible(listOf(one)))
        assertEquals("a new name changes nothing", sheets.visible(listOf(one)), sheets.visible(listOf(one.copy(hostname = "edge-9"))))
        sheets.forget(FleetNode(id = "2", hostname = "edge-2"))
        assertEquals(listOf(Sheet.Node("1"), Sheet.Dns), sheets.all)
    }

    @Test
    fun thePagesFollowTheTaps() {
        val nav = MainNavigation(NavTab.DASHBOARD)
        nav.showNodesOf("DE")
        assertEquals(NavTab.NODES to "DE", nav.tab to nav.region)
        nav.openTerminal("edge-1")
        assertEquals(ToolsSegment.TERMINAL, nav.tools)
        nav.toggleTerminalSize()
        assertTrue(nav.isTerminalFullScreen)
        nav.openSettings()
        assertFalse("the settings have a bar of their own", nav.isTerminalFullScreen)
        nav.closeSettings()
        nav.changeTools(ToolsSegment.PERFORMANCE)
        assertFalse(nav.isTerminalMaximized)
        nav.select(NavTab.VPN)
        assertEquals("the terminal is not waiting for that node any more", null to null, nav.terminalHost to nav.region)
        assertEquals("a tab that is hidden", NavTab.VPN, MainNavigation(NavTab.NODES).visibleTab(NavTab.VPN_ONLY, NavTab.VPN))
        nav.select(NavTab.SETTINGS)
        assertTrue(nav.isSettingsOpen)
        assertEquals("the page below stays", NavTab.VPN, nav.tab)
    }
}
