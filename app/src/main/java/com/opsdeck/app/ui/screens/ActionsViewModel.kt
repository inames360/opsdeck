package com.opsdeck.app.ui.screens

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.PersistentTerminalSession
import com.opsdeck.app.model.TerminalTabLayoutStore
import kotlinx.coroutines.flow.StateFlow

/**
 * Feature ViewModel for [ActionsScreen], isolating interactive SSH terminal tab lifecycle,
 * connection status observation, and PTY shell writes behind constructor-injected [AppContainer] gateways.
 */
class ActionsViewModel(
    application: Application,
    private val container: AppContainer
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AppContainer.get(application.applicationContext))

    init {
        container.terminalSessionGateway.restoreTabLayout(application.applicationContext)
        terminalTabs.forEach { it.useSavedGridSize(savedGridSize) }
    }

    private val savedGridSize: String
        get() = container.securityPreferences.nonSecretStore.terminalGridSize

    val terminalTabs: List<PersistentTerminalSession>
        get() = container.terminalSessionGateway.terminalTabs

    val activeTerminalTabId: String
        get() = container.terminalSessionGateway.activeTerminalTabId

    val connectionStateRevision: StateFlow<Long>
        get() = container.terminalSessionGateway.connectionStateRevision

    fun initialFallbackNode(nodes: List<FleetNode>): FleetNode =
        nodes.firstOrNull() ?: container.nodeTelemetryGateway.getInitialNodes().firstOrNull() ?: FleetNode(hostname = "")

    fun setAdHocPassword(hostname: String, password: String?) {
        container.terminalSessionGateway.setAdHocPassword(hostname, password)
    }

    /** The user asks for this server now: do not make them wait after earlier network failures. Refused logins keep their wait. */
    fun clearNetworkWait(node: FleetNode) = container.nodeTelemetryGateway.clearNetworkBackoff(node)

    fun writeToShell(data: String, appendCarriageReturn: Boolean, sessionId: String): Boolean =
        container.terminalSessionGateway.writeToShell(data, appendCarriageReturn, sessionId)

    fun selectTab(tabId: String) {
        container.terminalSessionGateway.activeTerminalTabId = tabId
    }

    fun openNewTab(): PersistentTerminalSession =
        container.terminalSessionGateway.openNewTerminalTab().also { it.useSavedGridSize(savedGridSize) }

    fun closeTab(tabId: String) {
        container.terminalSessionGateway.closeTerminalTab(tabId)
    }

    fun currentTabLayout(): TerminalTabLayoutStore.Layout? = container.terminalSessionGateway.currentTabLayout()

    fun saveTabLayout(layout: TerminalTabLayoutStore.Layout) {
        container.terminalSessionGateway.saveTabLayout(getApplication<Application>(), layout)
    }

    fun restoredTab(tabId: String): TerminalTabLayoutStore.SavedTab? = container.terminalSessionGateway.restoredTab(tabId)

    fun forgetRestoredTab(tabId: String) {
        container.terminalSessionGateway.forgetRestoredTab(tabId)
    }
}
