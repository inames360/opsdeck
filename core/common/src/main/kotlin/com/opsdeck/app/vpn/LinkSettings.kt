package com.opsdeck.app.vpn

/** The kinds of servers a share link can describe. [id] is the value of [ParsedVlessConfig.protocol]. */
enum class ProxyProtocol(
    val id: String,
    val scheme: String,
    val label: String,
    /** The cipher when none is chosen. */
    val defaultCipher: String,
    /** The security of a link that does not name one. */
    val defaultSecurity: String = "none",
    /** The user signs in with a password instead of a UUID. */
    val usesPassword: Boolean = false,
    /** Settings that stand first in a link, in this order; the others follow as in [LinkSettings]. */
    internal val firstNames: List<String> = emptyList()
) {
    VLESS("vless", "vless", "VLESS", defaultCipher = "none"),
    VMESS("vmess", "vmess", "VMess", defaultCipher = "auto", firstNames = listOf("scy", "net", "type", "host", "path", "tls", "sni", "fp")),
    TROJAN(
        "trojan", "trojan", "Trojan", defaultCipher = "none", defaultSecurity = "tls", usesPassword = true,
        firstNames = listOf("type", "security", "sni", "fp", "alpn")
    ),
    SHADOWSOCKS("shadowsocks", "ss", "SS", defaultCipher = "aes-256-gcm", usesPassword = true);

    companion object {
        fun of(id: String): ProxyProtocol = id.trim().lowercase().let { clean -> entries.find { it.id == clean } } ?: VLESS

        fun ofLink(link: String): ProxyProtocol? = entries.find { link.startsWith("${it.scheme}://", ignoreCase = true) }
    }
}

/**
 * One parameter of a share link: how to read it into a [ParsedVlessConfig] and to write it from one. [write] gives null
 * or blank text where the setting does not apply, so that the link does not get it.
 */
class LinkSetting internal constructor(
    private val name: String,
    val protocols: Set<ProxyProtocol>,
    /** Its value opens the way to the server, so no log may show it. */
    val isSecret: Boolean = false,
    /** A VMess link is a JSON object with names of its own. */
    private val vmessName: String = name,
    /** Read where the usual name is missing. */
    private val otherNames: Map<ProxyProtocol, String> = emptyMap(),
    /** On or off. */
    val isFlag: Boolean = false,
    /** A VMess link can have an object here instead of text. */
    val mayBeObject: Boolean = false,
    private val write: ParsedVlessConfig.() -> String?,
    private val read: ParsedVlessConfig.(String) -> ParsedVlessConfig
) {
    fun nameIn(protocol: ProxyProtocol): String = if (protocol == ProxyProtocol.VMESS) vmessName else name

    /** [config] with this setting from a link. [valueOf] gives the text of a parameter, or "" if the link has none. */
    fun readInto(config: ParsedVlessConfig, valueOf: (String) -> String): ParsedVlessConfig {
        val protocol = config.proxyProtocol
        return config.read(valueOf(nameIn(protocol)).ifEmpty { otherNames[protocol]?.let(valueOf).orEmpty() })
    }

    fun valueFrom(config: ParsedVlessConfig): String = config.write()?.trim().orEmpty()
}

val ParsedVlessConfig.proxyProtocol: ProxyProtocol get() = ProxyProtocol.of(protocol)

private val ParsedVlessConfig.linkNetwork: String
    get() = network.trim().lowercase().let { if (it.isEmpty() || it == "raw") "tcp" else it }
private val ParsedVlessConfig.isGrpc: Boolean get() = linkNetwork == "grpc"
private val ParsedVlessConfig.isXhttp: Boolean get() = linkNetwork == "xhttp" || linkNetwork == "splithttp"
private val ParsedVlessConfig.linkSecurity: String get() = security.trim().lowercase().ifEmpty { proxyProtocol.defaultSecurity }
private val ParsedVlessConfig.isReality: Boolean get() = linkSecurity == "reality"
private val ParsedVlessConfig.isVmess: Boolean get() = proxyProtocol == ProxyProtocol.VMESS
private val ParsedVlessConfig.isShadowsocks: Boolean get() = proxyProtocol == ProxyProtocol.SHADOWSOCKS

