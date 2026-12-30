package com.opsdeck.app.ui.vpn

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.vpn.ParsedVlessConfig
import com.opsdeck.app.vpn.XrayConfigBuilder

/**
 * Structured proxy fields of [VpnProfileEditorDialog] (v2rayNG layout), split out in 1.0.0-rc.6.
 * Each field is snapshot state, so the dialog recomposes exactly as when they were local `remember` vars.
 */
@Stable
internal class VpnProfileEditorFields(initialParsed: ParsedVlessConfig?) {
    // Structured proxy fields (v2rayNG layout)
    var protocol by mutableStateOf(initialParsed?.protocol ?: "vless")
    var address by mutableStateOf(initialParsed?.address ?: "")
    var portText by mutableStateOf(initialParsed?.port?.toString() ?: "443")
    var uuid by mutableStateOf(initialParsed?.uuid ?: "")
    var encryption by mutableStateOf(
        when (initialParsed?.protocol) {
            "vmess" -> initialParsed.method.ifBlank { "auto" }
            "shadowsocks" -> initialParsed.method.ifBlank { "aes-256-gcm" }
            else -> initialParsed?.encryption?.ifBlank { "none" } ?: "none"
        }
    )
    var flow by mutableStateOf(initialParsed?.flow?.ifBlank { "none" } ?: "none")

    private fun normalizeEditorNetwork(raw: String?): String = when (raw?.trim()?.lowercase()) {
        null, "", "raw" -> "tcp"
        "http" -> "h2"
        "splithttp" -> "xhttp"
        else -> raw.trim().lowercase()
    }

    // Transport
    var network by mutableStateOf(normalizeEditorNetwork(initialParsed?.network))
    var headerType by mutableStateOf(initialParsed?.headerType?.ifBlank { "none" } ?: "none")
    var httpHost by mutableStateOf(initialParsed?.hostHeader ?: "")
    var path by mutableStateOf(
        if (initialParsed?.network == "grpc") initialParsed.serviceName else (initialParsed?.path ?: "")
    )

    // FinalMask (JSON)
    var finalMaskJson by mutableStateOf(initialParsed?.finalMaskJson ?: "")

    // TLS / REALITY
    var security by mutableStateOf(initialParsed?.security?.ifBlank { "none" } ?: "none")
    var sni by mutableStateOf(initialParsed?.sni ?: "")
    var fingerprint by mutableStateOf(initialParsed?.fingerprint?.ifBlank { "chrome" } ?: "chrome")
    var publicKey by mutableStateOf(initialParsed?.publicKey ?: "")
    var shortId by mutableStateOf(initialParsed?.shortId ?: "")
    var spiderX by mutableStateOf(initialParsed?.spiderX ?: "")
    var mldsa65Verify by mutableStateOf(initialParsed?.mldsa65Verify ?: "")
    var alpn by mutableStateOf(initialParsed?.alpn ?: "")
    var xhttpMode by mutableStateOf(initialParsed?.xhttpMode ?: "")
    var grpcMode by mutableStateOf(initialParsed?.grpcMode?.ifBlank { "gun" } ?: "gun")
    var authority by mutableStateOf(initialParsed?.authority ?: "")
    var allowInsecure by mutableStateOf(initialParsed?.allowInsecure ?: false)
    private var pinnedCertSha256 = initialParsed?.pinnedCertSha256.orEmpty()
    private var verifyCertName = initialParsed?.verifyCertName.orEmpty()
    private var xhttpExtraJson = initialParsed?.xhttpExtraJson.orEmpty()
    private var echConfigList = initialParsed?.echConfigList.orEmpty()
    private var plugin = initialParsed?.plugin.orEmpty()
    /** The editor hides the transport of Shadowsocks, so only a link that came with one keeps it. */
    private var isShadowsocksLink = initialParsed?.protocol == "shadowsocks"

    private fun typedValues(): List<Any> = listOf(
        protocol, address, portText, uuid, encryption, flow, network, headerType, httpHost, path, finalMaskJson,
        security, sni, fingerprint, publicKey, shortId, spiderX, mldsa65Verify, alpn, xhttpMode, grpcMode, authority, allowInsecure,
        pinnedCertSha256, verifyCertName, xhttpExtraJson, echConfigList, plugin
    )
    private val openedWith = typedValues()

    /** True when a field differs from the link that was opened, also while the fields make no full link yet. */
    val hasChanges: Boolean get() = typedValues() != openedWith

