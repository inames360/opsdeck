package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles

/**
 * A key or password of the user. The [saved] one can be replaced or removed, but it is not shown again: whoever holds
 * the open phone could copy it. [value] is what the page would save now.
 *
 * A key has several [lines] and is readable while it is typed or pasted. A password is hidden until the eye is tapped.
 */
@Composable
internal fun SavedSecretField(
    label: String,
    saved: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    hint: String? = null,
    lines: IntRange = 1..1
) {
    var isReplacing by remember(saved) { mutableStateOf(false) }
    val hasSaved = saved.isNotBlank()
    val isUntouched = value == saved
    if (!hasSaved || isReplacing || (!isUntouched && value.isNotEmpty())) {
        Column(modifier.fillMaxWidth()) {
            SecretInput(
                label = label,
                value = if (hasSaved && isUntouched) "" else value,
                onValueChange = { typed ->
                    isReplacing = hasSaved && typed != saved
                    // An empty field is no wish to remove it: there is a button for that
                    onValueChange(if (hasSaved && typed.isEmpty()) saved else typed)
                },
                placeholder = placeholder,
                hint = hint,
                lines = lines
            )
            if (hasSaved) {
                TextButton(onClick = {
                    isReplacing = false
                    onValueChange(saved)
                }) { Text("Keep the saved one") }
            }
        }
    } else {
        SavedSecretRow(
            label = label,
            isRemoved = !isUntouched,
            onReplace = { isReplacing = true },
            onRemove = { onValueChange("") },
            onUndo = { onValueChange(saved) },
            modifier = modifier
        )
    }
}

@Composable
private fun SavedSecretRow(
    label: String,
    isRemoved: Boolean,
    onReplace: () -> Unit,
    onRemove: () -> Unit,
    onUndo: () -> Unit,
    modifier: Modifier
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Key, contentDescription = null, tint = AppColors.textSecondary, modifier = Modifier.size(20.dp))
        Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
            Text(
                text = if (isRemoved) "Removed when you save" else "Saved",
                style = MaterialTheme.typography.bodySmall,
                color = if (isRemoved) AppColors.warning else AppColors.textSecondary
            )
        }
        if (isRemoved) {
            TextButton(onClick = onUndo, modifier = Modifier.semantics { contentDescription = "Keep $label" }) { Text("Undo") }
        } else {
            TextButton(onClick = onReplace, modifier = Modifier.semantics { contentDescription = "Replace $label" }) { Text("Replace") }
            TextButton(onClick = onRemove, modifier = Modifier.semantics { contentDescription = "Remove $label" }) {
                Text("Remove", color = AppColors.danger)
            }
        }
    }
}

@Composable
private fun SecretInput(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String?,
    hint: String?,
    lines: IntRange
) {
    if (lines.last == 1) {
        SecretField(label, value, onValueChange, hint = hint)
        return
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = hint?.let { { Text(it) } },
        minLines = lines.first,
        maxLines = lines.last,
        textStyle = AppTextStyles.mono
    )
}

/** A single-line secret, hidden until the eye is tapped. */
@Composable
internal fun SecretField(label: String, value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String? = null) {
    var isVisible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(label) },
        supportingText = hint?.let { { Text(it) } },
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
