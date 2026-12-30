package com.opsdeck.app.model

import android.content.SharedPreferences
import com.opsdeck.app.ui.components.LogSeverityFilter
import com.opsdeck.app.ui.components.filterLogLines
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnServiceRuntimeSupport
import com.opsdeck.app.vpn.VpnTunBuilder
import com.opsdeck.app.vpn.VpnBootReceiver
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.buildAdBlockOnlyConfigJson
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

class AuditRemediationTest {

    private class InMemorySharedPreferences : SharedPreferences {
        val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                if (clearAll) map.clear()
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                return true
            }
            override fun apply() { commit() }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private fun newSoftwareBackend(): SoftwareAesGcmBackend {
        val gen = KeyGenerator.getInstance("AES").apply { init(256) }
        return SoftwareAesGcmBackend(gen.generateKey())
    }

    @Test
    fun keystoreEncryptedPrefsRoundTripsAllTypesAndEncryptsAtRest() {
        val backing = InMemorySharedPreferences()
        val backend = newSoftwareBackend()
        val prefs = KeystoreEncryptedPrefs(backing, backend)

        prefs.edit()
            .putString("token", "cfut_super_secret")
            .putInt("port", 2222)
            .putLong("ts", 1_764_460_800_000L)
            .putFloat("ratio", 0.75f)
            .putBoolean("enabled", true)
            .putStringSet("hosts", linkedSetOf("alpha", "lima"))
            .apply()

        // Stored raw value must be encrypted with enc_v1: prefix and never contain plaintext
        val rawStored = backing.getString("token", null)
        assertTrue(rawStored != null && rawStored.startsWith(AesGcmWireFormat.PREFIX))
        assertFalse(rawStored!!.contains("cfut_super_secret"))

        // Randomized IV: encrypting the same value again produces a different ciphertext
        val secondCipher = backend.encrypt("cfut_super_secret")
        assertNotEquals(rawStored, secondCipher)

        assertEquals("cfut_super_secret", prefs.getString("token", null))
        assertEquals(2222, prefs.getInt("port", 0))
        assertEquals(1_764_460_800_000L, prefs.getLong("ts", 0L))
        assertEquals(0.75f, prefs.getFloat("ratio", 0f), 0.0001f)
        assertTrue(prefs.getBoolean("enabled", false))
        assertEquals(setOf("alpha", "lima"), prefs.getStringSet("hosts", null))
    }

    @Test
    fun keystoreEncryptedPrefsDetectsTamperingAndDegradesGracefully() {
        val backing = InMemorySharedPreferences()
        val backend = newSoftwareBackend()
        val prefs = KeystoreEncryptedPrefs(backing, backend)

        prefs.edit().putString("secret", "original").apply()
        val stored = backing.getString("secret", "")!!
        val tampered = AesGcmWireFormat.PREFIX + stored.removePrefix(AesGcmWireFormat.PREFIX).reversed()
        backing.edit().putString("secret", tampered).apply()

        assertEquals("fallback", prefs.getString("secret", "fallback"))
        assertNull(prefs.getString("secret", null))
    }

