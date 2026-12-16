package com.opsdeck.app.config

import com.opsdeck.app.model.Base64Compat
import com.opsdeck.app.model.CloudReIpSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class ConfigHardeningPre2Test {

    @Test
    fun `readBoundedUtf8 reads within limit and rejects oversized streams without buffering all`() {
        val small = "hello-config"
        assertEquals(small, ConfigParser.readBoundedUtf8(ByteArrayInputStream(small.toByteArray()), maxBytes = 64))

        val oversized = ByteArray(128) { 'a'.code.toByte() }
        val error = runCatching {
            ConfigParser.readBoundedUtf8(ByteArrayInputStream(oversized), maxBytes = 64)
        }.exceptionOrNull()
        assertTrue(error is ConfigFormatException)
    }

    @Test
    fun `isValidPinMaterial accepts valid PBKDF2 material and rejects corrupt or wrong-sized blobs`() {
        val validHash = Base64Compat.encodeToString(ByteArray(32) { 1 })
        val validSalt = Base64Compat.encodeToString(ByteArray(16) { 2 })
        val shortHash = Base64Compat.encodeToString(ByteArray(16) { 1 })

        assertTrue(ConfigDeviceBridge.isValidPinMaterial(validHash, validSalt, 4))
        assertTrue(ConfigDeviceBridge.isValidPinMaterial(validHash, validSalt, 8))
        assertFalse(ConfigDeviceBridge.isValidPinMaterial(validHash, validSalt, 3))
        assertFalse(ConfigDeviceBridge.isValidPinMaterial(validHash, validSalt, 9))
        assertFalse(ConfigDeviceBridge.isValidPinMaterial(shortHash, validSalt, 4))
        assertFalse(ConfigDeviceBridge.isValidPinMaterial("!!!not-base64!!!", validSalt, 4))
        assertFalse(ConfigDeviceBridge.isValidPinMaterial(null, validSalt, 4))
    }

    @Test
    fun `SectionMappers tolerate null array elements in overrides and cloud accounts`() {
        val overridesJson = """{"items":[null,{"hostname":"demo-node","authMode":"password_only"}]}"""
        val overridesData = ConfigJson.compact.fromJson(overridesJson, HostOverridesSectionData::class.java)
        val mappedOverrides = SectionMappers.sectionToOverrides(overridesData, secrets = null, existing = emptyMap())
        assertEquals(1, mappedOverrides.size)
        assertTrue("demo-node" in mappedOverrides)

        val cloudJson = """{"ociAccounts":[null,{"key":"us-demo","region":"eu-frankfurt-1","tenancyOcid":"","userOcid":"","fingerprint":"","compartmentOcid":""}]}"""
        val cloudData = ConfigJson.compact.fromJson(cloudJson, CloudReIpConfigData::class.java)
        val mappedCloud = SectionMappers.sectionToCloud(cloudData, secret = null, existing = CloudReIpSettings())
        assertEquals(1, mappedCloud.ociAccounts.size)
        assertTrue("us-demo" in mappedCloud.ociAccounts)
    }
}
