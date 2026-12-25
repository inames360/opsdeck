package com.opsdeck.app.ui.config

import com.opsdeck.app.model.AppContainer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.TofuHostKeyRepository
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.ErrorBoundaryController
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.theme.AppColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
fun ConfigSshCredentialsCard(
    securityPrefs: SecurityPreferences,
    cfTokenInput: String,
    onCfTokenChange: (String) -> Unit,
    cfZoneIdInput: String,
    onCfZoneIdChange: (String) -> Unit,
    isTokenMasked: Boolean,
    onToggleTokenMask: () -> Unit,
    isZoneMasked: Boolean,
    onToggleZoneMask: () -> Unit,
    errorBoundary: ErrorBoundaryController,
    onCredentialsSaved: () -> Unit,
    restoreVersion: Int = 0
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext ?: context }
    val sshSession = remember(context) { AppContainer.get(context).sshSession }
    val scope = rememberCoroutineScope()
    val messenger = LocalAppMessenger.current

    var strictHostKeyChecking by rememberSaveable { mutableStateOf(securityPrefs.strictHostKeyChecking) }
    var knownHostsList by remember { mutableStateOf(securityPrefs.getKnownHostEntries()) }
    var pendingKnownHostRemoval by remember { mutableStateOf<String?>(null) }
    pendingKnownHostRemoval?.let { entry ->
        val host = TofuHostKeyRepository.parseKnownHostLine(entry)?.first ?: entry.substringBefore(' ')
        ConfirmActionDialog(
            title = "Remove host key for $host?",
            message = "Open SSH sessions close. The next connection to $host has to verify its key again.",
            confirmLabel = "Remove",
            onConfirm = {
                securityPrefs.removeKnownHostEntry(entry)
                knownHostsList = securityPrefs.getKnownHostEntries()
                scope.launch(Dispatchers.IO) {
                    runCatching { sshSession.loadIdentity(appContext) }
                    sshSession.disconnectAll("known_hosts_removed")
                }
            },
            onDismiss = { pendingKnownHostRemoval = null }
        )
    }
    var newKnownHostInput by rememberSaveable { mutableStateOf("") }
    var sshKeyInput by remember { mutableStateOf(securityPrefs.sshPrivateKey) }
    val builtInCredentials = remember { com.opsdeck.app.config.BuiltInSeed.defaultCredentials() }
    var confirmRestoreDefaults by remember { mutableStateOf(false) }
    var sshPasswordInput by remember { mutableStateOf(securityPrefs.sshPassword) }
    var sshPassphraseInput by remember { mutableStateOf(securityPrefs.sshKeyPassphrase) }
    LaunchedEffect(restoreVersion) {
        if (restoreVersion > 0) {
            strictHostKeyChecking = securityPrefs.strictHostKeyChecking
            knownHostsList = securityPrefs.getKnownHostEntries()
            sshKeyInput = securityPrefs.sshPrivateKey
            sshPasswordInput = securityPrefs.sshPassword
            sshPassphraseInput = securityPrefs.sshKeyPassphrase
        }
    }
    var showPassword by remember { mutableStateOf(false) }
    var showPassphrase by remember { mutableStateOf(false) }

    AppCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(0.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(imageVector = Icons.Default.Key, contentDescription = null, tint = AppColors.success, modifier = Modifier.size(18.dp))
                    Text(
                        text = "SSH authentication & private key",
                        style = MaterialTheme.typography.titleMedium,
                        color = AppColors.textPrimary
                    )
                }
            }

            Text(
                text = "Stored encrypted on this device. Paste a private key and/or an account password; an optional key passphrase can be added below.",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary
            )

            if (SecurityPreferences.isPlaintextFallbackActive) {
                val warningText = if (SecurityPreferences.isSecretWriteBlocked) {
                    "Android Keystore is unavailable on this device. Saving new SSH keys or API tokens is blocked to prevent plaintext storage. Unlock the device and restart OpsDeck to retry."
                } else {
                    "Warning: Android Keystore failed to initialize on this device; preferences fell back to private local storage."
                }
                Text(
                    text = warningText,
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.warning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(AppColors.background, shape = RoundedCornerShape(8.dp))
                        .padding(10.dp)
                )
            }

            OutlinedTextField(
                value = sshKeyInput,
                onValueChange = { sshKeyInput = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(130.dp),
                label = { Text("SSH Private Key (OpenSSH Ed25519 / RSA PEM)", color = AppColors.textMuted) },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = sshPasswordInput,
                    onValueChange = { sshPasswordInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("SSH Password (Optional)", fontSize = 12.sp, color = AppColors.textMuted) },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle Password",
                                tint = AppColors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                )

                OutlinedTextField(
                    value = sshPassphraseInput,
                    onValueChange = { sshPassphraseInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("Key Passphrase (Optional)", fontSize = 12.sp, color = AppColors.textMuted) },
                    visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassphrase = !showPassphrase }) {
                            Icon(
                                imageVector = if (showPassphrase) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle Passphrase",
                                tint = AppColors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                )
            }

            SettingSwitchRow(
                title = "Strict host key verification",
                subtitle = "Trust-On-First-Use (TOFU) automatically pins new server keys and blocks changed keys; enable strict mode to reject unknown hosts",
                checked = strictHostKeyChecking,
                onCheckedChange = {
                    strictHostKeyChecking = it
                    securityPrefs.strictHostKeyChecking = it
                    scope.launch(Dispatchers.IO) {
                        runCatching { sshSession.loadIdentity(appContext) }
                        sshSession.disconnectAll("strict_host_key_changed")
                    }
                }
            )

            if (strictHostKeyChecking || knownHostsList.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(AppColors.background, shape = RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Known SSH Host Keys (${knownHostsList.size})",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = AppColors.textPrimary
                    )
                    if (knownHostsList.isEmpty()) {
                        Text(
                            text = "No host keys pinned yet. Add an OpenSSH known_hosts line (e.g. [100.64.0.1]:2222 ssh-ed25519 AAAA...) before connecting with strict verification.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.warning
                        )
                    } else {
                        knownHostsList.forEach { entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                val parsedKh = TofuHostKeyRepository.parseKnownHostLine(entry)
                                Text(
                                    text = if (parsedKh != null) "${parsedKh.first} · ${parsedKh.second}" else entry,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = AppColors.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { pendingKnownHostRemoval = entry }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove host key for ${parsedKh?.first ?: entry.substringBefore(' ')}",
                                        tint = AppColors.danger,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = newKnownHostInput,
                            onValueChange = { newKnownHostInput = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text("Add known_hosts entry", fontSize = 12.sp, color = AppColors.textMuted) },
                            placeholder = { Text("[host]:2222 ssh-ed25519 AAAA...", fontSize = 12.sp) }
                        )
                        OutlinedButton(
                            onClick = {
                                val trimmed = newKnownHostInput.trim()
                                if (!TofuHostKeyRepository.isValidKnownHostLine(trimmed)) {
                                    messenger.notify(
                                        context,
                                        "Invalid known_hosts line (expected: [host]:port ssh-ed25519 AAAA...)",
                                        FeedbackLevel.WARNING
                                    )
                                } else {
                                    securityPrefs.addKnownHostEntry(trimmed)
                                    knownHostsList = securityPrefs.getKnownHostEntries()
                                    newKnownHostInput = ""
                                    scope.launch(Dispatchers.IO) {
                                        runCatching { sshSession.loadIdentity(appContext) }
                                        sshSession.disconnectAll("known_hosts_added")
                                    }
                                    messenger.notify(context, "Added SSH known_hosts entry", FeedbackLevel.SUCCESS)
                                }
                            },
                            enabled = newKnownHostInput.isNotBlank()
                        ) {
                            Text("Add")
                        }
                    }
                }
            }

            OutlinedTextField(
                value = cfTokenInput,
                onValueChange = onCfTokenChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Cloudflare API Token", fontSize = 12.sp, color = AppColors.textMuted) },
                visualTransformation = if (isTokenMasked) PasswordVisualTransformation() else VisualTransformation.None,
                trailingIcon = {
                    IconButton(onClick = onToggleTokenMask) {
                        Icon(
                            imageVector = if (isTokenMasked) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                            contentDescription = "Toggle Token Mask",
                            tint = AppColors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            )

            OutlinedTextField(
                value = cfZoneIdInput,
                onValueChange = onCfZoneIdChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Cloudflare Zone ID", fontSize = 12.sp, color = AppColors.textMuted) },
                visualTransformation = if (isZoneMasked) PasswordVisualTransformation() else VisualTransformation.None,
                trailingIcon = {
                    IconButton(onClick = onToggleZoneMask) {
                        Icon(
                            imageVector = if (isZoneMasked) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                            contentDescription = "Toggle Zone ID Mask",
                            tint = AppColors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Only offered when this build ships built-in credentials (private flavor); never wipes credentials silently
                if (builtInCredentials.hasAny) OutlinedButton(
                    onClick = { confirmRestoreDefaults = true },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Restore defaults", color = AppColors.textPrimary, fontSize = 12.sp)
                }
                if (confirmRestoreDefaults) androidx.compose.material3.AlertDialog(
                    onDismissRequest = { confirmRestoreDefaults = false },
                    title = { Text("Restore built-in credentials?") },
                    text = { Text("Replaces the global SSH key, password and Cloudflare settings with the ones bundled in this build, turns off strict host key checking and closes open SSH sessions.") },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmRestoreDefaults = false }) { Text("Cancel") } },
                    confirmButton = { androidx.compose.material3.TextButton(onClick = {
                        confirmRestoreDefaults = false
                        val builtIn = builtInCredentials
                        sshKeyInput = builtIn.sshPrivateKey
                        sshPasswordInput = builtIn.sshPassword
                        sshPassphraseInput = ""
                        strictHostKeyChecking = false
                        onCfTokenChange(builtIn.cloudflareToken)
                        onCfZoneIdChange(builtIn.cloudflareZoneId)
                        try {
                            securityPrefs.strictHostKeyChecking = false
                            sshSession.saveCredentials(context, sshKeyInput, sshPasswordInput, "")
                            sshSession.loadIdentity(context)
                            scope.launch(Dispatchers.IO) {
                                sshSession.disconnectAll("restore_defaults")
                            }
                            securityPrefs.cloudflareApiToken = builtIn.cloudflareToken
                            securityPrefs.cloudflareZoneId = builtIn.cloudflareZoneId
                            errorBoundary.clear()
                            messenger.notify(context, "Default SSH key and Cloudflare settings restored", FeedbackLevel.SUCCESS)
                            onCredentialsSaved()
                        } catch (e: Exception) {
                            errorBoundary.reportError(e)
                        }
                    }) { Text("Restore") } }
                )

                Button(
                    onClick = {
                        val hasSecretPayload = sshKeyInput.isNotBlank() || sshPasswordInput.isNotBlank() || cfTokenInput.isNotBlank()
                        if (SecurityPreferences.isSecretWriteBlocked && hasSecretPayload) {
                            messenger.notify(
                                context,
                                "Cannot save credentials while Android Keystore is unavailable — unlock device and restart OpsDeck",
                                FeedbackLevel.ERROR
                            )
                            return@Button
                        }
                        try {
                            // Cloudflare / strict-mode settings can be saved without any SSH credential
                            if (sshKeyInput.isNotBlank() || sshPasswordInput.isNotBlank()) {
                                sshSession.saveCredentials(
                                    context = context,
                                    privateKey = sshKeyInput,
                                    password = sshPasswordInput,
                                    passphrase = sshPassphraseInput
                                )
                            }
                            securityPrefs.cloudflareApiToken = cfTokenInput
                            securityPrefs.cloudflareZoneId = cfZoneIdInput
                            securityPrefs.strictHostKeyChecking = strictHostKeyChecking
                            errorBoundary.clear()
                            messenger.notify(context, "Configuration saved", FeedbackLevel.SUCCESS)
                            onCredentialsSaved()
                        } catch (e: Exception) {
                            errorBoundary.reportError(e)
                            messenger.notify(context, e.localizedMessage ?: "Invalid SSH key", FeedbackLevel.ERROR)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.primary, contentColor = AppColors.onStatus),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Save settings", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }
    }
}
