package com.opsdeck.app.ui

/**
 * Typed modal sheet state contract for [MainScreen] and [MainModalSheetsHost],
 * replacing ad-hoc mutually exclusive boolean flags with a single exhaustive representation.
 */
sealed interface ActiveModal {
    data object None : ActiveModal
    data object HealthAlerts : ActiveModal
    data object TrafficMatrix : ActiveModal
    data object NocConsole : ActiveModal
    data object ChangePin : ActiveModal
    data class Diagnostics(val targetHost: String? = null) : ActiveModal
    data class NodeDetail(val hostname: String) : ActiveModal
    data class SftpExplorer(val hostname: String) : ActiveModal
    data class VpnProxyDialog(val hostname: String) : ActiveModal
}
