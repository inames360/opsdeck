package com.opsdeck.app.model

import com.opsdeck.app.ops.AlertKind
import com.opsdeck.app.ops.AlertSeverity
import com.opsdeck.app.ui.components.ShareUtils
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.ParsedVlessConfig
import com.opsdeck.app.vpn.ProxyUriCodec
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.google.gson.JsonParser
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.util.Base64
import kotlin.system.measureTimeMillis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM JUnit4 regression tests covering bug fixes verified during the Phases 1-7 QA audit.
 */
class AuditBugFixesRegressionTest {

    @Test
    fun `isValidIpv6 handles compressed and embedded IPv4 and rejects invalid strings without DNS latency`() {
        assertTrue(IpAddressValidator.isValidIpv6("::1"))
        assertTrue(IpAddressValidator.isValidIpv6("::"))
        assertTrue(IpAddressValidator.isValidIpv6("2001:0db8:85a3:0000:0000:8a2e:0370:7334"))
        assertTrue(IpAddressValidator.isValidIpv6("2001:db8::1"))
        assertTrue(IpAddressValidator.isValidIpv6("::ffff:192.0.2.1"))
        assertTrue(IpAddressValidator.isValidIpv6("0:0:0:0:0:ffff:192.0.2.1"))

        assertFalse(IpAddressValidator.isValidIpv6(""))
        assertFalse(IpAddressValidator.isValidIpv6("1::2::3"))
        assertFalse(IpAddressValidator.isValidIpv6("2001:db8:::1"))
        assertFalse(IpAddressValidator.isValidIpv6("[::1]"))
        assertFalse(IpAddressValidator.isValidIpv6("fe80::1%eth0"))
        assertFalse(IpAddressValidator.isValidIpv6("1:2:3:4:5:6:7::8"))

        val elapsedMs = measureTimeMillis {
            assertFalse(IpAddressValidator.isValidIpv6("definitely-not-a-valid-host.invalid"))
        }
        assertTrue("Syntactic IPv6 check took too long (${elapsedMs}ms)", elapsedMs < 200L)
    }

    @Test
    fun `parseRsaPrivateKey ignores trailing OCI comment labels after END marker`() {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val generated = kpg.generateKeyPair().private as RSAPrivateKey
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(generated.encoded)
        val pemWithOciTrailer = "-----BEGIN PRIVATE KEY-----\n$b64\n-----END PRIVATE KEY-----\nOCI_API_KEY\n"

        val parsed = OciIpRotator.parseRsaPrivateKey(pemWithOciTrailer) as RSAPrivateKey
        assertEquals(generated.modulus, parsed.modulus)
        assertEquals(generated.privateExponent, parsed.privateExponent)
    }

