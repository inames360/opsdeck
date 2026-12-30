package com.opsdeck.app.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SftpExplorerSheet(
    node: FleetNode,
    onDismiss: () -> Unit,
    sftpViewModel: SftpExplorerViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messenger = LocalAppMessenger.current
    val errorBoundary = rememberErrorBoundary()
    val uiState by sftpViewModel.uiState.collectAsStateWithLifecycle()
    val actions = remember(context, node, sftpViewModel, errorBoundary, messenger) {
        SftpSheetActions(context, node, sftpViewModel, errorBoundary, messenger)
    }
    val dialogs = remember { SftpDialogState() }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pendingDiscardAction by remember(node.hostname) { mutableStateOf<(() -> Unit)?>(null) }
    var showSaveConfirm by remember(node.hostname) { mutableStateOf(false) }

    val uploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) actions.upload(uri, null)
    }

    LaunchedEffect(node.hostname) { actions.bindHost() }

    fun guardedLeaveEditor(action: () -> Unit) {
        if (uiState.hasUnsavedEdits) {
            pendingDiscardAction = action
        } else {
            action()
        }
    }

    fun goTo(path: String) = guardedLeaveEditor {
        sftpViewModel.closeEditor()
        actions.navigateTo(path)
    }

    // The view model outlives the sheet, so an editor left open would come back with the discarded text
    fun leaveSheet() = guardedLeaveEditor {
        sftpViewModel.leave()
        onDismiss()
    }

    AppBottomSheet(onDismiss = { leaveSheet() }, sheetState = sheetState) {
        SftpSheetHeader(
            hostname = node.hostname,
            isBrowsing = uiState.activeFileToEdit == null,
            isLoading = uiState.isLoading,
            onUpload = { uploadLauncher.launch("*/*") },
            onNewFolder = { dialogs.startNewFolder() },
            onRefresh = { actions.retryDirectory() },
            onClose = { leaveSheet() }
        )
        SftpSheetBody(
            node = node,
            model = sftpViewModel,
            uiState = uiState,
            actions = actions,
            dialogs = dialogs,
            errorBoundary = errorBoundary,
            onOpenPath = ::goTo,
            onCancelEdit = {
                guardedLeaveEditor {
                    showSaveConfirm = false
                    sftpViewModel.closeEditor()
                }
            },
            onSaveEdit = { showSaveConfirm = true }
        )
    }

    val discardAction = pendingDiscardAction
    if (discardAction != null) {
        SftpDiscardEditsDialog(
            fileName = uiState.activeFileToEdit?.name ?: "this file",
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

    SftpFileDialogs(
        node = node,
        uiState = uiState,
        dialogs = dialogs,
        actions = actions,
        isSaveQuestionOpen = showSaveConfirm,
        onSaveQuestionClosed = { showSaveConfirm = false },
        onUploadConflictClosed = { sftpViewModel.dismissUploadConflict() }
    )
}

@Composable
private fun SftpSheetBody(
    node: FleetNode,
    model: SftpExplorerViewModel,
    uiState: SftpExplorerUiState,
    actions: SftpSheetActions,
    dialogs: SftpDialogState,
    errorBoundary: ErrorBoundaryController,
    onOpenPath: (String) -> Unit,
    onCancelEdit: () -> Unit,
    onSaveEdit: () -> Unit
) {
    val transfers by model.transfers.collectAsStateWithLifecycle()
    // The same set as long as nothing starts or ends, so that the list is not drawn with every step of the progress
    val downloadingPaths by remember(node.hostname) {
        derivedStateOf { transfers.filter { it.isDownloadFrom(node.hostname) }.map { it.remotePath }.toSet() }
    }
    LaunchedEffect(transfers, uiState.isLoading, uiState.activeFileToEdit) { actions.refreshAfterUploads() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        SftpBreadcrumbs(currentPath = uiState.currentPath, enabled = !uiState.isSaving, onOpen = onOpenPath)
        SftpQuickPaths(sshUser = node.sshUser, currentPath = uiState.currentPath, enabled = !uiState.isSaving, onOpen = onOpenPath)

        // Retry reads the folder again, so it only helps when that is what failed. A failed listing leaves the list empty
        val canRetryListing = uiState.activeFileToEdit == null && uiState.fileItems.isEmpty() && !uiState.isLoading
        ErrorBoundaryBanner(
            controller = errorBoundary,
            onRetry = if (canRetryListing) ({ actions.retryDirectory() }) else null
        )

        SftpTransferList(
            transfers = transfers,
            onCancel = { model.cancelTransfer(it.id) },
            onRetry = { model.retryTransfer(it) },
            onClear = { model.clearTransfer(it.id) },
            onClearFinished = { model.clearFinishedTransfers() }
        )
        transfers.mapNotNull { it.finishedDownload(uiState.savingDownloads) }.forEach { download ->
            key(download.id) {
                SftpDownloadCard(
                    download = download,
                    onSave = { target -> actions.saveDownload(download, target) },
                    onShare = { actions.shareDownload(download) },
                    onNoFilePicker = { errorBoundary.reportMessage("This phone has no app to choose a place for the file. Use Share.") },
                    onClose = { model.clearTransfer(download.id) }
                )
            }
        }

        val editing = uiState.activeFileToEdit
        if (editing != null) {
            FileEditorCard(
                path = editing.path,
                content = uiState.fileContent,
                onContentChange = { model.updateFileContent(it) },
                isSaving = uiState.isSaving,
                onCancel = onCancelEdit,
                onSave = onSaveEdit
            )
        } else {
            // Kept visible alongside errors (e.g. a file too large to edit) so navigation still works;
            // a failed directory listing leaves fileItems empty
            SftpFileListCard(
                uiState = uiState,
                listingFailed = errorBoundary.currentError != null && errorBoundary.level == FeedbackLevel.ERROR,
                downloadingPaths = downloadingPaths,
                onOpenFolder = { actions.navigateTo(it.path) },
                onEdit = { actions.openFileForEdit(it) },
                onDownload = { model.downloadFile(node, it) },
                onRename = { dialogs.startRename(it) },
                onDelete = { dialogs.itemToDelete = it }
            )
        }

        Spacer(Modifier.height(Spacing.xl))
    }
}

@Composable
private fun SftpSheetHeader(
    hostname: String,
    isBrowsing: Boolean,
    isLoading: Boolean,
    onUpload: () -> Unit,
    onNewFolder: () -> Unit,
    onRefresh: () -> Unit,
    onClose: () -> Unit
) {
    SheetHeader(
        title = "Files · $hostname",
        onClose = onClose,
        icon = Icons.Default.Folder,
        actions = {
            if (isBrowsing) {
                IconButton(onClick = onUpload, enabled = !isLoading) {
                    Icon(imageVector = Icons.Default.CloudUpload, contentDescription = "Upload file")
                }
                IconButton(onClick = onNewFolder, enabled = !isLoading) {
                    Icon(imageVector = Icons.Default.CreateNewFolder, contentDescription = "New folder")
                }
            }
            // The listing sits behind the editor, so refreshing only makes sense while browsing
            IconButton(onClick = onRefresh, enabled = !isLoading && isBrowsing) {
                Icon(imageVector = Icons.Default.Refresh, contentDescription = "Refresh folder")
            }
        }
    )
}

/** Each part can be tapped, so climbing several folders takes one tap. */
@Composable
private fun SftpBreadcrumbs(currentPath: String, enabled: Boolean, onOpen: (String) -> Unit) {
    val segments = remember(currentPath) { SftpPathHelper.breadcrumbSegments(currentPath) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        segments.forEachIndexed { idx, (label, pathTarget) ->
            if (idx > 0) {
                Text("/", style = AppTextStyles.mono, color = AppColors.textMuted)
            }
            TextButton(
                onClick = { onOpen(pathTarget) },
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = label,
                    style = AppTextStyles.mono,
                    color = if (idx == segments.lastIndex) AppColors.primary else AppColors.textSecondary
                )
            }
        }
    }
}

@Composable
private fun SftpQuickPaths(sshUser: String, currentPath: String, enabled: Boolean, onOpen: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SftpPathHelper.quickPathsFor(sshUser).forEach { quickPath ->
            val selected = currentPath == quickPath
            FilterChip(
                selected = selected,
                onClick = { onOpen(quickPath) },
                label = { Text(text = quickPath, style = AppTextStyles.mono) },
                enabled = enabled,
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
}
