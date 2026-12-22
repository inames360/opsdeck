package com.opsdeck.app.model

/**
 * Pure-Kotlin RFC 4648 Base64 encoder/decoder compatible with Android API 24+ (`minSdk = 24`)
 * and plain JVM unit tests without depending on `java.util.Base64` (API 26+) or Android framework stubs.
 */
object Base64Compat {

    private const val ENCODE_TABLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private val DECODE_TABLE = IntArray(128) { -1 }.apply {
        ENCODE_TABLE.forEachIndexed { idx, ch -> this[ch.code] = idx }
        this['-'.code] = 62
        this['_'.code] = 63
    }

    fun encodeToString(input: ByteArray): String {
        if (input.isEmpty()) return ""
        val out = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i++].toInt() and 0xFF
            val hasB1 = i < input.size
            val b1 = if (hasB1) input[i++].toInt() and 0xFF else 0
            val hasB2 = i < input.size
            val b2 = if (hasB2) input[i++].toInt() and 0xFF else 0

            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(ENCODE_TABLE[(triple ushr 18) and 0x3F])
            out.append(ENCODE_TABLE[(triple ushr 12) and 0x3F])
            out.append(if (hasB1) ENCODE_TABLE[(triple ushr 6) and 0x3F] else '=')
            out.append(if (hasB2) ENCODE_TABLE[triple and 0x3F] else '=')
        }
        return out.toString()
    }

    /** URL-safe RFC 4648 §5 Base64 without `=` padding (required by SIP002 `ss://` userinfo). */
    fun encodeUrlSafeNoPadding(input: ByteArray): String =
        encodeToString(input).replace('+', '-').replace('/', '_').trimEnd('=')

    fun decode(encoded: String): ByteArray {
        val cleaned = encoded.trim().filter { !it.isWhitespace() && it != '=' }
        if (cleaned.isEmpty()) return ByteArray(0)
        val out = ByteArray((cleaned.length * 3) / 4)
        var outIdx = 0
        var buffer = 0
        var bitsLeft = 0
        for (ch in cleaned) {
            val code = ch.code
            val value = if (code < 128) DECODE_TABLE[code] else -1
            if (value < 0) throw IllegalArgumentException("Invalid Base64 character: '$ch'")
            buffer = (buffer shl 6) or value
            bitsLeft += 6
            if (bitsLeft >= 8) {
                bitsLeft -= 8
                if (outIdx < out.size) {
                    out[outIdx++] = ((buffer ushr bitsLeft) and 0xFF).toByte()
                }
            }
        }
        return if (outIdx == out.size) out else out.copyOf(outIdx)
    }

    fun decodeToString(encoded: String): String = String(decode(encoded), Charsets.UTF_8)
}
