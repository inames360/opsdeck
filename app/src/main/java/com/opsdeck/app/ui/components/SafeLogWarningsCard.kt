package com.opsdeck.app.ui.components

import androidx.compose.material.icons.filled.DataObject
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.AppLogEntry
import com.opsdeck.app.model.AppLogLevel
import com.opsdeck.app.model.AppVersion
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class LogFilter(val label: String) {
    ALL("All"),
    ERRORS("Errors"),
    WARNINGS("Warnings"),
    VPN("VPN")
}

/**
 * Persistent App Error Log viewer card mounted in both Settings/Config and Network Diagnostics.
 * Shows live errors, crashes, warnings, and VPN/Xray probe diagnostics with filter, copy, share, and clear.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SafeLogWarningsCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val messenger = LocalAppMessenger.current
    val allEntries by SafeLog.entries.collectAsStateWithLifecycle()
    var activeFilter by remember { mutableStateOf(LogFilter.ALL) }
    var expandedEntryId by remember { mutableStateOf<Long?>(null) }

    val filtered = remember(allEntries, activeFilter) {
        allEntries.asReversed().filter { entry ->
            when (activeFilter) {
                LogFilter.ALL -> true
                LogFilter.ERRORS -> entry.level == AppLogLevel.ERROR || entry.level == AppLogLevel.CRASH
                LogFilter.WARNINGS -> entry.level == AppLogLevel.WARN
                LogFilter.VPN -> entry.tag.contains("vpn", ignoreCase = true) ||
                    entry.tag.contains("xray", ignoreCase = true) ||
                    entry.tag.contains("switch", ignoreCase = true) ||
                    entry.message.contains("Real MS", ignoreCase = true)
            }
        }
    }

    val errorCount = remember(allEntries) {
        allEntries.count { it.level == AppLogLevel.ERROR || it.level == AppLogLevel.CRASH }
    }
    val timeFormatter = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.US) }

    AppCard(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.BugReport,
                    contentDescription = null,
                    tint = when {
                        errorCount > 0 -> AppColors.danger
                        allEntries.isNotEmpty() -> AppColors.warning
                        else -> AppColors.success
                    },
                    modifier = Modifier.size(18.dp)
                )
                Column {
                    Text(
                        text = "App log",
                        style = MaterialTheme.typography.titleMedium,
                        color = AppColors.textPrimary
                    )
                    Text(
                        text = "Problems of the VPN, SSH and the app. Tap one with a trace for details.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                }
            }
            StatusChip(
                text = when {
                    errorCount > 0 -> if (errorCount == 1) "1 error" else "$errorCount errors"
                    allEntries.isEmpty() -> "No problems"
                    else -> if (allEntries.size == 1) "1 entry" else "${allEntries.size} entries"
                },
                level = when {
                    errorCount > 0 -> StatusLevel.CRITICAL
                    allEntries.isEmpty() -> StatusLevel.OK
                    else -> StatusLevel.WARNING
                }
            )
        }

        Spacer(Modifier.height(Spacing.sm))

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            LogFilter.entries.forEach { f ->
                val selected = activeFilter == f
                FilterChip(
                    selected = selected,
                    onClick = { activeFilter = f },
                    label = {
                        Text(
                            text = f.label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
            }
        }

        Spacer(Modifier.height(Spacing.xs))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = {
                    val export = SafeLog.formatAllForExport(AppVersion.getCurrentVersion(context))
                    ShareUtils.copyToClipboard(context, export, "OpsDeck Error Log", showLegacyToast = false)
                    messenger.notify(context, "Log copied", FeedbackLevel.SUCCESS)
                },
                enabled = allEntries.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Copy", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = {
                    val export = SafeLog.formatAllForExport(AppVersion.getCurrentVersion(context))
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "OpsDeck Error Log (${AppVersion.getCurrentVersion(context)})")
                        putExtra(Intent.EXTRA_TEXT, export)
                    }
                    runCatching {
                        val chooser = Intent.createChooser(sendIntent, "Share Error Log").apply {
                            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(chooser)
                    }.onFailure { err ->
                        SafeLog.w("ErrorLogUI", "shareLog", err)
                        messenger.notify(context, "No app to share with", FeedbackLevel.WARNING)
                    }
                },
                enabled = allEntries.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Share", fontSize = 12.sp)
            }
            Spacer(Modifier.weight(1f))
            MoreMenu(label = "More log actions") { close ->
                MoreMenuItem("Copy as JSON", Icons.Default.DataObject, onClick = {
                    close()
                    val jsonExport = SafeLog.exportStructuredJson(AppVersion.getCurrentVersion(context))
                    ShareUtils.copyToClipboard(context, jsonExport, "OpsDeck Diagnostics JSON", showLegacyToast = false)
                    messenger.notify(context, "Log copied as JSON", FeedbackLevel.SUCCESS)
                })
                MoreMenuItem("Clear the log", Icons.Default.DeleteSweep, enabled = allEntries.isNotEmpty(), color = AppColors.danger, onClick = {
                    close()
                    SafeLog.clear()
                    expandedEntryId = null
                    messenger.notify(context, "Log cleared", FeedbackLevel.INFO)
                })
            }
        }

        Spacer(Modifier.height(Spacing.sm))
        if (filtered.isEmpty()) {
            Text(
                text = if (allEntries.isEmpty()) {
                    "No errors or warnings recorded yet."
                } else {
                    "No entries match the ${activeFilter.label} filter."
                },
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textMuted
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AppColors.background, RoundedCornerShape(10.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val visible = filtered.take(MAX_VISIBLE_ENTRIES)
                visible.forEachIndexed { idx, entry ->
                    LogEntryRow(
                        entry = entry,
                        timeText = timeFormatter.format(Date(entry.timestampMs)),
                        expanded = expandedEntryId == entry.id,
                        onToggleExpand = {
                            if (entry.stackTrace.isNotBlank()) {
                                expandedEntryId = if (expandedEntryId == entry.id) null else entry.id
                            }
                        }
                    )
                    if (idx < visible.size - 1) {
                        HorizontalDivider(color = AppColors.outline.copy(alpha = 0.45f))
                    }
                }
                olderLogEntriesText(filtered.size - visible.size)?.let { older ->
                    Text(text = older, style = MaterialTheme.typography.bodySmall, color = AppColors.textMuted)
                }
            }
        }
    }
}

private const val MAX_VISIBLE_ENTRIES = 40

/** Null when the page shows everything. */
internal fun olderLogEntriesText(count: Int): String? = when {
    count <= 0 -> null
    count == 1 -> "1 older entry is not shown here. Use Copy to see all."
    else -> "$count older entries are not shown here. Use Copy to see all."
}

