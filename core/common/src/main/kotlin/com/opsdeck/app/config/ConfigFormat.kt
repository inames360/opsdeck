package com.opsdeck.app.config

/**
 * Constants of the `opsdeck-config` JSON interchange format. See `docs/config-format.md`.
 *
 * Versioning rules:
 * - [SCHEMA_VERSION] is the envelope version this build writes. Every bump adds one step to [ConfigMigrations].
 * - [MIN_READER_VERSION] is written into each export: the oldest reader that can still use the file.
 *   It only increases on a breaking change; additive changes (new optional fields/sections) keep it.
 * - A reader rejects a file whose `minReaderVersion` is greater than its own [SCHEMA_VERSION], and reads newer
 *   files best-effort otherwise, preserving everything it does not understand.
 */
object ConfigFormat {
    const val FORMAT = "opsdeck-config"
    val ACCEPTED_FORMATS = setOf(FORMAT)
    const val SCHEMA_VERSION = 2
    const val MIN_READER_VERSION = 1
    const val FILE_EXTENSION = "json"
    const val MIME_TYPE = "application/json"

    /** Hard input limits: anything larger is rejected before parsing or any write. */
    const val MAX_FILE_BYTES = 8 * 1024 * 1024
    const val MAX_LIST_ITEMS = 5_000
    const val MAX_STRING_CHARS = 256 * 1024
    const val MAX_JSON_DEPTH = 32

    /** For new files. Files with a shorter password still open. */
    const val MIN_SECRETS_PASSWORD_LEN = 10

    // Envelope keys
    const val KEY_FORMAT = "format"
    const val KEY_SCHEMA_VERSION = "schemaVersion"
    const val KEY_MIN_READER_VERSION = "minReaderVersion"
    const val KEY_APP_VERSION = "appVersion"
    const val KEY_EXPORTED_AT = "exportedAt"
    const val KEY_SECTIONS = "sections"
    const val KEY_EXTENSIONS = "extensions"
    const val KEY_SECRETS = "secrets"
    const val KEY_CHECKSUM = "checksum"
    val ENVELOPE_KEYS = setOf(
        KEY_FORMAT, KEY_SCHEMA_VERSION, KEY_MIN_READER_VERSION, KEY_APP_VERSION, KEY_EXPORTED_AT,
        KEY_SECTIONS, KEY_EXTENSIONS, KEY_SECRETS, KEY_CHECKSUM
    )

    // Section wrapper keys
    const val KEY_SECTION_VERSION = "version"
    const val KEY_SECTION_DATA = "data"

    const val CHECKSUM_PREFIX = "sha256:"
}

/** Every section this build understands, with its current per-section data version. */
enum class ConfigSection(val key: String, val version: Int, val title: String) {
    FLEET_NODES("fleet.nodes", 1, "Fleet nodes"),
    FLEET_DNS("fleet.dns", 1, "Cloudflare DNS"),
    AI_GATEWAY("aiGateway", 1, "AI gateway & SSL targets"),
    PORT_FORWARD_PRESETS("portForwardPresets", 1, "Port-forward presets"),
    REGION_RULES("regionRules", 1, "Region rules"),
    SSH_SETTINGS("ssh.settings", 1, "SSH routing & idle timeout"),
    SSH_SNIPPETS("ssh.snippets", 1, "SSH snippets"),
    SSH_BOOKMARKS("ssh.bookmarks", 1, "SSH bookmarks"),
    SSH_STARTUP_COMMANDS("ssh.startupCommands", 1, "SSH startup commands"),
    SSH_HOST_OVERRIDES("ssh.hostOverrides", 1, "Per-host SSH auth"),
    SSH_KNOWN_HOSTS("ssh.knownHosts", 1, "Known hosts (TOFU pins)"),
    VPN("vpn", 1, "VPN profiles & settings"),
    CLOUD_RE_IP("cloudReIp", 1, "Cloud Re-IP (OCI / GCP)"),
    TAILSCALE("tailscale", 1, "Tailscale API"),
    SECURITY("security", 1, "App lock"),
    SYNC("sync", 1, "Background sync"),
    UI("ui", 1, "Appearance");

    companion object {
        private val byKey = entries.associateBy { it.key }
        fun fromKey(key: String): ConfigSection? = byKey[key]
    }
}

/** Keys inside the decrypted `secrets` object. Each maps to the section whose secret fields it carries. */
object SecretKeys {
    const val SSH_CREDENTIALS = "ssh.credentials"
    const val SSH_HOST_OVERRIDES = "ssh.hostOverrides"
    const val FLEET_DNS = "fleet.dns"
    const val VPN = "vpn"
    const val CLOUD_RE_IP = "cloudReIp"
    const val TAILSCALE = "tailscale"
    const val SECURITY = "security"
    val ALL = setOf(SSH_CREDENTIALS, SSH_HOST_OVERRIDES, FLEET_DNS, VPN, CLOUD_RE_IP, TAILSCALE, SECURITY)
}

class ConfigFormatException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)