    @Test
    fun aiGatewayCleartextGuardAllowsPrivateAndTailscaleAndBlocksPublicHosts() {
        // Allowed private / Tailscale / loopback
        assertTrue(AiGatewayProbeEngine.isPrivateOrTailscaleHost("100.64.0.1"))
        assertTrue(AiGatewayProbeEngine.isPrivateOrTailscaleHost("100.127.255.254"))
        assertTrue(AiGatewayProbeEngine.isPrivateOrTailscaleHost("10.0.0.5"))
        assertTrue(AiGatewayProbeEngine.isPrivateOrTailscaleHost("172.16.10.2"))
        assertTrue(AiGatewayProbeEngine.isPrivateOrTailscaleHost("192.168.50.10"))
        assertTrue(AiGatewayProbeEngine.isPrivateOrTailscaleHost("127.0.0.1"))
        assertTrue(AiGatewayProbeEngine.isPrivateOrTailscaleHost("localhost"))
        assertTrue(AiGatewayProbeEngine.isPrivateOrTailscaleHost("::1"))
        assertTrue(AiGatewayProbeEngine.isPrivateOrTailscaleHost("[fd00::1]"))

        // Blocked public hosts
        assertFalse(AiGatewayProbeEngine.isPrivateOrTailscaleHost("1.1.1.1"))
        assertFalse(AiGatewayProbeEngine.isPrivateOrTailscaleHost("8.8.8.8"))
        assertFalse(AiGatewayProbeEngine.isPrivateOrTailscaleHost("100.63.255.255"))
        assertFalse(AiGatewayProbeEngine.isPrivateOrTailscaleHost("100.128.0.1"))
        assertFalse(AiGatewayProbeEngine.isPrivateOrTailscaleHost("172.32.0.1"))
        assertFalse(AiGatewayProbeEngine.isPrivateOrTailscaleHost("ai.example.com"))
        assertFalse(AiGatewayProbeEngine.isPrivateOrTailscaleHost("fd.example.com"))
        assertFalse(AiGatewayProbeEngine.isPrivateOrTailscaleHost("2001:db8::1"))
        assertFalse(AiGatewayProbeEngine.isPrivateOrTailscaleHost(""))
    }

    @Test
    fun vpnRuntimeSupportFormatsBytesAndRatesCleanly() {
        assertEquals("512 B", VpnServiceRuntimeSupport.formatBytes(512))
        assertEquals("2 KB", VpnServiceRuntimeSupport.formatBytes(2048))
        assertEquals("1.5 MB/s", VpnServiceRuntimeSupport.formatRate(1_572_864))
        assertEquals("1.0GB", VpnServiceRuntimeSupport.formatCompactBytes(1_073_741_824))
        assertEquals("0B/s", VpnServiceRuntimeSupport.formatCompactRate(-10))
    }

    @Test
    fun persistentTerminalSessionDispatchesOutputCleanlyOnJvm() {
        val session = PersistentTerminalSession(
            SshPool(),
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined
        )
        session.appendOutput("hello mux\r\n")
        assertTrue(session.frame.allText().contains("hello mux"))
        session.clearScreen()
        assertFalse(session.frame.allText().contains("hello mux"))
    }

    @Test
    fun persistentTerminalSessionRemovesAndClearsAdHocTargets() {
        val session = PersistentTerminalSession(
            SshPool(),
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined
        )
        val node1 = SshQuickConnectTarget("root", "203.0.113.10", 2222).toAdHocNode()
        val node2 = SshQuickConnectTarget("ubuntu", "198.51.100.7", 22).toAdHocNode()
        session.rememberAdHocTarget(node1)
        session.rememberAdHocTarget(node2)
        assertEquals(2, session.recentAdHocNodes.size)

        session.removeAdHocTarget(node1)
        assertEquals(1, session.recentAdHocNodes.size)
        assertEquals(node2.hostname, session.recentAdHocNodes.first().hostname)

        session.clearAdHocTargets()
        assertTrue(session.recentAdHocNodes.isEmpty())
    }

    @Test
    fun sshAdHocBookmarkStoreRoundTripsDeduplicatesAndRemoves() {
        val t1 = SshQuickConnectTarget("root", "203.0.113.10", 2222)
        val t2 = SshQuickConnectTarget("ubuntu", "198.51.100.7", 22)
        var list = SshAdHocBookmarkStore.addOrPromote(emptyList(), t1)
        list = SshAdHocBookmarkStore.addOrPromote(list, t2)
        list = SshAdHocBookmarkStore.addOrPromote(list, t1) // promote to top without duplicate
        assertEquals(2, list.size)
        assertEquals(t1, list.first())

        val decoded = SshAdHocBookmarkStore.decode(SshAdHocBookmarkStore.encode(list))
        assertEquals(list, decoded)

        val afterRemove = SshAdHocBookmarkStore.remove(decoded, t1.toAdHocNode())
        assertEquals(listOf(t2), afterRemove)
    }

