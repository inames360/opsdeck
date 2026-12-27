package com.opsdeck.app.model

import android.content.Context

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
        val managesServers = managesServers(context, prefs)
        if (isFresh && !managesServers) {
            // Nothing to protect yet, and a lock with the default PIN protects nothing. Showing the tools offers a PIN.
            prefs.isLockEnabled = false
        }
        prefs.lockScope = if (prefs.isLockEnabled) LockScope.APP else LockScope.SERVER_TOOLS
        val vpn = prefs.loadVpnSettings()
        prefs.isVpnSetupDone = vpn.adBlockOnlyMode || vpn.profiles.any { it.vlessUri.isNotBlank() }
        prefs.showServerTools = managesServers
    }

    private fun managesServers(context: Context, prefs: SecurityPreferences): Boolean =
        AppContainer.get(context).fleetRepository.loadSavedNodes(context).isNotEmpty() ||
            prefs.sshPrivateKey.isNotBlank() || prefs.sshPassword.isNotEmpty() || prefs.loadHostSshOverrides().isNotEmpty() ||
            prefs.cloudflareApiToken.isNotBlank() || prefs.loadTailscaleApiSettings().isConfigured || prefs.periodicSyncEnabled

    /** Hidden tools rest completely, unless the user wants to hear about the servers all the same. */
    fun areServerChecksAllowed(prefs: SecurityPreferences): Boolean = prefs.showServerTools || prefs.keepServerChecks
}
