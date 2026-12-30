package com.opsdeck.app.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFolderUpload
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import kotlinx.coroutines.launch

@Immutable
data class SftpFileItem(
    val name: String,
    val path: String,
    val size: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0L
)

private fun quickPathsFor(sshUser: String): List<String> = SftpPathHelper.quickPathsFor(sshUser)

// The listing is a LazyColumn inside the scrolling sheet, so it needs a bounded height. Every list state
// (skeleton, opening, empty, entries) uses the same height so the card doesn't jump while a folder loads.
private val FileListHeight = 360.dp

private val SkeletonNameWidths = listOf(0.45f, 0.6f, 0.35f, 0.55f, 0.4f, 0.5f)

private fun SftpFileItem.isParentEntry(): Boolean = isDirectory && name == SftpPathHelper.PARENT_ENTRY_NAME

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SftpExplorerSheet(
    node: FleetNode,
    onDismiss: () -> Unit,
    sftpViewModel: SftpExplorerViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val errorBoundary = rememberErrorBoundary()
    val uiState by sftpViewModel.uiState.collectAsStateWithLifecycle()

    val currentPath = uiState.currentPath
    val activeFileToEdit = uiState.activeFileToEdit
    val fileContent = uiState.fileContent
    val isLoading = uiState.isLoading
    val fileItems = uiState.fileItems
    val downloadingFile = uiState.downloadingFile
    val isSaving = uiState.isSaving
    val hasUnsavedEdits = uiState.hasUnsavedEdits

    var pendingDiscardAction by remember(node.hostname) { mutableStateOf<(() -> Unit)?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showSaveConfirm by remember(node.hostname) { mutableStateOf(false) }

    fun normalizePath(rawPath: String): String = SftpPathHelper.normalizePath(rawPath)

    fun loadDirectory(rawPath: String, keepBanner: Boolean = false) {
        sftpViewModel.loadDirectory(
            node = node,
            rawPath = rawPath,
            keepBanner = keepBanner,
            onError = { errorBoundary.reportError(it) },
            onClearError = { errorBoundary.clear() }
        )
    }

    fun retryDirectory() {
        sftpViewModel.clearNetworkWait(node)
        loadDirectory(currentPath)
    }

    fun openFileForEdit(item: SftpFileItem) {
        sftpViewModel.openFileForEdit(
            node = node,
            item = item,
            onError = { errorBoundary.reportError(it) },
            onMessage = { errorBoundary.reportMessage(it) },
            onClearError = { errorBoundary.clear() }
        )
    }

    fun navigateTo(rawPath: String) {
        sftpViewModel.navigateTo(
            node = node,
            rawPath = rawPath,
            onError = { errorBoundary.reportError(it) },
            onClearError = { errorBoundary.clear() }
        )
    }

    fun downloadFile(item: SftpFileItem) =
        sftpViewModel.downloadFile(node = node, item = item, onError = { errorBoundary.reportError(it) })

    fun shareDownload(item: SftpDownload) {
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", item.file
            )
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = context.contentResolver.getType(uri) ?: "application/octet-stream"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                clipData = android.content.ClipData.newRawUri(item.name, uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = android.content.Intent.createChooser(send, "Share ${item.name}").apply {
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (e: Exception) {
            com.opsdeck.app.model.SafeLog.d("SftpExplorerSheet", "shareDownload: ${e.javaClass.simpleName}")
            errorBoundary.reportMessage("No app is available to share ${item.name}. Use Save to phone.")
        }
    }

    fun saveActiveFile() {
        sftpViewModel.saveActiveFile(
            node = node,
            onSuccess = { errorBoundary.reportSuccess(it) },
            onMessage = { errorBoundary.reportMessage(it) },
            onError = { errorBoundary.reportError(it) },
            onClearError = { errorBoundary.clear() }
        )
    }

    val messenger = LocalAppMessenger.current
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderNameInput by remember { mutableStateOf("") }
    var itemToRename by remember { mutableStateOf<SftpFileItem?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var itemToDelete by remember { mutableStateOf<SftpFileItem?>(null) }

    fun upload(uri: android.net.Uri, replacing: SftpUploadConflict?) {
        sftpViewModel.uploadUri(
            node = node,
            uri = uri,
            replacing = replacing,
            onSuccess = { fileName, byteCount ->
                messenger.notify(context, "Uploaded $fileName (${byteCount / 1024} KB)", FeedbackLevel.SUCCESS)
            },
            onMessage = { errorBoundary.reportMessage(it) },
            onError = { errorBoundary.reportError(it) },
            onClearError = { errorBoundary.clear() }
        )
    }

    val uploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) upload(uri, null)
    }

    LaunchedEffect(node.hostname) {
        sftpViewModel.bindHost(
            node = node,
            onError = { errorBoundary.reportError(it) },
            onClearError = { errorBoundary.clear() }
        )
    }

    fun guardedLeaveEditor(action: () -> Unit) {
        if (hasUnsavedEdits) {
            pendingDiscardAction = action
        } else {
            action()
        }
    }

    // The view model outlives the sheet, so an editor left open would come back with the discarded text
    fun leaveSheet() = guardedLeaveEditor {
        sftpViewModel.leave()
        onDismiss()
    }

    AppBottomSheet(onDismiss = { leaveSheet() }, sheetState = sheetState) {
        SheetHeader(
            title = "Files · ${node.hostname}",
            onClose = { leaveSheet() },
            icon = Icons.Default.Folder,
            actions = {
                if (activeFileToEdit == null) {
                    IconButton(onClick = { uploadLauncher.launch("*/*") }, enabled = !isLoading) {
                        Icon(imageVector = Icons.Default.CloudUpload, contentDescription = "Upload file")
                    }
                    IconButton(
                        onClick = {
                            newFolderNameInput = ""
                            showNewFolderDialog = true
                        },
                        enabled = !isLoading
                    ) {
                        Icon(imageVector = Icons.Default.CreateNewFolder, contentDescription = "New folder")
                    }
                }
                // The listing sits behind the editor, so refreshing only makes sense while browsing
                IconButton(onClick = { retryDirectory() }, enabled = !isLoading && activeFileToEdit == null) {
                    Icon(imageVector = Icons.Default.Refresh, contentDescription = "Refresh folder")
                }
            }
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            // Tappable breadcrumb bar so climbing multiple directories takes 1 tap
            val breadcrumbSegments = remember(currentPath) {
                val parts = currentPath.split("/").filter { it.isNotBlank() }
                buildList {
                    add("/" to "/")
                    var acc = ""
                    parts.forEach { seg ->
                        acc = "$acc/$seg"
                        add(seg to acc)
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                breadcrumbSegments.forEachIndexed { idx, (label, pathTarget) ->
                    if (idx > 0) {
                        Text("/", style = AppTextStyles.mono, color = AppColors.textMuted)
                    }
                    TextButton(
                        onClick = {
                            guardedLeaveEditor {
                                sftpViewModel.closeEditor()
                                navigateTo(pathTarget)
                            }
                        },
                        enabled = !isSaving,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = label,
                            style = AppTextStyles.mono,
                            color = if (idx == breadcrumbSegments.lastIndex) AppColors.primary else AppColors.textSecondary
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                quickPathsFor(node.sshUser).forEach { quickPath ->
                    val selected = currentPath == quickPath
                    FilterChip(
                        selected = selected,
                        onClick = {
                            guardedLeaveEditor {
                                sftpViewModel.closeEditor()
                                navigateTo(quickPath)
                            }
                        },
                        label = { Text(text = quickPath, style = AppTextStyles.mono) },
                        enabled = !isSaving,
                        leadingIcon = if (selected) {
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(FilterChipDefaults.IconSize)
                                )
                            }
                        } else {
                            null
                        }
                    )
                }
            }

            // Retry reads the folder again, so it only helps when that is what failed. A failed listing leaves the list empty
            val canRetryListing = activeFileToEdit == null && fileItems.isEmpty() && !isLoading
            ErrorBoundaryBanner(
                controller = errorBoundary,
                onRetry = if (canRetryListing) ({ retryDirectory() }) else null
            )

            uiState.download?.let { download ->
                SftpDownloadCard(
                    download = download,
                    onSave = { target ->
                        sftpViewModel.saveDownload(
                            target = target,
                            onSaved = { errorBoundary.reportSuccess(it) },
                            onMessage = { errorBoundary.reportMessage(it) }
                        )
                    },
                    onShare = { shareDownload(download) },
                    onNoFilePicker = { errorBoundary.reportMessage("This phone has no app to choose a place for the file. Use Share.") },
                    onClose = { sftpViewModel.closeDownload() }
                )
            }

            val editing = activeFileToEdit
            if (editing != null) {
                FileEditorCard(
                    path = editing.path,
                    content = fileContent,
                    onContentChange = { sftpViewModel.updateFileContent(it) },
                    isSaving = isSaving,
                    onCancel = {
                        guardedLeaveEditor {
                            showSaveConfirm = false
                            sftpViewModel.closeEditor()
                        }
                    },
                    onSave = { showSaveConfirm = true }
                )
            } else {
                // Kept visible alongside errors (e.g. a file too large to edit) so navigation still works;
                // a failed directory listing leaves fileItems empty
                AppCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = Spacing.xs)) {
                    when {
                        // loadDirectory clears the list before listing, so busy with entries still shown means a file is opening or being deleted
                        isLoading && fileItems.isNotEmpty() -> OpeningFileIndicator(uiState.deletingName?.let { "Deleting $it…" } ?: "Opening file…")
                        isLoading -> FileListSkeleton()
                        fileItems.isEmpty() -> Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(FileListHeight),
                            contentAlignment = Alignment.Center
                        ) {
                            // After a failed listing this isn't an empty folder; the banner above has the reason and Retry
                            val listingFailed = errorBoundary.currentError != null && errorBoundary.level == FeedbackLevel.ERROR
                            EmptyState(
                                icon = Icons.Default.FolderOff,
                                title = if (listingFailed) "Couldn't open $currentPath" else "Nothing to show",
                                message = if (listingFailed) "Check the message above, then retry." else "No entries were listed for $currentPath."
                            )
                        }
                        else -> {
                            val folderIsEmpty = fileItems.all { it.isParentEntry() }
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(FileListHeight)
                            ) {
                                // Names that are not UTF-8 can decode to the same text, so the path alone is not unique
                                itemsIndexed(fileItems, key = { index, item -> "$index:${item.path}" }) { index, item ->
                                    SftpEntryRow(
                                        item = item,
                                        onOpen = {
                                            if (item.isDirectory) {
                                                navigateTo(item.path)
                                            } else {
                                                openFileForEdit(item)
                                            }
                                        },
                                        onDownload = { downloadFile(item) },
                                        onEdit = { openFileForEdit(item) },
                                        onRename = {
                                            renameInput = item.name
                                            itemToRename = item
                                        },
                                        onDelete = { itemToDelete = item },
                                        isDownloading = downloadingFile == item.path,
                                        canDownload = downloadingFile == null
                                    )
                                    if (index < fileItems.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 56.dp),
                                            color = AppColors.outline.copy(alpha = 0.6f)
                                        )
                                    }
                                }
                                if (folderIsEmpty) {
                                    item {
                                        EmptyState(
                                            icon = Icons.Default.FolderOpen,
                                            title = "This folder is empty",
                                            message = "There are no files or folders in $currentPath."
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(Spacing.xl))
        }
    }

    val targetToConfirm = activeFileToEdit
    val discardAction = pendingDiscardAction
    if (discardAction != null) {
        SftpDiscardEditsDialog(
            fileName = activeFileToEdit?.name ?: "this file",
            onConfirmDiscard = {
                pendingDiscardAction = null
                discardAction()
            },
            onDismiss = {
                // Cancel keeps the edits; a swipe or the back key has already hidden the sheet by now
                if (pendingDiscardAction != null) {
                    pendingDiscardAction = null
                    if (!sheetState.isVisible) scope.launch { sheetState.show() }
                }
            }
        )
    }

    if (showSaveConfirm && targetToConfirm != null) {
        SftpOverwriteDialog(
            fileName = targetToConfirm.name,
            remotePath = targetToConfirm.path,
            hostname = node.hostname,
            byteCount = fileContent.toByteArray(Charsets.UTF_8).size,
            onConfirmOverwrite = { saveActiveFile() },
            onDismiss = { showSaveConfirm = false }
        )
    }

    uiState.uploadConflict?.let { conflict ->
        ConfirmActionDialog(
            title = "Replace ${conflict.fileName}?",
            message = "${conflict.directory} on ${node.hostname} already has something with this name. Uploading replaces the file there.",
            confirmLabel = "Replace",
            onConfirm = { upload(conflict.uri, conflict) },
            onDismiss = { sftpViewModel.dismissUploadConflict() }
        )
    }

    if (showNewFolderDialog) {
        SftpNewFolderDialog(
            folderNameInput = newFolderNameInput,
            onFolderNameChange = { newFolderNameInput = it },
            onConfirmCreate = { name ->
                showNewFolderDialog = false
                sftpViewModel.createFolder(
                    node = node,
                    folderName = name,
                    onSuccess = { targetDir -> messenger.notify(context, "Created $targetDir", FeedbackLevel.SUCCESS) },
                    onMessage = { errorBoundary.reportMessage(it) },
                    onError = { errorBoundary.reportError(it) },
                    onClearError = { errorBoundary.clear() }
                )
            },
            onDismiss = { showNewFolderDialog = false }
        )
    }

    itemToRename?.let { targetItem ->
        SftpRenameDialog(
            currentName = targetItem.name,
            renameInput = renameInput,
            onRenameInputChange = { renameInput = it },
            onConfirmRename = { newName ->
                itemToRename = null
                sftpViewModel.renameItem(
                    node = node,
                    targetItem = targetItem,
                    newName = newName,
                    onSuccess = { renamed -> messenger.notify(context, "Renamed to $renamed", FeedbackLevel.SUCCESS) },
                    onMessage = { errorBoundary.reportMessage(it) },
                    onError = { errorBoundary.reportError(it) },
                    onClearError = { errorBoundary.clear() }
                )
            },
            onDismiss = { itemToRename = null }
        )
    }

    itemToDelete?.let { targetItem ->
        SftpDeleteDialog(
            itemName = targetItem.name,
            remotePath = targetItem.path,
            hostname = node.hostname,
            isDirectory = targetItem.isDirectory,
            onConfirmDelete = {
                itemToDelete = null
                sftpViewModel.deleteItem(
                    node = node,
                    targetItem = targetItem,
                    onSuccess = { deleted -> messenger.notify(context, "Deleted $deleted", FeedbackLevel.SUCCESS) },
                    onMessage = { errorBoundary.reportMessage(it) },
                    onError = { errorBoundary.reportError(it) },
                    onClearError = { errorBoundary.clear() }
                )
            },
            onDismiss = { itemToDelete = null }
        )
    }
}

@Composable
private fun SftpEntryRow(
    item: SftpFileItem,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    isDownloading: Boolean = false,
    canDownload: Boolean = true
) {
    val isParent = item.isParentEntry()
    var showMoreMenu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(
                onClickLabel = when {
                    isParent -> "Open parent folder"
                    item.isDirectory -> "Open folder"
                    else -> "Edit file"
                },
                role = Role.Button,
                onClick = onOpen
            )
            .padding(start = Spacing.lg, end = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = when {
                isParent -> Icons.Default.DriveFolderUpload
                item.isDirectory -> Icons.Default.Folder
                else -> Icons.AutoMirrored.Filled.InsertDriveFile
            },
            contentDescription = null,
            tint = if (item.isDirectory) AppColors.primary else AppColors.textSecondary
        )
        Spacer(Modifier.width(Spacing.lg))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = Spacing.sm)
        ) {
            if (isParent) {
                Text(text = "Parent folder", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                Text(
                    text = item.path,
                    style = AppTextStyles.mono,
                    color = AppColors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Text(
                    text = item.name,
                    style = AppTextStyles.mono,
                    color = AppColors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (item.isDirectory) "Folder" else item.size,
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
            }
        }
        when {
            !item.isDirectory -> {
                if (isDownloading) {
                    CircularProgressIndicator(modifier = Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
                } else {
                    // One download at a time
                    IconButton(onClick = onDownload, enabled = canDownload) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "Download ${item.name}",
                            tint = AppColors.textSecondary.copy(alpha = if (canDownload) 1f else 0.38f)
                        )
                    }
                }
                IconButton(onClick = onEdit) {
                    Icon(imageVector = Icons.Default.Edit, contentDescription = "Edit ${item.name}", tint = AppColors.textSecondary)
                }
                EntryMoreMenu(
                    itemName = item.name,
                    expanded = showMoreMenu,
                    onExpandedChange = { showMoreMenu = it },
                    onRename = onRename,
                    onDelete = onDelete
                )
            }
            isParent -> Spacer(Modifier.width(Spacing.md))
            else -> Row(verticalAlignment = Alignment.CenterVertically) {
                EntryMoreMenu(
                    itemName = item.name,
                    expanded = showMoreMenu,
                    onExpandedChange = { showMoreMenu = it },
                    onRename = onRename,
                    onDelete = onDelete
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = AppColors.textMuted,
                    modifier = Modifier.padding(end = Spacing.sm)
                )
            }
        }
    }
}

@Composable
private fun EntryMoreMenu(
    itemName: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    Box {
        IconButton(onClick = { onExpandedChange(true) }) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = "More actions for $itemName",
                tint = AppColors.textSecondary
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            DropdownMenuItem(
                text = { Text("Rename") },
                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                onClick = { onExpandedChange(false); onRename() }
            )
            DropdownMenuItem(
                text = { Text("Delete", color = AppColors.danger) },
                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = AppColors.danger) },
                onClick = { onExpandedChange(false); onDelete() }
            )
        }
    }
}

