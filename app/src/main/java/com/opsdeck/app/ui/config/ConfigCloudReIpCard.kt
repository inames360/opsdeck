package com.opsdeck.app.ui.config

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.CloudReIpSettings
import com.opsdeck.app.model.GcpCloudAccount
import com.opsdeck.app.model.GcpIpRotator
import com.opsdeck.app.model.OciRegionAccount
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles

/**
 * Settings card for configuring separate per-region Oracle Cloud (OCI) API keys
 * (one tab per OCI region the user adds) and a GCP Service Account JSON
 * to enable 1-tap automatic Public IP rotation in the Re-IP dialog.
 */
@Composable
fun ConfigCloudReIpCard(reloadKey: Int = 0) {
    val context = LocalContext.current
    val messenger = LocalAppMessenger.current
    val prefs = remember(context) { AppContainer.get(context).securityPreferences }

    var settings by remember(reloadKey) { mutableStateOf(prefs.loadCloudReIpSettings()) }
    val addedRegions = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    val ociRegionKeys = (settings.ociAccounts.keys + com.opsdeck.app.config.AppCatalog.current.regionRules.regions.map { it.ociRegion } + addedRegions)
        .map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
    var selectedTab by remember { mutableStateOf(ociRegionKeys.firstOrNull() ?: "gcp") } // OCI region key or "gcp"
    var newRegionInput by remember { mutableStateOf("") }

    val isGcpTab = selectedTab == "gcp"
    // Drafts survive saving another region; only a reload (import/restore) discards them
    val ociDrafts = remember(reloadKey) { androidx.compose.runtime.mutableStateMapOf<String, OciRegionAccount>() }
    var confirmClearRegion by remember { mutableStateOf<String?>(null) }
    val currentOci = ociDrafts[selectedTab] ?: settings.ociAccounts[selectedTab] ?: OciRegionAccount(region = selectedTab)

    var ociTenancy by remember(selectedTab, settings) { mutableStateOf(currentOci.tenancyOcid) }
    var ociUser by remember(selectedTab, settings) { mutableStateOf(currentOci.userOcid) }
    var ociFingerprint by remember(selectedTab, settings) { mutableStateOf(currentOci.fingerprint) }
    var ociCompartment by remember(selectedTab, settings) { mutableStateOf(currentOci.compartmentOcid) }
    var ociPem by remember(selectedTab, settings) { mutableStateOf(currentOci.privateKeyPem) }
    var ociConfigPaste by remember(selectedTab) { mutableStateOf("") }

    fun flushCurrentOciDraft() {
        if (selectedTab != "gcp") {
            ociDrafts[selectedTab] = OciRegionAccount(
                region = selectedTab,
                tenancyOcid = ociTenancy,
                userOcid = ociUser,
                fingerprint = ociFingerprint,
                privateKeyPem = ociPem,
                compartmentOcid = ociCompartment
            )
        }
    }

    var gcpJson by remember(settings) { mutableStateOf(settings.gcpAccount.serviceAccountJson) }
    var gcpZone by remember(settings) { mutableStateOf(settings.gcpAccount.zone) }
    var gcpInstance by remember(settings) { mutableStateOf(settings.gcpAccount.instanceName) }

    val configuredCount = settings.ociAccounts.keys.count { r ->
        settings.ociAccountForRegion(r) != null
    } + if (settings.gcpAccount.isConfigured) 1 else 0

    AppCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.CloudSync, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
                Column {
                    Text("Cloud Auto-Re-IP API Keys", style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                    Text("Separate OCI accounts per region + GCP Service Account (encrypted)", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                }
            }
            StatusChip(
                text = "$configuredCount Ready",
                level = if (configuredCount > 0) StatusLevel.OK else StatusLevel.UNKNOWN
            )
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ociRegionKeys.forEach { regionKey ->
                val label = "OCI $regionKey"
                val ready = settings.ociAccountForRegion(regionKey) != null
                FilterChip(
                    selected = selectedTab == regionKey,
                    onClick = {
                        flushCurrentOciDraft()
                        selectedTab = regionKey
                    },
                    leadingIcon = if (ready) {
                        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp), tint = AppColors.success) }
                    } else null,
                    label = { Text(label, fontSize = 11.sp) }
                )
            }
            FilterChip(
                selected = isGcpTab,
                onClick = {
                    flushCurrentOciDraft()
                    selectedTab = "gcp"
                },
                leadingIcon = if (settings.gcpAccount.isConfigured) {
                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp), tint = AppColors.success) }
                } else null,
                label = { Text("GCP", fontSize = 11.sp) }
            )
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = newRegionInput,
                onValueChange = { newRegionInput = it.trim().lowercase() },
                label = { Text("Add OCI region (e.g. eu-frankfurt-1)", fontSize = 11.sp) },
                singleLine = true,
                textStyle = AppTextStyles.mono,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                enabled = OCI_REGION_KEY_REGEX.matches(newRegionInput),
                onClick = {
                    flushCurrentOciDraft()
                    if (newRegionInput !in addedRegions) addedRegions.add(newRegionInput)
                    selectedTab = newRegionInput
                    newRegionInput = ""
                }
            ) { Text("Add", fontSize = 12.sp) }
        }

        Spacer(Modifier.height(8.dp))

        if (!isGcpTab) {
            OutlinedTextField(
                value = ociConfigPaste,
                onValueChange = { raw ->
                    ociConfigPaste = raw
                    if (OCI_CONFIG_SNIPPET_REGEX.containsMatchIn(raw)) {
                        val parsed = CloudReIpSettings.parseOciConfigSnippet(
                            raw,
                            OciRegionAccount(
                                region = selectedTab,
                                tenancyOcid = ociTenancy,
                                userOcid = ociUser,
                                fingerprint = ociFingerprint,
                                privateKeyPem = ociPem,
                                compartmentOcid = ociCompartment
                            )
                        )
                        ociTenancy = parsed.tenancyOcid
                        ociUser = parsed.userOcid
                        ociFingerprint = parsed.fingerprint
                    }
                },
                label = { Text("Quick paste ~/.oci/config snippet (optional)", fontSize = 11.sp) },
                placeholder = { Text("user=ocid1.user...\nfingerprint=aa:bb...\ntenancy=ocid1.tenancy...", fontSize = 11.sp) },
                maxLines = 3,
                textStyle = AppTextStyles.mono,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = ociTenancy,
                onValueChange = { ociTenancy = it },
                label = { Text("Tenancy OCID ($selectedTab)", fontSize = 11.sp) },
                singleLine = true,
                textStyle = AppTextStyles.mono,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = ociUser,
                onValueChange = { ociUser = it },
                label = { Text("User OCID", fontSize = 11.sp) },
                singleLine = true,
                textStyle = AppTextStyles.mono,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = ociFingerprint,
                onValueChange = { ociFingerprint = it },
                label = { Text("API Key Fingerprint", fontSize = 11.sp) },
                singleLine = true,
                textStyle = AppTextStyles.mono,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = ociCompartment,
                onValueChange = { ociCompartment = it },
                label = { Text("Compartment OCID (optional, defaults to Tenancy)", fontSize = 11.sp) },
                singleLine = true,
                textStyle = AppTextStyles.mono,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = ociPem,
                onValueChange = { ociPem = it },
                label = { Text("OCI API Private Key (PEM)", fontSize = 11.sp) },
                placeholder = { Text("-----BEGIN PRIVATE KEY-----\n...", fontSize = 11.sp) },
                minLines = 3,
                maxLines = 5,
                textStyle = AppTextStyles.mono,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val builtInAccount = remember(selectedTab) { com.opsdeck.app.config.BuiltInSeed.ociAccount(selectedTab) }
                OutlinedButton(
                    onClick = {
                        if (builtInAccount != null) {
                            // Restore this build's bundled account for the region (private flavor)
                            prefs.saveCloudReIpSettings(settings.copy(ociAccounts = settings.ociAccounts + (selectedTab to builtInAccount)))
                            settings = prefs.loadCloudReIpSettings()
                            ociDrafts.remove(selectedTab)
                            ociConfigPaste = ""
                            messenger.notify(context, "Restored built-in OCI account for $selectedTab", FeedbackLevel.INFO)
                        } else {
                            confirmClearRegion = selectedTab
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (builtInAccount != null) "Reset Default" else "Clear", fontSize = 12.sp)
                }
                confirmClearRegion?.let { region ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { confirmClearRegion = null },
                        title = { Text("Clear OCI account for $region?") },
                        text = { Text("Removes the saved OCIDs, fingerprint and API private key for this region from this device.") },
                        dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmClearRegion = null }) { Text("Cancel") } },
                        confirmButton = {
                            androidx.compose.material3.TextButton(onClick = {
                                confirmClearRegion = null
                                prefs.saveCloudReIpSettings(settings.copy(ociAccounts = settings.ociAccounts - region))
                                settings = prefs.loadCloudReIpSettings()
                                ociDrafts.remove(region)
                                ociConfigPaste = ""
                                messenger.notify(context, "Cleared OCI account for $region", FeedbackLevel.INFO)
                            }) { Text("Clear") }
                        }
                    )
                }
                Button(
                    onClick = {
                        if (com.opsdeck.app.model.SecurityPreferences.isSecretWriteBlocked) {
                            messenger.notify(
                                context,
                                "Cannot save OCI API key while Android Keystore is unavailable",
                                FeedbackLevel.ERROR
                            )
                            return@Button
                        }
                        val acct = OciRegionAccount(
                            region = selectedTab,
                            tenancyOcid = ociTenancy.trim(),
                            userOcid = ociUser.trim(),
                            fingerprint = ociFingerprint.trim(),
                            privateKeyPem = ociPem.trim(),
                            compartmentOcid = ociCompartment.trim()
                        )
                        val next = settings.copy(ociAccounts = settings.ociAccounts + (selectedTab to acct))
                        prefs.saveCloudReIpSettings(next)
                        ociDrafts.remove(selectedTab)
                        settings = next
                        val statusMsg = if (acct.isConfigured) "Saved OCI API key for $selectedTab" else "Saved draft (fill all required fields)"
                        messenger.notify(context, statusMsg, if (acct.isConfigured) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING)
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Save $selectedTab", fontSize = 12.sp)
                }
            }
        } else {
            OutlinedTextField(
                value = gcpJson,
                onValueChange = { gcpJson = it },
                label = { Text("GCP Service Account JSON Key", fontSize = 11.sp) },
                placeholder = { Text("{\"type\":\"service_account\",\"project_id\":...,\"private_key\":...}", fontSize = 11.sp) },
                minLines = 4,
                maxLines = 6,
                textStyle = AppTextStyles.mono,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = gcpZone,
                    onValueChange = { gcpZone = it },
                    label = { Text("Zone", fontSize = 11.sp) },
                    placeholder = { Text("europe-west4-a", fontSize = 11.sp) },
                    singleLine = true,
                    textStyle = AppTextStyles.mono,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = gcpInstance,
                    onValueChange = { gcpInstance = it },
                    label = { Text("Instance Name", fontSize = 11.sp) },
                    placeholder = { Text("instance-name", fontSize = 11.sp) },
                    singleLine = true,
                    textStyle = AppTextStyles.mono,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val next = settings.copy(gcpAccount = GcpCloudAccount())
                        prefs.saveCloudReIpSettings(next)
                        settings = next
                        messenger.notify(context, "Cleared GCP Service Account credentials", FeedbackLevel.INFO)
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Clear", fontSize = 12.sp)
                }
                Button(
                    onClick = {
                        if (com.opsdeck.app.model.SecurityPreferences.isSecretWriteBlocked) {
                            messenger.notify(
                                context,
                                "Cannot save GCP Service Account key while Android Keystore is unavailable",
                                FeedbackLevel.ERROR
                            )
                            return@Button
                        }
                        val parsed = GcpIpRotator.parseServiceAccountJson(gcpJson)
                        val acct = GcpCloudAccount(
                            serviceAccountJson = gcpJson.trim(),
                            zone = gcpZone.trim(),
                            instanceName = gcpInstance.trim().ifBlank { com.opsdeck.app.config.AppCatalog.current.gcp.nodeHostnames.firstOrNull().orEmpty() }
                        )
                        val next = settings.copy(gcpAccount = acct)
                        prefs.saveCloudReIpSettings(next)
                        settings = next
                        val msg = parsed.fold(
                            onSuccess = { sa -> "Saved GCP key for project ${sa.projectId} (${acct.zone}/${acct.instanceName})" },
                            onFailure = { err -> "Saved draft — JSON check: ${err.message}" }
                        )
                        messenger.notify(context, msg, if (parsed.isSuccess) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING)
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Save GCP", fontSize = 12.sp)
                }
            }
        }
    }
}

private val OCI_CONFIG_SNIPPET_REGEX = Regex("""(?m)^\s*(tenancy|fingerprint)\s*=""")
private val OCI_REGION_KEY_REGEX = Regex("""^[a-z]{2,}-[a-z]+-[0-9]+$""")
