package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.ProxyProtocol
import com.opsdeck.app.vpn.RealitySniServerUpdater
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.XrayOutboundBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/* The cards of VpnProfileEditorDialog. */

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditorProtocolChips(fields: VpnProfileEditorFields) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ProxyProtocol.entries.forEach { protocol ->
            FilterChip(
                selected = fields.protocol == protocol.id,
                onClick = { fields.chooseProtocol(protocol) },
                label = { Text(protocol.label, fontSize = 12.sp) }
            )
        }
    }
}

/** Name, address, login and cipher. */
@Composable
internal fun EditorServerCard(state: VpnProfileEditorState) {
    val fields = state.fields
    EditorSectionCard {
        EditorTextField(state.name, { state.name = it }, label = "Remark (Name)", placeholder = "edge-reality")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = fields.address,
                onValueChange = { fields.address = it },
                modifier = Modifier.weight(2.2f),
                singleLine = true,
                label = { Text("Address") },
                placeholder = { Text("203.0.113.10 or host.example.com") }
            )
            OutlinedTextField(
                value = fields.portText,
                onValueChange = { next -> if (next.all { it.isDigit() } && next.length <= 5) fields.portText = next },
                modifier = Modifier.weight(1f),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                label = { Text("Port") },
                placeholder = { Text("443") }
            )
        }
        val protocol = ProxyProtocol.of(fields.protocol)
        EditorTextField(
            fields.uuid, { fields.uuid = it }, label = if (protocol.usesPassword) "Password" else "User ID (UUID)", placeholder = "00000000-0000-4000-8000-..."
        )
        if (protocol != ProxyProtocol.TROJAN) {
            EditorTextField(fields.encryption, { fields.encryption = it }, label = "Encryption", placeholder = protocol.defaultCipher)
        }
        if (protocol == ProxyProtocol.VLESS) {
            EditorDropdownRow(
                label = "Flow",
                selected = fields.flow,
                options = VPN_FLOW_OPTIONS,
                onSelect = { fields.flow = it }
            )
        }
    }
}

@Composable
internal fun EditorTransportCard(fields: VpnProfileEditorFields) {
    EditorHeading("TRANSPORT")
    EditorSectionCard {
        EditorDropdownRow(
            label = "Network",
            selected = fields.network,
            options = VPN_NETWORK_OPTIONS,
            onSelect = { fields.network = it }
        )
        EditorDropdownRow(
            label = "Header Type",
            selected = fields.headerType,
            options = VPN_HEADER_TYPE_OPTIONS,
            onSelect = { fields.headerType = it }
        )
        EditorTextField(fields.httpHost, { fields.httpHost = it }, label = "http host", placeholder = "optional host header")
        EditorTextField(fields.path, { fields.path = it }, label = if (fields.network == "grpc") "serviceName" else "path", placeholder = if (fields.network == "xhttp") "/xhttp" else "/")
    }
}

@Composable
internal fun EditorFinalMaskCard(fields: VpnProfileEditorFields, finalMaskValid: Boolean) {
    EditorHeading("FINALMASK (JSON)")
    EditorSectionCard {
        OutlinedTextField(
            value = fields.finalMaskJson,
            onValueChange = { fields.finalMaskJson = it },
            modifier = Modifier.fillMaxWidth(),
            minLines = 1,
            maxLines = 4,
            isError = !finalMaskValid,
            label = { Text("{...}") },
            placeholder = { Text("Optional Xray FinalMask JSON object") }
        )
        if (!finalMaskValid) {
            Text(
                text = "FinalMask must be a valid JSON object ({...})",
                style = MaterialTheme.typography.labelSmall,
                color = AppColors.danger
            )
        }
    }
}

