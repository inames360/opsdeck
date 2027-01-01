package com.opsdeck.app.ui.vpn

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.ShareUtils
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.BackgroundLimits
import com.opsdeck.app.vpn.VpnReport
import com.opsdeck.app.vpn.VpnSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Writes the VPN report, with the connection log if there is one, and lets the user choose who gets it. */
@Composable
internal fun ShareReportButton(settings: VpnSettings, @StringRes labelRes: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isSharing by remember { mutableStateOf(false) }
    var hasFailed by remember { mutableStateOf(false) }
    Column(modifier) {
        OutlinedButton(
            onClick = {
                scope.launch {
                    isSharing = true
                    hasFailed = false
                    try {
                        val now = System.currentTimeMillis()
                        val text = withContext(Dispatchers.IO) { VpnReport.build(context, settings, BackgroundLimits.read(context), now) }
                        hasFailed = !ShareUtils.shareTextFile(context, VpnReport.fileName(now), text)
                    } finally {
                        isSharing = false
                    }
                }
            },
            enabled = !isSharing,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(labelRes), fontSize = 12.sp)
        }
        if (hasFailed) Text(stringResource(R.string.vpn_report_failed), style = MaterialTheme.typography.bodySmall, color = AppColors.warning)
    }
}
