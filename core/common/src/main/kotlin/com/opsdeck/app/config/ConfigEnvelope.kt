package com.opsdeck.app.config

import com.opsdeck.app.model.Base64Compat
import com.opsdeck.app.model.PasswordAead
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.AEADBadTagException

/**
 * Parsed `opsdeck-config` document. [sections] holds the raw section wrappers (`{"version":N,"data":{...}}`),
 * including sections this build does not know; [unknownEnvelopeFields] keeps top-level keys from newer writers.
 */
data class ConfigEnvelope(
    val schemaVersion: Int = ConfigFormat.SCHEMA_VERSION,
    val minReaderVersion: Int = ConfigFormat.MIN_READER_VERSION,
    val appVersion: String = "",
    val exportedAt: String = "",
    val sections: JsonObject = JsonObject(),
    val extensions: JsonObject = JsonObject(),
    val secrets: JsonObject? = null,
    val checksum: String = "",
    val unknownEnvelopeFields: JsonObject = JsonObject()
) {
    val hasEncryptedSecrets: Boolean get() = secrets?.get(SecretsCodec.KEY_ENCODING)?.asStringOrNull() == SecretsCodec.ENCODING_AES_GCM
    val hasPlaintextSecrets: Boolean get() = secrets?.get(SecretsCodec.KEY_ENCODING)?.asStringOrNull() == SecretsCodec.ENCODING_PLAINTEXT

    fun sectionVersion(key: String): Int? =
        sections.get(key)?.takeIf { it.isJsonObject }?.asJsonObject?.get(ConfigFormat.KEY_SECTION_VERSION)?.asIntOrNull()

    fun sectionData(key: String): JsonElement? =
        sections.get(key)?.takeIf { it.isJsonObject }?.asJsonObject?.get(ConfigFormat.KEY_SECTION_DATA)

    fun computeChecksum(): String = ConfigFormat.CHECKSUM_PREFIX + CanonicalJson.sha256Hex(sections)

    fun toJsonObject(): JsonObject = JsonObject().apply {
        // Unknown top-level fields first so known keys always win and stay authoritative
        unknownEnvelopeFields.entrySet().forEach { (k, v) -> if (k !in ConfigFormat.ENVELOPE_KEYS) add(k, v.deepCopy()) }
        addProperty(ConfigFormat.KEY_FORMAT, ConfigFormat.FORMAT)
        addProperty(ConfigFormat.KEY_SCHEMA_VERSION, schemaVersion)
        addProperty(ConfigFormat.KEY_MIN_READER_VERSION, minReaderVersion)
        addProperty(ConfigFormat.KEY_APP_VERSION, appVersion)
        addProperty(ConfigFormat.KEY_EXPORTED_AT, exportedAt)
        add(ConfigFormat.KEY_SECTIONS, sections.deepCopy())
        add(ConfigFormat.KEY_EXTENSIONS, extensions.deepCopy())
        secrets?.let { add(ConfigFormat.KEY_SECRETS, it.deepCopy()) }
        addProperty(ConfigFormat.KEY_CHECKSUM, checksum.ifBlank { computeChecksum() })
    }

    fun toJson(): String = ConfigJson.pretty.toJson(toJsonObject())

    companion object {
        fun utcNowIso(nowMs: Long = System.currentTimeMillis()): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date(nowMs))
    }
}

/** Shared Gson instances for the config format (no HTML escaping, stable field order). */
object ConfigJson {
    val compact: Gson = com.opsdeck.app.model.JsonCodecs.compact
    val pretty: Gson = com.opsdeck.app.model.JsonCodecs.pretty
}

/** Outcome of [ConfigParser.parse]: the envelope plus non-fatal warnings to show in the preview. */
data class ParsedConfig(val envelope: ConfigEnvelope, val warnings: List<String>)

/**
 * Strict, bounded parser. Never throws anything but [ConfigFormatException] and never touches app state.
 */
object ConfigParser {

    fun stripBom(raw: String): String =
        if (raw.isNotEmpty() && raw[0].code == 0xFEFF) raw.substring(1) else raw

    fun utf8ByteLength(s: String): Int {
        var bytes = 0
        var i = 0
        while (i < s.length) {
            val ch = s[i].code
            bytes += when {
                ch < 0x80 -> 1
                ch < 0x800 -> 2
                ch in 0xD800..0xDBFF && i + 1 < s.length -> {
                    i++
                    4
                }
                else -> 3
            }
            i++
        }
        return bytes
    }

    fun looksLikeConfig(raw: String): Boolean = stripBom(raw).trimStart().startsWith("{")

