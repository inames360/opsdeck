package com.opsdeck.app.model

import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException

internal data class SshCredentials(
    val privateKey: String,
    val password: String,
    val passphrase: String,
    val knownHostsLines: List<String> = emptyList()
) {
    fun createClient(
        strictChecking: Boolean = false,
        onTrustNewHost: ((String) -> Unit)? = null
    ): JSch {
        val client = JSch()
        client.hostKeyRepository = TofuHostKeyRepository(
            jsch = client,
            knownHostsLines = knownHostsLines,
            strictChecking = strictChecking,
            onTrustNewHost = onTrustNewHost
        )
        val key = privateKey.trim().replace("\r\n", "\n")
        if (key.isNotEmpty()) {
            try {
                val blocks = key.split(Regex("(?=-----BEGIN )"))
                    .map { it.trim() }
                    .filter { it.startsWith("-----BEGIN ") }
                require(blocks.isNotEmpty()) { "Invalid SSH private key format" }
                blocks.forEachIndexed { index, block ->
                    val cleanBlock = block.trim()
                    if (cleanBlock.isNotEmpty()) {
                        client.addIdentity(
                            "user-key-$index",
                            "$cleanBlock\n".toByteArray(Charsets.UTF_8),
                            null,
                            passphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
                        )
                    }
                }
                require(client.identityRepository.identities.none { it.isEncrypted }) {
                    "SSH private key is encrypted. Enter its key passphrase in Settings > SSH sign-in."
                }
            } catch (e: JSchException) {
                throw IllegalArgumentException(
                    "Unable to load SSH private key. Check the complete key and its passphrase.", e
                )
            }
        }
        return client
    }

    override fun toString() = "SshCredentials(redacted)"

    companion object {
        init {
            // Android does not load JSch's Java 15 multi-release EdDSA implementation.
            JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
            JSch.setConfig("ssh-ed448", "com.jcraft.jsch.bc.SignatureEd448")
            JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
            JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
        }

        /** True when [a] and [b] log in with the same key, password and passphrase (trusted host keys may differ). */
        fun sameIdentity(a: SshCredentials, b: SshCredentials): Boolean =
            a.privateKey == b.privateKey && a.password == b.password && a.passphrase == b.passphrase
    }
}
