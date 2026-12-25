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
            "Cannot export while Android Keystore is unavailable — unlock the device and restart OpsDeck"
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
            appVersion = runCatching { AppVersion.getCurrentVersion(context) }.getOrDefault(AppVersion.CURRENT_VERSION),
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
