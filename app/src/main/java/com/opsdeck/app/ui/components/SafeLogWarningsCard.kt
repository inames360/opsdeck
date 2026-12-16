package com.opsdeck.app.ui.components

import android.content.Context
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
import androidx.compose.material3.TextButton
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
    VPN("VPN / Xray")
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
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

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
                        text = "App Error Log (${filtered.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = AppColors.textPrimary
                    )
                    Text(
                        text = "Persistent VPN, Xray, SSH & crash logs (tap an entry for stack trace)",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                }
            }
            StatusChip(
                text = when {
                    errorCount > 0 -> "$errorCount err"
                    allEntries.isEmpty() -> "Clean"
                    else -> "${allEntries.size}"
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
                            fontSize = 11.sp,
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
                    messenger.notify(context, "Copied ${allEntries.size} log entry(ies)", FeedbackLevel.SUCCESS)
                },
                enabled = allEntries.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Copy", fontSize = 11.sp)
            }
            OutlinedButton(
                onClick = {
                    val jsonExport = SafeLog.exportStructuredJson(AppVersion.getCurrentVersion(context))
                    ShareUtils.copyToClipboard(context, jsonExport, "OpsDeck Diagnostics JSON", showLegacyToast = false)
                    messenger.notify(context, "Copied structured JSON (${allEntries.size} entries)", FeedbackLevel.SUCCESS)
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("JSON", fontSize = 11.sp)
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
                        messenger.notify(context, "Could not open share sheet", FeedbackLevel.WARNING)
                    }
                },
                enabled = allEntries.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Share", fontSize = 11.sp)
            }
            Spacer(Modifier.weight(1f))
            if (allEntries.isNotEmpty()) {
                TextButton(
                    onClick = {
                        SafeLog.clear()
                        expandedEntryId = null
                        messenger.notify(context, "Cleared App Error Log", FeedbackLevel.INFO)
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = AppColors.danger, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Clear", fontSize = 11.sp, color = AppColors.danger)
                }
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
                val visible = filtered.take(40)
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
            }
        }
    }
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
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = levelColor
            )
            Text(
                text = timeText,
                style = AppTextStyles.mono,
                fontSize = 11.sp,
                color = AppColors.textMuted
            )
            Text(
                text = "[${entry.tag}]",
                style = AppTextStyles.mono,
                fontSize = 11.sp,
                color = AppColors.textSecondary
            )
            if (entry.stackTrace.isNotBlank()) {
                Spacer(Modifier.weight(1f))
                Text(
                    text = if (expanded) "Hide trace" else "Trace",
                    fontSize = 11.sp,
                    color = AppColors.primary
                )
            }
        }
        Text(
            text = entry.message,
            style = AppTextStyles.mono,
            fontSize = 11.sp,
            color = AppColors.textPrimary
        )
        if (expanded && entry.stackTrace.isNotBlank()) {
            Text(
                text = entry.stackTrace,
                style = AppTextStyles.mono,
                fontSize = 11.sp,
                color = AppColors.textMuted,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}