    /**
     * Reads at most [maxBytes] from [input] in 8 KB chunks so picking a huge file with the "any file type" picker
     * fails fast without exhausting heap memory.
     */
    fun readBoundedUtf8(input: java.io.InputStream, maxBytes: Int = ConfigFormat.MAX_FILE_BYTES): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw ConfigFormatException("File is too large (max ${maxBytes / (1024 * 1024)} MB)")
            }
            out.write(buf, 0, n)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    fun parse(raw: String, verifyChecksum: Boolean = true): ParsedConfig {
        val cleanRaw = stripBom(raw)
        if (cleanRaw.length > ConfigFormat.MAX_FILE_BYTES || utf8ByteLength(cleanRaw) > ConfigFormat.MAX_FILE_BYTES) {
            throw ConfigFormatException("File is too large (max ${ConfigFormat.MAX_FILE_BYTES / (1024 * 1024)} MB)")
        }
        val root: JsonElement = try {
            val reader = JsonReader(StringReader(cleanRaw)).apply { isLenient = false }
            // Gson's JsonParser forces lenient mode; the element adapter honours the reader's strictness
            val el = ConfigJson.compact.getAdapter(JsonElement::class.java).read(reader)
                ?: throw ConfigFormatException("Empty document")
            if (reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
                throw ConfigFormatException("Trailing data after JSON document")
            }
            el
        } catch (e: ConfigFormatException) {
            throw e
        } catch (e: JsonParseException) {
            throw ConfigFormatException("Not valid JSON: ${e.message?.take(200)}", e)
        } catch (e: Exception) {
            throw ConfigFormatException("Not valid JSON: ${e.message?.take(200)}", e)
        } catch (e: StackOverflowError) {
            throw ConfigFormatException("JSON nesting is too deep", null)
        }
        if (!root.isJsonObject) throw ConfigFormatException("Top level must be a JSON object")
        checkBounds(root, depth = 0)
        val obj = root.asJsonObject
        val warnings = mutableListOf<String>()

        val format = obj.get(ConfigFormat.KEY_FORMAT)?.asStringOrNull()
        if (format == null || format !in ConfigFormat.ACCEPTED_FORMATS) throw ConfigFormatException("Not a ${ConfigFormat.FORMAT} file (format = ${format ?: "missing"})")

        val schemaVersion = obj.get(ConfigFormat.KEY_SCHEMA_VERSION)?.asIntOrNull()
            ?: throw ConfigFormatException("Missing or invalid schemaVersion")
        if (schemaVersion < 1) throw ConfigFormatException("Invalid schemaVersion $schemaVersion")
        val minReader = obj.get(ConfigFormat.KEY_MIN_READER_VERSION)?.asIntOrNull() ?: schemaVersion
        if (minReader > ConfigFormat.SCHEMA_VERSION) {
            throw ConfigFormatException(
                "This file needs a newer OpsDeck (reader v$minReader+, this app reads v${ConfigFormat.SCHEMA_VERSION}). Please update the app."
            )
        }
        if (schemaVersion > ConfigFormat.SCHEMA_VERSION) {
            warnings += "File was written by a newer app (schema v$schemaVersion). Unknown data is kept and re-exported untouched."
        }

        val sections = obj.get(ConfigFormat.KEY_SECTIONS)
        if (sections == null || !sections.isJsonObject) throw ConfigFormatException("Missing sections object")
        sections.asJsonObject.entrySet().forEach { (key, wrapper) ->
            if (!wrapper.isJsonObject) throw ConfigFormatException("Section '$key' must be an object")
            val w = wrapper.asJsonObject
            val v = w.get(ConfigFormat.KEY_SECTION_VERSION)?.asIntOrNull()
                ?: throw ConfigFormatException("Section '$key' has no integer version")
            if (v < 0) throw ConfigFormatException("Section '$key' has invalid version $v")
            if (!w.has(ConfigFormat.KEY_SECTION_DATA)) throw ConfigFormatException("Section '$key' has no data")
            val known = ConfigSection.fromKey(key)
            if (known == null) {
                warnings += "Unknown section '$key' will be preserved, not applied."
            } else if (v > known.version) {
                warnings += "Section '$key' v$v is newer than this app (v${known.version}); known fields are applied, the rest preserved."
            }
        }

        val extensions = obj.get(ConfigFormat.KEY_EXTENSIONS)
        if (extensions != null && !extensions.isJsonNull && !extensions.isJsonObject) {
            throw ConfigFormatException("extensions must be an object")
        }
        val secrets = obj.get(ConfigFormat.KEY_SECRETS)?.takeUnless { it.isJsonNull }
        if (secrets != null) SecretsCodec.validateShape(secrets)

        val unknownTop = JsonObject()
        obj.entrySet().forEach { (k, v) -> if (k !in ConfigFormat.ENVELOPE_KEYS) unknownTop.add(k, v) }
        if (unknownTop.size() > 0) warnings += "Unknown top-level fields (${unknownTop.keySet().joinToString()}) are preserved."

        val envelope = ConfigEnvelope(
            schemaVersion = schemaVersion,
            minReaderVersion = minReader,
            appVersion = obj.get(ConfigFormat.KEY_APP_VERSION)?.asStringOrNull().orEmpty(),
            exportedAt = obj.get(ConfigFormat.KEY_EXPORTED_AT)?.asStringOrNull().orEmpty(),
            sections = sections.asJsonObject,
            extensions = extensions?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject(),
            secrets = secrets?.asJsonObject,
            checksum = obj.get(ConfigFormat.KEY_CHECKSUM)?.asStringOrNull().orEmpty(),
            unknownEnvelopeFields = unknownTop
        )
        if (verifyChecksum) {
            if (envelope.checksum.isBlank()) {
                warnings += "File has no checksum; integrity cannot be verified."
            } else if (!envelope.checksum.equals(envelope.computeChecksum(), ignoreCase = true)) {
                throw ConfigFormatException("Checksum mismatch: the file was modified or is corrupted")
            }
        }
        return ParsedConfig(envelope, warnings)
    }

    private fun checkBounds(el: JsonElement, depth: Int) {
        if (depth > ConfigFormat.MAX_JSON_DEPTH) throw ConfigFormatException("JSON nesting is too deep")
        when {
            el.isJsonObject -> {
                val o = el.asJsonObject
                if (o.size() > ConfigFormat.MAX_LIST_ITEMS) throw ConfigFormatException("Object has too many fields")
                o.entrySet().forEach { (k, v) ->
                    if (k.any { it == '\u0000' || it.isISOControl() }) {
                        throw ConfigFormatException("Object key contains invalid control characters")
                    }
                    // All secrets are one encrypted text, so it grows with the number of servers; the file size limit applies
                    val isCiphertext = depth == 1 && k == SecretsCodec.KEY_CIPHERTEXT && v.isJsonPrimitive
                    if (!isCiphertext) checkBounds(v, depth + 1)
                }
            }
            el.isJsonArray -> {
                val a = el.asJsonArray
                if (a.size() > ConfigFormat.MAX_LIST_ITEMS) throw ConfigFormatException("List has too many items (max ${ConfigFormat.MAX_LIST_ITEMS})")
                a.forEach { checkBounds(it, depth + 1) }
            }
            el.isJsonPrimitive && el.asJsonPrimitive.isString -> {
                if (el.asString.length > ConfigFormat.MAX_STRING_CHARS) throw ConfigFormatException("A text value is too long")
            }
        }
    }
}

