package com.opsdeck.app

import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeProbeScriptBuilder
import com.opsdeck.app.model.SshCredentialResolver
import com.opsdeck.app.model.SshEngine
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for Cycle 1 (1.0.0-pre.33) memory & unbounded-growth bounds:
 * - [NodeProbeScriptBuilder.lastCounters] stays <= MAX_CACHED_HOSTS
 * - [SshEngine.channelRoundTripMs] stays <= MAX_RTT_ENTRIES
 * - [SshCredentialResolver.adHocPasswords] stays <= MAX_AD_HOC_PASSWORDS
 */
class Pre33MemoryAndResourceBoundsTest {

    @Test
    fun nodeProbeScriptBuilder_evictsExpiredAndBoundsHostSnapshots() {
        NodeProbeScriptBuilder.clearAll()
        try {
            val baseNow = 10_000_000L
            for (i in 1..90) {
                NodeProbeScriptBuilder.recordSnapshot(
                    hostname = "edge-host-$i",
                    cpuStatLine = "cpu  100 0 50 1000 0 0 0 0",
                    netRxBytes = i * 1024L,
                    netTxBytes = i * 512L,
                    nowMs = baseNow + i * 1000L
                )
            }
            assertTrue(
                "NodeProbeScriptBuilder cache must stay <= ${NodeProbeScriptBuilder.MAX_CACHED_HOSTS}",
                NodeProbeScriptBuilder.cachedHostCount() <= NodeProbeScriptBuilder.MAX_CACHED_HOSTS
            )
        } finally {
            NodeProbeScriptBuilder.clearAll()
        }
    }

    @Test
    fun sshEngine_roundTripCache_staysBoundedAcrossManyHosts() {
        SshEngine.clearRoundTripCache()
        try {
            for (i in 1..90) {
                val node = FleetNode(
                    hostname = "edge-rtt-$i",
                    publicIp = "203.0.113.${(i % 250) + 1}",
                    tailscaleIp = "100.64.0.${(i % 250) + 1}",
                    sshUser = "ops",
                    sshPort = 22
                )
                SshEngine.recordChannelRoundTrip(node, i.toLong())
            }
            assertTrue(
                "SshEngine RTT cache must stay <= ${SshEngine.MAX_RTT_ENTRIES}",
                SshEngine.roundTripCacheSize() <= SshEngine.MAX_RTT_ENTRIES
            )
        } finally {
            SshEngine.clearRoundTripCache()
        }
    }

    @Test
    fun sshCredentialResolver_adHocPasswords_staysBounded() {
        val resolver = SshCredentialResolver()
        for (i in 1..60) {
            resolver.setAdHocPassword("adhoc-host-$i", "temp-pass-$i")
        }
        assertTrue(
            "Ad-hoc password map must stay <= ${SshCredentialResolver.MAX_AD_HOC_PASSWORDS}",
            resolver.adHocPasswordCount() <= SshCredentialResolver.MAX_AD_HOC_PASSWORDS
        )
    }
}
