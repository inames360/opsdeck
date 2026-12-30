package com.opsdeck.app.model

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * One plain HTTP GET to a server in the home network or on Tailscale. `network_security_config.xml` allows plain HTTP
 * only to this phone and cannot name address ranges, so [HttpTransport] refuses these servers on a device. The caller
 * makes sure that the address is private ([AiGatewayProbeEngine.isPrivateOrTailscaleHost]). Redirects are not followed.
 */
internal object PrivateHttpProbe {
    private const val MAX_BODY_BYTES = 1024 * 1024
    private const val MAX_LINE_CHARS = 8192
    private const val MAX_HEADERS = 100

    class Answer(val code: Int, val body: String)

    /** Blocks its thread, so call it on an IO dispatcher. Cancelling the caller closes the connection at once. */
    suspend fun get(host: String, port: Int, path: String, timeoutMs: Int): Answer {
        val address = host.trim().removePrefix("[").removeSuffix("]")
        val hostHeader = if (':' in address) "[$address]:$port" else "$address:$port"
        val socket = Socket()
        return socket.use {
            SshStreamExecutor.runWithCancelCleanup(onCancel = { socket.close() }) {
                socket.connect(InetSocketAddress(address, port), timeoutMs)
                socket.soTimeout = timeoutMs
                val request = "GET $path HTTP/1.1\r\nHost: $hostHeader\r\nAccept: application/json\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().apply {
                    write(request.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                readAnswer(BufferedInputStream(socket.getInputStream()))
            }
        }
    }

    internal fun readAnswer(input: InputStream): Answer {
        val status = readLine(input)
        val code = status.takeIf { it.startsWith("HTTP/") }?.split(' ')?.getOrNull(1)?.toIntOrNull()
            ?: throw IOException("No HTTP answer")
        val headers = HashMap<String, String>()
        var lines = 0
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) break
            if (++lines > MAX_HEADERS) throw IOException("Too many headers")
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
        }
        val body = ByteArrayOutputStream()
        if (headers["transfer-encoding"].orEmpty().contains("chunked", ignoreCase = true)) {
            while (body.size() < MAX_BODY_BYTES) {
                val size = readLine(input).substringBefore(';').trim().toIntOrNull(16) ?: break
                if (size <= 0) break
                copy(input, body, size)
                readLine(input)
            }
        } else {
            copy(input, body, headers["content-length"]?.toIntOrNull() ?: MAX_BODY_BYTES)
        }
        return Answer(code, String(body.toByteArray(), Charsets.UTF_8))
    }

    private fun copy(input: InputStream, out: ByteArrayOutputStream, count: Int) {
        val buffer = ByteArray(8192)
        var left = minOf(count, MAX_BODY_BYTES - out.size())
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, left))
            if (read <= 0) break
            out.write(buffer, 0, read)
            left -= read
        }
    }

    private fun readLine(input: InputStream): String {
        val line = StringBuilder()
        while (true) {
            val next = input.read()
            if (next == -1 || next == '\n'.code) break
            if (line.length >= MAX_LINE_CHARS) throw IOException("Line too long")
            line.append(next.toChar())
        }
        return line.toString().trimEnd('\r')
    }
}
