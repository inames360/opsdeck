package com.opsdeck.app.ui.components

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.DarkAppPalette
import com.opsdeck.app.ui.theme.LightAppPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

enum class FeedbackLevel(val icon: ImageVector) {
    INFO(Icons.Default.Info),
    SUCCESS(Icons.Default.CheckCircle),
    WARNING(Icons.Default.Warning),
    ERROR(Icons.Default.Error)
}

private class AppSnackbarVisuals(
    override val message: String,
    val level: FeedbackLevel,
    override val actionLabel: String?,
    override val duration: SnackbarDuration,
    override val withDismissAction: Boolean = false
) : SnackbarVisuals

/**
 * Screen-level feedback (replaces scattered Toasts): styled snackbars that sit above the bottom bar, can carry
 * an action, and are announced by TalkBack. Sheets and dialogs are windows above the page and have a snackbar host of
 * their own (see [rememberWindowSnackbarHost]); a message shows in the one that opened last.
 */
class AppMessenger internal constructor(
    hostState: SnackbarHostState,
    private val scope: CoroutineScope
) {
    private class Window(val hostState: SnackbarHostState) {
        /** The messages that show or wait here. */
        val messages = mutableListOf<Job>()
    }

    // The page itself, then the open sheets and dialogs. Only used on the main thread
    private val windows = mutableListOf(Window(hostState))
    private var lastNumber = 0
    private val locked = MutableStateFlow(false)

    /** True while a sheet or dialog lies above the page. */
    val isPageCovered: Boolean get() = windows.size > 1

    /** While [isLocked], messages that wait for the unlock are held back. */
    fun setLocked(isLocked: Boolean) {
        locked.value = isLocked
    }

    internal fun openWindow(hostState: SnackbarHostState) {
        windows += Window(hostState)
    }

    /** What still shows or waits in the window moves on to the one below it. */
    internal fun closeWindow(hostState: SnackbarHostState) {
        val window = windows.find { it.hostState === hostState } ?: return
        windows -= window
        window.messages.toList().forEach { it.cancel() }
    }

    /** [waitsForUnlock] is for results that name a server and can come while the app is locked. */
    fun show(
        message: String,
        level: FeedbackLevel = FeedbackLevel.INFO,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        waitsForUnlock: Boolean = false
    ) {
        val visuals = AppSnackbarVisuals(
            message = message,
            level = level,
            actionLabel = actionLabel,
            duration = when {
                actionLabel != null -> SnackbarDuration.Long
                level == FeedbackLevel.ERROR -> SnackbarDuration.Long
                else -> SnackbarDuration.Short
            }
        )
        val isSentUnlocked = !locked.value
        scope.launch {
            if (waitsForUnlock) locked.first { !it }
            val number = ++lastNumber
            var result = showIn(windows.last(), visuals)
            while (result == null) {
                // The lock closes the sheets. What stood in one of them is not for the page behind the lock
                if (waitsForUnlock || isSentUnlocked) locked.first { !it }
                // A newer message has taken its place
                if (number != lastNumber) return@launch
                result = showIn(windows.last(), visuals)
            }
            if (result == SnackbarResult.ActionPerformed) onAction?.invoke()
        }
    }

    /** Null when the window closed before the message had its time. */
    private suspend fun showIn(window: Window, visuals: AppSnackbarVisuals): SnackbarResult? = coroutineScope {
        var result: SnackbarResult? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            window.hostState.currentSnackbarData?.dismiss()
            result = window.hostState.showSnackbar(visuals)
        }
        window.messages += job
        job.join()
        window.messages -= job
        result
    }
}

val LocalAppMessenger = staticCompositionLocalOf<AppMessenger?> { null }

@Composable
fun rememberAppMessenger(hostState: SnackbarHostState): AppMessenger {
    val scope = rememberCoroutineScope()
    return remember(hostState, scope) { AppMessenger(hostState, scope) }
}

/** The snackbar host of an open sheet or dialog, for as long as it is open. Null where no messenger is provided. */
@Composable
internal fun rememberWindowSnackbarHost(): SnackbarHostState? {
    val messenger = LocalAppMessenger.current ?: return null
    val hostState = remember(messenger) { SnackbarHostState() }
    DisposableEffect(messenger, hostState) {
        messenger.openWindow(hostState)
        onDispose { messenger.closeWindow(hostState) }
    }
    return hostState
}

/** Falls back to a Toast where no messenger is provided (e.g. previews). */
fun AppMessenger?.notify(
    context: Context,
    message: String,
    level: FeedbackLevel = FeedbackLevel.INFO,
    waitsForUnlock: Boolean = false
) {
    if (this != null) show(message, level, waitsForUnlock = waitsForUnlock) else Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

@Composable
fun AppSnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    // The snackbar uses the inverse surface, so its icon takes the opposite theme's (contrast-checked) status colour
    val inverse = if (AppColors.isDark) LightAppPalette else DarkAppPalette
    SnackbarHost(hostState = hostState, modifier = modifier) { data ->
        val visuals = data.visuals as? AppSnackbarVisuals
        val level = visuals?.level ?: FeedbackLevel.INFO
        val iconTint: Color = when (level) {
            FeedbackLevel.INFO -> inverse.primary
            FeedbackLevel.SUCCESS -> inverse.success
            FeedbackLevel.WARNING -> inverse.warning
            FeedbackLevel.ERROR -> inverse.danger
        }
        Snackbar(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            shape = MaterialTheme.shapes.medium,
            action = data.visuals.actionLabel?.let { label ->
                {
                    TextButton(onClick = { data.performAction() }) {
                        Text(label, color = inverse.primary)
                    }
                }
            }
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(imageVector = level.icon, contentDescription = level.name.lowercase(), tint = iconTint, modifier = Modifier.size(20.dp))
                Text(text = data.visuals.message)
            }
        }
    }
}
