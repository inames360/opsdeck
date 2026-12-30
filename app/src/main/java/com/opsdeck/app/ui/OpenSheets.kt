package com.opsdeck.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.key
import com.opsdeck.app.ui.screens.DashboardAction

/** A sheet or dialog above the pages. A new one gets an entry here and a branch in [MainSheets]; the rest follows. */
internal sealed interface Sheet {
    data object Alerts : Sheet
    data object NocWall : Sheet
    data object Certificates : Sheet
    data object Dns : Sheet
    data object ChangePin : Sheet
    data class SetUpPin(val reason: PinSetupReason) : Sheet
    data class Diagnostics(val nodeKey: String?) : Sheet

    /** Asks for the node on which [action] is done. */
    data class PickNode(val action: DashboardAction) : Sheet

    /** A sheet about one node, by [FleetNode.key]: a new name of the node changes nothing. Without the node it is not on the screen. */
    sealed interface OfNode : Sheet {
        val nodeKey: String
    }

    data class Node(override val nodeKey: String) : OfNode
    data class VpnLink(override val nodeKey: String) : OfNode
    data class Files(override val nodeKey: String) : OfNode
    data class Logs(override val nodeKey: String) : OfNode
    data class Reboot(override val nodeKey: String) : OfNode
}

/** Knows which sheets are open. The one that was opened last lies on top, also after the phone was turned. */
@Stable
internal class OpenSheets(initial: List<Sheet> = emptyList()) {
    var all by mutableStateOf(initial)
        private set

    /** A sheet is open once: opening it again brings it to the top with its new content. */
    fun open(sheet: Sheet) {
        all = all.filter { it::class != sheet::class } + sheet
    }

    fun close(sheet: Sheet) {
        all = all - sheet
    }

    inline fun <reified T : Sheet> closeKind() = closeWhere { it is T }

    inline fun <reified T : Sheet> isOpen(): Boolean = all.any { it is T }

    fun closeWhere(isMeant: (Sheet) -> Boolean) {
        all = all.filterNot(isMeant)
    }

    fun visible(nodes: List<FleetNode>): List<Sheet> =
        all.filter { sheet -> sheet !is Sheet.OfNode || nodes.any { it.key == sheet.nodeKey } }

    /** The node was removed. */
    fun forget(node: FleetNode) = closeWhere { it is Sheet.OfNode && it.nodeKey == node.key }

    companion object {
        val Saver: Saver<OpenSheets, Any> = Saver(
            save = { sheets -> ArrayList(sheets.all.map { it.toText() }) },
            restore = { saved -> OpenSheets((saved as? List<*>).orEmpty().mapNotNull { sheetOf(it.toString()) }) }
        )
    }
}

@Composable
internal fun rememberOpenSheets(): OpenSheets = rememberSaveable(saver = OpenSheets.Saver) { OpenSheets() }

/** How a sheet is kept while the app is not on the screen: its name and, after a space, what it is about. */
internal fun Sheet.toText(): String = when (this) {
    Sheet.Alerts -> "alerts"
    Sheet.NocWall -> "noc"
    Sheet.Certificates -> "certificates"
    Sheet.Dns -> "dns"
    Sheet.ChangePin -> "change_pin"
    is Sheet.SetUpPin -> "set_up_pin ${reason.name}"
    is Sheet.Diagnostics -> "diagnostics ${nodeKey.orEmpty()}"
    is Sheet.PickNode -> "pick_node ${action.name}"
    is Sheet.Node -> "node $nodeKey"
    is Sheet.VpnLink -> "vpn_link $nodeKey"
    is Sheet.Files -> "files $nodeKey"
    is Sheet.Logs -> "logs $nodeKey"
    is Sheet.Reboot -> "reboot $nodeKey"
}

/** Null for a text of another version of the app. */
internal fun sheetOf(text: String): Sheet? {
    val about = text.substringAfter(' ', "")
    return when (text.substringBefore(' ')) {
        "alerts" -> Sheet.Alerts
        "noc" -> Sheet.NocWall
        "certificates" -> Sheet.Certificates
        "dns" -> Sheet.Dns
        "change_pin" -> Sheet.ChangePin
        "set_up_pin" -> PinSetupReason.entries.find { it.name == about }?.let { Sheet.SetUpPin(it) }
        "diagnostics" -> Sheet.Diagnostics(about.ifEmpty { null })
        "pick_node" -> DashboardAction.entries.find { it.name == about }?.let { Sheet.PickNode(it) }
        "node" -> Sheet.Node(about)
        "vpn_link" -> Sheet.VpnLink(about)
        "files" -> Sheet.Files(about)
        "logs" -> Sheet.Logs(about)
        "reboot" -> Sheet.Reboot(about)
        else -> null
    }
}
