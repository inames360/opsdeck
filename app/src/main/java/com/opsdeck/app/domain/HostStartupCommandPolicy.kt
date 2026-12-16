package com.opsdeck.app.domain

import com.google.gson.reflect.TypeToken

/**
 * Pure-JVM domain policy for per-host SSH terminal auto-run startup commands
 * (e.g., attaching a terminal multiplexer, `htop`, or custom workspace restore commands).
 * Zero Android framework dependencies.
 */
object HostStartupCommandPolicy {
    const val DEFAULT_TMUX_ATTACH_COMMAND = "tmux new -A -s main"
    private val gson = com.opsdeck.app.model.JsonCodecs.default
    private val mapType = object : TypeToken<Map<String, String>>() {}.type

    fun sanitizeCommand(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when {
                ch == '\r' || ch == '\n' || ch == '\t' -> sb.append(' ')
                ch.code >= 32 && ch.code != 127 -> sb.append(ch)
            }
        }
        return sb.toString().trim()
    }

    fun decode(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val raw: Map<String?, String?> = gson.fromJson(json, mapType) ?: emptyMap()
            buildMap {
                raw.forEach { (k, v) ->
                    val host = k?.trim()?.lowercase().orEmpty()
                    val cmd = sanitizeCommand(v)
                    if (host.isNotEmpty() && cmd.isNotEmpty()) put(host, cmd)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun encode(commands: Map<String, String>): String = gson.toJson(commands)

    fun resolveForHost(
        hostname: String,
        storedOverrides: Map<String, String>
    ): String? {
        val key = hostname.trim().lowercase()
        if (key.isEmpty()) return null
        val override = storedOverrides[key]
        return override?.takeIf { it != DISABLED_SENTINEL && it.isNotBlank() }
    }

    fun updateForHost(
        storedOverrides: Map<String, String>,
        hostname: String,
        command: String?
    ): Map<String, String> {
        val key = hostname.trim().lowercase()
        if (key.isEmpty()) return storedOverrides
        val next = storedOverrides.toMutableMap()
        val clean = sanitizeCommand(command)
        if (clean.isEmpty()) {
            next.remove(key)
        } else {
            next[key] = clean
        }
        return next
    }

    internal const val DISABLED_SENTINEL = "__DISABLED__"
}
