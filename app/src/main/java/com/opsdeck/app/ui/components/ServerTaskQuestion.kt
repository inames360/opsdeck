package com.opsdeck.app.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import com.opsdeck.app.ops.ServerTask

/** Asks before [task] interrupts something on [host]. Every page that starts the task shows the same window. */
@Composable
fun ServerTaskQuestion(task: ServerTask, host: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val question = task.question ?: return
    ConfirmActionDialog(
        title = task.questionTitle(host),
        message = question.warning(host),
        confirmLabel = question.confirmLabel,
        icon = if (task == ServerTask.RELOAD_FIREWALL) Icons.Default.Warning else Icons.Default.RestartAlt,
        onConfirm = onConfirm,
        onDismiss = onDismiss
    )
}
