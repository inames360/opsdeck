package com.opsdeck.app

import com.opsdeck.app.model.FleetCacheAndHistoryStore
import com.opsdeck.app.model.HealthStatus
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.model.SshCredentials
import com.opsdeck.app.model.SshSessionPolicyHelper
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.vpn.ParsedVlessConfig
import com.opsdeck.app.vpn.XrayOutboundBuilder
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for the helpers extracted in 1.0.0-pre.26:
 * [XrayOutboundBuilder], [SshSessionPolicyHelper], and [FleetCacheAndHistoryStore].
 */
class Pre26LargeFileDecompositionTest {

    @Test
    fun xrayOutboundBuilder_applyCdnOverrideAndBuildProxyOutbound_preservesSniAndHostHeader() {
        val base = ParsedVlessConfig(
            uuid = "11111111-2222-3333-4444-555555555555",
            address = "edge.example.com",
            port = 443,
            security = "tls",
            sni = "",
            fingerprint = "chrome",
            publicKey = "",
            shortId = "",
            flow = "",
            network = "xhttp",
            path = "/xhttp",
            hostHeader = "",
            serviceName = "",
            remark = "edge",
            protocol = "vless"
        )

        val overridden = XrayOutboundBuilder.applyCdnOverride(base, "203.0.113.25", 2083)
        assertEquals("203.0.113.25", overridden.address)
        assertEquals(2083, overridden.port)
        assertEquals("edge.example.com", overridden.sni)
        assertEquals("edge.example.com", overridden.hostHeader)
        assertTrue(XrayOutboundBuilder.isIpLiteral("203.0.113.25"))
        assertFalse(XrayOutboundBuilder.isIpLiteral("edge.example.com"))

        val outbound = XrayOutboundBuilder.buildProxyOutbound(overridden)
        assertEquals("vless", outbound.get("protocol").asString)
        val stream = outbound.getAsJsonObject("streamSettings")
        assertEquals("xhttp", stream.get("network").asString)
        assertEquals("edge.example.com", stream.getAsJsonObject("tlsSettings").get("serverName").asString)
        assertEquals("edge.example.com", stream.getAsJsonObject("xhttpSettings").get("host").asString)
    }

    @Test
    fun sshSessionPolicyHelper_classifiesFailuresComputesBackoffAndIdleDelay() {
        assertEquals(
            SshConnectionManager.FailureKind.AUTH,
            SshSessionPolicyHelper.classify(RuntimeException("Auth fail for methods 'publickey,password'"))
        )
        assertEquals(
            SshConnectionManager.FailureKind.NETWORK,
            SshSessionPolicyHelper.classify(SocketTimeoutException("connect timed out"))
        )
        assertEquals(1_000L, SshSessionPolicyHelper.exponential(1_000L, 1, 60_000L))
        assertEquals(4_000L, SshSessionPolicyHelper.exponential(1_000L, 3, 60_000L))
        assertEquals(60_000L, SshSessionPolicyHelper.exponential(1_000L, 10, 60_000L))

        val keyOnlyProps = SshSessionPolicyHelper.sessionConfig(
            SshCredentials(
                privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----",
                passphrase = "",
                password = ""
            )
        )
        assertEquals("publickey", keyOnlyProps.getProperty("PreferredAuthentications"))
        assertEquals("1", keyOnlyProps.getProperty("MaxAuthTries"))

        val nowNanos = 100_000_000_000L
        val nowEpoch = 1_700_000_100_000L
        val delay = SshSessionPolicyHelper.computeNextIdleCheckDelayMs(
            activeActivityPairs = listOf((nowNanos - 50_000_000_000L) to (nowEpoch - 50_000L)),
            maxIdleMs = 60_000L,
            nowNanos = nowNanos,
            nowEpochMs = nowEpoch
        )
        assertEquals(10_000L, delay)
        assertEquals(300_000L, SshSessionPolicyHelper.computeNextIdleCheckDelayMs(emptyList(), 60_000L, nowNanos, nowEpoch))
    }

    @Test
    fun fleetCacheAndHistoryStore_sanitizesSslAndAiGatewayRecords() {
        assertNull(FleetCacheAndHistoryStore.sanitizeSslCertInfo(null))
        assertNull(
            FleetCacheAndHistoryStore.sanitizeSslCertInfo(
                SslCertificateInfo(
                    domain = "   ",
                    issuer = "Unknown",
                    validFromTimestamp = 0L,
                    expiryTimestamp = 0L,
                    remainingDays = 0
                )
            )
        )
        val cleanCert = FleetCacheAndHistoryStore.sanitizeSslCertInfo(
            SslCertificateInfo(
                domain = " example.com ",
                issuer = "Let's Encrypt",
                validFromTimestamp = 1_700_000_000_000L,
                expiryTimestamp = 1_707_776_000_000L,
                remainingDays = 90
            )
        )
        assertNotNull(cleanCert)
        assertEquals("example.com", cleanCert?.domain)

        val cleanAi = FleetCacheAndHistoryStore.sanitizeAiGatewayStatus(null)
        assertEquals(HealthStatus.UNAVAILABLE, cleanAi.liteLlmStatus)
        assertEquals(emptyList<Any>(), cleanAi.models)
    }
}
