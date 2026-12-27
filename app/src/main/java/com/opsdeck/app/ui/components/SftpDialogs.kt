package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.opsdeck.app.ui.theme.AppColors

@Composable
internal fun SftpDiscardEditsDialog(
    fileName: String,
    onConfirmDiscard: () -> Unit,
    onDismiss: () -> Unit
) {
    ConfirmActionDialog(
        title = "Discard unsaved edits?",
        message = "Your changes to $fileName haven't been saved yet.",
        confirmLabel = "Discard",
        destructive = true,
        onConfirm = onConfirmDiscard,
        onDismiss = onDismiss
    )
}

@Composable
internal fun SftpOverwriteDialog(
    fileName: String,
    remotePath: String,
    hostname: String,
    byteCount: Int,
    onConfirmOverwrite: () -> Unit,
    onDismiss: () -> Unit
) {
    ConfirmActionDialog(
        title = "Overwrite $fileName?",
        message = "This will overwrite $remotePath on $hostname ($byteCount bytes).",
        confirmLabel = "Overwrite",
        icon = Icons.Default.Save,
        destructive = true,
        onConfirm = onConfirmOverwrite,
        onDismiss = onDismiss
    )
}

@Composable
internal fun SftpNewFolderDialog(
    folderNameInput: String,
    onFolderNameChange: (String) -> Unit,
    onConfirmCreate: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val cleanName = folderNameInput.trim().trim('/')
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Default.CreateNewFolder, contentDescription = null, tint = AppColors.primary) },
        title = { Text("Create folder") },
        text = {
            OutlinedTextField(
                value = folderNameInput,
                onValueChange = onFolderNameChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Folder name") },
                placeholder = { Text("new-folder") }
            )
        },
        confirmButton = {
            Button(
                onClick = { if (cleanName.isNotEmpty()) onConfirmCreate(cleanName) },
                enabled = cleanName.isNotEmpty()
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun SftpRenameDialog(
    currentName: String,
    renameInput: String,
    onRenameInputChange: (String) -> Unit,
    onConfirmRename: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val cleanNew = renameInput.trim().trim('/')
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Default.Edit, contentDescription = null, tint = AppColors.primary) },
        title = { Text("Rename $currentName") },
        text = {
            OutlinedTextField(
                value = renameInput,
                onValueChange = onRenameInputChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("New name") }
            )
        },
        confirmButton = {
            Button(
                onClick = { if (cleanNew.isNotEmpty() && cleanNew != currentName) onConfirmRename(cleanNew) },
                enabled = cleanNew.isNotEmpty() && cleanNew != currentName
            ) {
                Text("Rename")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun SftpDeleteDialog(
    itemName: String,
    remotePath: String,
    hostname: String,
    isDirectory: Boolean,
    onConfirmDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    ConfirmActionDialog(
        title = "Delete $itemName?",
        message = if (isDirectory) {
            "Permanently delete the folder $remotePath and everything in it on $hostname? Files of other users are deleted too if this login can use sudo."
        } else {
            "Permanently delete $remotePath on $hostname?"
        },
        confirmLabel = "Delete",
        icon = Icons.Default.Delete,
        destructive = true,
        onConfirm = onConfirmDelete,
        onDismiss = onDismiss
    )
}
