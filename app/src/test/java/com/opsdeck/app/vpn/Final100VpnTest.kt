package com.opsdeck.app.vpn

import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 1.0.0: what the last audit found in the VPN. */
@RunWith(RobolectricTestRunner::class)
class Final100VpnTest {
    private val u = "11111111-2222-4333-8444-555555555555"

    private fun refusal(extra: String) = VpnServerSwitchEngine.unsupportedReason(
        VpnProfile(id = "x", name = "x", vlessUri = "vless://$u@a.example.net:443?security=tls&type=xhttp&path=%2Fx&extra=" +
            java.net.URLEncoder.encode(extra, "UTF-8"))
    )

    private fun download(tls: String) = """{"downloadSettings":{"address":"b.example.net","port":443,"network":"xhttp","security":"tls","tlsSettings":$tls}}"""

    /** Every expectation was checked with `xray run -test` of 26.12.22. */
    @Test
    fun `XHTTP extra is judged like Xray does`() {
        val taken = listOf(
            """{"headers":null,"xmux":null,"downloadSettings":null,"xPaddingBytes":null}""", """{"headers":{"User-Agent":"a"}}""",
            download("null"), download("""{"allowInsecure":false}"""),
            """{"xPaddingBytes":"100-1000"}""", """{"xPaddingBytes":100}""", """{"xPaddingBytes":0}""", """{"xPaddingBytes":""}"""
        )
        assertEquals(emptyMap<String, String?>(), taken.associateWith(::refusal).filterValues { it != null })
        val refused = listOf(
            """{"headers":{"Host":"a"}}""", """{"headers":[]}""", download("""{"allowInsecure":true}"""), download("""{"allowInsecure":"true"}"""),
            """{"xPaddingBytes":"0-100"}""", """{"xPaddingBytes":"-1"}""", """{"xPaddingBytes":"abc"}""", """{"xPaddingBytes":1.5}""", """{"xPaddingBytes":{"from":1,"to":2}}"""
        )
        assertEquals(emptyList<String>(), refused.filter { refusal(it) == null })
    }

    @Test
    fun `ads only leaves the address of a LAN device alone`() {
        val config = JsonParser.parseString(XrayConfigBuilder.buildAdBlockOnlyConfigJson()).asJsonObject
        val excluded = config.getAsJsonArray("inbounds")[0].asJsonObject.getAsJsonObject("sniffing").getAsJsonArray("ipsExcluded")
        assertTrue(excluded.any { it.asString == "192.168.0.0/16" })
    }

    @Test
    fun `a retry never replaces a newer request`() = runBlocking {
        val ran = mutableListOf<String>()
        var latest = 1
        val jobs = VpnTunnelJobs(CoroutineScope(Dispatchers.Unconfined), Any(), { false }, { true })
        jobs.launch({ latest == 1 }) { ran += "retry" }
        latest = 2
        jobs.launch { ran += "disconnect" }
        jobs.launch({ latest == 1 }) { ran += "late retry" }
        assertEquals(listOf("retry", "disconnect"), ran)
    }
}