/**
 * The `secrets` block. Two encodings:
 * - `aes-256-gcm`: PBKDF2-HMAC-SHA256 + AES-256-GCM (see [PasswordAead]), AAD = the envelope checksum string,
 *   so the secrets cannot be moved onto a different/modified set of sections.
 * - `plaintext`: only written for the private built-in seed; any import shows a warning.
 */
object SecretsCodec {
    const val KEY_ENCODING = "encoding"
    const val ENCODING_AES_GCM = "aes-256-gcm"
    const val ENCODING_PLAINTEXT = "plaintext"
    private const val KEY_KDF = "kdf"
    private const val KEY_ITERATIONS = "iterations"
    private const val KEY_SALT = "salt"
    private const val KEY_IV = "iv"
    internal const val KEY_CIPHERTEXT = "ciphertext"
    private const val KEY_DATA = "data"
    private const val MAX_ITERATIONS = 10_000_000

    class WrongPasswordException : IllegalArgumentException("Wrong password, or the secrets were tampered with")

    fun encrypt(payload: ConfigSecretsPayload, password: String, checksum: String): JsonObject {
        if (password.isBlank() || password.length < ConfigFormat.MIN_SECRETS_PASSWORD_LEN) {
            throw IllegalArgumentException("Password must be at least ${ConfigFormat.MIN_SECRETS_PASSWORD_LEN} non-whitespace characters")
        }
        val plain = ConfigJson.compact.toJson(payload).toByteArray(Charsets.UTF_8)
        val sealed = try {
            PasswordAead.seal(plain, password, aad = checksum.toByteArray(Charsets.UTF_8))
        } finally {
            plain.fill(0)
        }
        return JsonObject().apply {
            addProperty(KEY_ENCODING, ENCODING_AES_GCM)
            addProperty(KEY_KDF, PasswordAead.KDF_NAME)
            addProperty(KEY_ITERATIONS, PasswordAead.PBKDF2_ITERATIONS)
            addProperty(KEY_SALT, Base64Compat.encodeToString(sealed.salt))
            addProperty(KEY_IV, Base64Compat.encodeToString(sealed.iv))
            addProperty(KEY_CIPHERTEXT, Base64Compat.encodeToString(sealed.ciphertext))
        }
    }

