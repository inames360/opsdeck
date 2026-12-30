package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.Transfer
import com.opsdeck.app.model.TransferDirection
import com.opsdeck.app.model.TransferState
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing

private val Transfer.isUpload: Boolean get() = direction == TransferDirection.UPLOAD

/** A download that is done has its own card with Save and Share. */
internal fun Transfer.finishedDownload(saving: Set<Long>): SftpDownload? {
    val done = file?.takeIf { state == TransferState.DONE && !isUpload } ?: return null
    return SftpDownload(id, node.hostname, name, done, bytes, isSaving = id in saving)
}

/** One line on how far a transfer is, or how it ended. */
internal fun transferStatusText(transfer: Transfer): String {
    val host = transfer.node.hostname
    val way = if (transfer.isUpload) "to $host" else "from $host"
    val size = SftpPathHelper.formatEntrySize(false, transfer.bytes)
    return when (transfer.state) {
        TransferState.WAITING -> (if (transfer.isUpload) "Upload " else "Download ") + "$way waits for others"
        TransferState.RUNNING -> transfer.reason ?: run {
            val doing = if (transfer.isUpload) "Uploading" else "Downloading"
            val percent = SftpPathHelper.computeTransferPercent(transfer.bytes, transfer.total)
            if (transfer.total > 0L) "$doing $way, $percent% of ${SftpPathHelper.formatEntrySize(false, transfer.total)}" else "$doing $way, $size"
        }
        TransferState.DONE -> (if (transfer.isUpload) "Uploaded " else "Downloaded ") + "$way ($size)"
        TransferState.FAILED -> transfer.reason ?: "Failed"
        TransferState.CANCELLED -> "Cancelled"
    }
}

/** Uploads and downloads of all servers, because at most a few run at once and the others wait for them. */
@Composable
internal fun SftpTransferList(
    transfers: List<Transfer>,
    onCancel: (Transfer) -> Unit,
    onRetry: (Transfer) -> Unit,
    onClear: (Transfer) -> Unit,
    onClearFinished: () -> Unit
) {
    val shown = transfers.filter { it.finishedDownload(emptySet()) == null }
    if (shown.isEmpty()) return
    AppCard(modifier = Modifier.fillMaxWidth()) {
        SectionHeader(
            title = "Transfers",
            action = {
                if (shown.count { !it.isActive } > 1) TextButton(onClick = onClearFinished) { Text("Clear finished") }
            }
        )
        shown.forEach { transfer ->
            key(transfer.id) {
                TransferRow(transfer, onCancel = { onCancel(transfer) }, onRetry = { onRetry(transfer) }, onClear = { onClear(transfer) })
            }
        }
    }
}

@Composable
private fun TransferRow(transfer: Transfer, onCancel: () -> Unit, onRetry: () -> Unit, onClear: () -> Unit) {
    val verb = if (transfer.isUpload) "upload" else "download"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = transfer.name,
                style = AppTextStyles.mono,
                color = AppColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (transfer.state == TransferState.RUNNING) {
                if (transfer.total > 0L) {
                    UsageBar(fraction = transfer.bytes.toFloat() / transfer.total.toFloat(), level = StatusLevel.OK)
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            Text(
                text = transferStatusText(transfer),
                style = MaterialTheme.typography.bodySmall,
                color = if (transfer.state == TransferState.FAILED) AppColors.danger else AppColors.textSecondary
            )
        }
        if (transfer.isActive) {
            TextButton(onClick = onCancel, modifier = Modifier.semantics { contentDescription = "Cancel the $verb of ${transfer.name}" }) {
                Text("Cancel")
            }
        } else {
            if (transfer.state == TransferState.FAILED) {
                TextButton(onClick = onRetry, modifier = Modifier.semantics { contentDescription = "Try the $verb of ${transfer.name} again" }) {
                    Text("Retry")
                }
            }
            IconButton(onClick = onClear) {
                Icon(Icons.Default.Close, contentDescription = "Remove ${transfer.name} from the list", tint = AppColors.textSecondary)
            }
        }
    }
}

/** What to say when [transfer] has ended. Null when the open list of the files sheet already shows it. */
internal fun transferEndText(transfer: Transfer, isListOpen: Boolean): Pair<String, FeedbackLevel>? {
    val host = transfer.node.hostname
    return when {
        transfer.isUpload && transfer.state == TransferState.DONE -> "Uploaded ${transfer.name} (${transfer.bytes / 1024} KB)" to FeedbackLevel.SUCCESS
        isListOpen -> null
        transfer.state == TransferState.DONE -> "Downloaded ${transfer.name}. Open the files of $host to save or share it" to FeedbackLevel.SUCCESS
        transfer.isUpload -> "Couldn't upload ${transfer.name} to $host: ${transfer.reason}" to FeedbackLevel.ERROR
        else -> "Couldn't download ${transfer.name} from $host: ${transfer.reason}" to FeedbackLevel.ERROR
    }
}

/** Tells how transfers ended, whatever page is open. While the app is in the background they wait in the manager. */
@Composable
internal fun TransferMessages(messenger: AppMessenger, isListOpen: Boolean) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val transfers = remember(context) { AppContainer.get(context).transfers }
    val currentIsListOpen by rememberUpdatedState(isListOpen)
    LaunchedEffect(transfers, messenger, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            transfers.endings.collect { ended ->
                transferEndText(ended, currentIsListOpen)?.let { (text, level) -> messenger.show(text, level, waitsForUnlock = true) }
            }
        }
    }
}
