package com.opsdeck.app

import com.opsdeck.app.model.BenchmarkRecord
import com.opsdeck.app.model.CloudReIpSettings
import com.opsdeck.app.model.FleetCacheAndHistoryStore
import com.opsdeck.app.model.HostSshAuthMode
import com.opsdeck.app.model.HostSshOverride
import com.opsdeck.app.model.JsonCodecs
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.model.TailscaleApiSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for Cycle 1/10 (1.0.0-pre.39) Kotlin/Gson nullability
 * and corrupted-state crash safety.
 */
class Pre39GsonNullSafetyTest {

    @Test
    fun cloudReIpSettings_fromEmptyOrNullJson_neverThrowsNpe() {
        val rawEmpty = JsonCodecs.compact.fromJson("{}", CloudReIpSettings::class.java)
        val cleanEmpty = SecurityPreferences.sanitizeCloudReIpSettings(rawEmpty)
        assertTrue(cleanEmpty.ociAccounts.isEmpty())
        assertEquals("External NAT", cleanEmpty.gcpAccount.accessConfigName)
        assertFalse(cleanEmpty.gcpAccount.isConfigured)

        val partialJson = """{"ociAccounts":{"uk-london-1":{"region":null,"tenancyOcid":null},"bad":null},"gcpAccount":{"zone":null,"accessConfigName":null}}"""
        val cleanPartial = SecurityPreferences.sanitizeCloudReIpSettings(
            JsonCodecs.compact.fromJson(partialJson, CloudReIpSettings::class.java)
        )
        assertEquals(1, cleanPartial.ociAccounts.size)
        val london = cleanPartial.ociAccounts["uk-london-1"]
        assertNotNull(london)
        assertEquals("", london!!.tenancyOcid)
        assertFalse(london.isConfigured)
        assertEquals("External NAT", cleanPartial.gcpAccount.accessConfigName)
    }

    @Test
    fun tailscaleApiSettings_andHostSshOverride_fromMalformedJson_sanitizeNullEnumsAndStrings() {
        val tsRaw = JsonCodecs.compact.fromJson("""{"tailnet":null,"apiKey":null}""", TailscaleApiSettings::class.java)
        val tsClean = SecurityPreferences.sanitizeTailscaleApiSettings(tsRaw)
        assertEquals("-", tsClean.tailnet)
        assertEquals("", tsClean.apiKey)
        assertEquals("", tsClean.oauthClientId)

        val ovrRaw = JsonCodecs.compact.fromJson(
            """{"authMode":"UNKNOWN_FUTURE_MODE","password":null,"privateKey":null,"keyPassphrase":null}""",
            HostSshOverride::class.java
        )
        val ovrClean = SecurityPreferences.sanitizeHostSshOverride(ovrRaw)
        assertNotNull(ovrClean)
        assertEquals(HostSshAuthMode.GLOBAL_DEFAULT, ovrClean!!.authMode)
        assertEquals("", ovrClean.password)
        assertEquals("", ovrClean.privateKey)
        assertEquals("", ovrClean.keyPassphrase)
    }

    @Test
    fun benchmarkRecord_normalizesNaNInfinityNegativeValuesAndNullCity() {
        val corrupt = BenchmarkRecord(
            timestamp = -500L,
            appToServerMbps = Double.NaN,
            serverToAppMbps = Double.POSITIVE_INFINITY,
            pingMs = -99,
            hopCount = -5,
            city = ""
        )
        val clean = FleetCacheAndHistoryStore.sanitizeBenchmarkRecord(corrupt)
        assertNotNull(clean)
        assertEquals(0L, clean!!.timestamp)
        assertEquals(0.0, clean.appToServerMbps, 0.0)
        assertEquals(0.0, clean.serverToAppMbps, 0.0)
        assertEquals(-1, clean.pingMs)
        assertEquals(0, clean.hopCount)
        assertEquals("Unknown", clean.city)

        val fromGson = JsonCodecs.compact.fromJson("""{"timestamp":1000,"appToServerMbps":55.5,"serverToAppMbps":-3.0,"pingMs":20,"hopCount":4,"city":null}""", BenchmarkRecord::class.java)
        val cleanGson = FleetCacheAndHistoryStore.sanitizeBenchmarkRecord(fromGson)!!
        assertEquals(55.5, cleanGson.appToServerMbps, 0.001)
        assertEquals(0.0, cleanGson.serverToAppMbps, 0.0)
        assertEquals("Unknown", cleanGson.city)
    }
}
