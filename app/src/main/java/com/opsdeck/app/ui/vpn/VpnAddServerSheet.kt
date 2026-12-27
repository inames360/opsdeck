package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppBottomSheet
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.SheetHeader

internal enum class VpnAddField { NONE, LINK, SUBSCRIPTION }

/** What came of the text in [field], shown below it. */
internal data class VpnAddNotice(val field: VpnAddField, val text: String, val isError: Boolean)

/** All ways to add a server. The two that need text open their field in place. */
@Composable
internal fun VpnAddServerSheet(
    linkInput: String,
    onLinkInputChange: (String) -> Unit,
    onImportLink: () -> Unit,
    notice: VpnAddNotice?,
    subscriptionInput: String,
    onSubscriptionInputChange: (String) -> Unit,
    onImportSubscription: () -> Unit,
    isImportingSubscription: Boolean,
    isSyncingNodes: Boolean,
    /** Servers bundled with this build; 0 hides the restore row. */
    builtInServerCount: Int,
    onScanQr: () -> Unit,
    onPickQrImage: () -> Unit,
    hasNodes: Boolean = true,
    onSyncNodes: () -> Unit,
    onEnterByHand: () -> Unit,
    onRestoreBuiltIn: () -> Unit,
    onDismiss: () -> Unit
) {
    var openField by rememberSaveable { mutableStateOf(VpnAddField.NONE) }
    fun toggle(field: VpnAddField) {
        openField = if (openField == field) VpnAddField.NONE else field
    }
    AppBottomSheet(onDismiss = onDismiss) {
        SheetHeader(title = stringResource(R.string.vpn_add_server), onClose = onDismiss)
        Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            NavRow(stringResource(R.string.vpn_add_scan), onScanQr, hint = stringResource(R.string.vpn_add_scan_hint), icon = Icons.Default.QrCodeScanner, showChevron = false)
            NavRow(stringResource(R.string.vpn_add_image), onPickQrImage, hint = stringResource(R.string.vpn_add_image_hint), icon = Icons.Default.Image, showChevron = false)
            NavRow(stringResource(R.string.vpn_add_link), { toggle(VpnAddField.LINK) }, hint = stringResource(R.string.vpn_add_link_hint), icon = Icons.Default.Link, showChevron = false)
            if (openField == VpnAddField.LINK) {
                AddField(linkInput, onLinkInputChange, stringResource(R.string.vpn_add_link), "vless://", stringResource(R.string.adb_add), isBusy = false, notice?.takeIf { it.field == VpnAddField.LINK }, onImportLink)
            }
            NavRow(stringResource(R.string.vpn_add_sub), { toggle(VpnAddField.SUBSCRIPTION) }, hint = stringResource(R.string.vpn_add_sub_hint), icon = Icons.Default.CloudDownload, showChevron = false)
            if (openField == VpnAddField.SUBSCRIPTION) {
                AddField(subscriptionInput, onSubscriptionInputChange, stringResource(R.string.vpn_add_sub_field), "https://example.com/sub", stringResource(R.string.vpn_cfg_import), isImportingSubscription, notice?.takeIf { it.field == VpnAddField.SUBSCRIPTION }, onImportSubscription)
            }
            if (hasNodes) NavRow(
                title = stringResource(R.string.vpn_add_nodes),
                onClick = onSyncNodes,
                hint = stringResource(if (isSyncingNodes) R.string.vpn_cfg_syncing else R.string.vpn_add_nodes_hint),
                icon = Icons.Default.Dns,
                showChevron = false,
                enabled = !isSyncingNodes
            )
            NavRow(stringResource(R.string.vpn_add_manual), onEnterByHand, hint = stringResource(R.string.vpn_add_manual_hint), icon = Icons.Default.Edit, showChevron = false)
            if (builtInServerCount > 0) {
                NavRow(stringResource(R.string.vpn_cfg_restore, builtInServerCount), onRestoreBuiltIn, hint = stringResource(R.string.vpn_add_restore_hint), icon = Icons.Default.Refresh, showChevron = false)
            }
        }
    }
}

@Composable
internal fun AddField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    actionLabel: String,
    isBusy: Boolean,
    notice: VpnAddNotice?,
    onSubmit: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 52.dp, end = 16.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            label = { Text(label) },
            placeholder = { Text(placeholder) },
            isError = notice?.isError == true,
            supportingText = notice?.let { { Text(it.text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } }
        )
        Button(onClick = onSubmit, modifier = Modifier.padding(top = 12.dp), enabled = value.isNotBlank() && !isBusy) {
            if (isBusy) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp) else Text(actionLabel)
        }
    }
}
