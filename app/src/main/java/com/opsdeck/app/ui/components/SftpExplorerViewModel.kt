package com.opsdeck.app.ui.components

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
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
    const val MAX_UPLOAD_FILE_BYTES = 25L * 1024L * 1024L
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

@Immutable
data class SftpExplorerUiState(
    val hostKey: String = "",
    val currentPath: String = "/",
    val fileItems: List<SftpFileItem> = emptyList(),
    val isLoading: Boolean = false,
    val activeFileToEdit: SftpFileItem? = null,
    val fileContent: String = "",
    val originalFileContent: String = "",
    val downloadingFile: String? = null,
    /** A chosen file whose name is taken in the folder; waits for the user to replace it or not. */
    val uploadConflict: SftpUploadConflict? = null
) {
    val isSaving: Boolean get() = isLoading && activeFileToEdit != null
    val hasUnsavedEdits: Boolean get() = activeFileToEdit != null && fileContent != originalFileContent
}

/**
 * ViewModel for [SftpExplorerSheet], owning directory listing, in-app text editing,
 * file download, and file upload inside [viewModelScope] so transfers survive configuration changes.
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

    fun bindHost(node: FleetNode, onError: (Throwable) -> Unit, onClearError: () -> Unit) {
        if (_uiState.value.hostKey == node.hostname && _uiState.value.fileItems.isNotEmpty()) return
        if (_uiState.value.hostKey != node.hostname) {
            directoryLoadJob?.cancel()
            activeLoadToken++
            _uiState.value = SftpExplorerUiState(hostKey = node.hostname, currentPath = "/")
        }
        loadDirectory(node, _uiState.value.currentPath, keepBanner = false, onError = onError, onClearError = onClearError)
    }

    fun updateFileContent(newContent: String) {
        _uiState.update { it.copy(fileContent = newContent) }
    }

    fun closeEditor() {
        _uiState.update { it.copy(activeFileToEdit = null) }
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
        val token = ++activeLoadToken
        directoryLoadJob = viewModelScope.launch {
            _uiState.update { it.copy(currentPath = path, isLoading = true, fileItems = emptyList()) }
            if (!keepBanner) onClearError()
            try {
                val entries = sftpGateway.listFiles(node, path, appContext)
                if (token != activeLoadToken) return@launch
                val items = buildList {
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

    fun downloadFile(
        node: FleetNode,
        item: SftpFileItem,
        onDownloaded: (file: File, bytes: Long) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        if (_uiState.value.downloadingFile != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(downloadingFile = item.path) }
            try {
                val outDir = File(appContext.cacheDir, "shared/sftp").apply { mkdirs() }
                val safeFileName = SftpPathHelper.sanitizeFileName(item.name, fallback = "download")
                val destFile = File(outDir, "${node.hostname}_$safeFileName")
                val bytes = sftpGateway.downloadFile(node, item.path, destFile, appContext)
                onDownloaded(destFile, bytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
            } finally {
                _uiState.update { it.copy(downloadingFile = null) }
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
        onSuccess: (fileName: String, byteCount: Int) -> Unit,
        onMessage: (String) -> Unit,
        onError: (Throwable) -> Unit,
        onClearError: () -> Unit
    ) {
        if (_uiState.value.isLoading) return
        val currentDir = replacing?.directory ?: _uiState.value.currentPath
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, uploadConflict = null) }
            onClearError()
            try {
                val (fileName, bytes) = withContext(container.dispatchers.io) {
                    var resolvedName = "upload_${System.currentTimeMillis()}"
                    appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) {
                                c.getString(idx)?.trim()?.takeIf { it.isNotEmpty() }?.let { resolvedName = it }
                            }
                        }
                    }
                    val safeFileName = SftpPathHelper.sanitizeFileName(resolvedName)
                    val stream = appContext.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Unable to open selected file")
                    val raw = stream.use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n == 0) continue
                            total += n
                            if (total > SftpPathHelper.MAX_UPLOAD_FILE_BYTES) {
                                throw IllegalStateException("File exceeds ${SftpPathHelper.MAX_UPLOAD_FILE_BYTES / (1024 * 1024)} MB upload limit")
                            }
                            out.write(buf, 0, n)
                        }
                        out.toByteArray()
                    }
                    safeFileName to raw
                }
                if (replacing?.fileName != fileName && sftpGateway.hasEntry(node, currentDir, fileName, appContext)) {
                    if (isSameHost(node.hostname)) _uiState.update { it.copy(uploadConflict = SftpUploadConflict(uri, fileName, currentDir)) }
                    return@launch
                }
                val remotePath = SftpPathHelper.joinPath(currentDir, fileName)
                val res = sftpGateway.uploadBytes(node, remotePath, bytes, appContext)
                if (res.isSuccess) {
                    onSuccess(fileName, bytes.size)
                    if (isSameHost(node.hostname)) loadDirectory(node, currentDir, keepBanner = true, onError = onError, onClearError = onClearError)
                } else {
                    onMessage(res.errorOrNull ?: "SFTP upload failed for $remotePath")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
            } finally {
                if (isSameHost(node.hostname)) _uiState.update { it.copy(isLoading = false) }
            }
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
            _uiState.update { it.copy(isLoading = true) }
            try {
                val res = sftpGateway.deletePath(node, targetItem.path, targetItem.isDirectory, appContext)
                if (res.isSuccess) {
                    onSuccess(targetItem.name)
                    if (isSameHost(node.hostname)) loadDirectory(node, currentDir, keepBanner = true, onError = onError, onClearError = onClearError)
                } else {
                    onMessage(res.errorOrNull ?: "Delete failed")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(e.localizedMessage ?: "Delete failed")
            } finally {
                if (isSameHost(node.hostname)) _uiState.update { it.copy(isLoading = false) }
            }
        }
    }
}
