package com.opsdeck.app.model

import android.content.Context
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.config.PersistedStoreRegistry

/** What the app lock covers. */
enum class LockScope { APP, SERVER_TOOLS }

/**
 * The app is a VPN with ad blocking; the tools for servers can be shown on top of it. Hiding them deletes nothing.
 */
object AppMode {
    /**
     * Decides once per installation what a user starts with. A phone that already manages servers keeps everything as it
     * was; [isFresh] is an installation that never held any settings.
     */
    fun setUp(context: Context, isFresh: Boolean) {
        val prefs = AppContainer.get(context).securityPreferences
        if (prefs.nonSecretStore.contains(NonSecretSettingsStore.KEY_SHOW_SERVER_TOOLS)) return
        // The phone does not hand out the saved logins right now. Everything stays as it was, and the next start decides
        if (prefs.areSecretsUnreadable() && !(isFresh && hasNoSecrets(context))) return
        val managesServers = managesServers(context, prefs)
        if (isFresh && !managesServers && prefs.pinState == SecurityPreferences.PinState.DEFAULT_PIN) {
            // Nothing to protect yet, and a lock with the default PIN protects nothing. Showing the tools offers a PIN.
            prefs.isLockEnabled = false
        }
        prefs.lockScope = if (prefs.isLockEnabled) LockScope.APP else LockScope.SERVER_TOOLS
        val vpn = prefs.loadVpnSettings()
        prefs.isVpnSetupDone = vpn.adBlockOnlyMode || vpn.profiles.any { it.vlessUri.isNotBlank() }
        prefs.showServerTools = managesServers
    }

    /** Read past the encryption, which may not work on this phone at all. Without it an old installation looks like a new one. */
    private fun hasNoSecrets(context: Context): Boolean =
        context.getSharedPreferences(PersistedStoreRegistry.SECURE, Context.MODE_PRIVATE).all.isEmpty()

    /** Something for servers is set up here, so the tools must not stay out of sight. */
    fun managesServers(context: Context, prefs: SecurityPreferences): Boolean =
        AppContainer.get(context).fleetRepository.loadSavedNodes(context).isNotEmpty() ||
            prefs.sshPrivateKey.isNotBlank() || prefs.sshPassword.isNotEmpty() || prefs.loadHostSshOverrides().isNotEmpty() ||
            prefs.cloudflareApiToken.isNotBlank() || prefs.loadTailscaleApiSettings().isConfigured || prefs.periodicSyncEnabled ||
            prefs.loadCloudReIpSettings().let { cloud -> cloud.gcpAccount.isConfigured || cloud.ociAccounts.values.any { it.isConfigured } } ||
            prefs.adHocSshBookmarksJson.let { it.isNotBlank() && it.trim() != "[]" } ||
            AppCatalog.current.aiGateway.let { it.liteLlm.hostname.isNotBlank() || it.ollama.hostname.isNotBlank() || it.sslTargetDomains.isNotEmpty() }

    /** Hidden tools rest completely, unless the user wants to hear about the servers all the same. */
    fun areServerChecksAllowed(prefs: SecurityPreferences): Boolean = prefs.showServerTools || prefs.keepServerChecks
}
