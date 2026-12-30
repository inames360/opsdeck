package com.opsdeck.app.ui.components

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SafeLog

/** What the buttons of the files sheet do. Failures go to the [banner] of the sheet. */
internal class SftpSheetActions(
    private val context: Context,
    private val node: FleetNode,
    private val model: SftpExplorerViewModel,
    private val banner: ErrorBoundaryController,
    private val messenger: AppMessenger?
) {
    private val onError: (Throwable) -> Unit = { banner.reportError(it) }
    private val onMessage: (String) -> Unit = { banner.reportMessage(it) }
    private val onClearError: () -> Unit = { banner.clear() }

    private fun tell(message: String) = messenger.notify(context, message, FeedbackLevel.SUCCESS)

    fun bindHost() = model.bindHost(node, onError, onClearError)

    fun retryDirectory() {
        model.clearNetworkWait(node)
        model.loadDirectory(node, model.uiState.value.currentPath, onError = onError, onClearError = onClearError)
    }

    fun navigateTo(path: String) = model.navigateTo(node, path, onError, onClearError)

    fun refreshAfterUploads() = model.refreshAfterUploads(node, onError, onClearError)

    fun openFileForEdit(item: SftpFileItem) = model.openFileForEdit(node, item, onError, onMessage, onClearError)

    fun saveActiveFile() = model.saveActiveFile(node, { banner.reportSuccess(it) }, onMessage, onError, onClearError)

    fun upload(uri: Uri, replacing: SftpUploadConflict?) = model.uploadUri(node, uri, replacing, onError, onClearError)

    fun createFolder(name: String) =
        model.createFolder(node, name, { tell("Created $it") }, onMessage, onError, onClearError)

    fun rename(item: SftpFileItem, newName: String) =
        model.renameItem(node, item, newName, { tell("Renamed to $it") }, onMessage, onError, onClearError)

    fun delete(item: SftpFileItem) =
        model.deleteItem(node, item, { tell("Deleted $it") }, onMessage, onError, onClearError)

    fun saveDownload(download: SftpDownload, target: Uri) =
        model.saveDownload(download, target, onSaved = { banner.reportSuccess(it) }, onMessage = onMessage)

    fun shareDownload(item: SftpDownload) {
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", item.file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = context.contentResolver.getType(uri) ?: "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(item.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, "Share ${item.name}").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (e: Exception) {
            SafeLog.d("SftpExplorerSheet", "shareDownload: ${e.javaClass.simpleName}")
            banner.reportMessage("No app is available to share ${item.name}. Use Save to phone.")
        }
    }
}