@Composable
internal fun EditorSecurityCard(state: VpnProfileEditorState, view: VpnProfileEditorView, matchedNode: FleetNode?, editorScope: CoroutineScope) {
    val fields = state.fields
    EditorHeading("TLS / REALITY")
    EditorSectionCard {
        EditorDropdownRow(
            label = "Transport Security (TLS)",
            selected = fields.security,
            options = VPN_SECURITY_OPTIONS,
            onSelect = { fields.security = it }
        )
        if (fields.security == "tls" || fields.security == "reality") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = fields.sni,
                    onValueChange = { fields.sni = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("SNI") },
                    placeholder = { Text("www.example.com") }
                )
                if (fields.security == "reality") {
                    OutlinedButton(
                        onClick = { view.showSniTester = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("Test SNI", fontSize = 12.sp)
                    }
                }
            }
            if (fields.security == "reality" && matchedNode != null) ApplySniToServer(state, view, matchedNode, editorScope)
            EditorDropdownRow(
                label = "Fingerprint",
                selected = fields.fingerprint,
                options = if (fields.security == "reality") XrayOutboundBuilder.REALITY_FINGERPRINTS else VPN_FINGERPRINT_OPTIONS,
                onSelect = { fields.fingerprint = it }
            )
        }
        if (fields.security == "reality") {
            EditorTextField(fields.publicKey, { fields.publicKey = it }, label = "PublicKey", placeholder = "REALITY x25519 public key")
            EditorTextField(fields.shortId, { fields.shortId = it }, label = "ShortId", placeholder = "hex shortId")
            EditorTextField(fields.spiderX, { fields.spiderX = it }, label = "SpiderX", placeholder = "optional, e.g. /")
            EditorTextField(fields.mldsa65Verify, { fields.mldsa65Verify = it }, label = "Mldsa65Verify", placeholder = "optional ML-DSA-65 verify key")
        }
    }
}

/** Writes the SNI of the fields into Xray on [node] and into the saved server. */
@Composable
private fun ApplySniToServer(state: VpnProfileEditorState, view: VpnProfileEditorView, node: FleetNode, editorScope: CoroutineScope) {
    val fields = state.fields
    val context = LocalContext.current
    OutlinedButton(
        onClick = {
            if (view.isSyncingServerSni) return@OutlinedButton
            val targetSni = fields.sni.trim()
            if (!RealitySniServerUpdater.isValidSniDomain(targetSni)) {
                view.serverSniFeedback = "Enter a valid SNI domain first"
                view.serverSniError = true
                return@OutlinedButton
            }
            editorScope.launch {
                view.isSyncingServerSni = true
                view.serverSniFeedback = "Updating ${node.hostname} server Xray config…"
                view.serverSniError = false
                try {
                    val res = RealitySniServerUpdater.updateServerAndAppSni(
                        context = context,
                        node = node,
                        newSni = targetSni,
                        profileId = state.initial?.id
                    )
                    res.onSuccess { msg ->
                        view.serverSniFeedback = msg
                        view.serverSniError = false
                        state.updateRawUri()
                    }.onFailure { err ->
                        view.serverSniFeedback = err.message ?: "Server SNI update failed"
                        view.serverSniError = true
                    }
                } finally {
                    view.isSyncingServerSni = false
                }
            }
        },
        enabled = !view.isSyncingServerSni && fields.sni.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
    ) {
        if (view.isSyncingServerSni) {
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
        } else {
            Text("Apply SNI to ${node.hostname} Server + App (SSH)", fontSize = 12.sp)
        }
    }
    view.serverSniFeedback?.let { fb ->
        Text(
            text = fb,
            style = MaterialTheme.typography.labelSmall,
            color = if (view.serverSniError) AppColors.danger else AppColors.success
        )
    }
}

