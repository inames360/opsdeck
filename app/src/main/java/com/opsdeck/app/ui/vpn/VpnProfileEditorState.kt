package com.opsdeck.app.ui.vpn

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opsdeck.app.vpn.CloudflareEdgeResult
import com.opsdeck.app.vpn.ParsedVlessConfig
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.XrayConfigBuilder
import java.util.UUID

/** What the user edits in [VpnProfileEditorDialog]: the fields of the link, the link itself and the app's own settings. */
@Stable
internal class VpnProfileEditorState(val initial: VpnProfile?) {
    private val initialParsed = initial?.vlessUri?.takeIf { it.isNotBlank() }?.let { XrayConfigBuilder.parseProxyUri(it) }
    val fields = VpnProfileEditorFields(initialParsed)

    /** The text of the link. It follows the fields when its tab opens. */
    var rawUri by mutableStateOf(initial?.vlessUri ?: "")

    var name by mutableStateOf(initial?.name ?: initialParsed?.remark ?: "")
    var nodeHostname by mutableStateOf(initial?.nodeHostname ?: "")
    var countryCode by mutableStateOf(initial?.countryCode?.takeUnless { it.equals(VpnServerSwitchEngine.COUNTRY_UNKNOWN, ignoreCase = true) } ?: "")
    var routingOverride by mutableStateOf(initial?.routingModeOverride)
    var adBlockOverride by mutableStateOf(initial?.adBlockOverride)
    var cdnAddressOverride by mutableStateOf(initial?.cdnAddressOverride ?: "")
    var cdnPortOverride by mutableIntStateOf(initial?.cdnPortOverride ?: 0)

    private fun ownSettings(): List<Any?> = listOf(name, nodeHostname, countryCode, routingOverride, adBlockOverride, cdnAddressOverride, cdnPortOverride)
    private val openedWith = ownSettings()

    fun applyParsedToFields(p: ParsedVlessConfig) {
        fields.applyParsed(p)
        if (name.isBlank() && p.remark.isNotBlank()) name = p.remark
    }

    fun buildUriFromFields(): String = fields.buildUri(name)

    fun updateRawUri() {
        val built = buildUriFromFields()
        if (built.isNotBlank()) rawUri = built
    }

    fun uriOf(tab: EditorTab): String = if (tab == EditorTab.LINK) rawUri.trim() else buildUriFromFields()

    fun hasChanges(tab: EditorTab, isLinkValid: Boolean): Boolean = fields.hasChanges || ownSettings() != openedWith ||
        (tab == EditorTab.LINK && !isLinkValid && rawUri.trim() != initial?.vlessUri.orEmpty().trim())

    /** The server to save. */
    fun toProfile(tab: EditorTab): VpnProfile {
        val finalUri = uriToSave(tab)
        val cleanCdnAddr = cdnAddressOverride.trim()
        val cleanCdnPort = cdnPortOverride.coerceIn(0, 65535)
        val uriChanged = initial != null && (
            initial.vlessUri.trim() != finalUri ||
                initial.cdnAddressOverride.trim() != cleanCdnAddr ||
                initial.cdnPortOverride != cleanCdnPort
            )
        return VpnProfile(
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
    }

    private fun uriToSave(tab: EditorTab): String {
        val uri = uriOf(tab)
        if (tab == EditorTab.LINK) return uri
        // Keep the original share link when only the remark/name changed, so a canonical rebuild
        // doesn't drop unknown params or mark the server untested. The name is saved separately.
        return if (initial != null && initialParsed != null &&
            XrayConfigBuilder.parseProxyUri(uri)?.copy(remark = "") == initialParsed.copy(remark = "")
        ) {
            initial.vlessUri.trim()
        } else {
            uri
        }
    }
}

internal enum class EditorTab(val label: String) { FIELDS("Config Fields"), LINK("Raw URI") }

/** What the dialog shows besides the server: the open tab and the tests that run. */
@Stable
internal class VpnProfileEditorView {
    var tab by mutableStateOf(EditorTab.FIELDS)
    var showSniTester by mutableStateOf(false)
    var isSyncingServerSni by mutableStateOf(false)
    var serverSniFeedback by mutableStateOf<String?>(null)
    var serverSniError by mutableStateOf(false)
    var isTestingCfEdges by mutableStateOf(false)
    var cfEdgeResults by mutableStateOf<List<CloudflareEdgeResult>>(emptyList())
    var cfEdgeFeedback by mutableStateOf<String?>(null)
}
