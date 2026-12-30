package com.opsdeck.app.model

/**
 * Pure-JVM parser for free-form SSH targets such as:
 * - `ssh username@203.0.113.4 -p 2222`
 * - `ssh -p 2222 username@203.0.113.4`
 * - `ssh -l username -p2222 203.0.113.4`
 * - `username@203.0.113.4:2222`
 * - `username@example.com`
 * - `203.0.113.4:2222`
 * - `[2001:db8::1]:2222`
 */
data class SshQuickConnectTarget(
    val user: String,
    val host: String,
    val port: Int = 22
) {
    val displayLabel: String
        get() = if (port == 22) "$user@$host" else "$user@$host:$port"

    val formattedCommand: String
        get() = if (port == 22) "ssh $user@$host" else "ssh $user@$host -p $port"

    fun toAdHocNode(): FleetNode = FleetNode(
        hostname = if (port == 22) host else "$host:$port",
        tailscaleIp = "",
        publicIp = host,
        region = "ad-hoc",
        roles = listOf("Ad-hoc SSH"),
        sshPort = port,
        sshUser = user,
        provider = AD_HOC_PROVIDER
    )

    companion object {
        const val AD_HOC_PROVIDER = "ad-hoc"
    }
}

object SshQuickConnectParser {
    private val FLAGS_WITH_VALUE = setOf("-i", "-o", "-F", "-J", "-L", "-R", "-D", "-W", "-c", "-m", "-b", "-B", "-S", "-E")

    /**
     * Returns true when [raw] looks like an explicit `ssh ...` command that parses to a valid target.
     */
    fun isDirectSshCommand(raw: String, defaultUser: String = "root"): Boolean {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("ssh ", ignoreCase = true)) return false
        return parse(trimmed, defaultUser) != null
    }

    /**
     * Parses either a full `ssh ...` command or a compact target (`user@host:port`, `host:port`, `host`).
     * Returns null if the input is blank, has an invalid port (outside 1..65535), or lacks a valid host.
     */
    fun parse(raw: String, defaultUser: String = "root"): SshQuickConnectTarget? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        var index = if (tokens[0].equals("ssh", ignoreCase = true)) 1 else 0
        if (index >= tokens.size) return null

        var explicitUser: String? = null
        var explicitPort: Int? = null
        var targetToken: String? = null

        while (index < tokens.size) {
            val token = tokens[index]
            when {
                token == "-p" -> {
                    val next = tokens.getOrNull(index + 1) ?: return null
                    val parsedPort = next.toIntOrNull() ?: return null
                    if (parsedPort !in 1..65535) return null
                    explicitPort = parsedPort
                    index += 2
                }
                token.startsWith("-p") && token.length > 2 -> {
                    val parsedPort = token.substring(2).toIntOrNull() ?: return null
                    if (parsedPort !in 1..65535) return null
                    explicitPort = parsedPort
                    index += 1
                }
                token == "-l" -> {
                    val next = tokens.getOrNull(index + 1) ?: return null
                    if (next.isBlank()) return null
                    explicitUser = next
                    index += 2
                }
                token.startsWith("-l") && token.length > 2 -> {
                    explicitUser = token.substring(2)
                    index += 1
                }
                token in FLAGS_WITH_VALUE -> {
                    // Skip known ssh options that take a separate argument (e.g. -i key, -o StrictHostKeyChecking=no)
                    index += 2
                }
                token.startsWith("-") -> {
                    // Ignore boolean flags like -v, -t, -A, -4, -6, -N
                    index += 1
                }
                targetToken == null -> {
                    targetToken = token
                    index += 1
                }
                // The next word after the host starts the remote command; its options are not for ssh
                else -> index = tokens.size
            }
        }

        val rawTarget = targetToken?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val atIndex = rawTarget.lastIndexOf('@')
        val userPart: String?
        val hostPortPart: String
        if (atIndex > 0) {
            userPart = rawTarget.substring(0, atIndex).trim().takeIf { it.isNotEmpty() }
            hostPortPart = rawTarget.substring(atIndex + 1).trim()
        } else if (atIndex == 0) {
            return null
        } else {
            userPart = null
            hostPortPart = rawTarget
        }

        if (hostPortPart.isEmpty()) return null

        val (host, embeddedPort) = splitHostAndPort(hostPortPart) ?: return null
        if (!isValidHost(host)) return null

        val finalUser = (explicitUser ?: userPart ?: defaultUser).trim()
        if (finalUser.isEmpty() || finalUser.startsWith("-") || finalUser.any { it.isWhitespace() || it.isISOControl() || it in SHELL_META_CHARS }) return null

        val finalPort = explicitPort ?: embeddedPort ?: 22
        if (finalPort !in 1..65535) return null

        return SshQuickConnectTarget(user = finalUser, host = host, port = finalPort)
    }

    private fun splitHostAndPort(hostPort: String): Pair<String, Int?>? {
        // Bracketed IPv6: [2001:db8::1] or [2001:db8::1]:2222
        if (hostPort.startsWith("[")) {
            val closeIdx = hostPort.indexOf(']')
            if (closeIdx <= 1) return null
            val host = hostPort.substring(1, closeIdx)
            val remainder = hostPort.substring(closeIdx + 1)
            if (remainder.isEmpty()) return host to null
            if (!remainder.startsWith(":")) return null
            val port = remainder.substring(1).toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            return host to port
        }

        val colonCount = hostPort.count { it == ':' }
        return when (colonCount) {
            0 -> hostPort to null
            1 -> {
                val idx = hostPort.indexOf(':')
                val host = hostPort.substring(0, idx)
                val portStr = hostPort.substring(idx + 1)
                val port = portStr.toIntOrNull() ?: return null
                if (port !in 1..65535) return null
                host to port
            }
            else -> {
                // Bare IPv6 address without brackets (e.g. 2001:db8::1)
                hostPort to null
            }
        }
    }

    private val SHELL_META_CHARS = setOf(';', '|', '&', '`', '$', '\'', '"', '<', '>')

    private fun isValidHost(host: String): Boolean {
        if (host.isBlank() || host.length > 253 || host.startsWith("-")) return false
        if (host.any { it.isWhitespace() || it.isISOControl() || it == '/' || it == '@' || it == '\\' || it in SHELL_META_CHARS }) return false
        return true
    }
}
