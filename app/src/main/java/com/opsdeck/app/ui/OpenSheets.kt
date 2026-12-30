package com.opsdeck.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.screens.DashboardAction

/** A sheet or dialog above the pages. A new one gets an entry here and a branch in [MainSheets]; the rest follows. */
internal sealed interface Sheet {
    data object Alerts : Sheet
    data object NocWall : Sheet
    data object Certificates : Sheet
    data object Dns : Sheet
    data object ChangePin : Sheet
    data class SetUpPin(val reason: PinSetupReason) : Sheet
    data class Diagnostics(val host: String?) : Sheet

    /** Asks for the node on which [action] is done. */
    data class PickNode(val action: DashboardAction) : Sheet

    /** A sheet about one node. It is not on the screen while no node has that name. */
    sealed interface OfNode : Sheet {
        val host: String
        fun on(newHost: String): Sheet
    }

    data class Node(override val host: String) : OfNode { override fun on(newHost: String) = Node(newHost) }
    data class VpnLink(override val host: String) : OfNode { override fun on(newHost: String) = VpnLink(newHost) }
    data class Files(override val host: String) : OfNode { override fun on(newHost: String) = Files(newHost) }
    data class Logs(override val host: String) : OfNode { override fun on(newHost: String) = Logs(newHost) }
    data class Reboot(override val host: String) : OfNode { override fun on(newHost: String) = Reboot(newHost) }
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
        all.filter { sheet -> sheet !is Sheet.OfNode || nodes.any { it.hostname.equals(sheet.host, ignoreCase = true) } }

    /** The node of the open sheets got a new name. */
    fun renameHost(oldName: String, newName: String) {
        all = all.map { if (it is Sheet.OfNode && it.host.equals(oldName, ignoreCase = true)) it.on(newName) else it }
    }

    /** The node was removed. */
    fun forgetHost(name: String) = closeWhere { it is Sheet.OfNode && it.host.equals(name, ignoreCase = true) }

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
    is Sheet.Diagnostics -> "diagnostics ${host.orEmpty()}"
    is Sheet.PickNode -> "pick_node ${action.name}"
    is Sheet.Node -> "node $host"
    is Sheet.VpnLink -> "vpn_link $host"
    is Sheet.Files -> "files $host"
    is Sheet.Logs -> "logs $host"
    is Sheet.Reboot -> "reboot $host"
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
