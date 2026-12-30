package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.google.gson.JsonParser
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.Dialog
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.RealitySniServerUpdater
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.XrayConfigBuilder

/**
 * Full-screen v2rayNG-style server editor. The fields and the text of the link follow each other when the tab changes,
 * see [VpnProfileEditorState]; the cards are in `VpnProfileEditorCards.kt`.
 */
@Composable
fun VpnProfileEditorDialog(
    initial: VpnProfile?,
    fleetNodes: List<FleetNode>,
    onDismiss: () -> Unit,
    onInspectNode: ((FleetNode) -> Unit)? = null,
    onSave: (VpnProfile) -> Unit
) {
    val state = remember(initial) { VpnProfileEditorState(initial) }
    val view = remember { VpnProfileEditorView() }
    // The dialog's own, so that a test or a change on the server goes on when its card is gone
    val editorScope = rememberCoroutineScope()

    val effectiveUri = state.uriOf(view.tab)
    val parsedEffective = remember(effectiveUri) {
        effectiveUri.takeIf { it.isNotBlank() }?.let { XrayConfigBuilder.parseProxyUri(it) }
    }
    val finalMaskJson = state.fields.finalMaskJson.trim()
    val finalMaskValid = remember(finalMaskJson) {
        finalMaskJson.isEmpty() || runCatching { JsonParser.parseString(finalMaskJson).isJsonObject }.getOrDefault(false)
    }
    val uriValidOrOptional = (effectiveUri.isBlank() && state.nodeHostname.isNotBlank()) || parsedEffective != null
    val canSave = state.name.trim().isNotEmpty() && uriValidOrOptional && finalMaskValid

    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }

    /** Goes on with [then] at once, or asks first when that would drop something the user typed. */
    fun leave(then: () -> Unit) {
        if (state.hasChanges(view.tab, isLinkValid = parsedEffective != null)) leaving = then else then()
    }

    val matchedNode = remember(state.nodeHostname, fleetNodes) {
        fleetNodes.firstOrNull { it.hostname.equals(state.nodeHostname.trim(), ignoreCase = true) }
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
                EditorTopBar(isNew = initial == null, canSave = canSave, onBack = { leave(onDismiss) }, onSave = { onSave(state.toProfile(view.tab)) })
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    EditorTabs(state, view)
                    if (view.tab == EditorTab.FIELDS) {
                        EditorProtocolChips(state.fields)
                        EditorServerCard(state)
                        if (state.fields.protocol != "shadowsocks") {
                            EditorTransportCard(state.fields)
                            EditorFinalMaskCard(state.fields, finalMaskValid)
                            EditorSecurityCard(state, view, matchedNode, editorScope)
                        }
                    } else {
                        EditorRawLinkCard(state)
                    }

                    val (statusText, statusLevel) = editorStatus(
                        parsedEffective, isLinkBlank = effectiveUri.isBlank(), hasNode = state.nodeHostname.isNotBlank(), hasName = state.name.isNotBlank()
                    )
                    EditorStatusLine(statusText, statusLevel)

                    // For servers behind Cloudflare, which keep their SNI and host
                    if (state.fields.security == "tls" || state.cdnAddressOverride.isNotBlank() || state.cdnPortOverride > 0) {
                        VpnProfileEditorCdnOverrideCard(
                            cdnAddressOverride = state.cdnAddressOverride,
                            onCdnAddressChange = { state.cdnAddressOverride = it },
                            cdnPortOverride = state.cdnPortOverride,
                            onCdnPortChange = { state.cdnPortOverride = it },
                            portText = state.fields.portText,
                            sni = state.fields.sni,
                            address = state.fields.address,
                            isTestingCfEdges = view.isTestingCfEdges,
                            onTestingChange = { view.isTestingCfEdges = it },
                            cfEdgeResults = view.cfEdgeResults,
                            onResultsChange = { view.cfEdgeResults = it },
                            cfEdgeFeedback = view.cfEdgeFeedback,
                            onFeedbackChange = { view.cfEdgeFeedback = it },
                            editorScope = editorScope
                        )
                    }
                    EditorFleetCard(
                        state = state,
                        fleetNodes = fleetNodes,
                        matchedNode = matchedNode,
                        onInspectNode = onInspectNode?.let { inspect -> { node: FleetNode -> leave { onDismiss(); inspect(node) } } }
                    )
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

    if (view.showSniTester) EditorSniTester(state, matchedNode, onDismiss = { view.showSniTester = false })
}

/** Back, title and the check mark that saves. */
@Composable
private fun EditorTopBar(isNew: Boolean, canSave: Boolean, onBack: () -> Unit, onSave: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(AppColors.surface)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = AppColors.primary
                )
            }
            Text(
                text = if (isNew) "Add Server" else "Edit Server",
                style = MaterialTheme.typography.titleLarge,
                color = AppColors.textPrimary
            )
        }
        IconButton(onClick = onSave, enabled = canSave) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = "Save Server",
                tint = if (canSave) AppColors.primary else AppColors.textMuted
            )
        }
    }
}

/** The tab that opens takes over what was typed in the other one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorTabs(state: VpnProfileEditorState, view: VpnProfileEditorView) {
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        EditorTab.entries.forEachIndexed { index, tab ->
            SegmentedButton(
                selected = view.tab == tab,
                onClick = {
                    if (tab != view.tab) {
                        if (tab == EditorTab.LINK) state.updateRawUri()
                        else XrayConfigBuilder.parseProxyUri(state.rawUri)?.let { state.applyParsedToFields(it) }
                    }
                    view.tab = tab
                },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = EditorTab.entries.size),
                icon = {}
            ) {
                Text(tab.label, fontSize = 12.sp)
            }
        }
    }
}

/** What is missing, or why the app cannot connect yet. */
@Composable
private fun EditorStatusLine(text: String, level: FeedbackLevel) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = when (level) {
            FeedbackLevel.SUCCESS -> AppColors.success
            FeedbackLevel.ERROR -> AppColors.danger
            FeedbackLevel.WARNING -> AppColors.warning
            FeedbackLevel.INFO -> AppColors.textSecondary
        },
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun EditorSniTester(state: VpnProfileEditorState, matchedNode: FleetNode?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    RealitySniTesterDialog(
        initialCustomDomains = state.fields.sni,
        targetHostname = matchedNode?.hostname ?: state.nodeHostname.trim(),
        actionLabel = "apply to App",
        onApplyAppAndServer = matchedNode?.let { targetNode ->
            { chosenDomain ->
                RealitySniServerUpdater.updateServerAndAppSni(
                    context = context,
                    node = targetNode,
                    newSni = chosenDomain,
                    profileId = state.initial?.id
                )
            }
        },
        onSelectDomain = { chosen ->
            state.fields.sni = chosen
            state.updateRawUri()
            onDismiss()
        },
        onDismiss = onDismiss
    )
}
