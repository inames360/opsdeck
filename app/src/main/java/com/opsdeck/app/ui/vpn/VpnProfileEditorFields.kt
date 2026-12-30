package com.opsdeck.app.ui.vpn

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.vpn.ParsedVlessConfig
import com.opsdeck.app.vpn.ProxyProtocol
import com.opsdeck.app.vpn.XrayConfigBuilder

/**
 * The fields of [VpnProfileEditorDialog]. Each one is snapshot state. A setting of the link without a field here stays
 * as it was in the link, see [linkSettings].
 */
@Stable
internal class VpnProfileEditorFields(initialParsed: ParsedVlessConfig?) {
    /** The link that was put into the fields last. */
    private var link = NEW_SERVER

    var protocol by mutableStateOf("")
    var address by mutableStateOf("")
    var portText by mutableStateOf("")
    var uuid by mutableStateOf("")

    /** The cipher for VMess and Shadowsocks. */
    var encryption by mutableStateOf("")
    var flow by mutableStateOf("")

    // Transport
    var network by mutableStateOf("")
    var headerType by mutableStateOf("")
    var httpHost by mutableStateOf("")

    /** The service name for gRPC. */
    var path by mutableStateOf("")
    var finalMaskJson by mutableStateOf("")

    // TLS / REALITY
    var security by mutableStateOf("")
    var sni by mutableStateOf("")
    var fingerprint by mutableStateOf("")
    var publicKey by mutableStateOf("")
    var shortId by mutableStateOf("")
    var spiderX by mutableStateOf("")
    var mldsa65Verify by mutableStateOf("")

    init {
        applyParsed(initialParsed ?: NEW_SERVER)
    }

    private fun typedValues(): List<Any> = listOf(
        protocol, address, portText, uuid, encryption, flow, network, headerType, httpHost, path, finalMaskJson,
        security, sni, fingerprint, publicKey, shortId, spiderX, mldsa65Verify, linkSettings(name = "")
    )
    private val openedWith = typedValues()

    /** True when a field differs from the link that was opened, also while the fields make no full link yet. */
    val hasChanges: Boolean get() = typedValues() != openedWith

    /** Copies a parsed share link into the fields; the profile name is the caller's. */
    fun applyParsed(p: ParsedVlessConfig) {
        link = p
        protocol = p.protocol
        address = p.address
        portText = p.port.toString()
        uuid = p.uuid
        encryption = (if (usesCipher(p.protocol)) p.method else p.encryption).ifBlank { ProxyProtocol.of(p.protocol).defaultCipher }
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
    }

    /** Changes the protocol, and the cipher where the one there is does not belong to it. */
    fun chooseProtocol(chosen: ProxyProtocol) {
        protocol = chosen.id
        val fits = when (chosen) {
            ProxyProtocol.VLESS -> encryption == "none"
            ProxyProtocol.VMESS -> encryption != "none"
            ProxyProtocol.SHADOWSOCKS -> encryption != "none" && encryption != "auto"
            ProxyProtocol.TROJAN -> true
        }
        if (!fits) encryption = chosen.defaultCipher
    }

    private fun usesCipher(protocol: String): Boolean = protocol == "vmess" || protocol == "shadowsocks"

    private fun normalizeEditorNetwork(raw: String): String = when (val name = raw.trim().lowercase()) {
        "", "raw" -> "tcp"
        "http" -> "h2"
        "splithttp" -> "xhttp"
        else -> name
    }

    /** Share link built from the fields, or "" while address or UUID is empty. [name] becomes the remark. */
    fun buildUri(name: String): String =
        if (address.isBlank() || uuid.isBlank()) "" else XrayConfigBuilder.buildProxyUri(linkSettings(name))

    /** The last link with what the fields say now. Which of the settings belong into a link is up to the codec. */
    private fun linkSettings(name: String): ParsedVlessConfig {
        val server = address.trim()
        val port = portText.trim().toIntOrNull()?.coerceIn(1, 65535) ?: 443
        // The editor hides the transport of Shadowsocks, so only a link that came with one keeps it
        val hasTransport = protocol != "shadowsocks" || link.protocol == "shadowsocks"
        val isGrpc = network == "grpc"
        return link.copy(
            uuid = uuid.trim(),
            address = server,
            port = port,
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
            remark = name.trim().ifEmpty { "$server:$port" },
            protocol = protocol,
            method = if (usesCipher(protocol)) encryption.trim() else "",
            encryption = if (protocol == "vless") encryption.trim().ifEmpty { "none" } else "none",
            headerType = headerType.ifBlank { "none" },
            spiderX = spiderX.trim(),
            mldsa65Verify = mldsa65Verify.trim(),
            finalMaskJson = finalMaskJson.trim()
        )
    }

    private companion object {
        val NEW_SERVER = ParsedVlessConfig(
            uuid = "", address = "", port = 443, network = "raw", security = "none", sni = "", fingerprint = "chrome", publicKey = "",
            shortId = "", flow = "", path = "", hostHeader = "", serviceName = "", remark = ""
        )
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
