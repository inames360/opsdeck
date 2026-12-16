package com.opsdeck.app.model

import java.security.MessageDigest

/**
 * Log-safe stand-in for a remote command: never the command text (snippets can carry inline passwords, the SFTP
 * staging fallback carries a base64 file payload). Logs the program name only when it is a well-known tool used by
 * the built-in command catalog, plus a short SHA-256 prefix and the length, so repeated runs can still be correlated.
 */
object CommandLogFingerprint {
    private val KNOWN_PROGRAMS = setOf(
        "cat", "df", "docker", "echo", "free", "hostname", "ip", "journalctl", "ls", "nproc", "ollama", "ps", "rm",
        "ss", "sudo", "systemctl", "tail", "tailscale", "test", "ufw", "uname", "uptime", "xray"
    )

    fun of(command: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(command.toByteArray(Charsets.UTF_8))
        val hash = digest.take(4).joinToString("") { "%02x".format(it) }
        val first = command.trimStart().substringBefore(' ').substringBefore('\t').substringBefore(';')
        val program = first.takeIf { it in KNOWN_PROGRAMS } ?: "cmd"
        return "$program#$hash len=${command.length}"
    }
}
