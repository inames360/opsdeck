package com.opsdeck.app.ui.config

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.TailscaleAclClient
import com.opsdeck.app.model.TailscaleApiSettings
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.TailscaleAclSheet
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.theme.AppColors
import kotlinx.coroutines.launch

/**
 * Settings card for configuring Tailscale Control Plane API credentials
 * (OAuth Client with `policy_file` scope, or personal API Access Token)
 * to enable in-app ACL editing and automatic `derpMap` IPv4 updates during Re-IP.
 */
@Composable
fun ConfigTailscaleCard(reloadKey: Int = 0, onUnsavedChange: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val messenger = LocalAppMessenger.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { AppContainer.get(context).securityPreferences }

    var settings by remember(reloadKey) { mutableStateOf(prefs.loadTailscaleApiSettings()) }
    var useOAuthTab by remember(reloadKey) { mutableStateOf(!settings.isApiKeyConfigured || settings.isOAuthConfigured) }

    var tailnetInput by remember(settings) { mutableStateOf(settings.tailnet) }
    var clientIdInput by remember(settings) { mutableStateOf(settings.oauthClientId) }
    var clientSecretInput by remember(settings) { mutableStateOf(settings.oauthClientSecret) }
    var apiKeyInput by remember(settings) { mutableStateOf(settings.apiKey) }
    val hasUnsaved = tailnetInput != settings.tailnet || clientIdInput != settings.oauthClientId ||
        clientSecretInput != settings.oauthClientSecret || apiKeyInput != settings.apiKey
    LaunchedEffect(hasUnsaved) { onUnsavedChange(hasUnsaved) }
    var showSecret by remember { mutableStateOf(false) }

    var isTesting by remember { mutableStateOf(false) }
    var testStatus by remember(reloadKey) { mutableStateOf<Pair<Boolean, String>?>(null) }
    var showAclEditor by remember { mutableStateOf(false) }

    fun buildCurrentSettings(): TailscaleApiSettings = if (useOAuthTab) {
        val hasOAuth = clientIdInput.isNotBlank() && clientSecretInput.isNotBlank()
        TailscaleApiSettings(
            tailnet = tailnetInput.trim().ifBlank { "-" },
            oauthClientId = clientIdInput.trim(),
            oauthClientSecret = clientSecretInput.trim(),
            apiKey = if (hasOAuth) "" else apiKeyInput.trim()
        )
    } else {
        val hasApi = apiKeyInput.isNotBlank()
        TailscaleApiSettings(
            tailnet = tailnetInput.trim().ifBlank { "-" },
            oauthClientId = if (hasApi) "" else clientIdInput.trim(),
            oauthClientSecret = if (hasApi) "" else clientSecretInput.trim(),
            apiKey = apiKeyInput.trim()
        )
    }

    fun save(updated: TailscaleApiSettings) {
        TailscaleAclClient.clearTokenCache()
        prefs.saveTailscaleApiSettings(updated)
        settings = updated
        testStatus = null
        messenger.notify(context, "Tailscale API settings saved", FeedbackLevel.SUCCESS)
    }

    var pendingReplacement by remember(reloadKey) { mutableStateOf<TailscaleApiSettings?>(null) }
    pendingReplacement?.let { updated ->
        val isTokenRemoved = settings.isApiKeyConfigured && !updated.isApiKeyConfigured
        ConfirmActionDialog(
            title = if (isTokenRemoved) "Replace the saved API token?" else "Replace the saved OAuth client?",
            message = if (isTokenRemoved) {
                "Only one kind of sign-in is kept. Saving the OAuth client removes the API token from this phone."
            } else {
                "Only one kind of sign-in is kept. Saving the API token removes the client ID and secret from this phone. Tailscale does not show a client secret again."
            },
            confirmLabel = "Replace",
            onConfirm = { save(updated) },
            onDismiss = { pendingReplacement = null }
        )
    }

    AppCard {
        Text(
            text = "Lets you edit the access rules (ACL) of your Tailscale network here, and updates the address of your own relays when a node gets a new IP.",
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary
        )

        Spacer(Modifier.height(10.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = useOAuthTab,
                onClick = { useOAuthTab = true },
                // "saved" is spelled out: a check icon here read as "selected", not "configured"
                label = { Text(if (settings.isOAuthConfigured) "OAuth client · saved" else "OAuth client (no expiry)") }
            )
            FilterChip(
                selected = !useOAuthTab,
                onClick = { useOAuthTab = false },
                label = { Text(if (settings.isApiKeyConfigured) "API token · saved" else "API token") }
            )
        }

        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = tailnetInput,
            onValueChange = { tailnetInput = it },
            label = { Text("Tailnet") },
            supportingText = { Text("Leave - for your own network") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(6.dp))

        if (useOAuthTab) {
            OutlinedTextField(
                value = clientIdInput,
                onValueChange = { clientIdInput = it },
                label = { Text("Client ID") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = clientSecretInput,
                onValueChange = { clientSecretInput = it },
                label = { Text("Client secret") },
                supportingText = { Text("Tailscale admin page > Settings > Trust credentials, scope policy_file") },
                singleLine = true,
                visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showSecret = !showSecret }) {
                        Icon(
                            imageVector = if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "Toggle secret visibility"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            OutlinedTextField(
                value = apiKeyInput,
                onValueChange = { apiKeyInput = it },
                label = { Text("API token (tskey-api-…)") },
                supportingText = { Text("Tailscale admin page > Settings > Keys. Expires after 90 days at most.") },
                singleLine = true,
                visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showSecret = !showSecret }) {
                        Icon(
                            imageVector = if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "Toggle token visibility"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }

        testStatus?.let { (ok, msg) ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = if (ok) AppColors.success else AppColors.danger
            )
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    if (com.opsdeck.app.model.SecurityPreferences.isSecretWriteBlocked) {
                        messenger.notify(
                            context,
                            "Not saved: the secure storage of this phone is not available",
                            FeedbackLevel.ERROR
                        )
                        return@Button
                    }
                    val updated = buildCurrentSettings()
                    val validationError = validateTailscaleSettingsInput(updated, useOAuthTab)
                    if (validationError != null) {
                        testStatus = false to validationError
                        messenger.notify(context, validationError, FeedbackLevel.WARNING)
                        return@Button
                    }
                    if (removesOtherTailscaleSignIn(settings, updated, useOAuthTab)) pendingReplacement = updated else save(updated)
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Save")
            }
            OutlinedButton(
                onClick = {
                    if (isTesting) return@OutlinedButton
                    val candidate = buildCurrentSettings()
                    if (!candidate.isConfigured) {
                        testStatus = false to "Enter a client ID and secret, or a token."
                        return@OutlinedButton
                    }
                    // A test only looks: the typed values are stored by Save
                    val saveHint = if (hasUnsaved) " Tap Save to keep this sign-in." else ""
                    TailscaleAclClient.clearTokenCache()
                    isTesting = true
                    testStatus = null
                    scope.launch {
                        try {
                            val res = TailscaleAclClient.fetchPolicy(candidate)
                            res.onSuccess { doc ->
                                testStatus = true to "Connected. The rules have ${doc.hujson.lines().size} lines and ${doc.derpEntries.size} relays of your own.$saveHint"
                            }.onFailure { err ->
                                testStatus = false to (err.localizedMessage ?: "Connection test failed.")
                            }
                        } finally {
                            isTesting = false
                        }
                    }
                },
                enabled = !isTesting,
                modifier = Modifier.weight(1f)
            ) {
                if (isTesting) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                }
                Text("Test")
            }
        }

        Spacer(Modifier.height(8.dp))

        FilledTonalButton(
            onClick = { showAclEditor = true },
            enabled = settings.isConfigured,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.EditNote, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Edit access rules")
        }
        if (!settings.isConfigured) {
            Text(
                text = "Save a client or token first.",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textMuted
            )
        }
    }

    if (showAclEditor) {
        TailscaleAclSheet(onDismiss = { showAclEditor = false })
    }
}

/** Saving one kind of sign-in drops the other. True when that one is stored, so the user has to be asked. */
internal fun removesOtherTailscaleSignIn(
    saved: TailscaleApiSettings,
    updated: TailscaleApiSettings,
    useOAuthTab: Boolean
): Boolean = if (useOAuthTab) {
    saved.isApiKeyConfigured && !updated.isApiKeyConfigured
} else {
    saved.isOAuthConfigured && !updated.isOAuthConfigured
}

internal fun validateTailscaleSettingsInput(
    settings: TailscaleApiSettings,
    useOAuthTab: Boolean
): String? {
    val tailnet = settings.tailnet.trim()
    if (tailnet.any { it.isWhitespace() || it.isISOControl() }) {
        return "Tailnet ID cannot contain spaces or control characters"
    }
    if (useOAuthTab) {
        val hasId = settings.oauthClientId.isNotBlank()
        val hasSecret = settings.oauthClientSecret.isNotBlank()
        if (hasId != hasSecret) {
            return "Enter both OAuth Client ID and Client Secret"
        }
    }
    return null
}
