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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.R
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.vpn.RealitySniTesterDialog
import com.opsdeck.app.ui.vpn.VpnProfileEditorDialog
import com.opsdeck.app.ui.vpn.VpnRecoverySheet
import com.opsdeck.app.ui.vpn.VpnViewModel
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.RealitySniServerUpdater
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.XrayConfigBuilder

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
    onReconnect: (profileId: String?) -> Unit,
    onDismissEditor: () -> Unit,
    onDismissDelete: () -> Unit,
    onDismissQr: () -> Unit,
    onOpenSniTester: () -> Unit,
    onEditActiveProfile: () -> Unit,
    onDismissRecovery: () -> Unit,
    onDismissSniTester: () -> Unit
) {
    val resources = LocalResources.current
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
                    (if (activeRunning) runtimeSnap.activeProfileId == saved.id else settings.activeProfile?.id == saved.id)
                val endpointChanged = currentEditing != null && (
                    currentEditing.cdnAddressOverride.trim() != saved.cdnAddressOverride.trim() ||
                        currentEditing.cdnPortOverride != saved.cdnPortOverride ||
                        currentEditing.vlessUri.trim() != saved.vlessUri.trim() ||
                        currentEditing.routingModeOverride != saved.routingModeOverride ||
                        currentEditing.adBlockOverride != saved.adBlockOverride
                    )
                val problem = VpnServerSwitchEngine.unsupportedReason(saved)
                // A server that cannot connect is refused, and the running connection stays as it is
                val shouldAutoReconnect = activeRunning && isEditingActive && endpointChanged && VpnServerSwitchEngine.isSyncedProfile(saved)
                // "Different routes" may use this server next to the main one; the country decides which route does
                val changesRoute = currentEditing != null && vpnViewModel.isRunningServerIn(setOf(saved.id)) &&
                    (endpointChanged || VpnServerSwitchEngine.inferCountryCode(currentEditing) != VpnServerSwitchEngine.inferCountryCode(saved))
                vpnViewModel.saveProfile(
                    saved = saved,
                    isNew = currentEditing == null,
                    markDirtyIfConnected = (isEditingActive || changesRoute) && !shouldAutoReconnect
                )
                if (shouldAutoReconnect) {
                    onReconnect(saved.id)
                    val cfLabel = saved.cfOverrideBadgeLabel()
                    val msg = if (cfLabel != null) {
                        resources.getString(R.string.vpn_updated_reconnecting_via, saved.name, cfLabel)
                    } else {
                        resources.getString(R.string.vpn_updated_reconnecting, saved.name)
                    }
                    messenger.notify(context, msg, FeedbackLevel.SUCCESS)
                } else {
                    val text = resources.getString(if (currentEditing == null) R.string.vpn_added else R.string.vpn_updated, saved.name)
                    if (problem == null) messenger.notify(context, text, FeedbackLevel.SUCCESS)
                    else messenger.notify(context, resources.getString(R.string.vpn_saved_unusable, text, problem), FeedbackLevel.WARNING)
                }
                onDismissEditor()
            }
        )
    }

    if (confirmDeleteProfile != null) {
        AlertDialog(
            onDismissRequest = onDismissDelete,
            title = { Text(stringResource(R.string.vpn_remove_title)) },
            text = {
                Text(
                    text = stringResource(
                        if (DEFAULT_FLEET_VPN_PROFILES.isNotEmpty()) R.string.vpn_remove_body_restore else R.string.vpn_remove_body,
                        confirmDeleteProfile.name
                    ),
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
                            messenger.notify(context, resources.getString(R.string.vpn_removed_disconnected, confirmDeleteProfile.name), FeedbackLevel.INFO)
                        } else {
                            messenger.notify(context, resources.getString(R.string.vpn_removed, confirmDeleteProfile.name), FeedbackLevel.INFO)
                        }
                        onDismissDelete()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.danger, contentColor = AppColors.onStatus)
                ) { Text(stringResource(R.string.vpn_cfg_menu_remove)) }
            },
            dismissButton = {
                TextButton(onClick = onDismissDelete) { Text(stringResource(R.string.vpn_cancel)) }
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
                        text = stringResource(R.string.vpn_qr_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        ShareUtils.copyToClipboard(context, qrProfileToShare.vlessUri, qrProfileToShare.name, showLegacyToast = false)
                        messenger.notify(context, resources.getString(R.string.vpn_qr_copied, qrProfileToShare.name), FeedbackLevel.SUCCESS)
                    }
                ) { Text(stringResource(R.string.vpn_qr_copy)) }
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
                            runCatching { context.startActivity(Intent.createChooser(send, resources.getString(R.string.vpn_qr_share_title))) }
                        }
                    ) { Text(stringResource(R.string.vpn_share)) }
                    TextButton(onClick = onDismissQr) { Text(stringResource(R.string.vpn_close)) }
                }
            }
        )
    }

    if (showRecoverySheet || showSniTesterDialog) {
        val recoveryRuntime by OpsDeckVpnService.state.collectAsStateWithLifecycle()
        val recoveryActiveRunning = connectionState == VpnConnectionState.CONNECTED || connectionState == VpnConnectionState.CONNECTING
        val recoveryProfile = (if (recoveryActiveRunning && recoveryRuntime.activeProfileId != OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) {
            settings.profiles.find { it.id == recoveryRuntime.activeProfileId }
        } else null) ?: settings.activeProfile

        if (showRecoverySheet) {
            VpnRecoverySheet(
                activeProfileName = recoveryRuntime.activeProfileName.ifBlank { recoveryProfile?.name.orEmpty() },
                probeTestUrl = settings.probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL },
                settings = settings,
                onReconnect = { onReconnect(recoveryProfile?.id) },
                onOpenSniTester = onOpenSniTester,
                onEditActiveProfile = onEditActiveProfile,
                onDismiss = onDismissRecovery
            )
        }

        if (showSniTesterDialog) {
            val parsedRecovery = recoveryProfile?.vlessUri?.let { XrayConfigBuilder.parseProxyUri(it) }
            val isRealityProfile = recoveryProfile != null && parsedRecovery?.security.equals("reality", ignoreCase = true)
            val recoveryNode = if (isRealityProfile) {
                nodes.firstOrNull { it.hostname.equals(recoveryProfile?.nodeHostname.orEmpty(), ignoreCase = true) }
            } else null
            RealitySniTesterDialog(
                initialCustomDomains = if (isRealityProfile) parsedRecovery?.sni.orEmpty() else "",
                targetHostname = if (isRealityProfile) (recoveryNode?.hostname ?: recoveryProfile?.nodeHostname.orEmpty()) else "",
                actionLabel = if (isRealityProfile) "apply to App" else "copy",
                onApplyAppAndServer = if (isRealityProfile && recoveryProfile != null && recoveryNode != null) {
                    { chosenDomain ->
                        RealitySniServerUpdater.updateServerAndAppSni(context, recoveryNode, chosenDomain, recoveryProfile.id)
                    }
                } else null,
                onSelectDomain = { domain ->
                    if (isRealityProfile && recoveryProfile != null) {
                        val latest = vpnViewModel.uiState.value.settings.profiles.find { it.id == recoveryProfile.id } ?: recoveryProfile
                        val updatedUri = RealitySniServerUpdater.replaceSniInUri(latest.vlessUri, domain)
                        if (updatedUri != null && updatedUri != latest.vlessUri) {
                            vpnViewModel.saveProfile(
                                latest.copy(
                                    vlessUri = updatedUri,
                                    lastRealDelayMs = VpnServerSwitchEngine.DELAY_UNTESTED,
                                    lastDelayCheckedAtMs = 0L
                                ),
                                isNew = false,
                                markDirtyIfConnected = true
                            )
                        }
                        messenger.notify(context, resources.getString(R.string.vpn_sni_updated, latest.name, domain), FeedbackLevel.SUCCESS)
                    } else {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("REALITY SNI", domain))
                        messenger.notify(context, resources.getString(R.string.vpn_sni_copied, domain), FeedbackLevel.SUCCESS)
                    }
                    onDismissSniTester()
                },
                onDismiss = onDismissSniTester
            )
        }
    }
}
