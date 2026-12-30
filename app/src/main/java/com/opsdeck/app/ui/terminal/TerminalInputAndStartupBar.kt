package com.opsdeck.app.ui.terminal

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.VisibilityOff
import com.opsdeck.app.ui.components.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.domain.HostStartupCommandPolicy
import com.opsdeck.app.ui.theme.AppColors

/** Shell input: no autocorrect or auto-capitals, which rewrite commands, flags and hostnames before they are sent. */
internal val TerminalKeyboardOptions = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Ascii
)

/** Escape sequence for an arrow key, or null for any other key. */
internal fun terminalArrowSequence(key: String, applicationCursorKeys: Boolean): String? {
    val final = when (key) {
        "↑" -> 'A'
        "↓" -> 'B'
        "→" -> 'C'
        "←" -> 'D'
        else -> return null
    }
    return "\u001B" + (if (applicationCursorKeys) "O" else "[") + final
}

/** Arrows go to the server (shell history, vim, htop) unless a command is being typed in the input row. */
internal fun arrowsGoToShell(isConnected: Boolean, commandInput: String): Boolean = isConnected && commandInput.isEmpty()

private val SECRET_PROMPT = Regex("""(password|passphrase|passcode|密碼|密码)[^:：]{0,80}[:：]$""", RegexOption.IGNORE_CASE)

/** True when the shell is waiting for a password, such as "[sudo] password for ops:". */
internal fun isSecretPrompt(cursorLine: String): Boolean = SECRET_PROMPT.containsMatchIn(cursorLine.trim())

/**
 * Keyboard accessory key strip and command prompt input row extracted from [ActionsScreen].
 */
@Composable
internal fun TerminalAccessoryAndCommandBar(
    isImeVisible: Boolean,
    isConnected: Boolean,
    commandInput: String,
    onCommandInputChange: (String) -> Unit,
    onSpecialKey: (String) -> Unit,
    onExecuteCommand: (String) -> Unit,
    secretInput: String? = null,
    onSecretInputChange: (String) -> Unit = {},
    onToggleSecret: () -> Unit = {},
    onSendSecret: () -> Unit = {}
) {
    val isSecret = secretInput != null
    val send = { if (isSecret) onSendSecret() else onExecuteCommand(commandInput) }
    AnimatedVisibility(
        visible = isImeVisible,
        enter = expandVertically(),
        exit = shrinkVertically()
    ) {
        val accessoryKeys = remember { listOf("ESC", "TAB", "↑", "↓", "←", "→", "CTRL+C", "CTRL+B", "CTRL+D", "CTRL+Z", "|", "/") }
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(accessoryKeys, key = { it }) { key ->
                // Control keys only reach a live shell; dim them instead of silently dropping the tap
                val keyEnabled = when {
                    key.startsWith("CTRL+") -> isConnected
                    key == "←" || key == "→" -> arrowsGoToShell(isConnected, commandInput)
                    else -> true
                }
                Surface(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .alpha(if (keyEnabled) 1f else 0.4f)
                        .clickable(enabled = keyEnabled, onClickLabel = "Send $key", role = Role.Button) { onSpecialKey(key) },
                    color = if (key == "CTRL+B") AppColors.primary.copy(alpha = 0.18f) else AppColors.surface,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = key,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 15.dp),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = if (key == "CTRL+B") AppColors.primary else AppColors.textPrimary
                    )
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$",
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            ),
            color = AppColors.primary,
            modifier = Modifier.padding(start = 4.dp, end = 2.dp)
        )

        OutlinedTextField(
            value = secretInput ?: commandInput,
            onValueChange = if (isSecret) onSecretInputChange else onCommandInputChange,
            modifier = Modifier.weight(1f),
            placeholder = {
                Text(
                    if (isSecret) "Password (hidden, not saved)" else if (isConnected) "Type a command" else "Command, or ssh user@host",
                    color = AppColors.textMuted
                )
            },
            singleLine = true,
            visualTransformation = if (isSecret) PasswordVisualTransformation() else VisualTransformation.None,
            trailingIcon = if (isConnected) {
                {
                    IconButton(onClick = onToggleSecret) {
                        Icon(
                            imageVector = if (isSecret) Icons.Default.VisibilityOff else Icons.Default.Key,
                            contentDescription = if (isSecret) "Back to command input" else "Type a password",
                            tint = if (isSecret) AppColors.warning else AppColors.textSecondary
                        )
                    }
                }
            } else null,
            keyboardOptions = TerminalKeyboardOptions.copy(
                keyboardType = if (isSecret) KeyboardType.Password else KeyboardType.Ascii,
                imeAction = ImeAction.Send
            ),
            keyboardActions = KeyboardActions(onSend = { send() }),
            shape = RoundedCornerShape(10.dp)
        )

        Button(
            onClick = { send() },
            // Offline, a blank Send does nothing; typed text still connects and runs
            enabled = isConnected || commandInput.isNotBlank(),
            colors = ButtonDefaults.buttonColors(
                containerColor = AppColors.primary,
                contentColor = AppColors.onStatus,
                disabledContainerColor = AppColors.surface,
                disabledContentColor = AppColors.textMuted
            ),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text("Send", fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * Per-host auto-run startup command editor dialog extracted from [ActionsScreen].
 */
@Composable
internal fun TerminalStartupCommandDialog(
    hostname: String,
    initialCommand: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var cmdDraft by remember(hostname) { mutableStateOf(initialCommand) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Startup command for $hostname") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Runs each time you tap Connect for this host. It does not run again when a lost connection comes back by itself. Leave it empty to run nothing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
                OutlinedTextField(
                    value = cmdDraft,
                    onValueChange = { cmdDraft = it.replace('\r', ' ').replace('\n', ' ') },
                    label = { Text("Startup command") },
                    placeholder = { Text(HostStartupCommandPolicy.DEFAULT_TMUX_ATTACH_COMMAND) },
                    singleLine = true,
                    keyboardOptions = TerminalKeyboardOptions,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(cmdDraft) }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
