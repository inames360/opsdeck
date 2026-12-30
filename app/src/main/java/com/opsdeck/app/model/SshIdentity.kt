package com.opsdeck.app.model

/** The sign-in an [SshPool] uses: the saved one, those of single servers, and passwords typed for one time. */
internal class SshIdentity(private val settings: () -> SecurityPreferences?) {

    /** Called after another key or password took the place of the one before, to end what uses the old one. */
    @Volatile
    var onReplaced: () -> Unit = {}

    @Volatile
    private var credentials: SshCredentials? = null

    /** Only for fast swaps in memory (never held across network/disk I/O). */
    private val lock = Any()

    /** Knows the passwords that were typed and says which sign-in comes first. */
    val resolver = SshCredentialResolver()

    fun load(): SecurityPreferences {
        val prefs = settings() ?: throw IllegalStateException("SSH credential storage is not initialized.")
        configure(prefs.sshPrivateKey, prefs.sshPassword, prefs.sshKeyPassphrase, prefs.getKnownHostEntries())
        return prefs
    }

    fun save(privateKey: String, password: String, passphrase: String) {
        val prefs = settings() ?: throw IllegalStateException("SSH credential storage is not initialized.")
        val knownHosts = prefs.getKnownHostEntries()
        SshCredentials(privateKey, password, passphrase, knownHosts).createClient()
        prefs.sshPrivateKey = privateKey
        prefs.sshPassword = password
        prefs.sshKeyPassphrase = passphrase
        configure(privateKey, password, passphrase, knownHosts)
    }

    fun configure(privateKey: String, password: String, passphrase: String, knownHostsLines: List<String> = emptyList()) {
        val updated = SshCredentials(privateKey, password, passphrase, knownHostsLines)
        val shouldApply = synchronized(lock) {
            val current = credentials
            when {
                updated == current -> false
                // Only trusted host keys changed (a background reload racing trustHostKey, or a new TOFU entry):
                // the identity is the same, so swap in place and keep every live PTY and pooled session.
                current != null && SshCredentials.sameIdentity(current, updated) -> {
                    credentials = updated
                    false
                }
                else -> true
            }
        }
        if (!shouldApply) return
        // Validate and tear down outside the lock to avoid holding monitors across I/O. The new identity comes first:
        // a login that starts during the teardown would otherwise still use the old one and stay in the pool.
        updated.createClient()
        synchronized(lock) { credentials = updated }
        onReplaced()
    }

    fun trustHostKey(line: String) {
        val updatedHosts = runCatching { settings()?.addKnownHostEntry(line) }.getOrNull() ?: return
        synchronized(lock) {
            credentials?.let { current ->
                if (current.knownHostsLines != updatedHosts) credentials = current.copy(knownHostsLines = updatedHosts)
            }
        }
    }

    /**
     * Reads the saved sign-in at the first use. A server with a sign-in of its own does not need it. One at a time,
     * because the second load would end the login of the first.
     */
    @Synchronized
    fun loadIfMissing(node: FleetNode, load: () -> Unit) {
        val prefs = settings()
        if (credentials != null || prefs == null) return
        if (overrideOf(node, prefs)?.hasCustomAuth == true) runCatching(load) else load()
    }

    fun credentialsFor(node: FleetNode): SshCredentials {
        val prefs = settings()
        val saved = credentials
        return resolver.resolve(
            nodeHostname = node.hostname,
            globalCredentials = saved,
            hostOverride = prefs?.let { overrideOf(node, it) },
            knownHostsFallback = if (saved == null) runCatching { prefs?.getKnownHostEntries() }.getOrNull().orEmpty() else emptyList(),
            isTypedHost = node.provider == SshQuickConnectTarget.AD_HOC_PROVIDER
        )
    }

    private fun overrideOf(node: FleetNode, prefs: SecurityPreferences): HostSshOverride? =
        runCatching { prefs.getHostSshOverride(node.hostname) }.getOrNull()
}
