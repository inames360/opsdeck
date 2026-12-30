package com.opsdeck.app.config

import android.content.Context
import com.opsdeck.app.model.AppVersion
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Builds an `opsdeck-config` document from the device. */
object ConfigExporter {

    enum class SecretsMode { NONE, ENCRYPTED, PLAINTEXT_SEED_ONLY }

    data class Options(
        val secretsMode: SecretsMode = SecretsMode.NONE,
        val password: String? = null,
        val sections: Set<ConfigSection> = ConfigSection.entries.toSet(),
        val nowMs: Long = System.currentTimeMillis()
    )

    fun export(context: Context, options: Options = Options()): String = buildEnvelope(context, options).toJson()

    fun buildEnvelope(context: Context, options: Options = Options()): ConfigEnvelope {
        if (options.secretsMode == SecretsMode.ENCRYPTED) {
            require((options.password?.length ?: 0) >= ConfigFormat.MIN_SECRETS_PASSWORD_LEN) {
                "Password must be at least ${ConfigFormat.MIN_SECRETS_PASSWORD_LEN} characters"
            }
        }
        // The store cannot be read now, so the file would silently hold defaults instead of the user's data
        check(!com.opsdeck.app.model.SecurityPreferences.isSecretWriteBlocked) {
            "Cannot export while Android Keystore is unavailable — unlock the phone and try again in a minute"
        }
        val bridge = ConfigDeviceBridge(context)
        val passthrough = bridge.readPassthrough()
        val residues = passthrough.objOrNull(PT_RESIDUE) ?: JsonObject()
        val wrappers = passthrough.objOrNull(PT_SECTION_WRAPPERS) ?: JsonObject()

        val sections = JsonObject()
        // Unknown sections from earlier imports first; known sections always win on key clashes
        passthrough.objOrNull(PT_UNKNOWN_SECTIONS)?.entrySet()?.forEach { (k, v) ->
            if (ConfigSection.fromKey(k) == null) sections.add(k, v.deepCopy())
        }
        ConfigSection.entries.filter { it in options.sections }.forEach { section ->
            val data: JsonElement = sectionTree(bridge.exportSection(section))
            ConfigResidue.restore(data, residues.objOrNull(section.key))
            val savedWrapper = wrappers.objOrNull(section.key)
            val savedVer = savedWrapper?.get(ConfigFormat.KEY_SECTION_VERSION)?.asIntOrNull() ?: section.version
            sections.add(section.key, JsonObject().apply {
                savedWrapper?.entrySet()?.forEach { (wk, wv) ->
                    if (wk != ConfigFormat.KEY_SECTION_VERSION && wk != ConfigFormat.KEY_SECTION_DATA) {
                        add(wk, wv.deepCopy())
                    }
                }
                addProperty(ConfigFormat.KEY_SECTION_VERSION, maxOf(section.version, savedVer))
                add(ConfigFormat.KEY_SECTION_DATA, data)
            })
        }
        val base = ConfigEnvelope(
            schemaVersion = ConfigFormat.SCHEMA_VERSION,
            minReaderVersion = ConfigFormat.MIN_READER_VERSION,
            appVersion = runCatching { AppVersion.getCurrentVersion(context) }.getOrDefault(AppVersion.BUILD_VERSION),
            exportedAt = ConfigEnvelope.utcNowIso(options.nowMs),
            sections = sections,
            extensions = passthrough.objOrNull(PT_EXTENSIONS)?.deepCopy() ?: JsonObject(),
            unknownEnvelopeFields = passthrough.objOrNull(PT_ENVELOPE)?.deepCopy() ?: JsonObject()
        )
        val checksum = base.computeChecksum()
        val secrets = when (options.secretsMode) {
            SecretsMode.NONE -> null
            SecretsMode.ENCRYPTED -> SecretsCodec.encrypt(filterSecrets(bridge.exportSecrets(), options.sections), options.password.orEmpty(), checksum)
            SecretsMode.PLAINTEXT_SEED_ONLY -> SecretsCodec.plaintext(filterSecrets(bridge.exportSecrets(), options.sections))
        }
        return base.copy(secrets = secrets, checksum = checksum)
    }

    /**
     * What the file of the last export lacks, because the secure storage did not answer for it. Empty when all could be
     * read. Ask right after the export: it goes by the reads of that export.
     */
    fun unreadableKinds(context: Context, withSecrets: Boolean): List<String> {
        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences.rawPrefs()
        return missingKinds((prefs as? com.opsdeck.app.model.KeystoreEncryptedPrefs)?.unreadableKeys().orEmpty(), withSecrets)
    }

    /** Keys that only the encrypted part of a file holds are not missed in a file without it. */
    internal fun missingKinds(unreadableKeys: Set<String>, withSecrets: Boolean): List<String> = unreadableKeys.mapNotNull { key ->
        when (key) {
            "ssh_private_key", "ssh_password", "ssh_key_passphrase" -> "SSH sign-in".takeIf { withSecrets }
            "user_pin_hash_v2", "user_pin_salt_v2", "user_pin_len_v2" -> "PIN".takeIf { withSecrets }
            "cloudflare_api_token" -> ConfigSection.FLEET_DNS.title.takeIf { withSecrets }
            ConfigDeviceBridge.VPN_PRESETS_SEEDED_KEY -> null
            else -> PersistedStoreRegistry.entry(PersistedStoreRegistry.SECURE, key)?.section?.title
        }
    }.distinct().sorted()

    /** Section data as a JSON tree with nulls kept, so known-but-null fields are never mistaken for unknown ones. */
    internal fun sectionTree(data: Any): JsonElement = NULL_SAFE.toJsonTree(data)

    internal fun filterSecrets(s: ConfigSecretsPayload, sections: Set<ConfigSection>): ConfigSecretsPayload = ConfigSecretsPayload(
        sshCredentials = s.sshCredentials.takeIf { ConfigSection.SSH_SETTINGS in sections },
        hostOverrides = s.hostOverrides.takeIf { ConfigSection.SSH_HOST_OVERRIDES in sections },
        dns = s.dns.takeIf { ConfigSection.FLEET_DNS in sections },
        vpn = s.vpn.takeIf { ConfigSection.VPN in sections },
        cloudReIp = s.cloudReIp.takeIf { ConfigSection.CLOUD_RE_IP in sections },
        tailscale = s.tailscale.takeIf { ConfigSection.TAILSCALE in sections },
        security = s.security.takeIf { ConfigSection.SECURITY in sections }
    )

    private val NULL_SAFE = com.opsdeck.app.model.JsonCodecs.nullSafe

    private fun JsonObject.objOrNull(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    internal const val PT_RESIDUE = "residue"
    internal const val PT_SECTION_WRAPPERS = "sectionWrappers"
    internal const val PT_UNKNOWN_SECTIONS = "unknownSections"
    internal const val PT_EXTENSIONS = "extensions"
    internal const val PT_ENVELOPE = "envelope"
}
