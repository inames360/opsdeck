package com.opsdeck.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.opsdeck.app.ui.screens.CONFIG_SECTION_ALL
import com.opsdeck.app.ui.screens.ToolsSegment

/** Which page is open. [tab] is the one that was chosen; [visibleTab] is the one that can be shown now. */
@Stable
internal class MainNavigation(
    tab: NavTab,
    isSettingsOpen: Boolean = false,
    settingsSection: String = CONFIG_SECTION_ALL,
    tools: ToolsSegment = ToolsSegment.MAINTENANCE,
    isTerminalMaximized: Boolean = false,
    region: String? = null,
    terminalHost: String? = null
) {
    var tab by mutableStateOf(tab)
        private set
    var isSettingsOpen by mutableStateOf(isSettingsOpen)
        private set
    var settingsSection by mutableStateOf(settingsSection)
        private set
    var tools by mutableStateOf(tools)
        private set
    var isTerminalMaximized by mutableStateOf(isTerminalMaximized)
        private set

    /** The nodes page starts with the nodes of this region. */
    var region by mutableStateOf(region)
        private set

    /** The terminal opens with this node, until it has taken it over. */
    var terminalHost by mutableStateOf(terminalHost)
        private set

    /** A page inside the settings has its own way back. */
    var isSettingsPageOpen by mutableStateOf(false)

    val isTerminalFullScreen: Boolean
        get() = isTerminalMaximized && !isSettingsOpen && tab == NavTab.TOOLS && tools == ToolsSegment.TERMINAL

    fun visibleTab(tabs: List<NavTab>, home: NavTab): NavTab = tab.takeIf { it in tabs && it != NavTab.SETTINGS } ?: home

    /** A tab of the bar was pressed. */
    fun select(newTab: NavTab) {
        if (newTab != NavTab.TOOLS) terminalHost = null
        region = null
        if (newTab == NavTab.SETTINGS) openSettings() else show(newTab)
    }

    fun show(newTab: NavTab) {
        isSettingsOpen = false
        tab = newTab
    }

    fun openSettings(section: String = CONFIG_SECTION_ALL) {
        settingsSection = section
        isSettingsOpen = true
    }

    fun closeSettings() {
        isSettingsOpen = false
    }

    fun showNodesOf(newRegion: String?) {
        region = newRegion
        show(NavTab.NODES)
    }

    fun showTools(segment: ToolsSegment) {
        changeTools(segment)
        show(NavTab.TOOLS)
    }

    fun changeTools(segment: ToolsSegment) {
        if (segment != ToolsSegment.TERMINAL) isTerminalMaximized = false
        tools = segment
    }

    fun openTerminal(host: String) {
        terminalHost = host
        showTools(ToolsSegment.TERMINAL)
    }

    fun onTerminalHostTaken() {
        terminalHost = null
    }

    fun toggleTerminalSize() {
        isTerminalMaximized = !isTerminalMaximized
    }

    companion object {
        val Saver = listSaver<MainNavigation, Any?>(
            save = { listOf(it.tab.name, it.isSettingsOpen, it.settingsSection, it.tools.name, it.isTerminalMaximized, it.region, it.terminalHost) },
            restore = { saved ->
                NavTab.entries.find { it.name == saved[0] }?.let { tab ->
                    MainNavigation(
                        tab = tab,
                        isSettingsOpen = saved[1] == true,
                        settingsSection = saved[2] as? String ?: CONFIG_SECTION_ALL,
                        tools = ToolsSegment.entries.find { it.name == saved[3] } ?: ToolsSegment.MAINTENANCE,
                        isTerminalMaximized = saved[4] == true,
                        region = saved[5] as? String,
                        terminalHost = saved[6] as? String
                    )
                }
            }
        )
    }
}

@Composable
internal fun rememberMainNavigation(start: NavTab): MainNavigation =
    rememberSaveable(saver = MainNavigation.Saver) { MainNavigation(start) }
