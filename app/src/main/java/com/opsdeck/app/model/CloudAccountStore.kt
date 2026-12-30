package com.opsdeck.app.model

/** The accounts of other services: Google Cloud, Oracle Cloud, Tailscale and Cloudflare. */
internal class CloudAccountStore(private val secrets: SecretTexts) {
    fun reIp(): CloudReIpSettings {
        val raw = secrets[KEY_CLOUD]
        return if (raw.isBlank()) CloudReIpSettings() else sanitize(secrets.read<CloudReIpSettings>(KEY_CLOUD, raw, "cloud accounts").value)
    }

    fun saveReIp(settings: CloudReIpSettings) {
        secrets[KEY_CLOUD] = FleetDataRepository.gson.toJson(sanitize(settings))
    }

    fun tailscale(): TailscaleApiSettings {
        val prefs = secrets.prefs
        remembered[prefs]?.let { return it }
        val raw = secrets[KEY_TAILSCALE]
        if (raw.isBlank()) return TailscaleApiSettings().also { if (!secrets.isUnreadable(KEY_TAILSCALE)) remembered[prefs] = it }
        return sanitize(secrets.read<TailscaleApiSettings>(KEY_TAILSCALE, raw, "Tailscale settings").value).also { remembered[prefs] = it }
    }

    fun saveTailscale(settings: TailscaleApiSettings) {
        secrets[KEY_TAILSCALE] = FleetDataRepository.gson.toJson(sanitize(settings))
        forget()
        TailscaleAclClient.clearTokenCache()
    }

    var cloudflareToken: String
        get() = secrets["cloudflare_api_token"]
        set(value) { secrets["cloudflare_api_token"] = value.trim() }

    var cloudflareZoneId: String
        get() = secrets["cloudflare_zone_id"]
        set(value) { secrets["cloudflare_zone_id"] = value.trim() }

    companion object {
        private const val KEY_CLOUD = "cloud_reip_settings_json"
        private const val KEY_TAILSCALE = "tailscale_api_settings_json"
        private val remembered = ReadOnce<TailscaleApiSettings>()

        fun forget() = remembered.forget()

        @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
        fun sanitize(raw: CloudReIpSettings?): CloudReIpSettings {
            if (raw == null) return CloudReIpSettings()
            val safeOci = LinkedHashMap<String, OciRegionAccount>()
            (raw.ociAccounts ?: emptyMap<String?, OciRegionAccount?>()).forEach { (k, v) ->
                val key = (k as String?)?.trim().orEmpty()
                if (key.isNotEmpty() && v != null) {
                    safeOci[key] = OciRegionAccount(
                        region = (v.region as String?) ?: "",
                        tenancyOcid = (v.tenancyOcid as String?) ?: "",
                        userOcid = (v.userOcid as String?) ?: "",
                        fingerprint = (v.fingerprint as String?) ?: "",
                        privateKeyPem = (v.privateKeyPem as String?) ?: "",
                        compartmentOcid = (v.compartmentOcid as String?) ?: ""
                    )
                }
            }
            val gcpRaw = raw.gcpAccount as GcpCloudAccount?
            val safeGcp = if (gcpRaw == null) {
                GcpCloudAccount()
            } else {
                GcpCloudAccount(
                    serviceAccountJson = (gcpRaw.serviceAccountJson as String?) ?: "",
                    zone = (gcpRaw.zone as String?) ?: "",
                    instanceName = (gcpRaw.instanceName as String?) ?: "",
                    accessConfigName = ((gcpRaw.accessConfigName as String?) ?: "").ifBlank { "External NAT" }
                )
            }
            return CloudReIpSettings(ociAccounts = safeOci, gcpAccount = safeGcp)
        }

        @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
        fun sanitize(raw: TailscaleApiSettings?): TailscaleApiSettings {
            if (raw == null) return TailscaleApiSettings()
            return TailscaleApiSettings(
                tailnet = ((raw.tailnet as String?) ?: "").ifBlank { "-" },
                oauthClientId = (raw.oauthClientId as String?) ?: "",
                oauthClientSecret = (raw.oauthClientSecret as String?) ?: "",
                apiKey = (raw.apiKey as String?) ?: ""
            )
        }
    }
}
