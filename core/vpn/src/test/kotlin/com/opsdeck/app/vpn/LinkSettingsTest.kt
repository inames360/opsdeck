package com.opsdeck.app.vpn

import com.opsdeck.app.model.LogRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list of link settings: none gets lost between a link and its fields, and no secret one shows in a log. */
class LinkSettingsTest {

    /** Values that a setting accepts, where any text will not do. */
    private val samples = mapOf(
        "flow" to "xtls-rprx-vision", "headertype" to "http", "allowinsecure" to "1", "extra" to "{\"sample\":\"a b\"}", "fm" to "{\"sample\":\"a b\"}"
    )

    private fun sampleOf(name: String) = samples[name.lowercase()] ?: "sample-${name.lowercase()}"

    /** A server with a value for every setting that its transport and its security have. */
    private fun fullServer(protocol: ProxyProtocol, network: String, security: String): ParsedVlessConfig {
        val empty = ParsedVlessConfig(
            uuid = "11111111-2222-3333-4444-555555555555", address = "edge.example.net", port = 8443, network = "raw", security = "none", sni = "",
            fingerprint = "", publicKey = "", shortId = "", flow = "", path = "", hostHeader = "", serviceName = "", remark = "Edge",
            protocol = protocol.id, method = protocol.defaultCipher
        )
        return LinkSettings.read(empty) { setting, name ->
            when (setting.nameIn(ProxyProtocol.VLESS)) {
                "type" -> network
                "security" -> security
                "mode" -> if (network == "grpc") "multi" else "packet-up"
                else -> sampleOf(name)
            }
        }
    }

    private val servers = ProxyProtocol.entries.flatMap { protocol ->
        listOf("ws", "xhttp", "grpc").flatMap { network -> listOf("tls", "reality").map { security -> fullServer(protocol, network, security) } }
    }

    @Test
    fun `every setting survives the way into a link and back`() {
        servers.forEach { server ->
            val link = ProxyUriCodec.buildProxyUri(server)
            val read = checkNotNull(ProxyUriCodec.parseProxyUri(link))
            LinkSettings.ALL.filter { server.proxyProtocol in it.protocols }.forEach { setting ->
                assertEquals("${setting.nameIn(server.proxyProtocol)} of $link", setting.valueFrom(server), setting.valueFrom(read))
            }
            assertEquals("a second time changes nothing", link, ProxyUriCodec.buildProxyUri(read))
        }
    }

    @Test
    fun `every setting is written for each protocol that has it`() = LinkSettings.ALL.forEach { setting ->
        setting.protocols.forEach { protocol ->
            val written = servers.filter { it.proxyProtocol == protocol }.map { setting.valueFrom(it) }
            // VMess has the service name of gRPC in the path
            val isPathOfVmess = protocol == ProxyProtocol.VMESS && setting.nameIn(protocol) == "serviceName"
            assertEquals("${setting.nameIn(protocol)} of ${protocol.label}", !isPathOfVmess, written.any { it.isNotEmpty() })
        }
    }

    @Test
    fun `no secret setting shows in a log`() = servers.forEach { server ->
        val protocol = server.proxyProtocol
        val link = ProxyUriCodec.buildProxyUri(server)
        // Copied by hand, the text of a setting is often not encoded
        val plain = link.substringBefore('?') + "?" + LinkSettings.write(server).joinToString("&") { (setting, value) ->
            "${setting.nameIn(protocol)}=${value.replace(" ", "%20")}"
        }
        LinkSettings.write(server).filter { (setting, _) -> setting.isSecret }.forEach { (setting, value) ->
            val name = setting.nameIn(protocol)
            assertFalse("$name in ${LogRedactor.redact(link)}", "$name=" in link && "$name=[REDACTED]" !in LogRedactor.redact(link))
            assertTrue("$name in ${LogRedactor.redact(plain)}", "$name=[REDACTED]" in LogRedactor.redact(plain) && value.replace(" ", "%20") !in LogRedactor.redact(plain))
        }
        assertFalse(server.uuid in LogRedactor.redact(link))
    }

    @Test
    fun `what a log may show stays readable`() {
        val text = LogRedactor.redact("trojan://pw@edge.example.net:443?type=ws&security=tls&path=%2Fws&encryption=none#Edge")
        assertEquals("trojan://[REDACTED]@edge.example.net:443?type=ws&security=tls&path=%2Fws&encryption=none#Edge", text)
    }

    @Test
    fun `a parameter that nobody knows is left out`() {
        val read = checkNotNull(ProxyUriCodec.parseProxyUri("trojan://pw@edge.example.net:443?type=ws&security=tls&fromTheFuture=1#Edge"))
        assertFalse("fromTheFuture" in ProxyUriCodec.buildProxyUri(read))
    }
}