/** The link as text. What it says goes into the fields while it is typed. */
@Composable
internal fun EditorRawLinkCard(state: VpnProfileEditorState) {
    EditorSectionCard {
        EditorTextField(state.name, { state.name = it }, label = "Display Name", placeholder = "e.g. \uD83C\uDDE9\uD83C\uDDEA Frankfurt · node-a (REALITY)")
        OutlinedTextField(
            value = state.rawUri,
            onValueChange = { next ->
                state.rawUri = next
                XrayConfigBuilder.parseProxyUri(next)?.let { state.applyParsedToFields(it) }
            },
            modifier = Modifier.fillMaxWidth(),
            minLines = 4,
            maxLines = 6,
            label = { Text("Proxy URI (vless / vmess / trojan / ss)") },
            placeholder = { Text("vless:// · vmess:// · trojan:// · ss://") }
        )
    }
}

/** The node of this server, and what the app does otherwise for it. */
@Composable
internal fun EditorFleetCard(state: VpnProfileEditorState, fleetNodes: List<FleetNode>, matchedNode: FleetNode?, onInspectNode: ((FleetNode) -> Unit)?) {
    EditorHeading("FLEET LINK & OVERRIDES")
    EditorSectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = state.nodeHostname,
                onValueChange = { state.nodeHostname = it },
                modifier = Modifier.weight(2f),
                singleLine = true,
                label = { Text("Fleet Hostname") },
                placeholder = { Text("node-1, node-2…") }
            )
            OutlinedTextField(
                value = state.countryCode,
                onValueChange = { if (it.length <= 3 || it.length < state.countryCode.length) state.countryCode = it.uppercase() },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("Country") },
                placeholder = { Text("US/JP") }
            )
        }
        FleetHostChips(state, fleetNodes)
        if (matchedNode != null && onInspectNode != null) {
            OutlinedButton(
                onClick = { onInspectNode(matchedNode) },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("Inspect Live Xray on ${matchedNode.hostname}", fontSize = 12.sp)
            }
        }
        HorizontalDivider(color = AppColors.outline)
        OverrideChips(state)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FleetHostChips(state: VpnProfileEditorState, fleetNodes: List<FleetNode>) {
    val vpnFleetHosts = remember(fleetNodes) {
        val hosts = fleetNodes.filter { n ->
            n.roles.any { it.contains("xray", ignoreCase = true) || it.contains("vless", ignoreCase = true) }
        }.map { it.hostname }
        hosts.ifEmpty { DEFAULT_FLEET_VPN_PROFILES.map { it.nodeHostname } }
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        vpnFleetHosts.forEach { host ->
            FilterChip(
                selected = state.nodeHostname.equals(host, ignoreCase = true),
                onClick = {
                    state.nodeHostname = host
                    if (state.name.isBlank()) {
                        state.name = DEFAULT_FLEET_VPN_PROFILES.find { it.nodeHostname == host }?.name ?: host
                    }
                },
                label = { Text(host, fontSize = 12.sp) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverrideChips(state: VpnProfileEditorState) {
    Text("Routing override", style = MaterialTheme.typography.labelMedium, color = AppColors.textSecondary)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        FilterChip(
            selected = state.routingOverride == null,
            onClick = { state.routingOverride = null },
            label = { Text("Auto", fontSize = 12.sp) }
        )
        VpnRoutingMode.entries.forEach { mode ->
            FilterChip(
                selected = state.routingOverride == mode,
                onClick = { state.routingOverride = mode },
                label = { Text(mode.shortLabel, fontSize = 12.sp) }
            )
        }
    }

    Text("AdBlock override", style = MaterialTheme.typography.labelMedium, color = AppColors.textSecondary)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        FilterChip(
            selected = state.adBlockOverride == null,
            onClick = { state.adBlockOverride = null },
            label = { Text("Auto", fontSize = 12.sp) },
            modifier = Modifier.weight(1f)
        )
        FilterChip(
            selected = state.adBlockOverride == true,
            onClick = { state.adBlockOverride = true },
            label = { Text("ON", fontSize = 12.sp) },
            modifier = Modifier.weight(1f)
        )
        FilterChip(
            selected = state.adBlockOverride == false,
            onClick = { state.adBlockOverride = false },
            label = { Text("OFF", fontSize = 12.sp) },
            modifier = Modifier.weight(1f)
        )
    }
}
