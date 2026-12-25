package com.opsdeck.app.ui.components

import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SshCommands
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.opsdeck.app.model.DockerContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.DarkAppPalette
import com.opsdeck.app.ui.theme.Spacing

internal enum class LogSeverityFilter(val label: String) {
    ALL("All"),
    ERRORS("Errors"),
    WARNINGS("Warn+")
}

/** Pure-JVM helper filtering live log lines by search query and severity level. */
internal fun filterLogLines(
    lines: List<String>,
    query: String,
    severity: LogSeverityFilter
): List<String> {
    val q = query.trim()
    return lines.filter { line ->
        val matchesSeverity = when (severity) {
            LogSeverityFilter.ALL -> true
            LogSeverityFilter.ERRORS -> isErrorLogLine(line)
            LogSeverityFilter.WARNINGS -> isErrorLogLine(line) || line.contains("warn", ignoreCase = true)
        }
        matchesSeverity && (q.isEmpty() || line.contains(q, ignoreCase = true))
    }
}

internal fun isErrorLogLine(line: String): Boolean =
    line.startsWith("[STREAM ERROR") ||
        line.contains("error", ignoreCase = true) ||
        line.contains("fail", ignoreCase = true) ||
        line.contains("fatal", ignoreCase = true) ||
        line.contains("panic", ignoreCase = true)

@Composable
fun ContainerLogsSheet(
    node: FleetNode,
    container: DockerContainer,
    onDismiss: () -> Unit
) {
    LiveLogSheet(
        node = node,
        title = "Logs · ${container.name}",
        subtitle = "${node.hostname} · ${container.image}",
        command = buildContainerLogsCommand(container.name),
        onDismiss = onDismiss
    )
}

/** System journal (falls back to syslog/messages on hosts without journald). */
@Composable
fun SystemLogsSheet(node: FleetNode, onDismiss: () -> Unit) {
    LiveLogSheet(
        node = node,
        title = "System logs",
        subtitle = "${node.hostname} · journalctl -f",
        command = "sudo -n journalctl -n 150 -f --no-pager 2>&1 || journalctl -n 150 -f --no-pager 2>&1 || " +
            "tail -n 150 -f /var/log/syslog /var/log/messages 2>&1",
        onDismiss = onDismiss
    )
}

