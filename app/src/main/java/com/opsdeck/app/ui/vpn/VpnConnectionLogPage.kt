package com.opsdeck.app.ui.vpn

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.BlockedSiteLog
import com.opsdeck.app.vpn.ConnectionLog
import com.opsdeck.app.vpn.LoggedConnection
import com.opsdeck.app.vpn.RouteLane
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.info
import com.opsdeck.app.vpn.usesTrafficRoutes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Which connections the page shows. */
internal enum class ConnectionFilter(@param:StringRes val labelRes: Int, val kind: TrafficKind? = null) {
    ALL(R.string.vpn_log_all),
    PROBLEMS(R.string.vpn_log_problems),
    AI(R.string.vpn_route_ai, TrafficKind.AI),
    HONG_KONG(R.string.vpn_route_hk, TrafficKind.HONG_KONG),
    CHINA(R.string.vpn_route_cn, TrafficKind.CHINA),
    REST(R.string.vpn_route_rest);

    /** Without "Different routes" there is nothing to tell apart. */
    val needsRoutes: Boolean get() = kind != null || this == REST

    fun accepts(connection: LoggedConnection, nowMs: Long): Boolean = when (this) {
        ALL -> true
        PROBLEMS -> connection.isProblem(nowMs)
        REST -> connection.lane == RouteLane.SERVER || connection.lane == RouteLane.DIRECT
        else -> connection.lane?.kind == kind
    }
}

@Stable
internal class ConnectionLogPageState {
    var filter by mutableStateOf(ConnectionFilter.ALL)
    var connections by mutableStateOf(emptyList<LoggedConnection>())
    var nowMs by mutableLongStateOf(System.currentTimeMillis())

    /** Newest first. */
    fun shown(): List<LoggedConnection> = connections.asReversed().filter { filter.accepts(it, nowMs) }
}

/** Keeps [state] up to date while the page is on the screen. The core can write many lines a second. */
@Composable
internal fun FollowConnectionLog(state: ConnectionLogPageState) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(state, owner) {
        withContext(Dispatchers.IO) { ConnectionLog.load(context) }
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var seen = -1L
            while (true) {
                val latest = ConnectionLog.changes.value
                if (latest != seen) state.connections = withContext(Dispatchers.Default) { ConnectionLog.connections() }
                seen = latest
                state.nowMs = System.currentTimeMillis()
                delay(REFRESH_MS)
            }
        }
    }
}

private const val REFRESH_MS = 1_000L

@Composable
internal fun rememberConnectionLogOn(): Boolean {
    val context = LocalContext.current
    LaunchedEffect(context) { withContext(Dispatchers.IO) { ConnectionLog.load(context) } }
    val isOn by ConnectionLog.isOn.collectAsStateWithLifecycle()
    return isOn
}

internal fun LazyListScope.vpnConnectionLogPageItems(settings: VpnSettings, state: ConnectionLogPageState, isConnected: Boolean, installedApps: List<InstalledAppItem>) {
    val shown = state.shown()
    val labels = installedApps.associate { it.packageName to it.label }
    item(key = "log_switch") { LogSwitchCard(settings, state, isConnected, Modifier.padding(bottom = 12.dp)) }
    item(key = "log_filter") { LogFilters(settings, state) }
    if (shown.isEmpty()) {
        item(key = "log_empty") { EmptyLog(isEmptyByFilter = state.connections.isNotEmpty()) }
        return
    }
    itemsIndexed(shown, key = { _, connection -> connection.id }, contentType = { _, _ -> "connection" }) { index, connection ->
        ConnectionRow(
            connection, appName = connection.app?.let { labels[it] ?: it }, isUnanswered = connection.isUnanswered(state.nowMs),
            hasRoutes = settings.usesTrafficRoutes, modifier = Modifier.background(AppColors.surface, groupedRowShape(index, shown.size))
        )
    }
}

