package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.RouteLane
import com.opsdeck.app.vpn.RouteTraffic
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.info

/** Name lookups and the app's own tests go outside the routes too. Less than this is not worth a line. */
internal const val MIN_OTHER_BYTES = 1_048_576L

/** The routes to show, and what belongs to none of them only once it is more than a little. */
internal fun List<RouteTraffic>.shown(): List<RouteTraffic> = filter { it.lane.kind != null || it.isRest || it.totalBytes >= MIN_OTHER_BYTES }

/** Speed and data of every route, one line each. */
@Composable
internal fun VpnRouteSpeeds(runtime: VpnRuntimeSnapshot, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HorizontalDivider(color = AppColors.outline)
        val small = MaterialTheme.typography.bodySmall
        SpeedRow(
            name = { Text(stringResource(R.string.vpn_speed_route), style = small, color = AppColors.textMuted) },
            numbers = listOf("↓", "↑", stringResource(R.string.vpn_speed_data)), color = AppColors.textMuted, style = small
        )
        runtime.routeTraffic.shown().forEach { route ->
            val isMoving = route.rxBytesPerSec > 0L || route.txBytesPerSec > 0L
            val down = OpsDeckVpnService.formatRate(route.rxBytesPerSec)
            val up = OpsDeckVpnService.formatRate(route.txBytesPerSec)
            val total = OpsDeckVpnService.formatBytes(route.totalBytes)
            val name = routeName(route)
            val standIn = runtime.standIns.find { it.kind == route.lane.kind }
            val way = if (standIn == null) targetName(route.target) else stringResource(R.string.vpn_route_for_now, targetName(standIn.via))
            val hasTrouble = standIn != null || route.target in runtime.routesDown
            val spoken = "$name, $way, ↓ $down, ↑ $up, ${stringResource(R.string.vpn_total, total)}"
            SpeedRow(
                name = {
                    Text(name, style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                    Text(way, style = small, color = if (hasTrouble) AppColors.warning else AppColors.textSecondary)
                },
                numbers = listOf(down, up, total),
                color = if (isMoving) AppColors.textPrimary else AppColors.textMuted,
                style = small.copy(fontFeatureSettings = "tnum"),
                // Read as one line, not as four cells
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = spoken }
            )
        }
    }
}

@Composable
private fun routeName(route: RouteTraffic): String {
    val kind = route.lane.kind
    return when {
        kind != null -> stringResource(kind.info.titleRes)
        route.isRest -> stringResource(R.string.vpn_route_rest)
        // Where everything else goes direct, only the app itself uses the server without a route: its SSH and its tests
        route.lane == RouteLane.SERVER -> "OpsDeck"
        else -> stringResource(R.string.vpn_speed_local)
    }
}

@Composable
private fun SpeedRow(name: @Composable () -> Unit, numbers: List<String>, color: Color, style: TextStyle, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1.45f)) { name() }
        numbers.forEach { number ->
            // A large font breaks the line before the unit, not inside it
            Text(number.replace("/s", "/\u2060s"), style = style, color = color, textAlign = TextAlign.End, modifier = Modifier.weight(1f).padding(vertical = 1.dp))
        }
    }
}
