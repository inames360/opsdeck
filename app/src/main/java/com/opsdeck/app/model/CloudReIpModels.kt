package com.opsdeck.app.model

import com.google.gson.annotations.SerializedName

/**
 * Per-region Oracle Cloud Infrastructure (OCI) API key credentials.
 * Supports separate OCI accounts per region (keyed by the OCI region identifier, e.g. `eu-frankfurt-1`).
 */
data class OciRegionAccount(
    @SerializedName("region") val region: String = "",
    @SerializedName("tenancyOcid") val tenancyOcid: String = "",
    @SerializedName("userOcid") val userOcid: String = "",
    @SerializedName("fingerprint") val fingerprint: String = "",
    @SerializedName("privateKeyPem") val privateKeyPem: String = "",
    @SerializedName("compartmentOcid") val compartmentOcid: String = ""
) {
    val isConfigured: Boolean
        get() = region.isNotBlank() &&
            tenancyOcid.isNotBlank() &&
            userOcid.isNotBlank() &&
            fingerprint.isNotBlank() &&
            privateKeyPem.contains("PRIVATE KEY")

    val effectiveCompartmentOcid: String
        get() = compartmentOcid.trim().ifBlank { tenancyOcid.trim() }
}

/**
 * Google Cloud Platform (GCP) Service Account credentials for Compute Engine ephemeral IP rotation.
 */
data class GcpCloudAccount(
    @SerializedName("serviceAccountJson") val serviceAccountJson: String = "",
    @SerializedName("zone") val zone: String = "",
    @SerializedName("instanceName") val instanceName: String = "",
    @SerializedName("accessConfigName") val accessConfigName: String = "External NAT"
) {
    val isConfigured: Boolean
        get() = zone.isNotBlank() &&
            instanceName.isNotBlank() &&
            GcpIpRotator.parseServiceAccountJson(serviceAccountJson).isSuccess
}

data class CloudReIpSettings(
    @SerializedName("ociAccounts") val ociAccounts: Map<String, OciRegionAccount> = emptyMap(),
    @SerializedName("gcpAccount") val gcpAccount: GcpCloudAccount = GcpCloudAccount()
) {
    fun ociAccountForRegion(ociRegion: String): OciRegionAccount? =
        ociAccounts[ociRegion.trim().lowercase()]?.takeIf { it.isConfigured }

    companion object {
        /** Maps a [FleetNode]'s internal region code to its canonical OCI API region identifier. */
        fun resolveOciRegion(node: FleetNode): String? {
            if (!node.provider.contains("oracle", ignoreCase = true)) return null
            val code = node.region.trim().lowercase()
            return com.opsdeck.app.config.AppCatalog.current.regionRules.regions.firstOrNull { it.code.equals(code, ignoreCase = true) }
                ?.ociRegion?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
                ?: code.takeIf { it.contains("-") }
        }

        fun isGcpNode(node: FleetNode): Boolean =
            node.provider.contains("gcp", ignoreCase = true) ||
                com.opsdeck.app.config.AppCatalog.current.gcp.nodeHostnames.any { it.equals(node.hostname, ignoreCase = true) } ||
                com.opsdeck.app.config.AppCatalog.current.gcp.nodeRegions.any { it.equals(node.region, ignoreCase = true) }

        /**
         * Parses a standard `~/.oci/config` snippet pasted by the user into an [OciRegionAccount]
         * (preserving any already-entered PEM key if `key_file` was a local path).
         */
        fun parseOciConfigSnippet(rawConfig: String, existing: OciRegionAccount): OciRegionAccount {
            var tenancy = existing.tenancyOcid
            var user = existing.userOcid
            var fp = existing.fingerprint
            var region = existing.region
            rawConfig.lines().forEach { line ->
                val clean = line.trim()
                if (clean.startsWith("#") || !clean.contains("=")) return@forEach
                val key = clean.substringBefore("=").trim().lowercase()
                val value = clean.substringAfter("=").trim()
                when (key) {
                    "tenancy" -> if (value.isNotBlank()) tenancy = value
                    "user" -> if (value.isNotBlank()) user = value
                    "fingerprint" -> if (value.isNotBlank()) fp = value
                    "region" -> if (value.isNotBlank()) region = value.lowercase()
                }
            }
            return existing.copy(
                region = region,
                tenancyOcid = tenancy,
                userOcid = user,
                fingerprint = fp
            )
        }
    }
}

data class CloudIpRotationResult(
    val newPublicIp: String,
    val providerLabel: String,
    val detail: String
)

/**
 * Re-IP failed AFTER the old ephemeral IP was released: the VM currently has no public IP.
 * Returned as the failure of a rotation [Result] so callers (and the migration step log) show
 * a distinct, actionable message instead of a generic error.
 */
class CloudIpPartialFailureException(
    val providerLabel: String,
    val oldPublicIp: String,
    val reason: String,
    cause: Throwable? = null
) : IllegalStateException(
    "Old IP ${oldPublicIp.ifBlank { "(unknown)" }} released; new IP not assigned — retry Re-IP to assign one. " +
        "[$providerLabel] $reason",
    cause
) {
    val oldIpReleased: Boolean get() = true
}
