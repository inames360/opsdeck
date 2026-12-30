package com.opsdeck.app.ui.components

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SftpDirectoryEntry
import com.opsdeck.app.model.Transfer
import com.opsdeck.app.model.TransferDirection
import com.opsdeck.app.model.TransferState
import com.opsdeck.app.model.UNKNOWN_SIZE
import com.opsdeck.app.model.UploadSource
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure-JVM path, size, and breadcrumb utilities for SFTP file browsing.
 */
object SftpPathHelper {
    const val MAX_EDITABLE_FILE_BYTES = 1_048_576L
    const val PARENT_ENTRY_NAME = ".. (Parent Directory)"
    private val DUPLICATE_SLASHES_REGEX = Regex("/+")

    fun normalizePath(rawPath: String): String {
        val noNul = rawPath.replace("\u0000", "")
        // In an absolute path from a listing a space at the end belongs to the name
        val cleaned = (if (noNul.startsWith("/")) noNul else noNul.trim()).replace(DUPLICATE_SLASHES_REGEX, "/")
        if (cleaned.isEmpty()) return "/"
        val stack = ArrayDeque<String>()
        cleaned.split('/').forEach { segment ->
            when {
                segment.isEmpty() || segment == "." -> Unit
                segment == ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(segment)
            }
        }
        return if (stack.isEmpty()) "/" else "/" + stack.joinToString("/")
    }

    fun parentPath(normalizedPath: String): String =
        normalizedPath.substringBeforeLast("/").ifEmpty { "/" }

    fun joinPath(dir: String, childName: String): String {
        val cleanDir = normalizePath(dir)
        val cleanChild = childName.trimStart('/')
        return normalizePath(if (cleanDir == "/") "/$cleanChild" else "$cleanDir/$cleanChild")
    }

    fun formatEntrySize(isDir: Boolean, sizeBytes: Long): String {
        if (isDir) return "DIR"
        val safeBytes = sizeBytes.coerceAtLeast(0L)
        return when {
            safeBytes < 1024L -> "$safeBytes B"
            safeBytes < 1024L * 1024L -> "${safeBytes / 1024L} KB"
            else -> String.format(java.util.Locale.US, "%.1f MB", safeBytes / (1024.0 * 1024.0))
        }
    }

    fun computeTransferPercent(transferredBytes: Long, totalBytes: Long): Int {
        if (totalBytes <= 0L || transferredBytes <= 0L) return 0
        if (transferredBytes >= totalBytes) return 100
        return ((transferredBytes.toDouble() / totalBytes.toDouble()) * 100.0).toInt().coerceIn(0, 100)
    }

    fun quickPathsFor(sshUser: String): List<String> {
        val home = if (sshUser.isBlank() || sshUser == "root") "/root" else "/home/$sshUser"
        return listOf("/", "/etc/xray", "/opt", home)
    }

    fun breadcrumbSegments(currentPath: String): List<Pair<String, String>> {
        val parts = normalizePath(currentPath).split("/").filter { it.isNotBlank() }
        return buildList {
            add("/" to "/")
            var acc = ""
            parts.forEach { seg ->
                acc = "$acc/$seg"
                add(seg to acc)
            }
        }
    }

    fun isValidEntryName(rawName: String): Boolean {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") return false
        return trimmed.none { it == '/' || it == '\\' || it < ' ' || it == '\u007F' }
    }

    fun sanitizeFileName(rawName: String, fallback: String = "upload"): String {
        val cleaned = rawName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .filter { it >= ' ' && it != '\u007F' }
            .trim()
        return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") fallback else cleaned
    }
}

@Immutable
data class SftpUploadConflict(val uri: Uri, val fileName: String, val directory: String)

/** A file that is in the app's cache now. [isSaving] is true while it is copied to a place the user chose. */
@Immutable
data class SftpDownload(val id: Long, val hostname: String, val name: String, val file: File, val bytes: Long, val isSaving: Boolean = false)

/**
 * Makes room for the next download. Files [inUse] by the list of transfers stay, and so does the newest one, because an
 * app it was shared with may still be reading it. A `.part` file that nothing has written to for an hour is left over
 * from a download that was cut off.
 */