@Composable
private fun LogEntryRow(
    entry: AppLogEntry,
    timeText: String,
    expanded: Boolean,
    onToggleExpand: () -> Unit
) {
    val levelColor = when (entry.level) {
        AppLogLevel.CRASH, AppLogLevel.ERROR -> AppColors.danger
        AppLogLevel.WARN -> AppColors.warning
        AppLogLevel.INFO -> AppColors.primary
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = entry.stackTrace.isNotBlank(), onClick = onToggleExpand),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = entry.level.shortTag,
                style = AppTextStyles.mono,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = levelColor
            )
            Text(
                text = timeText,
                style = AppTextStyles.mono,
                fontSize = 12.sp,
                color = AppColors.textMuted
            )
            Text(
                text = "[${entry.tag}]",
                style = AppTextStyles.mono,
                fontSize = 12.sp,
                color = AppColors.textSecondary,
                // Takes the rest of the line, so a long tag leaves room for "Trace"
                modifier = Modifier.weight(1f)
            )
            if (entry.stackTrace.isNotBlank()) {
                Text(
                    text = if (expanded) "Hide trace" else "Trace",
                    fontSize = 12.sp,
                    color = AppColors.primary
                )
            }
        }
        Text(
            text = entry.message,
            style = AppTextStyles.mono,
            fontSize = 12.sp,
            color = AppColors.textPrimary
        )
        if (expanded && entry.stackTrace.isNotBlank()) {
            Text(
                text = entry.stackTrace,
                style = AppTextStyles.mono,
                fontSize = 12.sp,
                color = AppColors.textMuted,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}
