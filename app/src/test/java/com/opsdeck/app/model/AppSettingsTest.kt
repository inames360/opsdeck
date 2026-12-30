package com.opsdeck.app.model

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opsdeck.app.config.ConfigFormatException
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigResidue
import com.opsdeck.app.config.ConfigSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The table of settings makes the storage, the export file and its import. */
class AppSettingsTest {
    private val storage = InMemoryKeyValueStore()
    private val store = NonSecretSettingsStore(storage)

    private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

    @Test
    fun `the file looks the same as in older versions`() {
        assertEquals("""{"lockEnabled":true,"autoLockTimeoutSeconds":120,"lockScope":"APP"}""", store.toFile(ConfigSection.SECURITY).toString())
        assertEquals(
            """{"periodicSyncEnabled":false,"intervalMinutes":15,"wifiOnly":false,"backgroundNotificationsEnabled":true}""",
            store.toFile(ConfigSection.SYNC).toString()
        )
        assertEquals(
            """{"themeMode":"SYSTEM","liveRefreshSeconds":0,"terminalFontSizeSp":12,"showServerTools":true,"keepServerChecks":false}""",
            store.toFile(ConfigSection.UI).toString()
        )
        assertEquals(setOf(ConfigSection.SECURITY, ConfigSection.SYNC, ConfigSection.UI), AppSettings.fileSections)
    }

    @Test
    fun `a setting that a file leaves out goes back to its default, a newer one stays`() {
        store.isLockEnabled = false
        store.lockScope = LockScope.SERVER_TOOLS
        store.takeFromFile(ConfigSection.SECURITY, json("""{"autoLockTimeoutSeconds":60}"""))
        assertEquals(Triple(true, 60, LockScope.SERVER_TOOLS), Triple(store.isLockEnabled, store.autoLockTimeoutSeconds, store.lockScope))

        store.themeMode = "DARK"
        store.showServerTools = false
        store.takeFromFile(ConfigSection.UI, json("""{"themeMode":null,"showServerTools":null,"keepServerChecks":true}"""))
        assertEquals(Triple("SYSTEM", false, true), Triple(store.themeMode, store.showServerTools, store.keepServerChecks))
    }

    @Test
    fun `values from a file are cleaned like those from the screen`() {
        store.takeFromFile(ConfigSection.UI, json("""{"themeMode":"dark","liveRefreshSeconds":2,"terminalFontSizeSp":99}"""))
        assertEquals(Triple("DARK", 5, 18), Triple(store.themeMode, store.liveRefreshSeconds, store.terminalFontSizeSp))
        store.takeFromFile(ConfigSection.UI, json("""{"themeMode":"PINK"}"""))
        assertEquals("SYSTEM", store.themeMode)
        store.lockScope = LockScope.SERVER_TOOLS
        store.takeFromFile(ConfigSection.SECURITY, json("""{"lockScope":"SOMETHING_NEW"}"""))
        assertEquals(LockScope.SERVER_TOOLS, store.lockScope)
    }

    @Test
    fun `a file with an impossible value is refused, and it says which one`() {
        fun mistake(section: ConfigSection, data: String): String =
            assertThrows(ConfigFormatException::class.java) { ConfigImporter.validateSection(section, json(data)) }.message.orEmpty()
        assertEquals("Section 'sync': intervalMinutes must be 15..1440", mistake(ConfigSection.SYNC, """{"intervalMinutes":5}"""))
        assertTrue(mistake(ConfigSection.SECURITY, """{"autoLockTimeoutSeconds":4000}""").endsWith("autoLockTimeoutSeconds must be 0..3600"))
        assertTrue(mistake(ConfigSection.SECURITY, """{"lockEnabled":{}}""").contains("has invalid data"))
        ConfigImporter.validateSection(ConfigSection.UI, json("""{"liveRefreshSeconds":"30","somethingNew":[1]}"""))
    }

    @Test
    fun `what a newer version added to a section is kept for the next export`() {
        assertNull(ConfigResidue.extract(ConfigSection.UI, store.toFile(ConfigSection.UI)))
        val rest = ConfigResidue.extract(ConfigSection.UI, json("""{"themeMode":"DARK","glow":{"on":true}}"""))
        assertEquals("""{"themeMode":"SYSTEM","glow":{"on":true}}""", ConfigResidue.restore(json("""{"themeMode":"SYSTEM"}"""), rest).toString())
    }

    @Test
    fun `every setting is saved under its own key and says what an export does with it`() {
        assertEquals(AppSettings.all.size, AppSettings.all.map { it.key }.toSet().size)
        AppSettings.all.forEach { assertTrue(it.key, (it.file == null) != (it.whyNotInFile == null)) }
        fun <T : Any> roundTrip(setting: Setting<T>) {
            store[setting] = setting.default
            assertTrue(setting.key, storage.contains(setting.key))
            assertEquals(setting.key, setting.default, store[setting])
        }
        AppSettings.all.forEach { roundTrip(it) }
    }

    @Test
    fun `a text of the engine that was never saved is not the same as an empty one`() {
        assertNull(store.engineText("catalog_dns_domain"))
        store.putEngineText("catalog_dns_domain", "")
        assertEquals("", store.engineText("catalog_dns_domain"))
    }
}
