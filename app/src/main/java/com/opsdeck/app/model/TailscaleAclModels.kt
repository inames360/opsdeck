package com.opsdeck.app.model

import androidx.compose.runtime.Immutable

/**
 * Encrypted credentials for the Tailscale Control Plane API v2 (`api.tailscale.com/api/v2`).
 *
 * Supports both long-lived OAuth clients (`policy_file` scope, recommended — does not expire)
 * and standard API access tokens (`tskey-api-...`, expires up to 90 days).
 */
data class TailscaleApiSettings(
    val tailnet: String = "-",
    val oauthClientId: String = "",
    val oauthClientSecret: String = "",
    val apiKey: String = ""
) {
    val effectiveTailnet: String
        get() = tailnet.trim().ifBlank { "-" }

    val isOAuthConfigured: Boolean
        get() = oauthClientId.isNotBlank() && oauthClientSecret.isNotBlank()

    val isApiKeyConfigured: Boolean
        get() = apiKey.isNotBlank()

    val isConfigured: Boolean
        get() = isOAuthConfigured || isApiKeyConfigured

    val authModeLabel: String
        get() = when {
            isOAuthConfigured -> "OAuth Client"
            isApiKeyConfigured -> "API Token"
            else -> "Not Configured"
        }
}

/**
 * A single DERP node entry parsed from the `derpMap` section of a Tailscale HuJSON policy file.
 */
@Immutable
data class TailscaleDerpEntry(
    val name: String,
    val hostName: String,
    val ipv4: String,
    val derpPort: String = ""
)

/**
 * Live Tailscale policy file (HuJSON) retrieved from `/api/v2/tailnet/{tailnet}/acl`.
 */
@Immutable
data class TailscaleAclDocument(
    val hujson: String,
    val etag: String,
    val derpEntries: List<TailscaleDerpEntry> = emptyList()
)

/**
 * Outcome of `/api/v2/tailnet/{tailnet}/acl/validate`.
 */
data class TailscaleAclValidationResult(
    val valid: Boolean,
    val message: String
)

/**
 * Outcome of an in-place HuJSON `derpMap` IPv4 replacement.
 */
data class TailscaleDerpUpdateResult(
    val updated: Boolean,
    val newHujson: String,
    val matchedHost: String,
    val previousIpv4: String,
    val message: String,
    /** The entry has the new IP already, so there is nothing to change and nothing wrong. */
    val isAlreadyCurrent: Boolean = false
)
