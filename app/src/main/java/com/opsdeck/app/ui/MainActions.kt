package com.opsdeck.app.ui

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.ops.QuickFix
import com.opsdeck.app.ui.components.AppMessenger
import com.opsdeck.app.ui.components.ErrorBoundaryController
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.ShareUtils
import com.opsdeck.app.ui.components.findHostActivity
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.screens.DashboardAction
import com.opsdeck.app.ui.screens.ToolsSegment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the buttons of the pages and sheets do. The work itself is done by [FleetViewModel]. */
@Stable
internal class MainActions(
    private val context: Context,
    private val scope: CoroutineScope,
    private val prefs: SecurityPreferences,
    private val fleet: FleetViewModel,
    private val console: FleetConsoleStateHolder,
    private val messenger: AppMessenger,
    private val errorBoundary: ErrorBoundaryController,
    private val nav: MainNavigation,
    private val sheets: OpenSheets,
    private val settings: MainSettings,
    private val isPhoneOnline: () -> Boolean
) {
    /** The check whose error is on the page, for its Retry button. */
    var failedCheck by mutableStateOf<FleetCheck?>(null)
        private set

    fun onFailure(event: FleetEvent.Failure) {
        failedCheck = event.check
        errorBoundary.reportError(event.error)
    }

    /** Without internet every check fails, and each node would be shown and saved as offline. The old values stay instead. */
    private fun isPhoneOffline(): Boolean {
        if (isPhoneOnline()) return false
        // These two cover the messages of the screen
        val shown = if (sheets.isOpen<Sheet.Certificates>() || sheets.isOpen<Sheet.NocWall>()) null else messenger
        shown.notify(context, "No internet. Showing the last values", FeedbackLevel.WARNING)
        return true
    }

    fun checkNodes(isAutomatic: Boolean = false) {
        if (isPhoneOffline()) return fleet.skipRefresh()
        errorBoundary.clear()
        // Without any SSH credential every node reads "offline": say why instead of only raising alerts
        val hasSshCredentials = prefs.sshPrivateKey.isNotBlank() || prefs.sshPassword.isNotEmpty() ||
            prefs.loadHostSshOverrides().values.any { it.hasCustomAuth }
        if (!hasSshCredentials) {
            messenger.show("No SSH credentials yet: add a key or password in Settings > SSH sign-in to read node metrics", FeedbackLevel.WARNING)
        }
        fleet.refreshFleetLive(isAutomatic)
    }

    fun checkDns() = fleet.verifyAndSyncDns()

    fun checkAiGateway() {
        if (!isPhoneOffline()) fleet.probeAiGateway()
    }

    fun checkCertificates() {
        if (!isPhoneOffline()) fleet.probeSslCertificates()
    }

    fun checkAll() {
        checkNodes()
        // The check of the nodes has already said it
        if (!isPhoneOnline()) return
        checkAiGateway()
        checkCertificates()
    }

    fun retry(check: FleetCheck) = when (check) {
        FleetCheck.NODES -> checkNodes()
        FleetCheck.DNS -> checkDns()
        FleetCheck.AI_GATEWAY -> checkAiGateway()
        FleetCheck.CERTIFICATES -> checkCertificates()
    }

    fun openNode(node: FleetNode) = sheets.open(Sheet.Node(node.hostname))

    fun openTerminal(node: FleetNode) {
        if (!settings.showServerTools) {
            messenger.show("Turn on Settings > Show server tools to open the terminal", FeedbackLevel.WARNING)
            return
        }
        sheets.closeKind<Sheet.Node>()
        nav.openTerminal(node.hostname)
    }

    fun openVpn() {
        sheets.closeKind<Sheet.VpnLink>()
        nav.show(NavTab.VPN)
    }

    fun renameNode(prior: FleetNode, changed: FleetNode) {
        val savedHost = fleet.renameCustomHost(prior, changed) ?: return
        console.renameHost(prior.hostname, savedHost)
        sheets.renameHost(prior.hostname, savedHost)
    }

    fun removeNode(node: FleetNode) {
        fleet.removeCustomHost(node.hostname)
        console.forgetHost(node.hostname)
        sheets.forgetHost(node.hostname)
    }

    fun runBenchmark(targetBytes: Long, timeoutMs: Long, singleNode: FleetNode?) {
        errorBoundary.clear()
        fleet.runBenchmark(targetBytes, timeoutMs, singleNode)
    }

    fun copy(text: String, label: String) = ShareUtils.copyToClipboard(context = context, text = text, label = label, showLegacyToast = true)

    fun run(action: DashboardAction) {
        when (action) {
            DashboardAction.SSH, DashboardAction.FILES, DashboardAction.LOGS, DashboardAction.REBOOT -> sheets.open(Sheet.PickNode(action))
            DashboardAction.NOC -> sheets.open(Sheet.NocWall)
            DashboardAction.DIAGNOSE -> sheets.open(Sheet.Diagnostics(null))
            DashboardAction.SPEED_TEST -> nav.showTools(ToolsSegment.PERFORMANCE)
            DashboardAction.SCREENSHOT -> shareScreenshot()
        }
    }

    /** [node] was picked for [action]. */
    fun run(action: DashboardAction, node: FleetNode) {
        sheets.closeKind<Sheet.PickNode>()
        when (action) {
            DashboardAction.SSH -> openTerminal(node)
            DashboardAction.FILES -> sheets.open(Sheet.Files(node.hostname))
            DashboardAction.LOGS -> sheets.open(Sheet.Logs(node.hostname))
            DashboardAction.REBOOT -> sheets.open(Sheet.Reboot(node.hostname))
            DashboardAction.NOC, DashboardAction.DIAGNOSE, DashboardAction.SPEED_TEST, DashboardAction.SCREENSHOT -> run(action)
        }
    }

    private fun shareScreenshot() {
        scope.launch {
            val activity: Activity? = context.findHostActivity()
            val shared = activity != null && try {
                ShareUtils.shareScreenshot(activity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.d("MainActions", "screenshot: ${e.javaClass.simpleName}")
                false
            }
            if (!shared) messenger.show("Couldn't capture the screen", FeedbackLevel.ERROR)
        }
    }

    suspend fun fix(alert: FleetAlert, fix: QuickFix): String {
        // Certificate incidents are keyed by domain host, which may not match a fleet node
        if (fix == QuickFix.SHOW_CERTIFICATE) {
            sheets.close(Sheet.Alerts)
            sheets.open(Sheet.Certificates)
            return "Opened TLS certificate inspector."
        }
        val target = fleet.currentNodes().find { it.hostname.equals(alert.hostname, ignoreCase = true) }
            ?: return "Node ${alert.hostname} not found."
        return IncidentQuickFixRunner.execute(
            alert = alert,
            fix = fix,
            target = target,
            context = context,
            currentNodes = { fleet.currentNodes() },
            onOpenNode = {
                sheets.close(Sheet.Alerts)
                openNode(it)
            },
            onUpdateNode = { fleet.updateNodeTelemetry(it) },
            onDismissAlert = { id ->
                console.snoozeIncidentForFourHours(id)
                // Under the id of the incident too, or the alerts do not say that one is snoozed
                console.snoozeIncidentForFourHours(alert.incidentId)
            }
        )
    }

    /** The list goes by the id of the incident, the active alerts by their own. Both are left alone from now on. */
    fun snooze(incidentId: String, alerts: List<FleetAlert>) = idsOf(incidentId, alerts).forEach { console.snoozeIncidentForFourHours(it) }

    fun mute(incidentId: String, alerts: List<FleetAlert>) = idsOf(incidentId, alerts).forEach { console.muteIncidentPermanently(it) }

    private fun idsOf(incidentId: String, alerts: List<FleetAlert>): Set<String> =
        setOf(incidentId) + alerts.filter { it.incidentId == incidentId }.map { it.id }

    /** Asks for a new PIN, or stops asking when none is needed. */
    fun askForPin(reason: PinSetupReason?) {
        sheets.closeKind<Sheet.SetUpPin>()
        if (reason != null) sheets.open(Sheet.SetUpPin(reason))
    }

    fun onServerToolsChanged() {
        fleet.applyServerToolsChange()
        if (settings.showServerTools) AppLockSetupFlow.onServerToolsShown(prefs)?.let { askForPin(it) }
    }
}