    @Test
    fun liveLogFilterMatchesQueryAndSeverityAccurately() {
        val sample = listOf(
            "2026-11-30 INFO server started",
            "2026-11-30 WARN retrying upstream 502",
            "2026-11-30 ERROR connection timeout on eth0",
            "2026-11-30 FATAL panic in worker"
        )
        assertEquals(4, filterLogLines(sample, "", LogSeverityFilter.ALL).size)
        assertEquals(2, filterLogLines(sample, "", LogSeverityFilter.ERRORS).size)
        assertEquals(3, filterLogLines(sample, "", LogSeverityFilter.WARNINGS).size)
        assertEquals(1, filterLogLines(sample, "502", LogSeverityFilter.WARNINGS).size)
        assertEquals(1, filterLogLines(sample, "timeout", LogSeverityFilter.ERRORS).size)
    }

    @Test
    fun vpnTunBuilderExcludesLocalLanRoutesOnlyInSplitModes() {
        assertFalse(VpnTunBuilder.shouldExcludeLocalLanRoutes(VpnRoutingMode.GLOBAL_NO_ROUTING))
        assertTrue(VpnTunBuilder.shouldExcludeLocalLanRoutes(VpnRoutingMode.BYPASS_LAN_AND_PRIVATE))
        assertTrue(VpnTunBuilder.shouldExcludeLocalLanRoutes(VpnRoutingMode.BYPASS_LAN_AND_CN))
        assertTrue(VpnTunBuilder.shouldExcludeLocalLanRoutes(VpnRoutingMode.BYPASS_LAN_CN_HK))
        assertTrue(VpnTunBuilder.LOCAL_BYPASS_CIDRS.any { it.first == "192.168.0.0" && it.second == 16 })
        assertTrue(VpnTunBuilder.LOCAL_BYPASS_CIDRS.any { it.first == "100.64.0.0" && it.second == 10 })
    }

    @Test
    fun adBlockOnlyConfigUsesDirectOutboundWithoutRemoteProxy() {
        val json = XrayConfigBuilder.buildAdBlockOnlyConfigJson(
            useAdBlockDns = true,
            customBlockedDomains = listOf("ads.test.example"),
            includeGeositeAds = true,
            includeDefaultDomains = true
        )
        assertTrue(json.contains("\"protocol\":\"freedom\""))
        assertFalse("blackhole is deprecated in Xray", json.contains("blackhole"))
        assertTrue(json.contains("\"action\":\"block\""))
        assertTrue(json.contains("\"protocol\":\"dns\""))
        assertTrue(json.contains("\"outboundTag\":\"dns-out\""))
        assertTrue(json.contains("\"mtu\":1400"))
        assertTrue(json.contains("\"tag\":\"dns-internal\""))
        assertTrue(json.contains("76.76.2.2"))
        assertTrue(json.contains("ads.test.example"))
        assertTrue(json.contains("geosite:category-ads-all"))
        assertFalse(json.contains("\"protocol\":\"vless\""))
        assertFalse(json.contains("\"protocol\":\"vmess\""))
        assertFalse(json.contains("\"protocol\":\"trojan\""))
    }

    @Test
    fun vpnBootReceiverAllowsAdBlockOnlyAutoStartWithoutSyncedVpnProfiles() {
        val settings = VpnSettings(
            autoConnectOnBoot = true,
            adBlockOnlyMode = true,
            profiles = emptyList()
        )
        assertTrue(VpnBootReceiver.shouldAutoStartOnBoot(settings, vpnPermissionGranted = true))
        assertFalse(VpnBootReceiver.shouldAutoStartOnBoot(settings, vpnPermissionGranted = false))
    }
}
