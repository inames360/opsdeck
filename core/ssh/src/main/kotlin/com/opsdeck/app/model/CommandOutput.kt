package com.opsdeck.app.model

import java.io.IOException
import java.io.InputStream

const val MAX_EXEC_OUTPUT_CHARS = 2 * 1024 * 1024

/** Reads [stream] as UTF-8 to its end, but keeps no more than [maxChars] of it. */
fun readStreamBounded(
    stream: InputStream,
    maxChars: Int = MAX_EXEC_OUTPUT_CHARS,
    isActiveCheck: () -> Boolean = { true },
    onActivity: () -> Unit = {}
): String {
    val sb = StringBuilder()
    val decoder = StreamingUtf8Decoder()
    val buf = ByteArray(4096)
    var truncated = false
    try {
        while (isActiveCheck()) {
            val n = stream.read(buf, 0, buf.size)
            if (n < 0) break
            if (n > 0) {
                onActivity()
                // Read on to the end: JSch would otherwise wait for room and hold up every channel of the session
                if (truncated) continue
                val decoded = decoder.decode(buf, 0, n)
                val remaining = maxChars - sb.length
                if (remaining > 0) {
                    if (decoded.length <= remaining) {
                        sb.append(decoded)
                    } else {
                        sb.append(decoded, 0, remaining)
                        truncated = true
                    }
                } else {
                    truncated = true
                }
            }
        }
    } catch (e: IOException) {
        if (isActiveCheck()) {
            // Pipe closure on timeout/channel disconnect is expected; avoid swallowing while active only if closed
            CoreLog.d("CommandOutput", "readStreamBounded: ${e.javaClass.simpleName}")
        }
    }
    if (!truncated) {
        val tail = decoder.flush()
        val remaining = maxChars - sb.length
        if (remaining > 0 && tail.isNotEmpty()) {
            sb.append(tail, 0, minOf(tail.length, remaining))
        }
    } else {
        sb.append("\n[Output truncated]")
    }
    return sb.toString()
}