@Composable
private fun LogSwitchCard(settings: VpnSettings, state: ConnectionLogPageState, isConnected: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val isOn = rememberConnectionLogOn()
    val small = MaterialTheme.typography.bodySmall
    AppCard(modifier = modifier, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
        SwitchRow(
            title = stringResource(R.string.vpn_log_switch),
            subtitle = stringResource(R.string.vpn_log_switch_hint),
            checked = isOn,
            onCheckedChange = { ConnectionLog.setOn(context, it) },
            titleStyle = MaterialTheme.typography.titleSmall
        )
        val problem = when {
            !isOn -> null
            settings.tunnelMode == VpnTunnelMode.PROXY_ONLY && !settings.adBlockOnlyMode -> R.string.vpn_log_proxy
            !isConnected -> R.string.vpn_log_vpn_off
            !BlockedSiteLog.seesConnections -> R.string.vpn_log_reconnect
            else -> null
        }
        if (problem != null) Text(stringResource(problem), style = small, color = AppColors.warning, modifier = Modifier.padding(top = 4.dp))
        Text(
            stringResource(R.string.vpn_log_note, ConnectionLog.MAX_CONNECTIONS), style = small, color = AppColors.textSecondary,
            modifier = Modifier.padding(vertical = 6.dp)
        )
        if (state.connections.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShareReportButton(settings, R.string.vpn_log_share, Modifier.weight(1f))
                OutlinedButton(
                    onClick = {
                        ConnectionLog.clear()
                        state.connections = emptyList()
                    },
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.vpn_clear), fontSize = 12.sp) }
            }
            Text(stringResource(R.string.vpn_log_share_hint), style = small, color = AppColors.textSecondary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LogFilters(settings: VpnSettings, state: ConnectionLogPageState) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
        ConnectionFilter.entries.filter { settings.usesTrafficRoutes || !it.needsRoutes || it == state.filter }.forEach { filter ->
            key(filter) {
                FilterChip(
                    selected = filter == state.filter,
                    onClick = { state.filter = filter },
                    label = { Text("${stringResource(filter.labelRes)} ${state.connections.count { filter.accepts(it, state.nowMs) }}") }
                )
            }
        }
    }
}

@Composable
private fun EmptyLog(isEmptyByFilter: Boolean) {
    val isOn by ConnectionLog.isOn.collectAsStateWithLifecycle()
    val text = when {
        isEmptyByFilter -> R.string.vpn_log_none_here
        isOn -> R.string.vpn_log_none_yet
        else -> R.string.vpn_log_none_off
    }
    AppCard { Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = AppColors.textSecondary) }
}

@Composable
private fun ConnectionRow(connection: LoggedConnection, appName: String?, isUnanswered: Boolean, hasRoutes: Boolean, modifier: Modifier) {
    val small = MaterialTheme.typography.bodySmall
    val time = remember(connection.atMs) { SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(connection.atMs)) }
    SelectionContainer {
        Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    appName ?: stringResource(R.string.vpn_log_unknown_app), style = MaterialTheme.typography.titleSmall,
                    color = AppColors.textPrimary, modifier = Modifier.weight(1f)
                )
                Text(time, style = small, color = AppColors.textMuted)
            }
            val address = if (connection.name == null) connection.target else "${connection.name} (${connection.target})"
            Text(if (connection.network == "udp") "$address UDP" else address, style = small, color = AppColors.textSecondary)
            val isBad = connection.error != null || isUnanswered || (connection.way == LoggedConnection.Way.REFUSED && !connection.isQuicRefusal)
            val color = when {
                isBad -> AppColors.warning
                connection.openedAfterMs != null -> AppColors.success
                // Whether a VPN server reached the site is not in the log of the core
                else -> AppColors.textSecondary
            }
            Text(connectionResult(connection, isUnanswered, hasRoutes), style = small, color = color)
        }
    }
}

/** "China · No VPN · open after 40 ms". */
@Composable
private fun connectionResult(connection: LoggedConnection, isUnanswered: Boolean, hasRoutes: Boolean): String = listOfNotNull(
    connection.lane?.takeIf { hasRoutes }?.let { stringResource(it.kind?.info?.titleRes ?: R.string.vpn_route_rest) },
    when (connection.way) {
        LoggedConnection.Way.DIRECT -> stringResource(R.string.vpn_route_direct)
        LoggedConnection.Way.SERVER -> connection.server ?: stringResource(R.string.vpn_route_main_server)
        LoggedConnection.Way.REFUSED -> stringResource(if (connection.isQuicRefusal) R.string.vpn_log_quic else R.string.vpn_log_blocked)
        null -> stringResource(R.string.vpn_log_not_sent)
    },
    connection.openedAfterMs?.let { stringResource(R.string.vpn_log_open, it) },
    if (isUnanswered) stringResource(R.string.vpn_log_no_answer) else null,
    connection.error?.let { stringResource(R.string.vpn_log_failed, it) }
).joinToString(" · ")