internal fun removeOldDownloads(directory: File, nowMs: Long = System.currentTimeMillis(), inUse: Set<File> = emptySet()) {
    val (parts, files) = directory.listFiles().orEmpty().filter { it.isFile && it !in inUse }.partition { it.name.endsWith(".part") }
    files.sortedByDescending { it.lastModified() }.drop(1).forEach { it.delete() }
    parts.filter { nowMs - it.lastModified() > 3_600_000L }.forEach { it.delete() }
}

internal fun Transfer.isDownloadFrom(hostname: String): Boolean =
    isActive && direction == TransferDirection.DOWNLOAD && node.hostname == hostname

@Immutable
data class SftpExplorerUiState(
    val hostKey: String = "",
    val currentPath: String = "/",
    val fileItems: List<SftpFileItem> = emptyList(),
    val isLoading: Boolean = false,
    val activeFileToEdit: SftpFileItem? = null,
    val fileContent: String = "",
    val originalFileContent: String = "",
    /** Set while the server deletes something, which can take minutes for a large folder. */
    val deletingName: String? = null,
    /** Downloads that are being copied to a place the user chose. */
    val savingDownloads: Set<Long> = emptySet(),
    /** A chosen file whose name is taken in the folder; waits for the user to replace it or not. */
    val uploadConflict: SftpUploadConflict? = null
) {
    val isSaving: Boolean get() = isLoading && activeFileToEdit != null
    val hasUnsavedEdits: Boolean get() = activeFileToEdit != null && fileContent != originalFileContent
}

/**
 * ViewModel for [SftpExplorerSheet], owning directory listing and in-app text editing. Uploads and downloads only start
 * here; the [com.opsdeck.app.model.TransferManager] owns them, so they go on without this sheet.
 */
