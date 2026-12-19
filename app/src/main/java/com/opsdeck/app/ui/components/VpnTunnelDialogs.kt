package com.opsdeck.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.vpn.RealitySniTesterDialog
import com.opsdeck.app.ui.vpn.VpnProfileEditorDialog
import com.opsdeck.app.ui.vpn.VpnRecoverySheet
import com.opsdeck.app.ui.vpn.VpnViewModel
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnSettings

/**
 * Overlay dialogs and sheets (profile editor, delete confirm, QR share, recovery, REALITY SNI tester)
 * extracted from [VpnTunnelSheet] to keep the main VPN panel under 900 LOC.
 */
@Composable
internal fun VpnTunnelOverlayDialogs(
    context: Context,
    nodes: List<FleetNode>,
    settings: VpnSettings,
    connectionState: VpnConnectionState,
    vpnViewModel: VpnViewModel,
    messenger: AppMessenger?,
    isAddingNewProfile: Boolean,
    editingProfile: VpnProfile?,
    confirmDeleteProfile: VpnProfile?,
    qrProfileToShare: VpnProfile?,
    showRecoverySheet: Boolean,
    showSniTesterDialog: Boolean,
    onOpenProxyDialogForNode: ((FleetNode) -> Unit)?,
    onRequestConnect: (profileId: String?, honorSwitchRule: Boolean) -> Unit,
    onDismissEditor: () -> Unit,
    onDismissDelete: () -> Unit,
    onDismissQr: () -> Unit,
    onOpenSniTester: () -> Unit,
    onEditActiveProfile: () -> Unit,
    onDismissRecovery: () -> Unit,
    onDismissSniTester: () -> Unit
) {
    if (isAddingNewProfile || editingProfile != null) {
        val currentEditing = editingProfile
        VpnProfileEditorDialog(
            initial = currentEditing,
            fleetNodes = nodes,
            onDismiss = onDismissEditor,
            onInspectNode = onOpenProxyDialogForNode,
            onSave = { saved ->
                val runtimeSnap = OpsDeckVpnService.state.value
                val activeRunning = connectionState == VpnConnectionState.CONNECTED ||
                    connectionState == VpnConnectionState.CONNECTING
                val runningAdBlockOnly = activeRunning &&
                    runtimeSnap.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
                val isEditingActive = currentEditing != null && !runningAdBlockOnly &&
                    (runtimeSnap.activeProfileId == saved.id || settings.activeProfile?.id == saved.id)
                val endpointChanged = currentEditing != null && (
                    currentEditing.cdnAddressOverride.trim() != saved.cdnAddressOverride.trim() ||
                        currentEditing.cdnPortOverride != saved.cdnPortOverride ||
                        currentEditing.vlessUri.trim() != saved.vlessUri.trim()
                    )
                val shouldAutoReconnect = activeRunning && isEditingActive && endpointChanged
                vpnViewModel.saveProfile(
                    saved = saved,
                    isNew = currentEditing == null,
                    markDirtyIfConnected = !shouldAutoReconnect
                )
                if (shouldAutoReconnect) {
                    onRequestConnect(saved.id, false)
                    val cfLabel = saved.cfOverrideBadgeLabel()
                    val msg = if (cfLabel != null) {
                        "Updated ${saved.name} · Reconnecting via $cfLabel…"
                    } else {
                        "Updated ${saved.name} · Reconnecting…"
                    }
                    messenger.notify(context, msg, FeedbackLevel.SUCCESS)
                } else {
                    messenger.notify(context, if (currentEditing == null) "Added ${saved.name}" else "Updated ${saved.name}", FeedbackLevel.SUCCESS)
                }
                onDismissEditor()
            }
        )
    }

    if (confirmDeleteProfile != null) {
        AlertDialog(
            onDismissRequest = onDismissDelete,
            title = { Text("Remove VPN server?") },
            text = {
                Text(
                    text = "Remove \"${confirmDeleteProfile.name}\" from VPN Config? " +
                        (if (DEFAULT_FLEET_VPN_PROFILES.isNotEmpty()) "You can restore built-in fleet servers anytime with \"Restore Fleet\"." else ""),
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppColors.textSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val runtimeSnap = OpsDeckVpnService.state.value
                        val deletingRunningActive = (connectionState == VpnConnectionState.CONNECTED ||
                            connectionState == VpnConnectionState.CONNECTING) &&
                            runtimeSnap.activeProfileId == confirmDeleteProfile.id
                        vpnViewModel.deleteProfile(confirmDeleteProfile.id)
                        if (deletingRunningActive) {
                            OpsDeckVpnService.stopVpn(context)
                            vpnViewModel.clearPendingConfigChanges()
                            messenger.notify(context, "Removed ${confirmDeleteProfile.name} & disconnected VPN", FeedbackLevel.INFO)
                        } else {
                            messenger.notify(context, "Removed ${confirmDeleteProfile.name}", FeedbackLevel.INFO)
                        }
                        onDismissDelete()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.danger, contentColor = AppColors.onStatus)
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = onDismissDelete) { Text("Cancel") }
            }
        )
    }

    if (qrProfileToShare != null) {
        AlertDialog(
            onDismissRequest = onDismissQr,
            title = { Text(qrProfileToShare.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QrCodeCanvas(data = qrProfileToShare.vlessUri, size = 210.dp)
                    Text(
                        text = "Scan with v2rayN, v2rayNG, or Shadowrocket to import this server.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        ShareUtils.copyToClipboard(context, qrProfileToShare.vlessUri, qrProfileToShare.name, showLegacyToast = false)
                        messenger.notify(context, "Copied ${qrProfileToShare.name} URI", FeedbackLevel.SUCCESS)
                    }
                ) { Text("Copy URI") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, qrProfileToShare.name)
                                putExtra(Intent.EXTRA_TEXT, qrProfileToShare.vlessUri)
                            }
                            runCatching { context.startActivity(Intent.createChooser(send, "Share VPN URI")) }
                        }
                    ) { Text("Share") }
                    TextButton(onClick = onDismissQr) { Text("Close") }
                }
            }
        )
    }

    if (showRecoverySheet) {
        VpnRecoverySheet(
            activeProfileName = settings.activeProfile?.name.orEmpty(),
            probeTestUrl = settings.probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL },
            onReconnect = { onRequestConnect(settings.activeProfile?.id, false) },
            onOpenSniTester = onOpenSniTester,
            onEditActiveProfile = onEditActiveProfile,
            onDismiss = onDismissRecovery
        )
    }

    if (showSniTesterDialog) {
        RealitySniTesterDialog(
            actionLabel = "copy",
            onSelectDomain = { domain ->
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("REALITY SNI", domain))
                messenger.notify(context, "Copied SNI: $domain", FeedbackLevel.SUCCESS)
                onDismissSniTester()
            },
            onDismiss = onDismissSniTester
        )
    }
}
