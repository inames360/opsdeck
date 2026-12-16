package com.opsdeck.app.ui.config

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SshRuntimeContext
import com.opsdeck.app.ui.components.FeedbackLevel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class ConfigUiState(
    val periodicSyncEnabled: Boolean = false,
    val periodicIntervalMin: Int = 15,
    val wifiOnlySync: Boolean = false,
    val bgNotificationsEnabled: Boolean = true,
    val sshIdleTimeoutMin: Int = 30,
    val selectedConnMode: String = "dual",
    val autoLockSeconds: Int = 300,
    val cfTokenInput: String = "",
    val cfZoneIdInput: String = "",
    val backupRestoreVersion: Int = 0
)

/**
 * Feature ViewModel for [com.opsdeck.app.ui.screens.ConfigScreen].
 *
 * Owns configuration UI state and executes routing-mode switching + TCP reachability probing
 * inside [viewModelScope] so configuration changes or screen rotations never cancel in-flight
 * network probes or leave routing/WorkManager state partially updated.
 */
class ConfigViewModel(
    application: Application,
    private val container: AppContainer
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AppContainer.get(application.applicationContext))

    private val appContext = application.applicationContext
    private val securityPrefs = container.securityPreferences

    private val _uiState = MutableStateFlow(readStateFromPrefs())
    val uiState: StateFlow<ConfigUiState> = _uiState.asStateFlow()
    private var routingSwitchJob: Job? = null

    private fun readStateFromPrefs(backupVersion: Int = 0): ConfigUiState = ConfigUiState(
        periodicSyncEnabled = securityPrefs.periodicSyncEnabled,
        periodicIntervalMin = securityPrefs.periodicSyncIntervalMinutes,
        wifiOnlySync = securityPrefs.periodicSyncWifiOnly,
        bgNotificationsEnabled = securityPrefs.backgroundNotificationsEnabled,
        sshIdleTimeoutMin = securityPrefs.sshIdleTimeoutMinutes,
        selectedConnMode = securityPrefs.routingMode,
        autoLockSeconds = securityPrefs.autoLockTimeoutSeconds,
        cfTokenInput = securityPrefs.cloudflareApiToken,
        cfZoneIdInput = securityPrefs.cloudflareZoneId,
        backupRestoreVersion = backupVersion
    )

    fun reloadFromPrefsAfterRestore() {
        _uiState.update { current ->
            readStateFromPrefs(backupVersion = current.backupRestoreVersion + 1)
        }
    }

    fun setPeriodicSyncEnabled(enabled: Boolean) {
        _uiState.update { it.copy(periodicSyncEnabled = enabled) }
    }

    fun setPeriodicIntervalMin(minutes: Int) {
        _uiState.update { it.copy(periodicIntervalMin = minutes.coerceIn(15, 1440)) }
    }

    fun setWifiOnlySync(wifiOnly: Boolean) {
        _uiState.update { it.copy(wifiOnlySync = wifiOnly) }
    }

    fun setBgNotificationsEnabled(enabled: Boolean) {
        _uiState.update { it.copy(bgNotificationsEnabled = enabled) }
    }

    fun setSshIdleTimeoutMin(minutes: Int) {
        val clamped = if (minutes <= 0) 0 else minutes.coerceIn(1, 240)
        _uiState.update { it.copy(sshIdleTimeoutMin = clamped) }
    }

    fun setAutoLockSeconds(seconds: Int) {
        _uiState.update { it.copy(autoLockSeconds = seconds.coerceIn(0, 3600)) }
    }

    fun setCfTokenInput(value: String) {
        _uiState.update { it.copy(cfTokenInput = value) }
    }

    fun setCfZoneIdInput(value: String) {
        _uiState.update { it.copy(cfZoneIdInput = value) }
    }

    /**
     * Switches global SSH routing mode, disconnects pooled sessions, reschedules periodic fleet
     * sync if enabled, and verifies reachability against the configured routing probe host.
     */
    fun switchRoutingMode(
        newMode: String,
        modeTitle: String,
        onCredentialsSaved: () -> Unit,
        onNotify: (message: String, level: FeedbackLevel) -> Unit
    ) {
        val normalizedMode = SshRuntimeContext.normalizeRoutingMode(newMode)
        val snapshot = _uiState.value
        if (snapshot.selectedConnMode == normalizedMode) return

        routingSwitchJob?.cancel()
        routingSwitchJob = viewModelScope.launch {
            onNotify("Checking the $modeTitle route…", FeedbackLevel.INFO)
            _uiState.update { it.copy(selectedConnMode = normalizedMode) }
            SshRuntimeContext.routingMode = normalizedMode
            securityPrefs.routingMode = normalizedMode
            onCredentialsSaved()

            if (snapshot.periodicSyncEnabled) {
                container.workSchedulerGateway.schedulePeriodicFleetSync(
                    context = appContext,
                    intervalMinutes = snapshot.periodicIntervalMin.toLong(),
                    requireUnmeteredWifi = snapshot.wifiOnlySync
                )
            }

            val probeNode = withContext(container.dispatchers.io) {
                container.sshSession.disconnectConnectedSessions("routing_mode_changed")
                val nodes = container.fleetInventoryStore.loadNodes(appContext)
                val probeHost = AppCatalog.current.nodes.routingProbeHostname
                nodes.find { probeHost.isNotBlank() && it.hostname.equals(probeHost, ignoreCase = true) }
                    ?: nodes.firstOrNull { it.publicIp.isNotBlank() || it.tailscaleIp.isNotBlank() }
            }
            val rawPort = probeNode?.sshPort ?: AppCatalog.current.nodes.defaultSshPort
            val probePort = if (rawPort in 1..65535) rawPort else 22
            val pubIp = probeNode?.publicIp?.trim().orEmpty()
            val tsIp = probeNode?.tailscaleIp?.trim().orEmpty()

            val (isOpen, rtt, endpoint) = when (normalizedMode) {
                "public" -> {
                    if (pubIp.isBlank()) {
                        onNotify("Routing set to $modeTitle · no public IP probe host configured", FeedbackLevel.WARNING)
                        return@launch
                    }
                    val (ok, ms, _) = container.networkProbeGateway.probeTcpHandshake(pubIp, probePort, 3000)
                    Triple(ok, ms, "$pubIp:$probePort")
                }
                "tailscale" -> {
                    if (tsIp.isBlank()) {
                        onNotify("Routing set to $modeTitle · no Tailscale probe host configured", FeedbackLevel.WARNING)
                        return@launch
                    }
                    val (ok, ms, _) = container.networkProbeGateway.probeTcpHandshake(tsIp, probePort, 3000)
                    Triple(ok, ms, "$tsIp:$probePort")
                }
                else -> {
                    if (tsIp.isBlank() && pubIp.isBlank()) {
                        onNotify("Routing set to $modeTitle · no probe host configured", FeedbackLevel.INFO)
                        return@launch
                    }
                    val (tsOk, tsMs, _) = if (tsIp.isNotBlank()) {
                        container.networkProbeGateway.probeTcpHandshake(tsIp, probePort, 2500)
                    } else {
                        Triple(false, -1L, "no_ts_ip")
                    }
                    if (tsOk) {
                        Triple(true, tsMs, "Tailscale $tsIp:$probePort")
                    } else if (pubIp.isNotBlank()) {
                        val (pubOk, pubMs, _) = container.networkProbeGateway.probeTcpHandshake(pubIp, probePort, 3000)
                        Triple(pubOk, pubMs, "Public Fallback $pubIp:$probePort")
                    } else {
                        Triple(false, -1L, "Tailscale $tsIp:$probePort")
                    }
                }
            }
            if (isOpen) {
                onNotify("Routing set to $modeTitle · $endpoint reachable (${rtt} ms)", FeedbackLevel.SUCCESS)
            } else {
                onNotify("Routing set to $modeTitle · $endpoint isn't reachable from this network", FeedbackLevel.WARNING)
            }
        }
    }
}
