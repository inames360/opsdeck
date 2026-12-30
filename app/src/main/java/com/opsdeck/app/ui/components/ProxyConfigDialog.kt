package com.opsdeck.app.ui.components

import com.opsdeck.app.model.AppContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import android.app.Activity
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.key
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing

@Composable
fun ProxyConfigDialog(
    node: FleetNode,
    onDismiss: () -> Unit,
    onCopyText: (String) -> Unit,
    autoLoad: Boolean = false,
    onVpnConnected: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val sshSession = remember(context) { AppContainer.get(context).sshSession }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var isLoading by remember { mutableStateOf(autoLoad) }
    var vlessUri by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var pendingConnectProfileId by remember { mutableStateOf<String?>(null) }

    val messenger = LocalAppMessenger.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* the VPN runs either way; the notification only adds the Disconnect action */ }
    fun requestNotificationsIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            OpsDeckVpnService.startVpn(context, pendingConnectProfileId, honorSwitchRule = false)
            requestNotificationsIfNeeded()
            messenger.notify(context, "Connecting the VPN through ${node.hostname}…", FeedbackLevel.SUCCESS)
            onVpnConnected?.invoke() ?: onDismiss()
        } else {
            messenger.notify(context, "VPN permission denied. Tap Connect VPN to ask again.", FeedbackLevel.WARNING)
        }
        pendingConnectProfileId = null
    }

    fun saveAndConnectVpn(link: String) {
        val unsupported = com.opsdeck.app.vpn.XrayConfigBuilder.parseProxyUri(link)
            ?.let { com.opsdeck.app.vpn.XrayConfigBuilder.validateProfileConfig(it) }
        if (unsupported != null) {
            messenger.notify(context, resources.getString(com.opsdeck.app.R.string.vpn_server_unsupported, node.hostname, unsupported), FeedbackLevel.ERROR)
            return
        }
        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
        val labelSuffix = if (link.contains("security=reality", ignoreCase = true)) "REALITY" else "XHTTP"
        // By the ID: the name can belong to another node later
        val defaultProfileId = "node_${node.key}"
        var targetId = defaultProfileId
        val updatedSettings = prefs.updateVpnSettings { current ->
            val linked = current.profiles.filter { it.nodeHostname.equals(node.hostname, ignoreCase = true) }
            val existing = com.opsdeck.app.vpn.VlessSshFetcher.profileForLink(linked, link.trim())
            val profile = if (existing != null) {
                existing.copy(vlessUri = link.trim(), nodeHostname = node.hostname)
            } else {
                val draft = VpnProfile(
                    id = if (current.profiles.none { it.id == defaultProfileId }) defaultProfileId else "${defaultProfileId}_${java.util.UUID.randomUUID().toString().take(8)}",
                    name = "${node.hostname} ($labelSuffix)",
                    vlessUri = link.trim(),
                    nodeHostname = node.hostname
                )
                draft.copy(countryCode = com.opsdeck.app.vpn.VpnServerSwitchEngine.countryCodeToSave(draft))
            }
            targetId = profile.id
            val updatedProfiles = if (existing != null) {
                current.profiles.map { if (it.id == targetId) profile else it }
            } else {
                current.profiles + profile
            }
            current.copy(profiles = updatedProfiles, activeProfileId = targetId)
        }

        val prepIntent = if (updatedSettings.tunnelMode == com.opsdeck.app.vpn.VpnTunnelMode.PROXY_ONLY) null else VpnService.prepare(context)
        if (prepIntent != null) {
            pendingConnectProfileId = targetId
            vpnPermissionLauncher.launch(prepIntent)
        } else {
            OpsDeckVpnService.startVpn(context, targetId, honorSwitchRule = false)
            requestNotificationsIfNeeded()
            messenger.notify(context, "Connecting the VPN through ${node.hostname}…", FeedbackLevel.SUCCESS)
            onVpnConnected?.invoke() ?: onDismiss()
        }
    }

    fun loadProxyConfigOverSsh() {
        if (isLoading && vlessUri == null && errorText == null && !autoLoad) return
        scope.launch {
            isLoading = true
            errorText = null
            vlessUri = null
            try {
                val cmd = com.opsdeck.app.model.SshCommandCatalog.extractXrayVlessUri(node.hostname, node.publicIp, com.opsdeck.app.config.AppCatalog.current.dnsDomain)
                val answer = sshSession.executeCommandTyped(node, cmd, 12_000L, context)
                val result = answer.asText()
                val vlessLine = result.lines().firstOrNull { it.trim().startsWith("vless://") }?.trim()
                if (vlessLine != null) {
                    vlessUri = vlessLine
                } else if (!answer.isSuccess) {
                    errorText = result
                } else {
                    errorText = "No active Xray config found at /opt/vpn-stack, /etc/xray, /usr/local/etc/xray, /opt/xray, or Docker xray container on ${node.hostname}."
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                errorText = "SSH error: ${e.localizedMessage ?: e.javaClass.simpleName}"
            } finally {
                isLoading = false
            }
        }
    }

    LaunchedEffect(node.hostname, autoLoad) {
        if (autoLoad) loadProxyConfigOverSsh()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Default.QrCode2, contentDescription = null, tint = AppColors.primary) },
        title = { Text(text = "Proxy link · ${node.hostname}", textAlign = TextAlign.Center) },
        text = {
            // Scrolls on short screens / large font scales instead of squeezing the QR code
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                val link = vlessUri
                val error = errorText
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.padding(top = Spacing.sm))
                    Text(
                        text = "Reading the proxy settings…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppColors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                } else if (error != null) {
                    ProxyErrorPanel(message = error)
                    Button(onClick = { loadProxyConfigOverSsh() }) {
                        Text("Retry")
                    }
                } else if (link != null) {
                    // QrCodeCanvas keeps its own white background: scanners need dark modules on a light quiet zone
                    QrCodeCanvas(
                        data = link,
                        size = 180.dp,
                        modifier = Modifier.semantics { contentDescription = "QR code for the ${node.hostname} proxy link" }
                    )
                    ProxyLinkBox(link = link)
                } else {
                    Text(
                        text = "Reads the proxy settings of ${node.hostname} over SSH and shows them as a link and QR code.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppColors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                    Button(onClick = { loadProxyConfigOverSsh() }) {
                        Text("Load")
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                val link = vlessUri
                if (link != null) {
                    Button(onClick = { saveAndConnectVpn(link) }) {
                        Text("Connect VPN")
                    }
                }
                Button(
                    onClick = {
                        val copyLink = vlessUri ?: return@Button
                        // The caller confirms the copy (on Android 13+ through the system clipboard notice)
                        onCopyText(copyLink)
                    },
                    enabled = vlessUri != null
                ) {
                    Text("Copy")
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                val link = vlessUri
                if (link != null) {
                    TextButton(onClick = { ShareUtils.shareText(context, "${node.hostname} proxy link", link) }) {
                        Text("Share")
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Close")
                }
            }
        }
    )
}

@Composable
private fun ProxyErrorPanel(message: String) {
    var showDetails by remember(message) { mutableStateOf(false) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.medium,
        color = AppColors.danger.softTint(),
        contentColor = AppColors.textPrimary
    ) {
        Row(
            modifier = Modifier.padding(Spacing.md),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Icon(
                imageVector = StatusLevel.CRITICAL.icon,
                contentDescription = null,
                tint = AppColors.danger,
                modifier = Modifier.size(20.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(
                    text = "Couldn't build the proxy link",
                    style = MaterialTheme.typography.titleSmall,
                    color = AppColors.textPrimary
                )
                FeedbackMessage(message = message, showDetails = showDetails, onToggleDetails = { showDetails = !showDetails })
            }
        }
    }
}

@Composable
private fun ProxyLinkBox(link: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = AppColors.surfaceVariant,
        contentColor = AppColors.textPrimary
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(text = "VLESS link", style = MaterialTheme.typography.labelMedium, color = AppColors.textSecondary)
            SelectionContainer {
                Text(text = link, style = AppTextStyles.mono, color = AppColors.textPrimary)
            }
        }
    }
}