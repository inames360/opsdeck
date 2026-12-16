package com.opsdeck.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import kotlinx.coroutines.launch

/**
 * Interactive Tailscale ACL & `derpMap` HuJSON policy manager sheet.
 * Fetches the live policy from Tailscale API v2, previews detected `derpMap` entries,
 * validates changes via `/acl/validate`, and saves with `If-Match` ETag conflict protection.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TailscaleAclSheet(
    onDismiss: () -> Unit,
    aclViewModel: TailscaleAclViewModel = viewModel()
) {
    val context = LocalContext.current
    val messenger = LocalAppMessenger.current
    val scope = rememberCoroutineScope()
    // Block swipe/scrim dismissal while a request runs; ignoring onDismissRequest alone left an invisible sheet behind
    val busyGate = remember { booleanArrayOf(false) }
    // Unsaved HuJSON edits are never dropped silently: closing or reloading asks first
    val dirtyGate = remember { booleanArrayOf(false) }
    var pendingDiscard by remember { mutableStateOf<(() -> Unit)?>(null) }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target ->
            when {
                target != androidx.compose.material3.SheetValue.Hidden -> true
                busyGate[0] -> false
                dirtyGate[0] -> {
                    pendingDiscard = onDismiss
                    false
                }
                else -> true
            }
        }
    )
    val settings = remember(context) {
        AppContainer.get(context).securityPreferences.loadTailscaleApiSettings()
    }

    val uiState by aclViewModel.uiState.collectAsStateWithLifecycle()
    val policyText = uiState.policyText
    val derpEntries = uiState.derpEntries
    val isBusy = uiState.isBusy
    val statusBanner = uiState.statusBanner
    val hasUnsavedChanges = uiState.hasUnsavedChanges

    fun loadPolicy() {
        aclViewModel.loadPolicy(settings)
    }

    fun validateCurrentPolicy() {
        aclViewModel.validateCurrentPolicy(settings)
    }

    fun saveCurrentPolicy() {
        aclViewModel.saveCurrentPolicy(settings) {
            messenger.notify(context, "Tailscale ACL saved", FeedbackLevel.SUCCESS)
        }
    }

    LaunchedEffect(settings.isConfigured) {
        if (settings.isConfigured) {
            loadPolicy()
        }
    }

    busyGate[0] = isBusy
    dirtyGate[0] = hasUnsavedChanges
    fun discardGuarded(action: () -> Unit) {
        if (hasUnsavedChanges) pendingDiscard = action else action()
    }
    pendingDiscard?.let { action ->
        ConfirmActionDialog(
            title = "Discard ACL changes?",
            message = "Your edits to the policy have not been saved to Tailscale.",
            confirmLabel = "Discard",
            onConfirm = {
                pendingDiscard = null
                action()
            },
            onDismiss = {
                // Cancel keeps the edits; bring the sheet back if a swipe or back press had started hiding it
                if (pendingDiscard != null) {
                    pendingDiscard = null
                    if (!sheetState.isVisible) scope.launch { sheetState.show() }
                }
            }
        )
    }
    ModalBottomSheet(
        onDismissRequest = { if (!isBusy) discardGuarded(onDismiss) },
        sheetState = sheetState,
        containerColor = AppColors.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.lg)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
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
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = null,
                        tint = AppColors.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "Tailscale ACL & derpMap",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = AppColors.textPrimary
                        )
                        Text(
                            text = "Tailnet: ${settings.effectiveTailnet} • ${settings.authModeLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textSecondary
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    StatusChip(
                        text = when {
                            !settings.isConfigured -> "No Key"
                            hasUnsavedChanges -> "Modified"
                            isBusy && uiState.originalText.isBlank() -> "Loading"
                            // A failed or pending load leaves both texts empty; that is not "Synced"
                            uiState.originalText.isBlank() -> "Not loaded"
                            else -> "Synced"
                        },
                        level = when {
                            !settings.isConfigured -> StatusLevel.WARNING
                            hasUnsavedChanges -> StatusLevel.WARNING
                            uiState.originalText.isBlank() -> StatusLevel.UNKNOWN
                            else -> StatusLevel.OK
                        }
                    )
                    IconButton(onClick = { if (!isBusy) discardGuarded(onDismiss) }) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = AppColors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (!settings.isConfigured) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AppColors.warning.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, AppColors.warning.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Configure Tailscale API in Settings",
                            style = MaterialTheme.typography.labelLarge,
                            color = AppColors.textPrimary
                        )
                        Text(
                            text = "Add a Tailscale OAuth Client (with policy_file scope) or API token under Settings -> Tailscale ACL & DERP API to edit your policy here, or open the Tailscale Admin Console directly.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textSecondary
                        )
                        FilledTonalButton(
                            onClick = { openTailscaleAdminAcls(context) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Open Tailscale Admin ACLs")
                        }
                    }
                }
            } else {
                // Detected derpMap summary strip
                if (derpEntries.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Detected derpMap Nodes (${derpEntries.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = AppColors.textSecondary
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            derpEntries.forEach { entry ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = AppColors.surfaceVariant,
                                    border = BorderStroke(1.dp, AppColors.outline)
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                                        Text(
                                            text = entry.hostName.ifBlank { entry.name.ifBlank { "DERP" } },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = AppColors.textPrimary
                                        )
                                        Text(
                                            text = if (entry.ipv4.isNotBlank()) "IPv4: ${entry.ipv4}" else "IPv4: DNS-only",
                                            style = AppTextStyles.mono.copy(fontSize = 11.sp),
                                            color = AppColors.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                statusBanner?.let { (ok, msg) ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = (if (ok) AppColors.success else AppColors.danger).copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, (if (ok) AppColors.success else AppColors.danger).copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (ok) Icons.Default.CheckCircle else Icons.Default.Error,
                                contentDescription = null,
                                tint = if (ok) AppColors.success else AppColors.danger,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.textPrimary
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = policyText,
                    onValueChange = { aclViewModel.updatePolicyText(it) },
                    label = { Text("Tailnet Policy File (HuJSON)") },
                    textStyle = AppTextStyles.mono.copy(fontSize = 11.5.sp),
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        capitalization = KeyboardCapitalization.None
                    ),
                    enabled = !isBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 240.dp, max = 380.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { discardGuarded { loadPolicy() } },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reload")
                    }
                    FilledTonalButton(
                        onClick = { validateCurrentPolicy() },
                        enabled = !isBusy && policyText.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Verified, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Validate")
                    }
                    Button(
                        onClick = { saveCurrentPolicy() },
                        enabled = !isBusy && policyText.isNotBlank() && hasUnsavedChanges,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(4.dp))
                        Text("Save")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Tailscale ACL", policyText))
                            messenger.notify(context, "Copied HuJSON policy", FeedbackLevel.INFO)
                        },
                        enabled = policyText.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy Policy")
                    }
                    OutlinedButton(
                        onClick = {
                            if (!openTailscaleAdminAcls(context)) {
                                messenger.notify(context, "No browser available to open Tailscale Web Console", FeedbackLevel.WARNING)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Web Console")
                    }
                }
            }
        }
    }
}

fun openTailscaleAdminAcls(context: Context): Boolean =
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, AppContainer.get(context).tailscaleAclGateway.adminAclsUrl.toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }.isSuccess