@Composable
private fun FileEditorCard(
    path: String,
    content: String,
    onContentChange: (String) -> Unit,
    isSaving: Boolean,
    onCancel: () -> Unit,
    onSave: () -> Unit
) {
    AppCard(modifier = Modifier.fillMaxWidth()) {
        SectionHeader(title = "Edit file")
        Text(
            text = path,
            style = AppTextStyles.mono,
            color = AppColors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(Spacing.md))
        OutlinedTextField(
            value = content,
            onValueChange = onContentChange,
            // The editor closes when the save is done, so text typed until then would be lost
            readOnly = isSaving,
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp),
            textStyle = AppTextStyles.mono,
            label = { Text("File contents") },
            // Keyboard autocorrect silently rewrites config keys and values
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
        )
        Spacer(Modifier.height(Spacing.md))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onCancel, enabled = !isSaving) {
                Text("Cancel")
            }
            Button(
                onClick = onSave,
                enabled = !isSaving,
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding
            ) {
                if (isSaving) {
                    CircularProgressIndicator(modifier = Modifier.size(ButtonDefaults.IconSize), strokeWidth = 2.dp)
                } else {
                    Icon(imageVector = Icons.Default.Save, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                }
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("Save to server")
            }
        }
    }
}

@Composable
private fun FileListSkeleton() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(FileListHeight)
            .semantics { contentDescription = "Loading folder" }
    ) {
        SkeletonNameWidths.forEach { nameWidth ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = Spacing.lg),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ShimmerBox(Modifier.size(24.dp), MaterialTheme.shapes.extraSmall)
                Spacer(Modifier.width(Spacing.lg))
                Column(modifier = Modifier.weight(1f)) {
                    ShimmerBox(Modifier.fillMaxWidth(nameWidth).height(12.dp))
                    Spacer(Modifier.height(6.dp))
                    ShimmerBox(Modifier.width(56.dp).height(10.dp))
                }
            }
        }
    }
}

@Composable
private fun OpeningFileIndicator(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(FileListHeight),
            contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(text = text, style = MaterialTheme.typography.bodyMedium, color = AppColors.textSecondary)
        }
    }
}
