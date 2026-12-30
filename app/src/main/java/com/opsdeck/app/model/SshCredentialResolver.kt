package com.opsdeck.app.model

import java.util.concurrent.ConcurrentHashMap

/**
 * Pure-JVM SSH credential resolution engine extracted from [SshEngine].
 *
 * Enforces deterministic precedence:
 * 1. Ephemeral in-memory ad-hoc password override (never persisted to disk)
 * 2. Per-host [HostSshOverride] (password-only, key-only, or key+password)
 * 3. Global default [SshCredentials]. A host that was only typed gets the key of it, never the password: a key does
 *    not leave the phone, but a server reads a password that is sent to it.
 */
class SshCredentialResolver {
    companion object {
        internal const val MAX_AD_HOC_PASSWORDS = 32
    }

    private val adHocPasswords = ConcurrentHashMap<String, String>()

    internal fun adHocPasswordCount(): Int = adHocPasswords.size

    fun setAdHocPassword(hostname: String, password: String?) {
        val key = hostname.trim().lowercase()
        if (key.isEmpty()) return
        if (password.isNullOrEmpty()) {
            adHocPasswords.remove(key)
        } else {
            if (adHocPasswords.size >= MAX_AD_HOC_PASSWORDS && !adHocPasswords.containsKey(key)) {
                val iterator = adHocPasswords.keys.iterator()
                while (adHocPasswords.size >= MAX_AD_HOC_PASSWORDS && iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            adHocPasswords[key] = password
        }
    }

    fun getAdHocPassword(hostname: String?): String? {
        val key = hostname?.trim()?.lowercase() ?: return null
        if (key.isEmpty()) return null
        return adHocPasswords[key]
    }

    fun clearAdHocPassword(hostname: String?) {
        val key = hostname?.trim()?.lowercase() ?: return
        if (key.isNotEmpty()) adHocPasswords.remove(key)
    }

    fun clearAllAdHocPasswords() {
        adHocPasswords.clear()
    }

    internal fun resolve(
        nodeHostname: String?,
        globalCredentials: SshCredentials?,
        hostOverride: HostSshOverride?,
        knownHostsFallback: List<String> = emptyList(),
        isTypedHost: Boolean = false
    ): SshCredentials {
        val knownHosts = globalCredentials?.knownHostsLines ?: knownHostsFallback
        val adHocPassword = getAdHocPassword(nodeHostname)
        if (!adHocPassword.isNullOrEmpty()) {
            return SshCredentials(
                privateKey = globalCredentials?.privateKey.orEmpty(),
                password = adHocPassword,
                passphrase = globalCredentials?.passphrase.orEmpty(),
                knownHostsLines = knownHosts
            )
        }
        if (hostOverride != null && hostOverride.authMode != HostSshAuthMode.GLOBAL_DEFAULT) {
            val resolved = when (hostOverride.authMode) {
                HostSshAuthMode.PASSWORD_ONLY -> SshCredentials(
                    privateKey = "",
                    password = hostOverride.password,
                    passphrase = "",
                    knownHostsLines = knownHosts
                )
                HostSshAuthMode.KEY_ONLY -> SshCredentials(
                    privateKey = hostOverride.privateKey,
                    password = "",
                    passphrase = hostOverride.keyPassphrase,
                    knownHostsLines = knownHosts
                )
                HostSshAuthMode.KEY_AND_PASSWORD -> SshCredentials(
                    privateKey = hostOverride.privateKey,
                    password = hostOverride.password,
                    passphrase = hostOverride.keyPassphrase,
                    knownHostsLines = knownHosts
                )
                HostSshAuthMode.GLOBAL_DEFAULT -> globalCredentials
            }
            if (resolved != null && (resolved.privateKey.isNotBlank() || resolved.password.isNotEmpty())) {
                return resolved
            }
        }
        if (isTypedHost) {
            check(!globalCredentials?.privateKey.isNullOrBlank()) {
                "No SSH key is saved. Connect again with the password of this host, or add it to your nodes."
            }
            return checkNotNull(globalCredentials).copy(password = "")
        }
        val saved = globalCredentials ?: throw IllegalStateException("No SSH sign-in is saved. Add one in Settings > SSH sign-in.")
        check(saved.privateKey.isNotBlank() || saved.password.isNotEmpty()) {
            "No SSH key or password is saved. Add one in Settings > SSH sign-in."
        }
        return saved
    }
}