    @Test
    fun `TailscaleAclClient ignores commented derpMap entries and preserves comments on IPv4 update`() {
        val hujson = """
            {
              // "derpMap": { "Regions": { "901": { "Nodes": [{ "HostName": "fake.example.com", "IPv4": "198.51.100.1" }] } } },
              /*
               * "derpMap": { "Regions": { "902": { "Nodes": [{ "HostName": "bravo.example.net", "IPv4": "198.51.100.2" }] } } }
               */
              "derpMap": {
                "Regions": {
                  "900": {
                    "Nodes": [
                      {
                        "Name": "900a",
                        // Commented decoy: "IPv4": "198.51.100.99",
                        "HostName": "bravo.example.net",
                        "IPv4": "203.0.113.10",
                        "DERPPort": 443
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val entries = TailscaleAclClient.parseDerpEntries(hujson)
        assertEquals(1, entries.size)
        assertEquals("bravo.example.net", entries[0].hostName)
        assertEquals("203.0.113.10", entries[0].ipv4)

        val updated = TailscaleAclClient.replaceDerpMapIpv4(
            hujson = hujson,
            oldIp = "203.0.113.10",
            newIp = "203.0.113.55",
            hostHints = listOf("bravo")
        )
        assertTrue(updated.updated)
        assertTrue(updated.newHujson.contains("\"IPv4\": \"203.0.113.55\""))
        assertTrue(updated.newHujson.contains("// Commented decoy: \"IPv4\": \"198.51.100.99\""))
    }

    @Test
    fun `XrayConfigBuilder preserves literal plus unwraps IPv6 supports alpn and decodes SIP002 ss`() {
        val ipv6Uri = "vless://uuid-1@[2001:db8::1]:443?encryption=none&security=tls&sni=cdn.example.com&alpn=h2,http/1.1&type=ws&path=/ws+v2#Node+One"
        val parsed = XrayConfigBuilder.parseProxyUri(ipv6Uri)
        assertNotNull(parsed)
        assertEquals("2001:db8::1", parsed!!.address)
        assertEquals("h2,http/1.1", parsed.alpn)
        assertEquals("/ws+v2", parsed.path)
        assertEquals("Node+One", parsed.remark)

        val probeJson = XrayConfigBuilder.buildProbeConfigJson(ipv6Uri)
        assertNotNull(probeJson)
        val root = JsonParser.parseString(probeJson!!).asJsonObject
        val stream = root.getAsJsonArray("outbounds")[0].asJsonObject.getAsJsonObject("streamSettings")
        val alpn = stream.getAsJsonObject("tlsSettings").getAsJsonArray("alpn")
        assertEquals(2, alpn.size())
        assertEquals("h2", alpn[0].asString)
        assertEquals("http/1.1", alpn[1].asString)

        val trojanUri = "trojan://pass%2Bword%251@198.51.100.7:443?security=reality&sni=example.com&pbk=FakeRealityPublicKeyForUnitTestsOnly0000000&sid=ab12&spx=/x+y&alpn=h2#Trojan"
        val trojan = XrayConfigBuilder.parseProxyUri(trojanUri)
        assertNotNull(trojan)
        assertEquals("pass+word%1", trojan!!.uuid)
        assertEquals("/x+y", trojan.spiderX)
        assertEquals("h2", trojan.alpn)

        val ssUri = "ss://aes-256-gcm:p%40ss%2Bword@198.51.100.8:8388#SS+Test"
        val ss = XrayConfigBuilder.parseProxyUri(ssUri)
        assertNotNull(ss)
        assertEquals("p@ss+word", ss!!.uuid)
        assertEquals("SS+Test", ss.remark)
    }

    @Test
    fun `AdBlockListManager handles multi-host hosts lines and rejects scoped ABP rules`() {
        val raw = """
            0.0.0.0 first.ads.example second.ads.example third.ads.example
            ||scoped.example.com^${'$'}domain=news.example.org
            ||script.example.org^${'$'}script
            ||popup.example.net^${'$'}popup
            ||global.tracker.example^${'$'}important
            ||third.ads.example^${'$'}third-party
        """.trimIndent()
        val domains = AdBlockListManager.parseFilterListDomains(raw)
        assertTrue("first.ads.example" in domains)
        assertTrue("second.ads.example" in domains)
        assertTrue("third.ads.example" in domains)
        assertTrue("global.tracker.example" in domains)
        assertFalse("scoped.example.com" in domains)
        assertFalse("script.example.org" in domains)
        assertFalse("popup.example.net" in domains)
    }

    @Test
    fun `IncidentTriageEngine gives zero trend weight for recovering slopes and distinct IDs for same-host SSL certs`() {
        assertEquals(0, IncidentTriageEngine.trendWeight(-2.5))
        assertEquals(20, IncidentTriageEngine.trendWeight(2.5))

        val now = 1_762_000_000_000L
        val certs = listOf(
            SslCertificateInfo(
                domain = "api.india.example.net",
                issuer = "Let's Encrypt",
                validFromTimestamp = now - 80 * 86_400_000L,
                expiryTimestamp = now + 2 * 86_400_000L,
                remainingDays = 2L,
                isReachable = true
            ),
            SslCertificateInfo(
                domain = "derp.india.example.net",
                issuer = "Let's Encrypt",
                validFromTimestamp = now - 80 * 86_400_000L,
                expiryTimestamp = now + 3 * 86_400_000L,
                remainingDays = 3L,
                isReachable = true
            )
        )
        val ranked = IncidentTriageEngine.rank(
            alerts = emptyList(),
            history = emptyMap(),
            certs = certs,
            snoozedUntil = emptyMap(),
            nowMs = now
        )
        assertEquals(2, ranked.size)
        assertEquals(2, ranked.map { it.id }.distinct().size)
    }

    @Test
    fun `ProxyUriCodec preserves VMess headerType round-trip and ShareUtils masks all proxy URIs`() {
        val original = ParsedVlessConfig(
            uuid = "11111111-2222-3333-4444-555555555555",
            address = "vmess.example.com",
            port = 80,
            network = "raw",
            security = "none",
            sni = "",
            fingerprint = "chrome",
            publicKey = "",
            shortId = "",
            flow = "",
            path = "/stream",
            hostHeader = "cdn.example.com",
            serviceName = "",
            remark = "VMess HTTP",
            protocol = "vmess",
            method = "auto",
            headerType = "http"
        )
        val encoded = XrayConfigBuilder.buildProxyUri(original)
        val parsed = XrayConfigBuilder.parseProxyUri(encoded)
        assertNotNull(parsed)
        assertEquals("http", parsed!!.headerType)
        assertEquals("vmess", parsed.protocol)

        assertEquals("Copied URI", ShareUtils.formatClipboardConfirmation("vmess://YWJj", "URI"))
        assertEquals("Copied URI", ShareUtils.formatClipboardConfirmation("trojan://pw@203.0.113.4:443", "URI"))
        assertEquals("Copied URI", ShareUtils.formatClipboardConfirmation("ss://YWFh@203.0.113.4:8388", "URI"))
        assertEquals("Copied: 10.0.0.1", ShareUtils.formatClipboardConfirmation("10.0.0.1", "IP"))
    }

    @Test
    fun `IncidentTriageEngine emits unique IDs when alerts and mixed-case SSL certs collide`() {
        val now = 1_762_000_000_000L
        val collidingAlerts = listOf(
            FleetAlert(
                kind = AlertKind.CERTIFICATE_EXPIRY,
                hostname = "charlie",
                description = "Alert 1",
                severity = AlertSeverity.WARNING
            ),
            FleetAlert(
                kind = AlertKind.CERTIFICATE_EXPIRY,
                hostname = "charlie",
                description = "Alert 2",
                severity = AlertSeverity.WARNING
            )
        )
        val certs = listOf(
            SslCertificateInfo(
                domain = "CHARLIE.example.net",
                issuer = "Let's Encrypt",
                validFromTimestamp = now - 80 * 86_400_000L,
                expiryTimestamp = now + 2 * 86_400_000L,
                remainingDays = 2L,
                isReachable = true
            ),
            SslCertificateInfo(
                domain = "charlie.example.net",
                issuer = "Let's Encrypt",
                validFromTimestamp = now - 80 * 86_400_000L,
                expiryTimestamp = now + 2 * 86_400_000L,
                remainingDays = 2L,
                isReachable = true
            )
        )
        val ranked = IncidentTriageEngine.rank(
            alerts = collidingAlerts,
            history = emptyMap(),
            certs = certs,
            snoozedUntil = emptyMap(),
            nowMs = now
        )
        assertEquals(4, ranked.size)
        assertEquals(4, ranked.map { it.id }.distinct().size)
    }
}
