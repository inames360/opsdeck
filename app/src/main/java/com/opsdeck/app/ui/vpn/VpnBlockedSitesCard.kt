package com.opsdeck.app.ui.vpn

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.BlockedSiteLog
import com.opsdeck.app.vpn.BlockedSites
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val VISIBLE_SITES = 5

/** Starts the blocking while nothing is connected; [labelRes] says whether that is the VPN or Ads only. */
internal class AdBlockStart(@param:StringRes val labelRes: Int, val onStart: () -> Unit)

/** How much was blocked today and what came last. A site that is needed is allowed with one tap. [adServer]: the server in use, if its own ad setting wins over the switch. */
@Composable
internal fun VpnBlockedSitesCard(settings: VpnSettings, isBlocking: Boolean, adServer: VpnProfile?, start: AdBlockStart?, onAllow: (String) -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(context) { withContext(Dispatchers.IO) { BlockedSiteLog.load(context) } }
    // Collected here, so a block redraws this card and not the page
    val blocked by BlockedSiteLog.state.collectAsStateWithLifecycle()
    val counting by BlockedSiteLog.counting.collectAsStateWithLifecycle()
    BlockedSitesContent(blocked, settings, isBlocking, counting, onAllow, start, adServer)
}

@Composable
internal fun BlockedSitesContent(blocked: BlockedSites, settings: VpnSettings, isBlocking: Boolean, counting: BlockedSiteLog.Counting, onAllow: (String) -> Unit, start: AdBlockStart? = null, adServer: VpnProfile? = null) {
    var showAll by remember { mutableStateOf(false) }
    val today = BlockedSiteLog.localDay(System.currentTimeMillis())
    val count = blocked.countOn(today)
    val sites = if (blocked.day == today) blocked.sites else emptyList()
    AppCard {
        Column {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.adb_today_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = AppColors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "%,d".format(count),
                    style = MaterialTheme.typography.headlineMedium,
                    color = if (isBlocking) AppColors.success else AppColors.textMuted
                )
            }
            Text(
                text = when {
                    !isBlocking && start == null && adServer != null && !settings.effectiveAdBlock(adServer) -> stringResource(R.string.adb_server_off, adServer.name)
                    !isBlocking -> stringResource(if (start != null) R.string.adb_not_connected else R.string.adb_rec_needs_vpn)
                    counting == BlockedSiteLog.Counting.UNTIL_RECONNECT -> stringResource(R.string.adb_today_until_reconnect)
                    counting == BlockedSiteLog.Counting.NOT_ON_THIS_PHONE -> stringResource(R.string.adb_today_unavailable)
                    count == 0 -> stringResource(R.string.adb_today_none)
                    sites.isEmpty() -> stringResource(R.string.adb_today_only_new)
                    else -> stringResource(R.string.adb_today_hint)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (isBlocking) AppColors.textSecondary else AppColors.warning
            )
        }
        if (!isBlocking && start != null) Button(onClick = start.onStart, modifier = Modifier.padding(vertical = 8.dp)) { Text(stringResource(start.labelRes)) }
        val shown = if (showAll) sites else sites.take(VISIBLE_SITES)
        shown.forEach { site ->
            key(site.domain) {
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (site.count > 1) "${site.domain} ×${site.count}" else site.domain,
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    val isAllowed = site.domain in settings.customAllowedDomains
                    TextButton(onClick = { onAllow(site.domain) }, enabled = !isAllowed) {
                        Text(stringResource(if (isAllowed) R.string.adb_allowed else R.string.adb_allow))
                    }
                }
            }
        }
        if (sites.size > VISIBLE_SITES) {
            TextButton(onClick = { showAll = !showAll }) {
                Text(if (showAll) stringResource(R.string.adb_show_less) else stringResource(R.string.adb_show_all, sites.size))
            }
        }
        Text(
            text = stringResource(R.string.adb_today_rules, adBlockFreshnessText(settings.adBlockLastUpdatedMs)),
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textMuted
        )
    }
}