    fun plaintext(payload: ConfigSecretsPayload): JsonObject = JsonObject().apply {
        addProperty(KEY_ENCODING, ENCODING_PLAINTEXT)
        add(KEY_DATA, ConfigJson.compact.toJsonTree(payload))
    }

    /** Decodes the block. [password] is required for `aes-256-gcm`, ignored for `plaintext`. */
    fun decode(block: JsonObject, password: String?, checksum: String): ConfigSecretsPayload {
        validateShape(block)
        val json: String = when (block.get(KEY_ENCODING).asString) {
            ENCODING_PLAINTEXT -> block.get(KEY_DATA).toString()
            else -> {
                if (password.isNullOrEmpty()) throw IllegalArgumentException("This file has encrypted secrets: enter the export password")
                if (checksum.isBlank()) throw ConfigFormatException("Encrypted secrets require a valid envelope checksum")
                val iterations = block.get(KEY_ITERATIONS)?.asIntOrNull() ?: PasswordAead.FIRST_PBKDF2_ITERATIONS
                val sealed = PasswordAead.Sealed(
                    Base64Compat.decode(block.get(KEY_SALT).asString),
                    Base64Compat.decode(block.get(KEY_IV).asString),
                    Base64Compat.decode(block.get(KEY_CIPHERTEXT).asString)
                )
                val bytes = try {
                    PasswordAead.open(sealed, password, checksum.toByteArray(Charsets.UTF_8), iterations)
                } catch (_: AEADBadTagException) {
                    throw WrongPasswordException()
                }
                try {
                    String(bytes, Charsets.UTF_8)
                } finally {
                    bytes.fill(0)
                }
            }
        }
        return try {
            ConfigJson.compact.fromJson(json, ConfigSecretsPayload::class.java) ?: ConfigSecretsPayload()
        } catch (e: Exception) {
            throw ConfigFormatException("Secrets block is malformed", e)
        }
    }

    fun validateShape(el: JsonElement) {
        if (!el.isJsonObject) throw ConfigFormatException("secrets must be an object")
        val o = el.asJsonObject
        when (o.get(KEY_ENCODING)?.asStringOrNull()) {
            ENCODING_PLAINTEXT -> if (o.get(KEY_DATA)?.isJsonObject != true) throw ConfigFormatException("plaintext secrets need a data object")
            ENCODING_AES_GCM -> {
                val kdf = o.get(KEY_KDF)?.asStringOrNull()
                if (kdf != null && kdf != PasswordAead.KDF_NAME) throw ConfigFormatException("Unsupported secrets KDF '$kdf'")
                val it = o.get(KEY_ITERATIONS)?.asIntOrNull() ?: PasswordAead.FIRST_PBKDF2_ITERATIONS
                if (it !in 10_000..MAX_ITERATIONS) throw ConfigFormatException("Unsupported secrets iteration count")
                listOf(KEY_SALT, KEY_IV, KEY_CIPHERTEXT).forEach { k ->
                    val v = o.get(k)?.asStringOrNull() ?: throw ConfigFormatException("secrets.$k is missing")
                    val decoded = try {
                        Base64Compat.decode(v)
                    } catch (e: Exception) {
                        throw ConfigFormatException("secrets.$k is not base64", e)
                    }
                    when (k) {
                        KEY_SALT -> if (decoded.size != PasswordAead.SALT_BYTES) throw ConfigFormatException("secrets.salt has the wrong size")
                        KEY_IV -> if (decoded.size != PasswordAead.IV_BYTES) throw ConfigFormatException("secrets.iv has the wrong size")
                        else -> if (decoded.size < 16) throw ConfigFormatException("secrets.ciphertext is truncated")
                    }
                }
            }
            else -> throw ConfigFormatException("Unknown secrets encoding")
        }
    }
}

fun JsonElement.asStringOrNull(): String? =
    if (isJsonPrimitive && asJsonPrimitive.isString) asString else null

fun JsonElement.asIntOrNull(): Int? {
    if (!isJsonPrimitive) return null
    val p: JsonPrimitive = asJsonPrimitive
    if (!p.isNumber) return null
    return try {
        val bd = java.math.BigDecimal(p.asString)
        if (bd.stripTrailingZeros().scale() > 0) null else bd.intValueExact()
    } catch (e: NumberFormatException) {
        null
    } catch (e: ArithmeticException) {
        null
    }
}
