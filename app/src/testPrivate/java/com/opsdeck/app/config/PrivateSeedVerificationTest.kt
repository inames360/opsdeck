package com.opsdeck.app.config

import com.opsdeck.app.model.Setting
import com.opsdeck.app.model.AppSettings
import com.google.gson.JsonObject
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SshSnippetStore
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * PRIVATE flavor only (generic seed mechanism). Proves that a fresh install of a build that bundles a seed:
 *  1. imports assets/seed-config.json on first launch through the normal ConfigImporter (second launch is a no-op);
 *  2. exports exactly what the seed holds (typed comparison per section);
 *  3. survives export -> wipe -> import -> export unchanged, secrets included.
 * Writes app/src/private/seed-verification-report.txt (names only, never values). Skips when app/src/private/ is absent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrivateSeedVerificationTest {

    private lateinit var ctx: Context
    private val root = File(System.getProperty("opsdeck.projectDir") ?: ".")
    private val privateDir = File(root, "app/src/private")
    private val gson = GsonBuilder().disableHtmlEscaping().serializeNulls().create()
    private val results = mutableListOf<Pair<String, String?>>() // name -> failure detail (null = pass)

    @Before
    fun setUp() {
        assumeTrue("app/src/private absent: nothing to verify", File(privateDir, "assets/seed-config.json").exists())
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
        ctx = ApplicationProvider.getApplicationContext()
        AppContainer.get(ctx).securityPreferences.invalidateCaches()
    }

    @After
    fun tearDown() {
        if (::ctx.isInitialized) {
            // Leave no real data in process-wide caches for later test classes
            val prefs = AppContainer.get(ctx).securityPreferences
            prefs.rawPrefs().edit().clear().commit()
            ctx.getSharedPreferences(SshSnippetStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
            prefs.invalidateCaches()
        }
        AppContainer.resetForTests()
        AppCatalog.resetForTests()
    }

    private fun check(name: String, ok: Boolean, detail: String = "") {
        results += name to (if (ok) null else detail.ifBlank { "mismatch" })
    }

    private fun same(name: String, expected: JsonElement?, actual: JsonElement?) {
        val e = CanonicalJson.write(expected)
        val a = CanonicalJson.write(actual)
        check(name, e == a, if (e == a) "" else "differs (expected ${e.length} chars, got ${a.length} chars)")
    }

    /** Section data decoded through the current section class and re-encoded: defaults applied, field order normalized. */
    private fun typed(section: ConfigSection, wrapper: JsonElement?): JsonElement? {
        val data = wrapper?.takeIf { it.isJsonObject }?.asJsonObject?.get("data") ?: return wrapper
        val cls = ConfigResidue.dataClassFor(section) ?: return withDefaults(section, data.asJsonObject)
        return gson.toJsonTree(gson.fromJson(data, cls))
    }

    private fun withDefaults(section: ConfigSection, data: JsonObject): JsonObject {
        fun <T : Any> add(setting: Setting<T>) {
            if (!data.has(setting.file?.name)) data.add(setting.file?.name, setting.toJson(setting.default))
        }
        AppSettings.inFile(section).forEach { add(it) }
        return data
    }

    @Test
    fun freshInstallImportsAndRoundTripsTheBundledSeed() {
        val prefs = AppContainer.get(ctx).securityPreferences

        // 1) first launch
        val outcome = BuiltInSeed.ensureApplied(ctx)
        check("first launch imports the bundled seed", outcome is BuiltInSeed.Outcome.Applied, outcome.toString())
        check("second launch is a no-op", BuiltInSeed.ensureApplied(ctx) == BuiltInSeed.Outcome.AlreadySeeded)

        // 2) seed -> export -> wipe -> import -> export
        val seedSections = JsonParser.parseString(BuiltInSeed.readSeed(ctx).orEmpty()).asJsonObject.getAsJsonObject("sections")
        val exported = ConfigExporter.export(ctx, ConfigExporter.Options(ConfigExporter.SecretsMode.PLAINTEXT_SEED_ONLY))
        val exportedObj = JsonParser.parseString(exported).asJsonObject
        // Typed comparison: an optional field added to the format later (absent in the seed = its default) is not a difference
        ConfigSection.entries.forEach { s -> same("seed == export: ${s.key}", typed(s, seedSections.get(s.key)), typed(s, exportedObj.getAsJsonObject("sections").get(s.key))) }
        val secretsBefore = ConfigDeviceBridge(ctx).exportSecrets()
        prefs.rawPrefs().edit().clear().commit()
        ctx.getSharedPreferences(SshSnippetStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences(PersistedStoreRegistry.NON_SECRET_SETTINGS, Context.MODE_PRIVATE).edit().clear().commit()
        prefs.invalidateCaches()
        AppCatalog.reload(ctx)
        val plan = ConfigImporter.prepare(exported, null, source = ImportSource.BUILT_IN_SEED)
        ConfigImporter.apply(ctx, plan, plan.availableSections.associateWith { ImportMode.REPLACE })
        val again = JsonParser.parseString(ConfigExporter.export(ctx)).asJsonObject.getAsJsonObject("sections")
        ConfigSection.entries.forEach { s -> same("export -> wipe -> import: ${s.key}", exportedObj.getAsJsonObject("sections").get(s.key), again.get(s.key)) }
        check("export -> wipe -> import: all secrets", secretsBefore == ConfigDeviceBridge(ctx).exportSecrets())

        // report
        val report = buildString {
            appendLine("Private seed verification — ${ConfigEnvelope.utcNowIso()}")
            appendLine("checks: ${results.size}, passed: ${results.count { it.second == null }}, failed: ${results.count { it.second != null }}")
            results.forEach { (name, fail) -> appendLine((if (fail == null) "PASS  " else "FAIL  ") + name + (fail?.let { "  -> $it" } ?: "")) }
        }
        File(privateDir, "seed-verification-report.txt").writeText(report)
        println(report)
        val failures = results.filter { it.second != null }
        assertTrue("Seed verification failed:\n" + failures.joinToString("\n") { "${it.first}: ${it.second}" }, failures.isEmpty())
    }
}
