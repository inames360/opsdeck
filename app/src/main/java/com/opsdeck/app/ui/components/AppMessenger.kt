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
 * an action, and are announced by TalkBack. Modal sheets draw above the snackbar host, so they use inline banners.
 */
class AppMessenger internal constructor(
    private val hostState: SnackbarHostState,
    private val scope: CoroutineScope
) {
    fun show(
        message: String,
        level: FeedbackLevel = FeedbackLevel.INFO,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        scope.launch {
            hostState.currentSnackbarData?.dismiss()
            val result = hostState.showSnackbar(
                AppSnackbarVisuals(
                    message = message,
                    level = level,
                    actionLabel = actionLabel,
                    duration = when {
                        actionLabel != null -> SnackbarDuration.Long
                        level == FeedbackLevel.ERROR -> SnackbarDuration.Long
                        else -> SnackbarDuration.Short
                    }
                )
            )
            if (result == SnackbarResult.ActionPerformed) onAction?.invoke()
        }
    }
}

val LocalAppMessenger = staticCompositionLocalOf<AppMessenger?> { null }

@Composable
fun rememberAppMessenger(hostState: SnackbarHostState): AppMessenger {
    val scope = rememberCoroutineScope()
    return remember(hostState, scope) { AppMessenger(hostState, scope) }
}

/** Falls back to a Toast where no messenger is provided (e.g. previews). */
fun AppMessenger?.notify(context: Context, message: String, level: FeedbackLevel = FeedbackLevel.INFO) {
    if (this != null) show(message, level) else Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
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
