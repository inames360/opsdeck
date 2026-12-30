package com.opsdeck.app.ui.components

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFolderUpload
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing

// The listing is a LazyColumn inside the scrolling sheet, so it needs a bounded height. Every list state
// (skeleton, opening, empty, entries) uses the same height so the card doesn't jump while a folder loads.
private val FileListHeight = 360.dp

private val SkeletonNameWidths = listOf(0.45f, 0.6f, 0.35f, 0.55f, 0.4f, 0.5f)

private fun SftpFileItem.isParentEntry(): Boolean = isDirectory && name == SftpPathHelper.PARENT_ENTRY_NAME

/** The open folder. The files in [downloadingPaths] are on their way to the phone. */
@Composable
internal fun SftpFileListCard(
    uiState: SftpExplorerUiState,
    /** After a failed listing this isn't an empty folder; the banner above has the reason and Retry. */
    listingFailed: Boolean,
    downloadingPaths: Set<String>,
    onOpenFolder: (SftpFileItem) -> Unit,
    onEdit: (SftpFileItem) -> Unit,
    onDownload: (SftpFileItem) -> Unit,
    onRename: (SftpFileItem) -> Unit,
    onDelete: (SftpFileItem) -> Unit
) {
    val fileItems = uiState.fileItems
    val currentPath = uiState.currentPath
    AppCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = Spacing.xs)) {
        when {
            // loadDirectory clears the list before listing, so busy with entries still shown means a file is opening or being deleted
            uiState.isLoading && fileItems.isNotEmpty() -> OpeningFileIndicator(uiState.deletingName?.let { "Deleting $it…" } ?: "Opening file…")
            uiState.isLoading -> FileListSkeleton()
            fileItems.isEmpty() -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(FileListHeight),
                contentAlignment = Alignment.Center
            ) {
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
                            onOpen = { if (item.isDirectory) onOpenFolder(item) else onEdit(item) },
                            onDownload = { onDownload(item) },
                            onEdit = { onEdit(item) },
                            onRename = { onRename(item) },
                            onDelete = { onDelete(item) },
                            isDownloading = item.path in downloadingPaths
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

@Composable
private fun SftpEntryRow(
    item: SftpFileItem,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    isDownloading: Boolean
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
                    IconButton(onClick = onDownload) {
                        Icon(imageVector = Icons.Default.Download, contentDescription = "Download ${item.name}", tint = AppColors.textSecondary)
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