/** A VLESS link names the TLS settings only where it uses TLS. */
private val ParsedVlessConfig.namesTls: Boolean get() = proxyProtocol != ProxyProtocol.VLESS || linkSecurity == "tls" || isReality

/**
 * Every setting of a share link, in the order to write them. Reading and writing links, the server editor and hiding
 * secrets in logs all use this list, so a new one needs its entry here and its field in [ParsedVlessConfig]. A setting
 * can depend on the ones above it.
 */
object LinkSettings {
    private val VLESS = setOf(ProxyProtocol.VLESS)
    private val WITH_QUERY = setOf(ProxyProtocol.VLESS, ProxyProtocol.TROJAN)
    private val WITH_TRANSPORT = WITH_QUERY + ProxyProtocol.VMESS

    val ALL: List<LinkSetting> = listOf(
        // It holds the password of the plugin. Xray refuses plugins, but the user is told and the link stays whole.
        LinkSetting("plugin", setOf(ProxyProtocol.SHADOWSOCKS), isSecret = true, write = { plugin }, read = { copy(plugin = it) }),
        LinkSetting(
            "encryption", VLESS, isSecret = true,
            write = { encryption.trim().ifEmpty { "none" } }, read = { copy(encryption = it.ifEmpty { "none" }) }
        ),
        LinkSetting("scy", setOf(ProxyProtocol.VMESS), write = { method.trim().ifEmpty { "auto" } }, read = { copy(method = it.ifEmpty { "auto" }) }),
        LinkSetting("flow", VLESS, write = { flow.takeUnless { it.equals("none", ignoreCase = true) } }, read = { copy(flow = it) }),
        LinkSetting(
            "type", ProxyProtocol.entries.toSet(), vmessName = "net",
            write = { linkNetwork.takeUnless { isShadowsocks && it == "tcp" } },
            read = { value ->
                val network = value.lowercase().ifEmpty { "raw" }
                copy(network = if (network == "tcp" && !isShadowsocks) "raw" else network)
            }
        ),
        LinkSetting(
            "security", ProxyProtocol.entries.toSet(), vmessName = "tls",
            write = { linkSecurity.takeUnless { it == "none" && (isShadowsocks || isVmess) } },
            read = { value ->
                val security = value.lowercase().ifEmpty { proxyProtocol.defaultSecurity }
                copy(security = if (isVmess && security !in setOf("tls", "reality")) "none" else security)
            }
        ),
        LinkSetting(
            "headerType", WITH_TRANSPORT, vmessName = "type",
            write = { if (isVmess) headerType.trim().ifEmpty { "none" } else headerType.takeUnless { it == "none" } },
            read = { copy(headerType = it.lowercase().ifEmpty { "none" }) }
        ),
        LinkSetting("host", WITH_TRANSPORT, write = { hostHeader }, read = { copy(hostHeader = it) }),
        // VMess writes it as the path
        LinkSetting(
            "serviceName", WITH_TRANSPORT, otherNames = mapOf(ProxyProtocol.VMESS to "path"),
            write = { serviceName.takeIf { isGrpc && !isVmess } }, read = { copy(serviceName = if (isVmess && !isGrpc) "" else it) }
        ),
        LinkSetting(
            "path", WITH_TRANSPORT,
            write = { if (isGrpc && isVmess) serviceName else path.takeUnless { isGrpc && serviceName.isNotBlank() } },
            read = { copy(path = if (isVmess && isGrpc) "" else it) }
        ),
        LinkSetting(
            "sni", WITH_TRANSPORT, otherNames = mapOf(ProxyProtocol.TROJAN to "peer", ProxyProtocol.VMESS to "host"),
            write = { sni.takeIf { namesTls } }, read = { copy(sni = it) }
        ),
        LinkSetting("fp", WITH_TRANSPORT, write = { fingerprint.takeIf { namesTls } }, read = { copy(fingerprint = it.ifEmpty { "chrome" }) }),
        LinkSetting("alpn", WITH_TRANSPORT, write = { alpn.takeIf { namesTls } }, read = { copy(alpn = it) }),
        LinkSetting("pbk", WITH_QUERY, isSecret = true, write = { publicKey.takeIf { isReality } }, read = { copy(publicKey = it) }),
        LinkSetting("sid", WITH_QUERY, isSecret = true, write = { shortId.takeIf { isReality } }, read = { copy(shortId = it) }),
        LinkSetting("spx", WITH_QUERY, write = { spiderX.takeIf { isReality } }, read = { copy(spiderX = it) }),
        LinkSetting("pqv", WITH_QUERY, isSecret = true, write = { mldsa65Verify.takeIf { isReality } }, read = { copy(mldsa65Verify = it) }),
        LinkSetting("mode", WITH_TRANSPORT, write = { xhttpMode.takeIf { isXhttp } }, read = { copy(xhttpMode = if (isXhttp) it else "") }),
        // It can hold headers for the login
        LinkSetting(
            "extra", WITH_TRANSPORT, isSecret = true, mayBeObject = true,
            write = { xhttpExtraJson.takeIf { isXhttp } }, read = { copy(xhttpExtraJson = if (isXhttp) it.trim() else "") }
        ),
        LinkSetting("ech", WITH_TRANSPORT, write = { echConfigList.takeIf { linkSecurity == "tls" } }, read = { copy(echConfigList = it.trim()) }),
        LinkSetting(
            "mode", WITH_TRANSPORT,
            write = { "multi".takeIf { isGrpc && grpcMode.equals("multi", ignoreCase = true) } },
            read = { copy(grpcMode = if (isGrpc) it.lowercase().ifEmpty { "gun" } else "gun") }
        ),
        LinkSetting(
            "authority", WITH_TRANSPORT,
            write = { authority.takeIf { isGrpc } }, read = { copy(authority = if (isVmess && !isGrpc) "" else it) }
        ),
        LinkSetting(
            "allowInsecure", WITH_TRANSPORT, isFlag = true,
            write = { "1".takeIf { allowInsecure } }, read = { copy(allowInsecure = it == "1" || it.equals("true", ignoreCase = true)) }
        ),
        LinkSetting("pcs", WITH_TRANSPORT, write = { pinnedCertSha256 }, read = { copy(pinnedCertSha256 = it) }),
        LinkSetting("vcn", WITH_TRANSPORT, write = { verifyCertName }, read = { copy(verifyCertName = it) }),
        // Some disguises have a password
        LinkSetting("fm", WITH_TRANSPORT, isSecret = true, write = { finalMaskJson }, read = { copy(finalMaskJson = it) })
    )

