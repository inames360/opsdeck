package com.opsdeck.app.config

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonPrimitive
import java.math.BigDecimal
import java.security.MessageDigest

/**
 * Deterministic JSON serialization used for checksums: object members whose value is `null` are omitted (writers may
 * or may not emit them), object keys sorted by UTF-16 code unit order,
 * no insignificant whitespace, numbers normalized (integral values without fraction, others as plain
 * decimal with trailing zeros stripped), strings escaped per RFC 8259 with only the mandatory escapes.
 */
object CanonicalJson {

    fun write(element: JsonElement?): String = StringBuilder().also { append(it, element ?: JsonNull.INSTANCE) }.toString()

    fun sha256Hex(element: JsonElement?): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(write(element).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun append(sb: StringBuilder, element: JsonElement, depth: Int = 0) {
        if (depth > ConfigFormat.MAX_JSON_DEPTH * 2) {
            throw ConfigFormatException("JSON nesting is too deep")
        }
        when {
            element.isJsonNull -> sb.append("null")
            element.isJsonObject -> {
                val obj = element.asJsonObject
                sb.append('{')
                obj.keySet().filter { obj.get(it)?.isJsonNull == false }.sorted().forEachIndexed { i, key ->
                    if (i > 0) sb.append(',')
                    appendString(sb, key)
                    sb.append(':')
                    append(sb, obj.get(key) ?: JsonNull.INSTANCE, depth + 1)
                }
                sb.append('}')
            }
            element.isJsonArray -> {
                val arr: JsonArray = element.asJsonArray
                sb.append('[')
                arr.forEachIndexed { i, item ->
                    if (i > 0) sb.append(',')
                    append(sb, item ?: JsonNull.INSTANCE, depth + 1)
                }
                sb.append(']')
            }
            else -> appendPrimitive(sb, element.asJsonPrimitive)
        }
    }

    private fun appendPrimitive(sb: StringBuilder, p: JsonPrimitive) {
        when {
            p.isBoolean -> sb.append(if (p.asBoolean) "true" else "false")
            p.isNumber -> sb.append(normalizeNumber(p.asString))
            else -> appendString(sb, p.asString)
        }
    }

    fun normalizeNumber(raw: String): String {
        val bd = try {
            BigDecimal(raw)
        } catch (_: NumberFormatException) {
            // NaN / Infinity cannot be produced by a strict parser; keep the text as a string token
            return "\"$raw\""
        }
        if (bd.signum() == 0) return "0"
        if (kotlin.math.abs(bd.scale().toLong()) > 1_000L || bd.precision() > 1_000) {
            return bd.toString()
        }
        val stripped = bd.stripTrailingZeros()
        if (kotlin.math.abs(stripped.scale().toLong()) > 1_000L) {
            return stripped.toString()
        }
        return if (stripped.scale() <= 0) stripped.toBigIntegerExact().toString() else stripped.toPlainString()
    }

    private fun appendString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch < ' ') sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
            }
        }
        sb.append('"')
    }
}
