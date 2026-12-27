package com.opsdeck.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.components.VpnControlPanel
import com.opsdeck.app.ui.vpn.VpnPage

/**
 * Dedicated top-level VPN tab hosting Xray-core VPN controls, app choice (with groups and saved lists),
 * No-Routing / Split-LAN toggle, Low-Power Always-On Mode, and selectable AdBlock filter lists.
 */
@Composable
internal fun VpnScreen(
    nodes: List<FleetNode>,
    modifier: Modifier = Modifier,
    onOpenProxyDialogForNode: ((FleetNode) -> Unit)? = null,
    /** Set when AdBlock has its own tab. */
    onOpenAdBlock: (() -> Unit)? = null,
    rootPage: VpnPage = VpnPage.HOME
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        VpnControlPanel(
            nodes = nodes,
            onOpenProxyDialogForNode = onOpenProxyDialogForNode,
            onOpenAdBlock = onOpenAdBlock,
            rootPage = rootPage
        )
    }
}
