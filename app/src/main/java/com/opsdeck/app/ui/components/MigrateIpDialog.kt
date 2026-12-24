package com.opsdeck.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.CloudReIpSettings
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.GcpIpRotator
import com.opsdeck.app.model.IpAddressValidator
import com.opsdeck.app.model.IpTargetType
import com.opsdeck.app.model.MigrationStepResult
import com.opsdeck.app.model.NodeMigrationResult
import com.opsdeck.app.model.OciIpRotator
import com.opsdeck.app.model.TailscaleAclClient
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
fun MigrateIpDialog(
    node: FleetNode,
    initialTargetType: IpTargetType = IpTargetType.PUBLIC_IP,
    onDismiss: () -> Unit,
    onNodeMigrated: (FleetNode) -> Unit
) {
    val context = LocalContext.current
    val fleetRepo = remember(context) { AppContainer.get(context).fleetRepository }
    val messenger = LocalAppMessenger.current
    val scope = rememberCoroutineScope()

    var targetType by remember(node.hostname, initialTargetType) { mutableStateOf(initialTargetType) }
    var newIpAddress by remember(node.hostname, initialTargetType) {
        mutableStateOf(if (targetType == IpTargetType.PUBLIC_IP) node.publicIp else node.tailscaleIp)
    }
    var updateCloudflareDns by remember { mutableStateOf(true) }
    var syncVpnProfiles by remember { mutableStateOf(true) }
    var verifyRemoteConnectivity by remember { mutableStateOf(true) }

    val isDerpNode = remember(node) { TailscaleAclClient.isDerpNode(node) }
    val tailscaleSettings = remember(context) {
        AppContainer.get(context).securityPreferences.loadTailscaleApiSettings()
    }
    var updateTailscaleDerpMap by remember(isDerpNode, tailscaleSettings) {
        mutableStateOf(isDerpNode && tailscaleSettings.isConfigured)
    }
    var showAclSheet by remember { mutableStateOf(false) }

    val currentOldIp = remember(targetType, node) {
        if (targetType == IpTargetType.PUBLIC_IP) node.publicIp else node.tailscaleIp
    }

    val isValidIp = remember(newIpAddress) { IpAddressValidator.isValidIp(newIpAddress) }
    val isChangedIp = remember(newIpAddress, currentOldIp) {
        isValidIp && !newIpAddress.trim().equals(currentOldIp.trim(), ignoreCase = true)
    }

    val cloudSettings = remember(context) { AppContainer.get(context).securityPreferences.loadCloudReIpSettings() }
    val ociRegion = remember(node) { CloudReIpSettings.resolveOciRegion(node) }
    val ociAccount = remember(ociRegion, cloudSettings) { ociRegion?.let { cloudSettings.ociAccountForRegion(it) } }
    val isGcpNode = remember(node) { CloudReIpSettings.isGcpNode(node) }
    val gcpAccount = remember(isGcpNode, cloudSettings) { if (isGcpNode && cloudSettings.gcpAccount.isConfigured) cloudSettings.gcpAccount else null }
    val canAutoRotateCloud = targetType == IpTargetType.PUBLIC_IP && (ociAccount != null || gcpAccount != null)
    val autoRotateProviderLabel = when {
        ociAccount != null -> "Oracle Cloud (${ociAccount.region})"
        gcpAccount != null -> "Google Cloud (${gcpAccount.zone})"
        ociRegion != null -> "Oracle Cloud ($ociRegion)"
        isGcpNode -> "Google Cloud"
        else -> null
    }

    var isMigrating by remember { mutableStateOf(false) }
    var confirmAutoRotate by remember { mutableStateOf(false) }
    var isRequestingCloudIp by remember { mutableStateOf(false) }
    val liveSteps = remember { mutableStateListOf<MigrationStepResult>() }
    var migrationResult by remember { mutableStateOf<NodeMigrationResult?>(null) }
    var migratedFromIp by remember { mutableStateOf("") }

    fun startAutoRotateAndMigrate() {
        if (isMigrating || !canAutoRotateCloud) return
        isMigrating = true
        liveSteps.clear()
        migrationResult = null
        migratedFromIp = node.publicIp
        isRequestingCloudIp = true

        scope.launch {
            try {
                // The configured instance belongs to the catalog's GCP node(s); any other GCP node is addressed by hostname
                val gcpHosts = com.opsdeck.app.config.AppCatalog.current.gcp.nodeHostnames
                val targetGcpInstance = gcpAccount?.instanceName?.trim()
                    ?.takeIf { it.isNotBlank() && (gcpHosts.isEmpty() || gcpHosts.any { h -> h.equals(node.hostname, ignoreCase = true) }) }
                    ?: node.hostname
                val rotationRes = when {
                    ociAccount != null -> OciIpRotator.rotateEphemeralPublicIp(ociAccount, node.publicIp)
                    gcpAccount != null -> GcpIpRotator.rotateEphemeralPublicIp(gcpAccount, targetGcpInstance)
                    else -> Result.failure(IllegalStateException("No cloud API credentials configured"))
                }
                val rotated = rotationRes.getOrElse { err ->
                    val failStep = MigrationStepResult(
                        stepIndex = 1,
                        stepName = "Cloud Public IP Rotation",
                        success = false,
                        detail = err.localizedMessage ?: "Cloud IP rotation failed"
                    )
                    liveSteps.add(failStep)
                    migrationResult = NodeMigrationResult(
                        success = false,
                        updatedNode = node,
                        steps = listOf(failStep),
                        summaryMessage = "Cloud IP rotation failed: ${err.localizedMessage ?: "Unknown error"}"
                    )
                    return@launch
                }

                val cloudStep = MigrationStepResult(
                    stepIndex = 1,
                    stepName = "Cloud Public IP Rotation",
                    success = true,
                    detail = rotated.detail
                )
                liveSteps.add(cloudStep)
                newIpAddress = rotated.newPublicIp
                isRequestingCloudIp = false

                val result = fleetRepo.migrateNodeIp(
                    context = context,
                    node = node,
                    newIpRaw = rotated.newPublicIp,
                    targetType = IpTargetType.PUBLIC_IP,
                    updateCloudflareDns = updateCloudflareDns,
                    regenerateProxyConfig = syncVpnProfiles,
                    verifyRemoteConnectivity = verifyRemoteConnectivity,
                    updateTailscaleDerpMap = updateTailscaleDerpMap,
                    onStepProgress = { idx, name, ok, detail ->
                        scope.launch(Dispatchers.Main.immediate) {
                            liveSteps.add(MigrationStepResult(idx + 1, name, ok, detail))
                        }
                    }
                )
                migrationResult = result.copy(
                    steps = listOf(cloudStep) + result.steps.map { it.copy(stepIndex = it.stepIndex + 1) },
                    summaryMessage = if (result.success) {
                        "Auto-rotated via ${rotated.providerLabel} & synced (${node.publicIp} -> ${rotated.newPublicIp})."
                    } else {
                        val failedDetail = result.steps.firstOrNull { !it.success }?.detail ?: "One or more follow-up steps failed"
                        "Cloud IP rotated via ${rotated.providerLabel} (${node.publicIp} -> ${rotated.newPublicIp}), but sync reported an issue: $failedDetail"
                    }
                )
                if (result.success || result.updatedNode != node) {
                    onNodeMigrated(result.updatedNode)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                migrationResult = NodeMigrationResult(
                    success = false,
                    updatedNode = node,
                    steps = liveSteps.toList(),
                    summaryMessage = "Re-IP failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
                )
            } finally {
                isMigrating = false
                isRequestingCloudIp = false
            }
        }
    }

    fun startMigration() {
        if (isMigrating || !isChangedIp) return
        isMigrating = true
        liveSteps.clear()
        migrationResult = null
        migratedFromIp = currentOldIp

        scope.launch {
            try {
                val result = fleetRepo.migrateNodeIp(
                    context = context,
                    node = node,
                    newIpRaw = newIpAddress,
                    targetType = targetType,
                    updateCloudflareDns = updateCloudflareDns && targetType == IpTargetType.PUBLIC_IP,
                    regenerateProxyConfig = syncVpnProfiles && targetType == IpTargetType.PUBLIC_IP,
                    verifyRemoteConnectivity = verifyRemoteConnectivity,
                    updateTailscaleDerpMap = updateTailscaleDerpMap && targetType == IpTargetType.PUBLIC_IP,
                    onStepProgress = { idx, name, ok, detail ->
                        scope.launch(Dispatchers.Main.immediate) {
                            liveSteps.add(MigrationStepResult(idx, name, ok, detail))
                        }
                    }
                )
                migrationResult = result
                if (result.success || result.updatedNode != node) {
                    onNodeMigrated(result.updatedNode)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                migrationResult = NodeMigrationResult(
                    success = false,
                    updatedNode = node,
                    steps = liveSteps.toList(),
                    summaryMessage = "Re-IP failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
                )
            } finally {
                isMigrating = false
            }
        }
    }

    val needsManualDerpReminder = remember(migrationResult, isDerpNode, targetType, migratedFromIp) {
        val res = migrationResult ?: return@remember false
        if (!isDerpNode || targetType != IpTargetType.PUBLIC_IP) return@remember false
        if (migratedFromIp.isBlank() || res.updatedNode.publicIp.equals(migratedFromIp, ignoreCase = true)) return@remember false
        val derpAutoSynced = res.steps.any {
            it.stepName.equals("Tailscale derpMap Sync", ignoreCase = true) && it.success
        }
        !derpAutoSynced
    }

    if (confirmAutoRotate) {
        ConfirmActionDialog(
            title = "Replace ${node.hostname}'s public IP?",
            message = autoRotateConfirmMessage(
                oldIp = node.publicIp,
                providerLabel = autoRotateProviderLabel.orEmpty(),
                dnsRecord = node.cloudflareDns.record.takeIf { updateCloudflareDns }.orEmpty(),
                syncVpnProfiles = syncVpnProfiles
            ),
            confirmLabel = "Replace IP",
            onConfirm = { startAutoRotateAndMigrate() },
            onDismiss = { confirmAutoRotate = false }
        )
    }

    AlertDialog(
        onDismissRequest = { if (!isMigrating) onDismiss() },
        icon = { Icon(imageVector = Icons.Default.Router, contentDescription = null, tint = AppColors.primary) },
        title = {
            Text(
                text = "Re-IP ${node.hostname}",
                style = MaterialTheme.typography.titleLarge,
                color = AppColors.textPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                if (migrationResult == null && !isMigrating) {
                    Text(
                        text = "Migrate ${node.hostname}'s network address, evict stale SSH sessions, sync linked VPN profile URIs, and update Cloudflare DNS / telemetry.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppColors.textSecondary
                    )

                    Spacer(Modifier.height(Spacing.xs))

                    Text("Select IP Address Type:", style = MaterialTheme.typography.labelMedium, color = AppColors.textPrimary)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = targetType == IpTargetType.PUBLIC_IP,
                            onClick = {
                                targetType = IpTargetType.PUBLIC_IP
                                newIpAddress = node.publicIp
                            }
                        )
                        Text(
                            text = "Public IP (${node.publicIp})",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppColors.textPrimary
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = targetType == IpTargetType.TAILSCALE_IP,
                            onClick = {
                                targetType = IpTargetType.TAILSCALE_IP
                                newIpAddress = node.tailscaleIp
                            }
                        )
                        Text(
                            text = "Tailscale IP (${node.tailscaleIp})",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppColors.textPrimary
                        )
                    }

                    OutlinedTextField(
                        value = newIpAddress,
                        onValueChange = { newIpAddress = it },
                        label = { Text("New ${targetType.label}") },
                        isError = newIpAddress.isNotBlank() && !isValidIp,
                        supportingText = {
                            if (newIpAddress.isNotBlank() && !isValidIp) {
                                Text("Enter a valid IPv4 or IPv6 address", color = AppColors.danger)
                            } else if (newIpAddress.trim().equals(currentOldIp.trim(), ignoreCase = true)) {
                                Text("Same as current ${targetType.label}", color = AppColors.warning)
                            } else {
                                Text("Previous: $currentOldIp", color = AppColors.textMuted)
                            }
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "New IP Address Input" }
                    )

                    Spacer(Modifier.height(Spacing.xs))

                    if (targetType == IpTargetType.PUBLIC_IP && node.cloudflareDns.record.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = updateCloudflareDns,
                                onCheckedChange = { updateCloudflareDns = it }
                            )
                            Text(
                                text = "Update Cloudflare A-Record (${node.cloudflareDns.record})",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AppColors.textPrimary
                            )
                        }
                    }

                    if (targetType == IpTargetType.PUBLIC_IP) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = syncVpnProfiles,
                                onCheckedChange = { syncVpnProfiles = it }
                            )
                            Text(
                                text = "Sync linked VPN profiles (update URI IP & reconnect if active)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AppColors.textPrimary
                            )
                        }
                    }

                    if (targetType == IpTargetType.PUBLIC_IP && isDerpNode) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = updateTailscaleDerpMap,
                                enabled = tailscaleSettings.isConfigured,
                                onCheckedChange = { updateTailscaleDerpMap = it }
                            )
                            Column {
                                Text(
                                    text = "Auto-update Tailscale derpMap IPv4",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (tailscaleSettings.isConfigured) AppColors.textPrimary else AppColors.textMuted
                                )
                                Text(
                                    text = if (tailscaleSettings.isConfigured) {
                                        "Uses ${tailscaleSettings.authModeLabel} to update derpMap via Tailscale API"
                                    } else {
                                        "DERP relay: you'll get a reminder after Re-IP (or add Tailscale API in Settings)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AppColors.textMuted
                                )
                            }
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = verifyRemoteConnectivity,
                            onCheckedChange = { verifyRemoteConnectivity = it }
                        )
                        Text(
                            text = "Probe new IP (SSH & Ping verification)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppColors.textPrimary
                        )
                    }

                    if (targetType == IpTargetType.PUBLIC_IP && autoRotateProviderLabel != null) {
                        if (canAutoRotateCloud) {
                            FilledTonalButton(
                                onClick = { confirmAutoRotate = true },
                                enabled = !isMigrating,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(imageVector = Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Auto-Rotate via $autoRotateProviderLabel")
                            }
                        } else {
                            Text(
                                text = "Tip: Configure $autoRotateProviderLabel API key in Settings -> Cloud Auto-Re-IP for 1-tap automatic IP rotation, or enter a new IP manually above.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.textMuted
                            )
                        }
                    }
                } else {
                    // Progress & Results View
                    if (isMigrating) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                            Text(
                                text = if (isRequestingCloudIp) {
                                    "Requesting a new IP to replace $migratedFromIp…"
                                } else {
                                    "Migrating IP to $newIpAddress…"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = AppColors.primary
                            )
                        }
                    } else migrationResult?.let { result ->
                        StatusChip(
                            text = if (result.success) "Migration Succeeded" else "Migration Partial / Warning",
                            level = if (result.success) StatusLevel.OK else StatusLevel.WARNING
                        )
                        Spacer(Modifier.height(Spacing.xs))
                        Text(
                            text = result.summaryMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppColors.textPrimary
                        )

                        if (needsManualDerpReminder) {
                            val migratedIp = result.updatedNode.publicIp
                            val derpHost = node.cloudflareDns.record.ifBlank { node.hostname }
                            Spacer(Modifier.height(Spacing.xs))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = AppColors.warning.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, AppColors.warning.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Warning,
                                            contentDescription = null,
                                            tint = AppColors.warning,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = "Reminder: Update Tailscale derpMap IP",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = AppColors.textPrimary
                                        )
                                    }
                                    Text(
                                        text = "$derpHost is a Tailscale DERP relay. Update \"IPv4\" in Tailscale Admin -> Access controls to $migratedIp.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = AppColors.textPrimary
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                cm?.setPrimaryClip(ClipData.newPlainText("DERP IPv4", migratedIp))
                                                messenger.notify(context, "Copied $migratedIp", FeedbackLevel.INFO)
                                            },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Copy IP")
                                        }
                                        FilledTonalButton(
                                            onClick = { openTailscaleAdminAcls(context) },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("TS Admin")
                                        }
                                    }
                                    if (tailscaleSettings.isConfigured) {
                                        OutlinedButton(
                                            onClick = { showAclSheet = true },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Icon(Icons.Default.EditNote, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Open In-App ACL Editor")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(Spacing.sm))

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        liveSteps.forEach { step ->
                            Row(verticalAlignment = Alignment.Top) {
                                Icon(
                                    imageVector = if (step.success) Icons.Default.CheckCircle else Icons.Default.Error,
                                    contentDescription = null,
                                    tint = if (step.success) AppColors.success else AppColors.danger,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .padding(top = 2.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = "${step.stepIndex}. ${step.stepName}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = AppColors.textPrimary
                                    )
                                    Text(
                                        text = step.detail,
                                        style = AppTextStyles.mono,
                                        color = AppColors.textSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (migrationResult != null) {
                Button(onClick = onDismiss) {
                    Text("Done")
                }
            } else {
                Button(
                    onClick = { startMigration() },
                    enabled = isChangedIp && !isMigrating
                ) {
                    if (isMigrating) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (isMigrating) "Migrating..." else "Migrate IP")
                }
            }
        },
        dismissButton = {
            if (!isMigrating) {
                TextButton(onClick = onDismiss) {
                    Text(if (migrationResult != null) "Close" else "Cancel")
                }
            }
        },
        containerColor = AppColors.surface
    )

    if (showAclSheet) {
        TailscaleAclSheet(onDismiss = { showAclSheet = false })
    }
}

/** Says what the one-tap cloud rotation gives up and what it updates, using the options ticked in the dialog. */
internal fun autoRotateConfirmMessage(
    oldIp: String,
    providerLabel: String,
    dnsRecord: String,
    syncVpnProfiles: Boolean
): String = buildString {
    append("$providerLabel releases $oldIp and assigns a new address. You may not be able to get $oldIp back, ")
    append("and connections through it drop.\n\n")
    append(if (dnsRecord.isNotBlank()) "DNS: $dnsRecord is updated.\n" else "DNS: not updated.\n")
    append(if (syncVpnProfiles) "VPN profiles: linked profiles are updated." else "VPN profiles: not updated.")
}