class SftpExplorerViewModel(
    application: Application,
    private val container: AppContainer
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AppContainer.get(application.applicationContext))

    private val appContext = application.applicationContext
    private val sftpGateway = container.sftpGateway
    private val _uiState = MutableStateFlow(SftpExplorerUiState())
    val uiState: StateFlow<SftpExplorerUiState> = _uiState.asStateFlow()

    private var directoryLoadJob: Job? = null
    private var activeLoadToken: Long = 0L

    val transfers: StateFlow<List<Transfer>> = container.transfers.transfers

    /** Uploads that had ended when the folder was last read. */
    private var uploadsInList: Set<Long> = emptySet()

    /** The view model outlives the sheet, so the list may be old when the sheet opens again. */
    private var isListOld = false

    fun bindHost(node: FleetNode, onError: (Throwable) -> Unit, onClearError: () -> Unit) {
        if (_uiState.value.hostKey == node.hostname && _uiState.value.fileItems.isNotEmpty() && !isListOld) return
        isListOld = false
        if (_uiState.value.hostKey != node.hostname) {
            directoryLoadJob?.cancel()
            activeLoadToken++
            _uiState.value = SftpExplorerUiState(hostKey = node.hostname, currentPath = "/", savingDownloads = _uiState.value.savingDownloads)
        }
        loadDirectory(node, _uiState.value.currentPath, keepBanner = false, onError = onError, onClearError = onClearError)
    }

    fun updateFileContent(newContent: String) {
        _uiState.update { it.copy(fileContent = newContent) }
    }

    fun closeEditor() {
        _uiState.update { it.copy(activeFileToEdit = null) }
    }

    /** The sheet is gone, not only turned with the phone. */
    fun leave() {
        closeEditor()
        isListOld = true
    }

    /** For a tap on Retry or Refresh: do not make the user wait after earlier network failures. Refused logins keep their wait. */
    fun clearNetworkWait(node: FleetNode) = container.nodeTelemetryGateway.clearNetworkBackoff(node)

    fun navigateTo(
        node: FleetNode,
        rawPath: String,
        onError: (Throwable) -> Unit,
        onClearError: () -> Unit
    ) {
        val target = SftpPathHelper.normalizePath(rawPath)
        _uiState.update { it.copy(currentPath = target) }
        loadDirectory(node, target, keepBanner = false, onError = onError, onClearError = onClearError)
    }

    fun loadDirectory(
        node: FleetNode,
        rawPath: String,
        keepBanner: Boolean = false,
        onError: (Throwable) -> Unit,
        onClearError: () -> Unit
    ) {
        val path = SftpPathHelper.normalizePath(rawPath)
        directoryLoadJob?.cancel()
        uploadsInList = doneUploads(node).map { it.id }.toSet()
        val token = ++activeLoadToken
        directoryLoadJob = viewModelScope.launch {
            _uiState.update { it.copy(currentPath = path, isLoading = true, fileItems = emptyList()) }
            if (!keepBanner) onClearError()
            try {
                val entries = sftpGateway.listFiles(node, path, appContext)
                if (token != activeLoadToken) return@launch
                // Thousands of names take too long for the thread that draws the screen
                val items = if (entries.size > 500) withContext(Dispatchers.Default) { itemsOf(path, entries) } else itemsOf(path, entries)
                if (token != activeLoadToken) return@launch
                _uiState.update { it.copy(fileItems = items) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (token == activeLoadToken) onError(e)
            } finally {
                if (token == activeLoadToken) {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    private fun doneUploads(node: FleetNode): List<Transfer> = transfers.value.filter {
        it.direction == TransferDirection.UPLOAD && it.state == TransferState.DONE && it.node.hostname == node.hostname
    }

    /** Reads the open folder again when an upload into it has ended. Not while it loads or the editor lies above it: call again then. */
    fun refreshAfterUploads(node: FleetNode, onError: (Throwable) -> Unit, onClearError: () -> Unit) {
        val state = _uiState.value
        if (state.hostKey != node.hostname || state.isLoading || state.activeFileToEdit != null) return
        val isNewInFolder = doneUploads(node).any { it.id !in uploadsInList && SftpPathHelper.parentPath(it.remotePath) == state.currentPath }
        if (isNewInFolder) loadDirectory(node, state.currentPath, keepBanner = true, onError = onError, onClearError = onClearError)
    }

    private fun itemsOf(path: String, entries: List<SftpDirectoryEntry>): List<SftpFileItem> = buildList {
        if (path != "/") {
            add(SftpFileItem(SftpPathHelper.PARENT_ENTRY_NAME, SftpPathHelper.parentPath(path), "--", true))
        }
        entries.forEach { entry ->
            add(
                SftpFileItem(
                    name = entry.filename,
                    path = SftpPathHelper.joinPath(path, entry.filename),
                    size = SftpPathHelper.formatEntrySize(entry.isDirectory, entry.sizeBytes),
                    isDirectory = entry.isDirectory,
                    sizeBytes = entry.sizeBytes
                )
            )
        }
    }

    private fun isSameHost(expectedHost: String): Boolean =
        _uiState.value.hostKey.let { it.isEmpty() || it == expectedHost }

    fun openFileForEdit(
        node: FleetNode,
        item: SftpFileItem,
        onError: (Throwable) -> Unit,
        onMessage: (String) -> Unit,
        onClearError: () -> Unit
    ) {
        if (_uiState.value.isLoading) return
        if (item.sizeBytes > SftpPathHelper.MAX_EDITABLE_FILE_BYTES) {
            onMessage(
                "${item.name} is ${item.sizeBytes / 1024} KB — too large to edit in-app " +
                    "(limit ${SftpPathHelper.MAX_EDITABLE_FILE_BYTES / 1024} KB). Use Download instead."
            )
            return
        }
        val expectedHost = node.hostname
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            onClearError()
            try {
                val loaded = sftpGateway.readFile(node, item.path, appContext)
                if (!isSameHost(expectedHost)) return@launch
                _uiState.update {
                    it.copy(
                        fileContent = loaded,
                        originalFileContent = loaded,
                        activeFileToEdit = item
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isSameHost(expectedHost)) onError(e)
            } finally {
                if (isSameHost(expectedHost)) {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    fun saveActiveFile(
        node: FleetNode,
        onSuccess: (String) -> Unit,
        onMessage: (String) -> Unit,
        onError: (Throwable) -> Unit,
        onClearError: () -> Unit
    ) {
        val snap = _uiState.value
        if (snap.isLoading) return
        val targetFile = snap.activeFileToEdit ?: return
        val expectedHost = node.hostname
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            var reloadStarted = false
            try {
                val res = sftpGateway.writeFile(node, targetFile.path, snap.fileContent, appContext)
                if (!isSameHost(expectedHost)) return@launch
                if (res.isSuccess) {
                    onSuccess("Saved ${targetFile.name}")
                    _uiState.update { it.copy(originalFileContent = snap.fileContent, activeFileToEdit = null) }
                    reloadStarted = true
                    loadDirectory(node, snap.currentPath, keepBanner = true, onError = onError, onClearError = onClearError)
                } else {
                    onMessage(res.errorOrNull ?: "SFTP write failed for ${targetFile.path}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isSameHost(expectedHost)) onError(e)
            } finally {
                if (!reloadStarted && isSameHost(expectedHost)) {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    fun downloadFile(node: FleetNode, item: SftpFileItem) {
        if (transfers.value.any { it.isDownloadFrom(node.hostname) && it.remotePath == item.path }) return
        val directory = File(appContext.cacheDir, "shared/sftp")
        val file = File(directory, "${node.hostname}_${SftpPathHelper.sanitizeFileName(item.name, fallback = "download")}")
        val inUse = container.transfers.filesInUse()
        // Files of the same name from two folders
        val free = if (file in inUse) File(directory, "${System.currentTimeMillis()}_${file.name}") else file
        container.transfers.download(node, item.path, item.name, free, item.sizeBytes)
        viewModelScope.launch(container.dispatchers.io) { removeOldDownloads(directory, inUse = container.transfers.filesInUse()) }
    }

    fun cancelTransfer(id: Long) = container.transfers.cancel(id)

    fun retryTransfer(transfer: Transfer) {
        clearNetworkWait(transfer.node)
        container.transfers.retry(transfer.id)
    }

    fun clearTransfer(id: Long) = container.transfers.clear(id)

    fun clearFinishedTransfers() = container.transfers.clearFinished()

    /** Copies [download] to [target], a document the user has just created. */
    fun saveDownload(download: SftpDownload, target: Uri, onSaved: (String) -> Unit, onMessage: (String) -> Unit) {
        if (download.id in _uiState.value.savingDownloads) return
        viewModelScope.launch {
            _uiState.update { it.copy(savingDownloads = it.savingDownloads + download.id) }
            try {
                withContext(container.dispatchers.io) {
                    val stream = appContext.contentResolver.openOutputStream(target, "wt") ?: throw IOException("the place can't be opened")
                    stream.use { output -> download.file.inputStream().use { it.copyTo(output) } }
                }
                onSaved("Saved ${download.name} to the phone")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Half a file is worse than none
                withContext(container.dispatchers.io) { runCatching { DocumentsContract.deleteDocument(appContext.contentResolver, target) } }
                onMessage("Couldn't save ${download.name} to the phone: ${e.localizedMessage ?: "unknown reason"}")
            } finally {
                _uiState.update { it.copy(savingDownloads = it.savingDownloads - download.id) }
            }
        }
    }

    fun dismissUploadConflict() {
        _uiState.update { it.copy(uploadConflict = null) }
    }

    /** Asks first when the name is taken: see [SftpExplorerUiState.uploadConflict]. [replacing] is the answer. */
    fun uploadUri(
        node: FleetNode,
        uri: Uri,
        replacing: SftpUploadConflict? = null,
        onError: (Throwable) -> Unit,
        onClearError: () -> Unit
    ) {
        if (_uiState.value.isLoading) return
        val currentDir = replacing?.directory ?: _uiState.value.currentPath
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, uploadConflict = null) }
            onClearError()
            try {
                val source = withContext(container.dispatchers.io) { sourceOf(uri) }
                val remotePath = SftpPathHelper.joinPath(currentDir, source.name)
                if (replacing?.fileName != source.name && isTaken(node, currentDir, source.name, remotePath)) {
                    if (isSameHost(node.hostname)) _uiState.update { it.copy(uploadConflict = SftpUploadConflict(uri, source.name, currentDir)) }
                    return@launch
                }
                container.transfers.upload(node, remotePath, source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
            } finally {
                if (isSameHost(node.hostname)) _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    private suspend fun isTaken(node: FleetNode, directory: String, name: String, remotePath: String): Boolean =
        transfers.value.any { it.isActive && it.direction == TransferDirection.UPLOAD && it.node.hostname == node.hostname && it.remotePath == remotePath } ||
            sftpGateway.hasEntry(node, directory, name, appContext)

    /** Name and size of a file the user has chosen. The size is only for the progress, and not every app tells it. */
    private fun sourceOf(uri: Uri): UploadSource {
        var name = "upload_${System.currentTimeMillis()}"
        var size = UNKNOWN_SIZE
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameColumn = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameColumn >= 0) c.getString(nameColumn)?.trim()?.takeIf { it.isNotEmpty() }?.let { name = it }
                val sizeColumn = c.getColumnIndex(OpenableColumns.SIZE)
                if (sizeColumn >= 0 && !c.isNull(sizeColumn)) size = c.getLong(sizeColumn)
            }
        }
        return UploadSource(SftpPathHelper.sanitizeFileName(name), size) {
            appContext.contentResolver.openInputStream(uri) ?: throw IOException("the file can't be opened")
        }
    }

    fun createFolder(
        node: FleetNode,
        folderName: String,
        onSuccess: (targetDir: String) -> Unit,
        onMessage: (String) -> Unit,
        onError: (Throwable) -> Unit,
        onClearError: () -> Unit
    ) {
        val cleanName = folderName.trim()
        if (!SftpPathHelper.isValidEntryName(cleanName)) {
            onMessage("Invalid folder name")
            return
        }
        val currentDir = _uiState.value.currentPath
        val targetDir = SftpPathHelper.joinPath(currentDir, cleanName)
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            try {
                val res = sftpGateway.createDirectory(node, targetDir, appContext)
                if (res.isSuccess) {
                    onSuccess(targetDir)
                    if (isSameHost(node.hostname)) loadDirectory(node, currentDir, keepBanner = true, onError = onError, onClearError = onClearError)
                } else {
                    onMessage(res.errorOrNull ?: "Couldn't create $targetDir")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(e.localizedMessage ?: "Couldn't create $targetDir")
            } finally {
                if (isSameHost(node.hostname)) _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun renameItem(
        node: FleetNode,
        targetItem: SftpFileItem,
        newName: String,
        onSuccess: (String) -> Unit,
        onMessage: (String) -> Unit,
        onError: (Throwable) -> Unit,
        onClearError: () -> Unit
    ) {
        val cleanName = newName.trim()
        if (!SftpPathHelper.isValidEntryName(cleanName)) {
            onMessage("Invalid file or folder name")
            return
        }
        val currentDir = _uiState.value.currentPath
        val parentDir = SftpPathHelper.parentPath(targetItem.path)
        val destPath = SftpPathHelper.joinPath(parentDir, cleanName)
        if (destPath == targetItem.path) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            try {
                val res = sftpGateway.renamePath(node, targetItem.path, destPath, appContext)
                if (res.isSuccess) {
                    onSuccess(newName)
                    if (isSameHost(node.hostname)) loadDirectory(node, currentDir, keepBanner = true, onError = onError, onClearError = onClearError)
                } else {
                    onMessage(res.errorOrNull ?: "Rename failed")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(e.localizedMessage ?: "Rename failed")
            } finally {
                if (isSameHost(node.hostname)) _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun deleteItem(
        node: FleetNode,
        targetItem: SftpFileItem,
        onSuccess: (String) -> Unit,
        onMessage: (String) -> Unit,
        onError: (Throwable) -> Unit,
        onClearError: () -> Unit
    ) {
        val currentDir = _uiState.value.currentPath
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, deletingName = targetItem.name) }
            var reloadStarted = false
            // Also after a failure, because a part of a folder may be gone by then
            fun reload() {
                if (!isSameHost(node.hostname) || _uiState.value.currentPath != currentDir) return
                reloadStarted = true
                loadDirectory(node, currentDir, keepBanner = true, onError = onError, onClearError = onClearError)
            }
            try {
                val res = sftpGateway.deletePath(node, targetItem.path, targetItem.isDirectory, appContext)
                if (res.isSuccess) {
                    onSuccess(targetItem.name)
                } else {
                    onMessage(res.errorOrNull ?: "Delete failed")
                }
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(e.localizedMessage ?: "Delete failed")
                reload()
            } finally {
                if (!reloadStarted && isSameHost(node.hostname)) _uiState.update { it.copy(isLoading = false) }
                _uiState.update { it.copy(deletingName = null) }
            }
        }
    }
}
