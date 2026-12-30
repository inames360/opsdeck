package com.opsdeck.app.ui.components

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.opsdeck.app.model.IpChangeOptions
import com.opsdeck.app.model.IpAddressValidator
import com.opsdeck.app.model.IpTargetType
import com.opsdeck.app.model.TailscaleAclClient
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun MigrateIpDialog(
    node: FleetNode,
    initialTargetType: IpTargetType = IpTargetType.PUBLIC_IP,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val messenger = LocalAppMessenger.current

    var targetType by remember(node.hostname, initialTargetType) { mutableStateOf(initialTargetType) }
    var newIpAddress by remember(node.hostname, initialTargetType) {
        mutableStateOf(currentIpOf(node, targetType))
    }
    val isCloudflareSetUp = remember(context) {
        val prefs = AppContainer.get(context).securityPreferences
        prefs.cloudflareApiToken.isNotBlank() && prefs.cloudflareZoneId.isNotBlank()
    }
    var updateCloudflareDns by remember { mutableStateOf(isCloudflareSetUp) }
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

    val ipChanges = remember(context) { AppContainer.get(context).ipChanges }
    val anyChange by ipChanges.state.collectAsStateWithLifecycle()
    // Runs outside this dialog: the app lock or a rotation closes it, and the change must not stop halfway
    val change = anyChange?.takeIf { it.hostname.equals(node.hostname, ignoreCase = true) }
    val otherHostBusy = anyChange?.takeIf { it !== change && it.isRunning }?.hostname
    val isMigrating = change?.isRunning == true
    val isRequestingCloudIp = change?.isRequestingCloudIp == true
    val liveSteps = change?.steps.orEmpty()
    val migrationResult = change?.result
    val migratedFromIp = change?.fromIp.orEmpty()
    var confirmAutoRotate by remember { mutableStateOf(false) }
    val close = {
        ipChanges.forget(node.hostname)
        onDismiss()
    }

    fun changeOptions() = IpChangeOptions(
        updateCloudflareDns = updateCloudflareDns && targetType == IpTargetType.PUBLIC_IP,
        syncVpnProfiles = syncVpnProfiles && targetType == IpTargetType.PUBLIC_IP,
        verifyRemoteConnectivity = verifyRemoteConnectivity,
        updateTailscaleDerpMap = updateTailscaleDerpMap && targetType == IpTargetType.PUBLIC_IP
    )

    fun startAutoRotateAndMigrate() {
        if (canAutoRotateCloud) ipChanges.rotate(node, ociAccount, gcpAccount, changeOptions())
    }

    fun startMigration() {
        if (isChangedIp) ipChanges.migrate(node, newIpAddress, targetType, changeOptions())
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
                oldIp = currentIpOf(node, IpTargetType.PUBLIC_IP).ifBlank { "the IP of ${node.publicIp}" },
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
        onDismissRequest = { if (!isMigrating) close() },
        icon = { Icon(imageVector = Icons.Default.Router, contentDescription = null, tint = AppColors.primary) },
        title = {
            Text(
                text = "Change the IP of ${node.hostname}",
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
                if (otherHostBusy != null) {
                    Text(
                        text = "The IP of $otherHostBusy is being changed. Wait until that is done.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppColors.warning
                    )
                }
                if (migrationResult == null && !isMigrating) {
                    Text(
                        text = "Tells OpsDeck the new address of this node. Open SSH sessions to the old address are closed.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppColors.textSecondary
                    )

                    Spacer(Modifier.height(Spacing.xs))

                    SegmentedChoice(
                        options = IpTargetType.entries,
                        selected = targetType,
                        onSelect = {
                            targetType = it
                            newIpAddress = currentIpOf(node, it)
                        },
                        label = { it.label },
                        modifier = Modifier.fillMaxWidth()
                    )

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
                                Text("Now: $currentOldIp", color = AppColors.textMuted)
                            }
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "New IP address" }
                    )

                    Spacer(Modifier.height(Spacing.xs))

                    if (targetType == IpTargetType.PUBLIC_IP && node.cloudflareDns.record.isNotBlank()) {
                        CheckRow(
                            "Update the DNS record",
                            if (isCloudflareSetUp) node.cloudflareDns.record else "Needs Cloudflare in Settings",
                            updateCloudflareDns,
                            { updateCloudflareDns = it },
                            enabled = isCloudflareSetUp
                        )
                    }
                    if (targetType == IpTargetType.PUBLIC_IP) {
                        CheckRow(
                            "Update VPN servers",
                            "Servers on this node get the new IP; an active VPN reconnects",
                            syncVpnProfiles,
                            { syncVpnProfiles = it }
                        )
                    }
                    if (targetType == IpTargetType.PUBLIC_IP && isDerpNode) {
                        CheckRow(
                            "Update the Tailscale relay",
                            if (tailscaleSettings.isConfigured) "Writes the new IP to your access rules" else "Needs Tailscale in Settings. You get a reminder instead.",
                            updateTailscaleDerpMap,
                            { updateTailscaleDerpMap = it },
                            enabled = tailscaleSettings.isConfigured
                        )
                    }
                    CheckRow("Test the new IP", "Checks that SSH answers there", verifyRemoteConnectivity, { verifyRemoteConnectivity = it })

                    if (targetType == IpTargetType.PUBLIC_IP && autoRotateProviderLabel != null) {
                        if (canAutoRotateCloud) {
                            FilledTonalButton(
                                onClick = { confirmAutoRotate = true },
                                enabled = !isMigrating && otherHostBusy == null,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(imageVector = Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Get a new IP from $autoRotateProviderLabel")
                            }
                        } else {
                            Text(
                                text = "With a $autoRotateProviderLabel key in Settings, OpsDeck can get a new IP for this node.",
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
                                } else if (change?.newIp.isNullOrBlank()) {
                                    "Setting up the new IP…"
                                } else {
                                    "Changing the IP to ${change?.newIp}…"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = AppColors.primary
                            )
                        }
                    } else migrationResult?.let { result ->
                        StatusChip(
                            text = if (result.success) "IP changed" else "Not everything worked",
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
                                            text = "Update the Tailscale relay too",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = AppColors.textPrimary
                                        )
                                    }
                                    Text(
                                        text = "$derpHost is a relay of your Tailscale network. Set its IPv4 to $migratedIp in the access rules.",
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
                                            Text("Website")
                                        }
                                    }
                                    if (tailscaleSettings.isConfigured) {
                                        OutlinedButton(
                                            onClick = { showAclSheet = true },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Icon(Icons.Default.EditNote, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Edit access rules here")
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
                Button(onClick = close) {
                    Text("Done")
                }
            } else {
                Button(
                    onClick = { startMigration() },
                    enabled = isChangedIp && !isMigrating && otherHostBusy == null
                ) {
                    if (isMigrating) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (isMigrating) "Changing…" else "Change IP")
                }
            }
        },
        dismissButton = {
            if (!isMigrating) {
                TextButton(onClick = close) {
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

/** Blank for a node that was added by its domain: the field takes only an IP. */
private fun currentIpOf(node: FleetNode, targetType: IpTargetType): String =
    (if (targetType == IpTargetType.PUBLIC_IP) node.publicIp else node.tailscaleIp).takeIf { IpAddressValidator.isValidIp(it) }.orEmpty()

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

@Composable
private fun CheckRow(title: String, hint: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = if (enabled) AppColors.textPrimary else AppColors.textMuted)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        }
    }
}
