package com.opsdeck.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.vpn.RealitySniTesterDialog
import com.opsdeck.app.ui.vpn.VpnAddServerSheet
import com.opsdeck.app.ui.vpn.VpnPage
import com.opsdeck.app.ui.vpn.VpnProfileEditorDialog
import com.opsdeck.app.ui.vpn.VpnRecoverySheet
import com.opsdeck.app.ui.vpn.VpnTrafficSheet
import com.opsdeck.app.ui.vpn.getServersFromNodes
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.RealitySniServerUpdater
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.XrayConfigBuilder

/** Draws the dialog or sheet that is open above the VPN pages. */
@Composable
internal fun VpnTunnelOverlayDialogs(panel: VpnPanel, onOpenProxyDialogForNode: ((FleetNode) -> Unit)?) {
    val dialog = panel.state.dialog.current ?: return
    val close = { panel.state.dialog.close(dialog) }
    when (dialog) {
        VpnDialog.Traffic -> VpnTrafficSheet(
            settings = panel.settings,
            overridingServer = panel.status.server?.takeIf { it.routingModeOverride != null },
            needsReconnect = panel.status.isConnected && panel.status.uiState.hasPendingConfigChanges,
            onChange = { panel.save(it) },
            onApply = panel.tunnel::applyChanges,
            onDismiss = close
        )
        VpnDialog.AddServer -> AddServerOfPanel(panel, close)
        VpnDialog.NewServer -> ServerEditor(panel, null, onOpenProxyDialogForNode, close)
        is VpnDialog.EditServer -> ServerEditor(panel, dialog.server, onOpenProxyDialogForNode, close)
        is VpnDialog.RemoveServer -> RemoveServerDialog(panel, dialog.server, close)
        is VpnDialog.ShareServer -> ShareServerDialog(panel.messages, dialog.server, close)
        VpnDialog.Recovery -> RecoveryOfPanel(panel, close)
        VpnDialog.SniTester -> SniTesterOfPanel(panel, close)
        VpnDialog.LeaveVpn -> ConfirmActionDialog(
            title = stringResource(R.string.vpn_adonly_confirm_title),
            message = stringResource(R.string.vpn_adonly_confirm_body, panel.status.runtime.activeProfileName.ifBlank { "VPN" }),
            confirmLabel = stringResource(R.string.vpn_adonly_confirm_switch),
            onConfirm = { panel.tunnel.startAdsOnly() },
            onDismiss = close
        )
    }
}

@Composable
private fun AddServerOfPanel(panel: VpnPanel, close: () -> Unit) {
    val inputs = panel.state.addServer
    val actions = panel.addServer
    VpnAddServerSheet(
        linkInput = inputs.link,
        onLinkInputChange = actions::typeLink,
        onImportLink = actions::importLink,
        notice = inputs.notice,
        subscriptionInput = inputs.subscription,
        onSubscriptionInputChange = actions::typeSubscription,
        onImportSubscription = actions::importSubscription,
        isImportingSubscription = panel.status.uiState.isImportingSubscription,
        isSyncingNodes = panel.status.uiState.isSyncingAll,
        builtInServerCount = remember { DEFAULT_FLEET_VPN_PROFILES.size },
        onScanQr = {
            close()
            panel.qrScan.scanWithCamera()
        },
        onPickQrImage = {
            close()
            panel.qrScan.pickImage()
        },
        hasNodes = panel.nodes.isNotEmpty(),
        onSyncNodes = {
            close()
            getServersFromNodes(panel.viewModel, panel.nodes, panel.messages.context, panel.messages.messenger)
        },
        onEnterByHand = { panel.open(VpnDialog.NewServer) },
        onRestoreBuiltIn = actions::restoreBuiltIn,
        onDismiss = close
    )
}

/** [server]: null for a new one. */
@Composable
private fun ServerEditor(panel: VpnPanel, server: VpnProfile?, onOpenProxyDialogForNode: ((FleetNode) -> Unit)?, close: () -> Unit) {
    val messages = panel.messages
    VpnProfileEditorDialog(
        initial = server,
        fleetNodes = panel.nodes,
        onDismiss = close,
        onInspectNode = onOpenProxyDialogForNode,
        onSave = { saved ->
            if (panel.viewModel.saveEditedServer(before = server, saved = saved)) {
                panel.tunnel.reconnect(saved.id)
                val cdnLabel = saved.cfOverrideBadgeLabel()
                val text = if (cdnLabel != null) messages.text(R.string.vpn_updated_reconnecting_via, saved.name, cdnLabel)
                else messages.text(R.string.vpn_updated_reconnecting, saved.name)
                messages.show(text, FeedbackLevel.SUCCESS)
            } else {
                val text = messages.text(if (server == null) R.string.vpn_added else R.string.vpn_updated, saved.name)
                val problem = VpnServerSwitchEngine.unsupportedReason(saved)
                if (problem == null) messages.show(text, FeedbackLevel.SUCCESS)
                else messages.show(messages.text(R.string.vpn_saved_unusable, text, problem), FeedbackLevel.WARNING)
            }
            close()
        }
    )
}