    /** Copies a parsed share link into the fields; the profile name is the caller's. */
    fun applyParsed(p: ParsedVlessConfig) {
        protocol = p.protocol
        address = p.address
        portText = p.port.toString()
        uuid = p.uuid
        encryption = when (p.protocol) {
            "vmess" -> p.method.ifBlank { "auto" }
            "shadowsocks" -> p.method.ifBlank { "aes-256-gcm" }
            else -> p.encryption.ifBlank { "none" }
        }
        flow = p.flow.ifBlank { "none" }
        network = normalizeEditorNetwork(p.network)
        headerType = p.headerType.ifBlank { "none" }
        httpHost = p.hostHeader
        path = if (p.network == "grpc") p.serviceName else p.path
        finalMaskJson = p.finalMaskJson
        security = p.security.ifBlank { "none" }
        sni = p.sni
        fingerprint = p.fingerprint.ifBlank { "chrome" }
        publicKey = p.publicKey
        shortId = p.shortId
        spiderX = p.spiderX
        mldsa65Verify = p.mldsa65Verify
        alpn = p.alpn
        xhttpMode = p.xhttpMode
        grpcMode = p.grpcMode.ifBlank { "gun" }
        authority = p.authority
        allowInsecure = p.allowInsecure
        pinnedCertSha256 = p.pinnedCertSha256
        verifyCertName = p.verifyCertName
        xhttpExtraJson = p.xhttpExtraJson
        echConfigList = p.echConfigList
        plugin = p.plugin
        isShadowsocksLink = p.protocol == "shadowsocks"
    }

    /** Share link built from the fields, or "" while address or UUID is empty. [name] becomes the remark. */
    fun buildUri(name: String): String {
        val addr = address.trim()
        val id = uuid.trim()
        if (addr.isEmpty() || id.isEmpty()) return ""
        val portNum = portText.trim().toIntOrNull()?.coerceIn(1, 65535) ?: 443
        val isGrpc = network == "grpc"
        val isXhttp = network == "xhttp" || network == "splithttp"
        val hasTransport = protocol != "shadowsocks" || isShadowsocksLink
        val cfg = ParsedVlessConfig(
            uuid = id,
            address = addr,
            port = portNum,
            network = if (network == "tcp" || !hasTransport) "raw" else network,
            security = if (hasTransport) security.ifBlank { "none" } else "none",
            sni = sni.trim(),
            fingerprint = fingerprint.ifBlank { "chrome" },
            publicKey = publicKey.trim(),
            shortId = shortId.trim(),
            flow = if (flow == "none") "" else flow.trim(),
            path = if (isGrpc) "" else path.trim(),
            hostHeader = httpHost.trim(),
            serviceName = if (isGrpc) path.trim() else "",
            remark = name.trim().ifEmpty { "$addr:$portNum" },
            protocol = protocol,
            method = if (protocol == "vmess" || protocol == "shadowsocks") encryption.trim() else "",
            encryption = if (protocol == "vless") encryption.trim().ifEmpty { "none" } else "none",
            headerType = headerType.ifBlank { "none" },
            spiderX = spiderX.trim(),
            mldsa65Verify = mldsa65Verify.trim(),
            finalMaskJson = finalMaskJson.trim(),
            alpn = alpn.trim(),
            xhttpMode = if (isXhttp) xhttpMode.trim() else "",
            grpcMode = if (isGrpc) grpcMode.trim().ifEmpty { "gun" } else "gun",
            authority = if (isGrpc) authority.trim() else "",
            allowInsecure = allowInsecure,
            pinnedCertSha256 = pinnedCertSha256,
            verifyCertName = verifyCertName,
            xhttpExtraJson = if (isXhttp) xhttpExtraJson else "",
            echConfigList = echConfigList,
            plugin = plugin
        )
        return XrayConfigBuilder.buildProxyUri(cfg)
    }
}

/** The line below the fields: what is still missing, or why the app cannot connect to this server. Saving stays possible. */
internal fun editorStatus(parsed: ParsedVlessConfig?, isLinkBlank: Boolean, hasNode: Boolean, hasName: Boolean): Pair<String, FeedbackLevel> {
    val problem = parsed?.let { XrayConfigBuilder.validateProfileConfig(it) }
    return when {
        problem != null -> "Cannot connect yet: $problem" to FeedbackLevel.ERROR
        parsed == null && !isLinkBlank -> "Invalid proxy configuration" to FeedbackLevel.ERROR
        parsed == null && !hasNode -> "Fill Address & User ID (or paste a Raw URI / link a fleet hostname)." to FeedbackLevel.INFO
        !hasName -> "Give it a name to save it." to FeedbackLevel.WARNING
        parsed == null -> "URI can be left blank and fetched via Sync SSH." to FeedbackLevel.INFO
        else -> {
            val kind = if (parsed.protocol == "shadowsocks") parsed.method.uppercase() else "${parsed.security.uppercase()} / ${parsed.network.uppercase()}"
            "Valid ${parsed.protocol.uppercase()}: ${parsed.address}:${parsed.port} ($kind)" to FeedbackLevel.SUCCESS
        }
    }
}
