package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.window.DialogProperties

/** True while the app lock covers the screen. */
val LocalAppLocked = compositionLocalOf { false }

/**
 * The lock screen is a window of its own, and a window that opens later lies above it: a file that was still being
 * read could show its import dialog there. So nothing new opens while the app is locked; it opens after the unlock.
 * What was already open stays below the lock screen and keeps its state.
 */
@Composable
private fun mayOpenWindow(): Boolean {
    val isLocked = LocalAppLocked.current
    var isOpened by remember { mutableStateOf(!isLocked) }
    if (!isLocked && !isOpened) isOpened = true
    return isOpened
}

/** Use this instead of the Material one, see [mayOpenWindow]. Messages show below the text while it is open. */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    shape: Shape = AlertDialogDefaults.shape,
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    properties: DialogProperties = DialogProperties()
) {
    if (!mayOpenWindow()) return
    // Without a text there is no place for a message, so it stays where it was
    val snackbarHost = if (text != null) rememberWindowSnackbarHost() else null
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = if (text == null || snackbarHost == null) {
            text
        } else {
            {
                Column {
                    Box(Modifier.weight(1f, fill = false)) { text() }
                    AppSnackbarHost(snackbarHost)
                }
            }
        },
        shape = shape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        properties = properties
    )
}

/** Use this instead of the one of Compose UI, see [mayOpenWindow]. Messages show at its bottom while it is open. */
@Composable
fun Dialog(onDismissRequest: () -> Unit, properties: DialogProperties = DialogProperties(), content: @Composable () -> Unit) {
    if (!mayOpenWindow()) return
    val snackbarHost = rememberWindowSnackbarHost()
    androidx.compose.ui.window.Dialog(onDismissRequest, properties) {
        if (snackbarHost == null) {
            content()
        } else {
            Box {
                content()
                AppSnackbarHost(snackbarHost, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding())
            }
        }
    }
}

/** Use this instead of the Material one, see [mayOpenWindow]. Messages show at its bottom while it is open. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModalBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    containerColor: Color,
    contentColor: Color = androidx.compose.material3.contentColorFor(containerColor),
    content: @Composable ColumnScope.() -> Unit
) {
    if (!mayOpenWindow()) return
    val snackbarHost = rememberWindowSnackbarHost()
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = containerColor,
        contentColor = contentColor
    ) {
        if (snackbarHost == null) {
            content()
        } else {
            Box(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth(), content = content)
                // The sheet keeps clear of the bars and the keyboard itself; this only adds what it left over
                AppSnackbarHost(snackbarHost, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding())
            }
        }
    }
}