@Composable
private fun RemoveServerDialog(panel: VpnPanel, server: VpnProfile, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.vpn_remove_title)) },
        text = {
            Text(
                text = stringResource(
                    if (DEFAULT_FLEET_VPN_PROFILES.isNotEmpty()) R.string.vpn_remove_body_restore else R.string.vpn_remove_body,
                    server.name
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = AppColors.textSecondary
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val isInUse = panel.status.isTunnelActive && OpsDeckVpnService.state.value.activeProfileId == server.id
                    panel.viewModel.deleteProfile(server.id)
                    if (isInUse) {
                        panel.tunnel.stop()
                        panel.viewModel.clearPendingConfigChanges()
                    }
                    val textRes = if (isInUse) R.string.vpn_removed_disconnected else R.string.vpn_removed
                    panel.messages.show(panel.messages.text(textRes, server.name), FeedbackLevel.INFO)
                    close()
                },
                colors = ButtonDefaults.buttonColors(containerColor = AppColors.danger, contentColor = AppColors.onStatus)
            ) { Text(stringResource(R.string.vpn_cfg_menu_remove)) }
        },
        dismissButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.vpn_cancel)) }
        }
    )
}

@Composable
private fun ShareServerDialog(messages: VpnMessages, server: VpnProfile, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(server.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                QrCodeCanvas(data = server.vlessUri, size = 210.dp)
                Text(
                    text = stringResource(R.string.vpn_qr_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    ShareUtils.copyToClipboard(messages.context, server.vlessUri, server.name, showLegacyToast = false)
                    messages.show(messages.text(R.string.vpn_qr_copied, server.name), FeedbackLevel.SUCCESS)
                }
            ) { Text(stringResource(R.string.vpn_qr_copy)) }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, server.name)
                            putExtra(Intent.EXTRA_TEXT, server.vlessUri)
                        }
                        runCatching { messages.context.startActivity(Intent.createChooser(send, messages.text(R.string.vpn_qr_share_title))) }
                    }
                ) { Text(stringResource(R.string.vpn_share)) }
                TextButton(onClick = close) { Text(stringResource(R.string.vpn_close)) }
            }
        }
    )
}

@Composable
private fun RecoveryOfPanel(panel: VpnPanel, close: () -> Unit) {
    val server = panel.status.serverToRepair
    VpnRecoverySheet(
        activeProfileName = panel.status.runtime.activeProfileName.ifBlank { server?.name.orEmpty() },
        probeTestUrl = panel.settings.probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL },
        settings = panel.settings,
        onReconnect = { panel.tunnel.reconnect(server?.id) },
        onOpenSniTester = { panel.open(VpnDialog.SniTester) },
        onEditActiveProfile = {
            val shown = panel.status.server
            if (shown != null) panel.open(VpnDialog.EditServer(shown)) else panel.pages.open(VpnPage.SERVER)
        },
        onDismiss = close,
        onOpenConnectionLog = {
            close()
            panel.pages.open(VpnPage.CONNECTIONS)
        }
    )
}

@Composable
private fun SniTesterOfPanel(panel: VpnPanel, close: () -> Unit) {
    val messages = panel.messages
    val link = panel.status.serverToRepair?.let { XrayConfigBuilder.parseProxyUri(it.vlessUri) }
    // Only a REALITY server has a name to replace; without one the chosen name is copied
    val server = panel.status.serverToRepair?.takeIf { link?.security.equals("reality", ignoreCase = true) }
    val node = server?.let { panel.nodes.firstOrNull { node -> node.hostname.equals(it.nodeHostname, ignoreCase = true) } }
    RealitySniTesterDialog(
        initialCustomDomains = if (server != null) link?.sni.orEmpty() else "",
        targetHostname = node?.hostname ?: server?.nodeHostname.orEmpty(),
        actionLabel = if (server != null) "apply to App" else "copy",
        onApplyAppAndServer = if (server != null && node != null) {
            { domain -> RealitySniServerUpdater.updateServerAndAppSni(messages.context, node, domain, server.id) }
        } else null,
        onSelectDomain = { domain ->
            if (server != null) {
                val saved = panel.viewModel.useSniDomain(server, domain)
                messages.show(messages.text(R.string.vpn_sni_updated, saved.name, domain), FeedbackLevel.SUCCESS)
            } else {
                val clipboard = messages.context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("REALITY SNI", domain))
                messages.show(messages.text(R.string.vpn_sni_copied, domain), FeedbackLevel.SUCCESS)
            }
            close()
        },
        onDismiss = close
    )
}
