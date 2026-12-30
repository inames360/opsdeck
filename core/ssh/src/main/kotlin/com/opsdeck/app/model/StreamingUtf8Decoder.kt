package com.opsdeck.app.model

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * Stateful streaming UTF-8 decoder that carries incomplete trailing multi-byte sequences
 * (CJK, emoji, box-drawing characters) across TCP read boundaries without garbling.
 */
class StreamingUtf8Decoder {
    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var pending = ByteArray(0)

    fun decode(bytes: ByteArray, offset: Int, length: Int, endOfInput: Boolean = false): String {
        if (length <= 0 && pending.isEmpty() && !endOfInput) return ""
        val combined = if (pending.isEmpty()) {
            ByteBuffer.wrap(bytes, offset, length.coerceAtLeast(0))
        } else {
            val merged = ByteArray(pending.size + length.coerceAtLeast(0))
            System.arraycopy(pending, 0, merged, 0, pending.size)
            if (length > 0) System.arraycopy(bytes, offset, merged, pending.size, length)
            ByteBuffer.wrap(merged)
        }
        val out = CharBuffer.allocate((combined.remaining() * 2).coerceAtLeast(16))
        val sb = StringBuilder()
        while (true) {
            out.clear()
            val res = decoder.decode(combined, out, endOfInput)
            out.flip()
            if (out.hasRemaining()) sb.append(out)
            if (res.isOverflow) continue
            break
        }
        if (endOfInput) {
            out.clear()
            decoder.flush(out)
            out.flip()
            if (out.hasRemaining()) sb.append(out)
            decoder.reset()
            pending = ByteArray(0)
        } else if (combined.hasRemaining()) {
            pending = ByteArray(combined.remaining())
            combined.get(pending)
        } else {
            pending = ByteArray(0)
        }
        return sb.toString()
    }

    fun flush(): String = decode(ByteArray(0), 0, 0, endOfInput = true)

    fun reset() {
        decoder.reset()
        pending = ByteArray(0)
    }
}
