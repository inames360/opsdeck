package com.opsdeck.app.model

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayInputStream

/**
 * Trust-On-First-Use (TOFU) [HostKeyRepository] backed by OpenSSH `known_hosts` entries.
 *
 * - In TOFU mode (`strictChecking == false`): hosts with no pinned key at all are accepted,
 *   added to the in-memory repository, and surfaced via [onTrustNewHost] so they are persisted in
 *   [SecurityPreferences]. Key mismatches for pinned hosts are rejected (`CHANGED`) to block
 *   MITM / key-substitution attacks until explicitly removed in Settings — including the case where
 *   the host is pinned with a key of a different TYPE (JSch reports that as `NOT_INCLUDED`).
 * - In strict mode (`strictChecking == true`): both unknown and changed host keys are rejected.
 */
internal class TofuHostKeyRepository(
    jsch: JSch,
    knownHostsLines: List<String>,
    private val strictChecking: Boolean,
    private val onTrustNewHost: ((String) -> Unit)? = null
) : HostKeyRepository {

    private val delegate: HostKeyRepository = run {
        val repo = jsch.hostKeyRepository
        val validLines = knownHostsLines
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        val tempJsch = JSch()
        validLines.forEach { line ->
            val parsed = parseKnownHostLine(line)
            if (parsed == null) {
                SafeLog.w("TofuHostKeyRepo", "Skipping malformed known_hosts entry")
            } else {
                try {
                    tempJsch.setKnownHosts(ByteArrayInputStream("$line\n".toByteArray(Charsets.UTF_8)))
                    tempJsch.hostKeyRepository.hostKey?.forEach { pinned ->
                        repo.add(pinned, null)
                    }
                } catch (e: Exception) {
                    SafeLog.w("TofuHostKeyRepo", "Skipping unparseable known_hosts entry for ${parsed.first}", e)
                }
            }
        }
        repo
    }

    /**
     * JSch also answers for `[ip]:2222` with the keys of plain `ip`, which is the server on port 22. Behind one address
     * these can be two servers, so such a key says nothing about this one. Entries that cannot be compared by name count.
     */
    private fun hasAnyKey(host: String): Boolean = runCatching {
        val keys = delegate.getHostKey(host, null) ?: emptyArray()
        if (!host.startsWith("[")) return@runCatching keys.isNotEmpty()
        keys.any { key ->
            key.host.split(',').any { it.equals(host, ignoreCase = true) || it.startsWith("|") || it.contains('*') || it.contains('?') }
        }
    }.getOrDefault(true)

    private fun pin(host: String, key: ByteArray, event: String): Boolean = runCatching {
        val pinned = HostKey(host, key)
        delegate.add(pinned, null)
        val line = "${pinned.host} ${pinned.type} ${pinned.key}"
        onTrustNewHost?.invoke(line)
        SafeLog.i("TofuHostKeyRepo", "Pinned host key for ${pinned.host} (${pinned.type})")
        SshConnectionManager.log(event, "host=${pinned.host} type=${pinned.type}")
        true
    }.getOrElse {
        SafeLog.w("TofuHostKeyRepo", "Failed to pin host key for $host", it)
        false
    }

    @Synchronized
    override fun check(host: String, key: ByteArray): Int {
        if (key.isEmpty()) return HostKeyRepository.NOT_INCLUDED
        val status = delegate.check(host, key)
        if (status == HostKeyRepository.OK) return HostKeyRepository.OK

        if (hasAnyKey(host)) {
            // Same-type mismatch (CHANGED) or a pin with a different key type (NOT_INCLUDED): never silently re-pin
            SafeLog.w("TofuHostKeyRepo", "SSH host key CHANGED for $host; blocking possible MITM")
            SshConnectionManager.log("HOST_KEY_MISMATCH", "host=$host")
            return HostKeyRepository.CHANGED
        }

        if (!strictChecking && pin(host, key, "HOST_KEY_TOFU_PINNED")) return HostKeyRepository.OK
        return HostKeyRepository.NOT_INCLUDED
    }

    @Synchronized
    override fun add(hostkey: HostKey?, ui: UserInfo?) {
        delegate.add(hostkey, ui)
    }

    @Synchronized
    override fun remove(host: String?, type: String?) {
        delegate.remove(host, type)
    }

    @Synchronized
    override fun remove(host: String?, type: String?, key: ByteArray?) {
        delegate.remove(host, type, key)
    }

    override fun getKnownHostsRepositoryID(): String = delegate.knownHostsRepositoryID ?: "tofu_known_hosts"

    @Synchronized
    override fun getHostKey(): Array<HostKey> = delegate.hostKey ?: emptyArray()

    @Synchronized
    override fun getHostKey(host: String?, type: String?): Array<HostKey> =
        delegate.getHostKey(host, type) ?: emptyArray()

    companion object {
        private val SUPPORTED_KEY_TYPES = setOf(
            "ssh-ed25519",
            "ssh-rsa",
            "ssh-dss",
            "ecdsa-sha2-nistp256",
            "ecdsa-sha2-nistp384",
            "ecdsa-sha2-nistp521"
        )

        /**
         * Validates an OpenSSH `known_hosts` line (`<host> <key-type> <base64-key> [comment]`).
         * Returns `(host, keyType)` when valid, or null if malformed.
         */
        fun parseKnownHostLine(raw: String): Pair<String, String>? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
            val parts = trimmed.split(Regex("\\s+"))
            if (parts.size < 3) return null
            val host = parts[0]
            val keyType = parts[1]
            val keyB64 = parts[2]
            if (host.isEmpty() || keyType !in SUPPORTED_KEY_TYPES) return null
            val decoded = runCatching { Base64Compat.decode(keyB64) }.getOrNull() ?: return null
            if (decoded.size < 16) return null
            return host to keyType
        }

        fun isValidKnownHostLine(raw: String): Boolean = parseKnownHostLine(raw) != null
    }
}
