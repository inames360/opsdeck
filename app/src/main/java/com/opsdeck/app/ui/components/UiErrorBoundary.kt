package com.opsdeck.app.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import kotlinx.coroutines.delay

/**
 * Inline status banner state for a screen or sheet. Errors stay until dismissed or retried; successes auto-clear.
 * (Name kept from the original error-only version so existing call sites keep working.)
 */
class ErrorBoundaryController {
    var currentError by mutableStateOf<String?>(null)
        private set
    var level by mutableStateOf(FeedbackLevel.ERROR)
        private set

    private fun formatActionableMessage(raw: String): String {
        val redacted = com.opsdeck.app.model.LogRedactor.redact(raw)
        val bounded = if (redacted.length > 1000) redacted.take(1000) + "…" else redacted
        val lower = bounded.lowercase()
        return when {
            lower.contains("hostkey has been changed") || lower.contains("host key has been changed") ->
                "The SSH key of this node has changed. If you reinstalled the node, remove the old key in Settings > SSH sign-in. If not, someone may be intercepting the connection."
            lower.contains("reject hostkey") || lower.contains("unknownhostkey") ->
                "This node is not in your list of known hosts. Add its key in Settings > SSH sign-in, or turn off \"Only connect to known hosts\" there."
            else -> bounded
        }
    }

    fun reportError(throwable: Throwable) {
        show(formatActionableMessage(throwable.localizedMessage ?: throwable.javaClass.simpleName), FeedbackLevel.ERROR)
    }

    fun reportMessage(message: String) = show(formatActionableMessage(message), FeedbackLevel.ERROR)

    fun reportWarning(message: String) = show(message, FeedbackLevel.WARNING)

    fun reportSuccess(message: String) = show(message, FeedbackLevel.SUCCESS)

    fun reportInfo(message: String) = show(message, FeedbackLevel.INFO)

    private fun show(message: String, newLevel: FeedbackLevel) {
        level = newLevel
        currentError = message
    }

    fun clear() {
        currentError = null
    }

    /** True while an [ErrorBoundaryBanner] for this controller is part of the screen. */
    internal var isBannerShown = false

    /** A result that comes after its page was closed goes to the message bar instead, so that it is seen. */
    internal fun passOnIfHidden(messenger: AppMessenger?, context: Context) {
        if (isBannerShown) return
        val message = currentError ?: return
        messenger.notify(context, splitBannerMessage(message).first, level, waitsForUnlock = true)
        clear()
    }
}

@Composable
fun rememberErrorBoundary(): ErrorBoundaryController {
    return remember { ErrorBoundaryController() }
}

/**
 * Long technical errors (an SSH login lists one failure per address it tried) become their first sentence plus details,
 * one item per line. Short messages come back whole. The "ERROR:" prefix is dropped: the banner's icon says it.
 */
internal fun splitBannerMessage(message: String): Pair<String, String?> {
    val text = message.removePrefix("ERROR:").trim()
    if (text.length <= 140) return text to null
    val sentenceEnd = text.indexOf(". ")
    val hasSentence = sentenceEnd in 15..140
    val headline = if (hasSentence) text.substring(0, sentenceEnd + 1) else text.take(120).trimEnd() + "…"
    val rest = if (hasSentence) text.substring(sentenceEnd + 2) else text
    return headline to rest.split("; ").joinToString("\n") { it.trim() }
}

@Composable
fun ErrorBoundaryBanner(
    controller: ErrorBoundaryController,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null
) {
    DisposableEffect(controller) {
        controller.isBannerShown = true
        onDispose { controller.isBannerShown = false }
    }
    val message = controller.currentError ?: return
    val level = controller.level
    var showDetails by remember(message) { mutableStateOf(false) }
    if (level == FeedbackLevel.SUCCESS || level == FeedbackLevel.INFO) {
        LaunchedEffect(message, level) {
            delay(4_000)
            if (controller.currentError == message) controller.clear()
        }
    }
    val color = when (level) {
        FeedbackLevel.INFO -> AppColors.primary
        FeedbackLevel.SUCCESS -> AppColors.success
        FeedbackLevel.WARNING -> AppColors.warning
        FeedbackLevel.ERROR -> AppColors.danger
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.medium,
        color = color.softTint(),
        contentColor = AppColors.textPrimary
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = if (showDetails) Alignment.Top else Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = level.icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier
                    .padding(top = if (showDetails) 6.dp else 0.dp)
                    .size(20.dp)
            )
            FeedbackMessage(
                message = message,
                showDetails = showDetails,
                onToggleDetails = { showDetails = !showDetails },
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp)
            )
            if (onRetry != null && level == FeedbackLevel.ERROR) {
                TextButton(onClick = {
                    controller.clear()
                    onRetry()
                }) {
                    Icon(imageVector = Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("Retry", modifier = Modifier.padding(start = 4.dp))
                }
            }
            IconButton(onClick = { controller.clear() }) {
                Icon(imageVector = Icons.Default.Close, contentDescription = "Dismiss message", tint = AppColors.textSecondary)
            }
        }
    }
}

/** A feedback message's first sentence, with any long technical tail (selectable, monospace) behind a "Details" toggle. */
@Composable
fun FeedbackMessage(
    message: String,
    showDetails: Boolean,
    onToggleDetails: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (headline, details) = remember(message) { splitBannerMessage(message) }
    Column(modifier = modifier) {
        Text(text = headline, style = MaterialTheme.typography.bodySmall, color = AppColors.textPrimary)
        if (details != null) {
            if (showDetails) {
                SelectionContainer {
                    Text(
                        text = details,
                        style = MaterialTheme.typography.labelSmall.merge(AppTextStyles.mono),
                        color = AppColors.textSecondary,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
            TextButton(onClick = onToggleDetails, contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)) {
                Text(if (showDetails) "Hide details" else "Details")
            }
        }
    }
}
