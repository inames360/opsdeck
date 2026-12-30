package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.Dialog
import com.opsdeck.app.ui.components.FeedbackLevel
import androidx.compose.ui.window.DialogProperties
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.ParsedVlessConfig
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.CloudflareEdgeResult
import com.opsdeck.app.vpn.RealitySniServerUpdater
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.XrayOutboundBuilder
import kotlinx.coroutines.launch
import com.google.gson.JsonParser
import java.util.UUID


/**
 * Full-screen v2rayNG-style structured VPN profile editor with two-way live sync between
 * structured fields (Address, Port, UUID, Encryption, Flow, Transport, FinalMask, TLS/REALITY,
 * SNI, Fingerprint, PublicKey, ShortId, SpiderX, Mldsa65Verify) and raw share URI.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun VpnProfileEditorDialog(
    initial: VpnProfile?,
    fleetNodes: List<FleetNode>,
    onDismiss: () -> Unit,
    onInspectNode: ((FleetNode) -> Unit)? = null,
    onSave: (VpnProfile) -> Unit
) {
    val initialParsed = remember(initial) {
        initial?.vlessUri?.takeIf { it.isNotBlank() }?.let { XrayConfigBuilder.parseProxyUri(it) }
    }

    var editorTab by remember { mutableIntStateOf(0) } // 0 = Structured, 1 = Raw URI

    // Profile metadata
    var name by remember(initial) { mutableStateOf(initial?.name ?: initialParsed?.remark ?: "") }
    var nodeHostname by remember(initial) { mutableStateOf(initial?.nodeHostname ?: "") }
    var countryCode by remember(initial) { mutableStateOf(initial?.countryCode?.takeUnless { it.equals(VpnServerSwitchEngine.COUNTRY_UNKNOWN, ignoreCase = true) } ?: "") }
    var routingOverride by remember(initial) { mutableStateOf(initial?.routingModeOverride) }
    var adBlockOverride by remember(initial) { mutableStateOf(initial?.adBlockOverride) }
    var cdnAddressOverride by remember(initial) { mutableStateOf(initial?.cdnAddressOverride ?: "") }
    var cdnPortOverride by remember(initial) { mutableIntStateOf(initial?.cdnPortOverride ?: 0) }
    var isTestingCfEdges by remember { mutableStateOf(false) }
    var cfEdgeResults by remember { mutableStateOf<List<CloudflareEdgeResult>>(emptyList()) }
    var cfEdgeFeedback by remember { mutableStateOf<String?>(null) }
    var showSniTester by remember { mutableStateOf(false) }
    var isSyncingServerSni by remember { mutableStateOf(false) }
    var serverSniFeedback by remember { mutableStateOf<String?>(null) }
    var serverSniError by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val editorScope = rememberCoroutineScope()

    // Structured proxy fields (v2rayNG layout); state lives in VpnProfileEditorFields
    val fields = remember(initial) { VpnProfileEditorFields(initialParsed) }
    var protocol by fields::protocol
    var address by fields::address
    var portText by fields::portText
    var uuid by fields::uuid
    var encryption by fields::encryption
    var flow by fields::flow
    var network by fields::network
    var headerType by fields::headerType
    var httpHost by fields::httpHost
    var path by fields::path
    var finalMaskJson by fields::finalMaskJson
    var security by fields::security
    var sni by fields::sni
    var fingerprint by fields::fingerprint
    var publicKey by fields::publicKey
    var shortId by fields::shortId
    var spiderX by fields::spiderX
    var mldsa65Verify by fields::mldsa65Verify

    // Raw URI buffer (two-way synced)
    var rawUri by remember(initial) { mutableStateOf(initial?.vlessUri ?: "") }

    fun applyParsedToFields(p: ParsedVlessConfig) {
        fields.applyParsed(p)
        if (name.isBlank() && p.remark.isNotBlank()) name = p.remark
    }

    fun buildUriFromFields(): String = fields.buildUri(name)

    val effectiveUri = if (editorTab == 1) rawUri.trim() else buildUriFromFields()
    val parsedEffective = remember(effectiveUri) {
        effectiveUri.takeIf { it.isNotBlank() }?.let { XrayConfigBuilder.parseProxyUri(it) }
    }
    val finalMaskValid = remember(finalMaskJson) {
        val t = finalMaskJson.trim()
        if (t.isEmpty()) true else runCatching { JsonParser.parseString(t).isJsonObject }.getOrDefault(false)
    }
    val uriValidOrOptional = (effectiveUri.isBlank() && nodeHostname.isNotBlank()) || parsedEffective != null
    val canSave = name.trim().isNotEmpty() && uriValidOrOptional && finalMaskValid

    val openedWith = remember(initial) { listOf(name, nodeHostname, countryCode, routingOverride, adBlockOverride, cdnAddressOverride, cdnPortOverride) }
    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }

    /** Goes on with [then] at once, or asks first when that would drop something the user typed. */
    fun leave(then: () -> Unit) {
        val hasChanges = fields.hasChanges ||
            listOf(name, nodeHostname, countryCode, routingOverride, adBlockOverride, cdnAddressOverride, cdnPortOverride) != openedWith ||
            (editorTab == 1 && parsedEffective == null && rawUri.trim() != initial?.vlessUri.orEmpty().trim())
        if (hasChanges) leaving = then else then()
    }

    val matchedNode = remember(nodeHostname, fleetNodes) {
        fleetNodes.firstOrNull { it.hostname.equals(nodeHostname.trim(), ignoreCase = true) }
    }

    fun performSave() {
        val finalUri = if (editorTab == 1) {
            rawUri.trim()
        } else {
            val built = buildUriFromFields()
            // Keep the original share link when only the remark/name changed, so a canonical rebuild
            // doesn't drop unknown params or mark the server untested. The name is saved separately.
            if (initial != null && initialParsed != null &&
                XrayConfigBuilder.parseProxyUri(built)?.copy(remark = "") == initialParsed.copy(remark = "")
            ) {
                initial.vlessUri.trim()
            } else {
                built
            }
        }
        val cleanCdnAddr = cdnAddressOverride.trim()
        val cleanCdnPort = cdnPortOverride.coerceIn(0, 65535)
        val uriChanged = initial != null && (
            initial.vlessUri.trim() != finalUri ||
                initial.cdnAddressOverride.trim() != cleanCdnAddr ||
                initial.cdnPortOverride != cleanCdnPort
            )
        val saved = VpnProfile(
            id = initial?.id ?: UUID.randomUUID().toString(),
            name = name.trim(),
            vlessUri = finalUri,
            nodeHostname = nodeHostname.trim(),
            routingModeOverride = routingOverride,
            adBlockOverride = adBlockOverride,
            countryCode = countryCode.trim().uppercase(),
            lastRealDelayMs = if (uriChanged) VpnServerSwitchEngine.DELAY_UNTESTED else (initial?.lastRealDelayMs ?: VpnServerSwitchEngine.DELAY_UNTESTED),
            lastDelayCheckedAtMs = if (uriChanged) 0L else (initial?.lastDelayCheckedAtMs ?: 0L),
            cdnAddressOverride = cleanCdnAddr,
            cdnPortOverride = cleanCdnPort
        )
        onSave(saved)
    }

    Dialog(
        onDismissRequest = { leave(onDismiss) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = AppColors.background
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top App Bar (matches v2rayNG header: Back | Title | Checkmark Save)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(AppColors.surface)
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { leave(onDismiss) }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = AppColors.primary
                            )
                        }
                        Text(
                            text = if (initial == null) "Add Server" else "Edit Server",
                            style = MaterialTheme.typography.titleLarge,
                            color = AppColors.textPrimary
                        )
                    }
                    IconButton(onClick = { performSave() }, enabled = canSave) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Save Server",
                            tint = if (canSave) AppColors.primary else AppColors.textMuted
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Mode switcher: Structured Fields vs Raw URI
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        listOf("Config Fields", "Raw URI").forEachIndexed { idx, label ->
                            SegmentedButton(
                                selected = editorTab == idx,
                                onClick = {
                                    if (idx == 1 && editorTab == 0) {
                                        val built = buildUriFromFields()
                                        if (built.isNotBlank()) rawUri = built
                                    } else if (idx == 0 && editorTab == 1) {
                                        XrayConfigBuilder.parseProxyUri(rawUri)?.let { applyParsedToFields(it) }
                                    }
                                    editorTab = idx
                                },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = 2),
                                icon = {}
                            ) {
                                Text(label, fontSize = 12.sp)
                            }
                        }
                    }

                    if (editorTab == 0) {
                        // Protocol chips
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            VPN_PROTOCOL_OPTIONS.forEach { (key, label) ->
                                FilterChip(
                                    selected = protocol == key,
                                    onClick = {
                                        protocol = key
                                        if (key == "vless" && encryption !in listOf("none")) encryption = "none"
                                        if (key == "vmess" && encryption == "none") encryption = "auto"
                                        if (key == "shadowsocks" && (encryption == "none" || encryption == "auto")) encryption = "aes-256-gcm"
                                    },
                                    label = { Text(label, fontSize = 12.sp) }
                                )
                            }
                        }

                        // Card 1: Core Proxy Settings (Remark, Address, Port, User ID, Encryption, Flow)
                        EditorSectionCard {
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text("Remark (Name)") },
                                placeholder = { Text("edge-reality") }
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = address,
                                    onValueChange = { address = it },
                                    modifier = Modifier.weight(2.2f),
                                    singleLine = true,
                                    label = { Text("Address") },
                                    placeholder = { Text("203.0.113.10 or host.example.com") }
                                )
                                OutlinedTextField(
                                    value = portText,
                                    onValueChange = { next -> if (next.all { it.isDigit() } && next.length <= 5) portText = next },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    label = { Text("Port") },
                                    placeholder = { Text("443") }
                                )
                            }
                            OutlinedTextField(
                                value = uuid,
                                onValueChange = { uuid = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = {
                                    Text(
                                        when (protocol) {
                                            "trojan", "shadowsocks" -> "Password"
                                            else -> "User ID (UUID)"
                                        }
                                    )
                                },
                                placeholder = { Text("00000000-0000-4000-8000-...") }
                            )
                            if (protocol != "trojan") {
                                OutlinedTextField(
                                    value = encryption,
                                    onValueChange = { encryption = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("Encryption") },
                                    placeholder = {
                                        Text(
                                            when (protocol) {
                                                "vmess" -> "auto"
                                                "shadowsocks" -> "aes-256-gcm"
                                                else -> "none"
                                            }
                                        )
                                    }
                                )
                            }
                            if (protocol == "vless") {
                                EditorDropdownRow(
                                    label = "Flow",
                                    selected = flow,
                                    options = VPN_FLOW_OPTIONS,
                                    onSelect = { flow = it }
                                )
                            }
                        }

                        if (protocol != "shadowsocks") {
                            // Card 2: TRANSPORT
                            Text(
                                text = "TRANSPORT",
                                style = MaterialTheme.typography.labelMedium,
                                color = AppColors.textSecondary,
                                modifier = Modifier.padding(start = 4.dp)
                            )
                            EditorSectionCard {
                                EditorDropdownRow(
                                    label = "Network",
                                    selected = network,
                                    options = VPN_NETWORK_OPTIONS,
                                    onSelect = { network = it }
                                )
                                EditorDropdownRow(
                                    label = "Header Type",
                                    selected = headerType,
                                    options = VPN_HEADER_TYPE_OPTIONS,
                                    onSelect = { headerType = it }
                                )
                                OutlinedTextField(
                                    value = httpHost,
                                    onValueChange = { httpHost = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("http host") },
                                    placeholder = { Text("optional host header") }
                                )
                                OutlinedTextField(
                                    value = path,
                                    onValueChange = { path = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text(if (network == "grpc") "serviceName" else "path") },
                                    placeholder = { Text(if (network == "xhttp") "/xhttp" else "/") }
                                )
                            }

                            // Card 3: FINALMASK (JSON)
                            Text(
                                text = "FINALMASK (JSON)",
                                style = MaterialTheme.typography.labelMedium,
                                color = AppColors.textSecondary,
                                modifier = Modifier.padding(start = 4.dp)
                            )
                            EditorSectionCard {
                                OutlinedTextField(
                                    value = finalMaskJson,
                                    onValueChange = { finalMaskJson = it },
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

                            // Card 4: TLS / REALITY Encryption Layer
                            Text(
                                text = "TLS / REALITY",
                                style = MaterialTheme.typography.labelMedium,
                                color = AppColors.textSecondary,
                                modifier = Modifier.padding(start = 4.dp)
                            )
                            EditorSectionCard {
                                EditorDropdownRow(
                                    label = "Transport Security (TLS)",
                                    selected = security,
                                    options = VPN_SECURITY_OPTIONS,
                                    onSelect = { security = it }
                                )
                                if (security == "tls" || security == "reality") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = sni,
                                            onValueChange = { sni = it },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true,
                                            label = { Text("SNI") },
                                            placeholder = { Text("www.example.com") }
                                        )
                                        if (security == "reality") {
                                            OutlinedButton(
                                                onClick = { showSniTester = true },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                            ) {
                                                Text("Test SNI", fontSize = 12.sp)
                                            }
                                        }
                                    }
                                    if (security == "reality" && matchedNode != null) {
                                        OutlinedButton(
                                            onClick = {
                                                if (isSyncingServerSni) return@OutlinedButton
                                                val targetSni = sni.trim()
                                                if (!RealitySniServerUpdater.isValidSniDomain(targetSni)) {
                                                    serverSniFeedback = "Enter a valid SNI domain first"
                                                    serverSniError = true
                                                    return@OutlinedButton
                                                }
                                                editorScope.launch {
                                                    isSyncingServerSni = true
                                                    serverSniFeedback = "Updating ${matchedNode.hostname} server Xray config…"
                                                    serverSniError = false
                                                    try {
                                                        val res = RealitySniServerUpdater.updateServerAndAppSni(
                                                            context = context,
                                                            node = matchedNode,
                                                            newSni = targetSni,
                                                            profileId = initial?.id
                                                        )
                                                        res.onSuccess { msg ->
                                                            serverSniFeedback = msg
                                                            serverSniError = false
                                                            val rebuilt = buildUriFromFields()
                                                            if (rebuilt.isNotBlank()) rawUri = rebuilt
                                                        }.onFailure { err ->
                                                            serverSniFeedback = err.message ?: "Server SNI update failed"
                                                            serverSniError = true
                                                        }
                                                    } finally {
                                                        isSyncingServerSni = false
                                                    }
                                                }
                                            },
                                            enabled = !isSyncingServerSni && sni.isNotBlank(),
                                            modifier = Modifier.fillMaxWidth(),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            if (isSyncingServerSni) {
                                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                            } else {
                                                Text("Apply SNI to ${matchedNode.hostname} Server + App (SSH)", fontSize = 12.sp)
                                            }
                                        }
                                        serverSniFeedback?.let { fb ->
                                            Text(
                                                text = fb,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (serverSniError) AppColors.danger else AppColors.success
                                            )
                                        }
                                    }
                                    EditorDropdownRow(
                                        label = "Fingerprint",
                                        selected = fingerprint,
                                        options = if (security == "reality") XrayOutboundBuilder.REALITY_FINGERPRINTS else VPN_FINGERPRINT_OPTIONS,
                                        onSelect = { fingerprint = it }
                                    )
                                }
                                if (security == "reality") {
                                    OutlinedTextField(
                                        value = publicKey,
                                        onValueChange = { publicKey = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        label = { Text("PublicKey") },
                                        placeholder = { Text("REALITY x25519 public key") }
                                    )
                                    OutlinedTextField(
                                        value = shortId,
                                        onValueChange = { shortId = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        label = { Text("ShortId") },
                                        placeholder = { Text("hex shortId") }
                                    )
                                    OutlinedTextField(
                                        value = spiderX,
                                        onValueChange = { spiderX = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        label = { Text("SpiderX") },
                                        placeholder = { Text("optional, e.g. /") }
                                    )
                                    OutlinedTextField(
                                        value = mldsa65Verify,
                                        onValueChange = { mldsa65Verify = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        label = { Text("Mldsa65Verify") },
                                        placeholder = { Text("optional ML-DSA-65 verify key") }
                                    )
                                }
                            }
                        }
                    } else {
                        // Raw URI mode
                        EditorSectionCard {
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text("Display Name") },
                                placeholder = { Text("e.g. \uD83C\uDDE9\uD83C\uDDEA Frankfurt · node-a (REALITY)") }
                            )
                            OutlinedTextField(
                                value = rawUri,
                                onValueChange = { next ->
                                    rawUri = next
                                    XrayConfigBuilder.parseProxyUri(next)?.let { parsed ->
                                        applyParsedToFields(parsed)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 4,
                                maxLines = 6,
                                label = { Text("Proxy URI (vless / vmess / trojan / ss)") },
                                placeholder = { Text("vless:// · vmess:// · trojan:// · ss://") }
                            )
                        }
                    }

                    // Live validation status banner
                    val (statusText, statusLevel) = editorStatus(parsedEffective, isLinkBlank = effectiveUri.isBlank(), hasNode = nodeHostname.isNotBlank(), hasName = name.isNotBlank())
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = when (statusLevel) {
                            FeedbackLevel.SUCCESS -> AppColors.success
                            FeedbackLevel.ERROR -> AppColors.danger
                            FeedbackLevel.WARNING -> AppColors.warning
                            FeedbackLevel.INFO -> AppColors.textSecondary
                        },
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )

                    // Card 4b: Cloudflare CDN Clean-IP & Port Override (keeps SNI/Host = *.example.com)
                    if (security == "tls" || cdnAddressOverride.isNotBlank() || cdnPortOverride > 0) {
                        VpnProfileEditorCdnOverrideCard(
                            cdnAddressOverride = cdnAddressOverride,
                            onCdnAddressChange = { cdnAddressOverride = it },
                            cdnPortOverride = cdnPortOverride,
                            onCdnPortChange = { cdnPortOverride = it },
                            portText = portText,
                            sni = sni,
                            address = address,
                            isTestingCfEdges = isTestingCfEdges,
                            onTestingChange = { isTestingCfEdges = it },
                            cfEdgeResults = cfEdgeResults,
                            onResultsChange = { cfEdgeResults = it },
                            cfEdgeFeedback = cfEdgeFeedback,
                            onFeedbackChange = { cfEdgeFeedback = it },
                            editorScope = editorScope
                        )
                    }

                    // Card 5: Fleet Link & Per-Profile Overrides
                    Text(
                        text = "FLEET LINK & OVERRIDES",
                        style = MaterialTheme.typography.labelMedium,
                        color = AppColors.textSecondary,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                    EditorSectionCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = nodeHostname,
                                onValueChange = { nodeHostname = it },
                                modifier = Modifier.weight(2f),
                                singleLine = true,
                                label = { Text("Fleet Hostname") },
                                placeholder = { Text("node-1, node-2…") }
                            )
                            OutlinedTextField(
                                value = countryCode,
                                onValueChange = { if (it.length <= 3 || it.length < countryCode.length) countryCode = it.uppercase() },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                label = { Text("Country") },
                                placeholder = { Text("US/JP") }
                            )
                        }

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
                                    selected = nodeHostname.equals(host, ignoreCase = true),
                                    onClick = {
                                        nodeHostname = host
                                        if (name.isBlank()) {
                                            name = DEFAULT_FLEET_VPN_PROFILES.find { it.nodeHostname == host }?.name ?: host
                                        }
                                    },
                                    label = { Text(host, fontSize = 12.sp) }
                                )
                            }
                        }

                        if (matchedNode != null && onInspectNode != null) {
                            OutlinedButton(
                                onClick = {
                                    leave {
                                        onDismiss()
                                        onInspectNode(matchedNode)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("Inspect Live Xray on ${matchedNode.hostname}", fontSize = 12.sp)
                            }
                        }

                        HorizontalDivider(color = AppColors.outline)

                        Text("Routing override", style = MaterialTheme.typography.labelMedium, color = AppColors.textSecondary)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            FilterChip(
                                selected = routingOverride == null,
                                onClick = { routingOverride = null },
                                label = { Text("Auto", fontSize = 12.sp) }
                            )
                            VpnRoutingMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = routingOverride == mode,
                                    onClick = { routingOverride = mode },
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
                                selected = adBlockOverride == null,
                                onClick = { adBlockOverride = null },
                                label = { Text("Auto", fontSize = 12.sp) },
                                modifier = Modifier.weight(1f)
                            )
                            FilterChip(
                                selected = adBlockOverride == true,
                                onClick = { adBlockOverride = true },
                                label = { Text("ON", fontSize = 12.sp) },
                                modifier = Modifier.weight(1f)
                            )
                            FilterChip(
                                selected = adBlockOverride == false,
                                onClick = { adBlockOverride = false },
                                label = { Text("OFF", fontSize = 12.sp) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }

    leaving?.let { then ->
        ConfirmActionDialog(
            title = "Discard changes?",
            message = "What you changed for this server has not been saved.",
            confirmLabel = "Discard",
            onConfirm = then,
            onDismiss = { leaving = null }
        )
    }

    if (showSniTester) {
        RealitySniTesterDialog(
            initialCustomDomains = sni,
            targetHostname = matchedNode?.hostname ?: nodeHostname.trim(),
            actionLabel = "apply to App",
            onApplyAppAndServer = matchedNode?.let { targetNode ->
                { chosenDomain ->
                    RealitySniServerUpdater.updateServerAndAppSni(
                        context = context,
                        node = targetNode,
                        newSni = chosenDomain,
                        profileId = initial?.id
                    )
                }
            },
            onSelectDomain = { chosen ->
                sni = chosen
                val rebuilt = buildUriFromFields()
                if (rebuilt.isNotBlank()) rawUri = rebuilt
                showSniTester = false
            },
            onDismiss = { showSniTester = false }
        )
    }
}