    private val byProtocol: Map<ProxyProtocol, List<LinkSetting>> = ProxyProtocol.entries.associateWith { protocol ->
        ALL.filter { protocol in it.protocols }
    }

    private val writeOrder: Map<ProxyProtocol, List<LinkSetting>> = byProtocol.mapValues { (protocol, settings) ->
        settings.sortedBy { protocol.firstNames.indexOf(it.nameIn(protocol)).takeIf { place -> place >= 0 } ?: Int.MAX_VALUE }
    }

    /** Parameters of a link that no log may show. */
    val SECRET_NAMES: List<String> = ALL.filter { it.isSecret }.flatMap { setting -> setting.protocols.map { setting.nameIn(it) } }.distinct()

    /** [config] with every setting of the link behind [valueOf], which gives "" for a parameter that the link lacks. */
    fun read(config: ParsedVlessConfig, valueOf: (LinkSetting, String) -> String): ParsedVlessConfig =
        byProtocol.getValue(config.proxyProtocol).fold(config) { read, setting -> setting.readInto(read) { name -> valueOf(setting, name) } }

    /** What a link for [config] says, by name. Only [ProxyProtocol.VMESS] has names without a value. */
    fun write(config: ParsedVlessConfig): List<Pair<LinkSetting, String>> {
        val protocol = config.proxyProtocol
        return writeOrder.getValue(protocol).map { it to it.valueFrom(config) }
            .filter { (setting, value) -> value.isNotEmpty() || (protocol == ProxyProtocol.VMESS && setting.nameIn(protocol) in protocol.firstNames) }
    }
}
