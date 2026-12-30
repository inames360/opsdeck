package com.opsdeck.app.ui.config

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.filled.RestartAlt
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.components.SettingsGroup
import com.opsdeck.app.model.AppContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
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
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.ErrorBoundaryController
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.theme.AppColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Key and password used for every node, and which host keys are trusted. */
@Composable
internal fun SshSignInPage(
    securityPrefs: SecurityPreferences,
    onCfTokenChange: (String) -> Unit,
    onCfZoneIdChange: (String) -> Unit,
    errorBoundary: ErrorBoundaryController,
    onCredentialsSaved: () -> Unit,
    onUnsavedChange: (Boolean) -> Unit = {},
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
    var saved by remember { mutableStateOf(Triple(sshKeyInput, sshPasswordInput, sshPassphraseInput)) }
    val hasUnsaved = saved != Triple(sshKeyInput, sshPasswordInput, sshPassphraseInput)
    val hasStoredSignIn = saved.toList().any { it.isNotBlank() }
    var confirmRemoveSignIn by remember { mutableStateOf(false) }
    if (confirmRemoveSignIn) {
        ConfirmActionDialog(
            title = "Remove the saved SSH sign-in?",
            message = "The key and the password are deleted from this phone, and open SSH sessions close. Nodes with a sign-in of their own keep it.",
            confirmLabel = "Remove",
            onConfirm = {
                try {
                    securityPrefs.clearCredentials()
                    sshKeyInput = ""
                    sshPasswordInput = ""
                    sshPassphraseInput = ""
                    saved = Triple("", "", "")
                    sshSession.loadIdentity(context)
                    errorBoundary.clear()
                    messenger.notify(context, "Sign-in removed", FeedbackLevel.SUCCESS)
                    onCredentialsSaved()
                } catch (e: Exception) {
                    errorBoundary.reportError(e)
                }
            },
            onDismiss = { confirmRemoveSignIn = false }
        )
    }
    LaunchedEffect(hasUnsaved) { onUnsavedChange(hasUnsaved) }
    LaunchedEffect(restoreVersion) {
        if (restoreVersion > 0) {
            strictHostKeyChecking = securityPrefs.strictHostKeyChecking
            knownHostsList = securityPrefs.getKnownHostEntries()
            sshKeyInput = securityPrefs.sshPrivateKey
            sshPasswordInput = securityPrefs.sshPassword
            sshPassphraseInput = securityPrefs.sshKeyPassphrase
            saved = Triple(sshKeyInput, sshPasswordInput, sshPassphraseInput)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        KeystoreWarning()
        SettingsGroup(title = "Key and password") {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Used for every node that has no sign-in of its own. Stored encrypted on this phone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
                OutlinedTextField(
                    value = sshKeyInput,
                    onValueChange = { sshKeyInput = it },
                    modifier = Modifier.fillMaxWidth().height(130.dp),
                    label = { Text("Private key") },
                    placeholder = { Text("Paste an OpenSSH or PEM key") },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                )
                SecretField("Key passphrase (optional)", sshPassphraseInput, { sshPassphraseInput = it })
                SecretField("Password (if you use no key)", sshPasswordInput, { sshPasswordInput = it })
                Button(
                    onClick = {
                        if (SecurityPreferences.isSecretWriteBlocked) {
                            messenger.notify(context, KEYSTORE_BLOCKED_MESSAGE, FeedbackLevel.ERROR)
                            return@Button
                        }
                        if (sshKeyInput.isBlank() && sshPasswordInput.isBlank()) {
                            confirmRemoveSignIn = true
                            return@Button
                        }
                        try {
                            sshSession.saveCredentials(context = context, privateKey = sshKeyInput, password = sshPasswordInput, passphrase = sshPassphraseInput)
                            saved = Triple(sshKeyInput, sshPasswordInput, sshPassphraseInput)
                            errorBoundary.clear()
                            messenger.notify(context, "Sign-in saved", FeedbackLevel.SUCCESS)
                            onCredentialsSaved()
                        } catch (e: Exception) {
                            errorBoundary.reportError(e)
                            messenger.notify(context, e.localizedMessage ?: "This is not a valid SSH key", FeedbackLevel.ERROR)
                        }
                    },
                    enabled = sshKeyInput.isNotBlank() || sshPasswordInput.isNotBlank() || hasStoredSignIn,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("Save") }
            }
        }
        SettingsGroup(title = "Safety") {
            SwitchRow(
                title = "Only connect to known hosts",
                subtitle = "Off: a new node is trusted the first time, and blocked if its key ever changes. On: its key must be listed here first.",
                checked = strictHostKeyChecking,
                onCheckedChange = {
                    strictHostKeyChecking = it
                    securityPrefs.strictHostKeyChecking = it
                    scope.launch(Dispatchers.IO) {
                        runCatching { sshSession.loadIdentity(appContext) }
                        sshSession.disconnectAll("strict_host_key_changed")
                    }
                },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            if (strictHostKeyChecking || knownHostsList.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Known host keys (${knownHostsList.size})",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = AppColors.textPrimary
                    )
                    if (knownHostsList.isEmpty()) {
                        Text(
                            text = "None yet. With this switch on you can only connect to a node after adding its key here.",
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
                            label = { Text("Add a known_hosts line", fontSize = 12.sp, color = AppColors.textMuted) },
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
        }
        if (builtInCredentials.hasAny) {
            // Only offered when this build ships built-in credentials (private flavor); never wipes credentials silently
            SettingsGroup(title = "Built-in sign-in") {
                NavRow(
                    title = "Restore built-in credentials",
                    hint = "SSH key, password and Cloudflare settings of this build",
                    icon = Icons.Default.RestartAlt,
                    onClick = { confirmRestoreDefaults = true }
                )
            }
        }
    }

    if (confirmRestoreDefaults) com.opsdeck.app.ui.components.AlertDialog(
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
                saved = Triple(sshKeyInput, sshPasswordInput, sshPassphraseInput)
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
}

private const val KEYSTORE_BLOCKED_MESSAGE = "Not saved: the secure storage of this phone is not available. Unlock the phone and restart OpsDeck."

@Composable
private fun KeystoreWarning() {
    if (!SecurityPreferences.isPlaintextFallbackActive) return
    Text(
        text = if (SecurityPreferences.isSecretWriteBlocked) {
            "The secure storage of this phone (Android Keystore) is not available, so keys and passwords cannot be saved. Unlock the phone and restart OpsDeck."
        } else {
            "The secure storage of this phone (Android Keystore) is not available. Settings are kept in the private storage of the app without extra encryption."
        },
        style = MaterialTheme.typography.bodySmall,
        color = AppColors.warning
    )
}

/** A single-line secret, hidden until the eye is tapped. */
@Composable
internal fun SecretField(label: String, value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var isVisible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(label) },
        visualTransformation = if (isVisible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { isVisible = !isVisible }) {
                Icon(
                    imageVector = if (isVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (isVisible) "Hide $label" else "Show $label",
                    tint = AppColors.textSecondary
                )
            }
        }
    )
}

/** What the DNS checks need to compare and correct the records of the nodes. */
@Composable
internal fun CloudflarePage(
    securityPrefs: SecurityPreferences,
    token: String,
    onTokenChange: (String) -> Unit,
    zoneId: String,
    onZoneIdChange: (String) -> Unit,
    onSaved: () -> Unit,
    onUnsavedChange: (Boolean) -> Unit = {}
) {
    var saved by remember { mutableStateOf(securityPrefs.cloudflareApiToken to securityPrefs.cloudflareZoneId) }
    val hasUnsaved = saved != (token to zoneId)
    LaunchedEffect(hasUnsaved) { onUnsavedChange(hasUnsaved) }
    val context = LocalContext.current
    val messenger = LocalAppMessenger.current
    val domain = remember { com.opsdeck.app.config.AppCatalog.current.dnsDomain }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        KeystoreWarning()
        SettingsGroup(title = domain.ifBlank { "Your domain" }) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "With a token and the Zone ID OpsDeck can correct the DNS record of a node when its IP changes. Without them it only compares.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
                SecretField("API token", token, onTokenChange)
                SecretField("Zone ID", zoneId, onZoneIdChange)
                Button(
                    onClick = {
                        if (SecurityPreferences.isSecretWriteBlocked && token.isNotBlank()) {
                            messenger.notify(context, KEYSTORE_BLOCKED_MESSAGE, FeedbackLevel.ERROR)
                            return@Button
                        }
                        // The store trims, so the fields show the same: a pasted space is no unsaved change
                        val cleanToken = token.trim()
                        val cleanZoneId = zoneId.trim()
                        securityPrefs.cloudflareApiToken = cleanToken
                        securityPrefs.cloudflareZoneId = cleanZoneId
                        onTokenChange(cleanToken)
                        onZoneIdChange(cleanZoneId)
                        saved = cleanToken to cleanZoneId
                        if (token.isBlank() != zoneId.isBlank()) {
                            messenger.notify(context, if (zoneId.isBlank()) "Saved. The Zone ID is still missing" else "Saved. The API token is still missing", FeedbackLevel.WARNING)
                        } else {
                            messenger.notify(context, "Cloudflare settings saved", FeedbackLevel.SUCCESS)
                        }
                        onSaved()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("Save") }
            }
        }
    }
}