/** Streams a long-running command over SSH into a capped, searchable, auto-scrolling, colour-coded log view. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LiveLogSheet(
    node: FleetNode,
    title: String,
    subtitle: String,
    command: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sshSession = remember(context) { AppContainer.get(context).sshSession }
    val lifecycleOwner = LocalLifecycleOwner.current
    val listState = rememberLazyListState()
    val banner = rememberErrorBoundary()
    var autoScrollEnabled by rememberSaveable(node.hostname, command) { mutableStateOf(true) }
    var streamPaused by rememberSaveable(node.hostname, command) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(node.hostname, command) { mutableStateOf("") }
    var severityFilter by rememberSaveable(node.hostname, command) { mutableStateOf(LogSeverityFilter.ALL) }
    var streamGeneration by remember { mutableIntStateOf(0) }
    var isStreaming by remember { mutableStateOf(true) }
    val liveLogs = remember(node.hostname, command) { mutableStateListOf<String>() }

    val filteredLogs by remember(liveLogs, searchQuery, severityFilter) {
        derivedStateOf { filterLogLines(liveLogs, searchQuery, severityFilter) }
    }

    LaunchedEffect(node.hostname, command, streamPaused, streamGeneration) {
        if (streamPaused) {
            isStreaming = false
            return@LaunchedEffect
        }
        var hasStarted = streamGeneration > 0
        var hasEnded = false
        // Off screen nobody reads the log, and the stream would keep the radio and the SSH session awake
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (hasEnded) return@repeatOnLifecycle
            // The command prints the last lines again, so a new stream starts from an empty view
            if (hasStarted) liveLogs.clear()
            hasStarted = true
            isStreaming = true
            banner.clear()
            try {
                sshSession.streamCommandOutput(node = node, command = command, context = context) { line ->
                    if (liveLogs.size >= 550) {
                        liveLogs.removeRange(0, 50)
                    }
                    val sanitized = line.replace(ANSI_ESCAPE_REGEX, "")
                    liveLogs.add(if (sanitized.length > MAX_LOG_LINE_CHARS) sanitized.take(MAX_LOG_LINE_CHARS) + "…" else sanitized)
                }
                hasEnded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                hasEnded = true
                banner.reportError(e)
            } finally {
                isStreaming = false
                // The clean-up on leaving the app skipped this session because the stream was still using it
                if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    withContext(NonCancellable + Dispatchers.IO) { sshSession.disconnectIdleBackgroundSessions() }
                }
            }
        }
    }

    LaunchedEffect(filteredLogs.size, autoScrollEnabled) {
        if (autoScrollEnabled && filteredLogs.isNotEmpty()) listState.scrollToItem(filteredLogs.lastIndex)
    }

    val term = DarkAppPalette
    AppBottomSheet(onDismiss = onDismiss) {
        SheetHeader(
            title = title,
            subtitle = subtitle,
            icon = Icons.Default.Description,
            iconTint = AppColors.accent,
            onClose = onDismiss
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            ErrorBoundaryBanner(controller = banner)

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Filter logs (e.g. error, timeout, 502)…") },
                leadingIcon = {
                    Icon(imageVector = Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(imageVector = Icons.Default.Clear, contentDescription = "Clear filter", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                StatusChip(
                    text = if (isStreaming) "Live (${filteredLogs.size}/${liveLogs.size})" else "Ended (${filteredLogs.size})",
                    level = if (isStreaming) StatusLevel.OK else StatusLevel.UNKNOWN
                )
                FilterChip(
                    selected = !streamPaused && isStreaming,
                    onClick = {
                        if (isStreaming) {
                            streamPaused = true
                        } else {
                            streamPaused = false
                            streamGeneration++
                        }
                    },
                    label = { Text(if (isStreaming) "Pause" else "Reconnect") }
                )
                FilterChip(
                    selected = autoScrollEnabled,
                    onClick = { autoScrollEnabled = !autoScrollEnabled },
                    label = { Text("Auto-scroll") }
                )
                LogSeverityFilter.entries.forEach { level ->
                    FilterChip(
                        selected = severityFilter == level,
                        onClick = { severityFilter = level },
                        label = { Text(level.label) }
                    )
                }
                TextButton(onClick = { liveLogs.clear() }) {
                    Icon(imageVector = Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("Clear", modifier = Modifier.padding(start = 4.dp))
                }
                TextButton(onClick = {
                    val joined = filteredLogs.joinToString("\n")
                    val bounded = if (joined.length > MAX_CLIPBOARD_CHARS) joined.takeLast(MAX_CLIPBOARD_CHARS) else joined
                    val redacted = com.opsdeck.app.model.LogRedactor.redact(bounded)
                    ShareUtils.copyToClipboard(context, redacted, title, showLegacyToast = false)
                    banner.reportSuccess("Copied ${filteredLogs.size} lines")
                }, enabled = filteredLogs.isNotEmpty()) {
                    Icon(imageVector = Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("Copy", modifier = Modifier.padding(start = 4.dp))
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(360.dp)
                    .background(term.terminalBackground, MaterialTheme.shapes.medium)
                    .padding(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (filteredLogs.isEmpty()) {
                    item {
                        Text(
                            text = when {
                                liveLogs.isEmpty() && isStreaming -> "Connecting over SSH…"
                                liveLogs.isNotEmpty() -> "No lines match filter."
                                else -> "No output."
                            },
                            style = AppTextStyles.mono,
                            color = term.textMuted
                        )
                    }
                }
                itemsIndexed(filteredLogs) { _, logLine ->
                    Text(
                        text = logLine,
                        style = AppTextStyles.mono,
                        color = when {
                            isErrorLogLine(logLine) -> term.danger
                            logLine.contains("warn", true) -> term.warning
                            logLine.contains("info", true) -> term.success
                            else -> term.terminalText
                        }
                    )
                }
            }
            Spacer(Modifier.height(Spacing.lg))
        }
    }
}

/** Builds a shell-safe `docker logs -f` command with a single-quoted container name. */
internal fun buildContainerLogsCommand(containerName: String): String {
    val quoted = SshCommands.shellQuote(containerName.trim())
    return "sudo -n docker logs -f --tail 100 $quoted 2>&1 || docker logs -f --tail 100 $quoted 2>&1"
}

/** CSI colour/cursor sequences (ESC [ ... final byte) plus a few lone ESC controls. */
private const val MAX_LOG_LINE_CHARS = 2048
private const val MAX_CLIPBOARD_CHARS = 250_000

private val ANSI_ESCAPE_REGEX = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]|\u001B[()][A-Za-z0-9]|\u001B[=>]")
