package com.opsdeck.app.config

import com.google.gson.annotations.SerializedName

/*
 * Typed payloads ("data") of every opsdeck-config section, version 1.
 * Every field has a default so Gson uses the generated no-arg constructor and missing fields keep defaults.
 * Secret values never appear here; they travel in the `secrets` block (see [ConfigSecretsPayload]).
 */

// ---------- fleet.nodes ----------
data class NodesSectionData(
    @SerializedName("items") val items: List<NodeItem> = emptyList(),
    /** Legacy Tailscale IP repairs applied when nodes load: hostname + stale IPs -> replacement IP. */
    @SerializedName("tailscaleIpFixups") val tailscaleIpFixups: List<TailscaleIpFixup> = emptyList(),
    /** Hosts whose Tailscale route also tries port 22 after their configured SSH port. */
    @SerializedName("tailscalePort22FallbackHosts") val tailscalePort22FallbackHosts: List<String> = emptyList(),
    /** Node probed first when the SSH routing mode changes (falls back to the first node with an IP). */
    @SerializedName("routingProbeHostname") val routingProbeHostname: String = "",
    /** Defaults for nodes added in the app. */
    @SerializedName("defaultSshUser") val defaultSshUser: String = "",
    @SerializedName("defaultSshPort") val defaultSshPort: Int = 22
)

data class NodeItem(
    @SerializedName("uuid") val uuid: String = "",
    @SerializedName("hostname") val hostname: String = "",
    /** Part of the protected built-in inventory (cannot be deleted from the Fleet screen). */
    @SerializedName("builtIn") val builtIn: Boolean = false,
    @SerializedName("tailscaleIp") val tailscaleIp: String = "",
    @SerializedName("publicIp") val publicIp: String = "",
    @SerializedName("privateIp") val privateIp: String = "",
    @SerializedName("region") val region: String = "",
    @SerializedName("architecture") val architecture: String = "",
    @SerializedName("kernel") val kernel: String = "",
    @SerializedName("roles") val roles: List<String> = emptyList(),
    @SerializedName("sshPort") val sshPort: Int = 22,
    @SerializedName("sshUser") val sshUser: String = "",
    @SerializedName("provider") val provider: String = "",
    @SerializedName("sshAuthMode") val sshAuthMode: String = "global",
    @SerializedName("notes") val notes: String = "",
    @SerializedName("oci") val oci: NodeOciInfo = NodeOciInfo(),
    @SerializedName("wakeOnLanMac") val wakeOnLanMac: String = ""
)

data class NodeOciInfo(
    @SerializedName("shape") val shape: String = "",
    @SerializedName("availabilityDomain") val availabilityDomain: String = "",
    @SerializedName("bandwidthGbps") val bandwidthGbps: Double = -1.0,
    @SerializedName("freeTier") val freeTier: Boolean = false
)

data class TailscaleIpFixup(
    @SerializedName("hostname") val hostname: String = "",
    @SerializedName("staleIps") val staleIps: List<String> = emptyList(),
    @SerializedName("replacementIp") val replacementIp: String = ""
)

// ---------- fleet.dns ----------
data class DnsSectionData(
    @SerializedName("provider") val provider: String = "cloudflare",
    @SerializedName("domain") val domain: String = "",
    @SerializedName("zoneId") val zoneId: String = "",
    @SerializedName("records") val records: List<DnsRecordItem> = emptyList()
)

data class DnsRecordItem(
    @SerializedName("hostname") val hostname: String = "",
    @SerializedName("record") val record: String = "",
    @SerializedName("dnsIp") val dnsIp: String = "",
    @SerializedName("proxied") val proxied: Boolean = false,
    @SerializedName("ttl") val ttl: Int = 1,
    @SerializedName("status") val status: String = "match"
)

// ---------- aiGateway ----------
data class AiGatewaySectionData(
    @SerializedName("liteLlm") val liteLlm: AiEndpoint = AiEndpoint(port = 4000),
    @SerializedName("ollama") val ollama: AiEndpoint = AiEndpoint(port = 11434),
    @SerializedName("monitoredModels") val monitoredModels: List<String> = emptyList(),
    @SerializedName("sslTargetDomains") val sslTargetDomains: List<String> = emptyList()
)

data class AiEndpoint(
    @SerializedName("hostname") val hostname: String = "",
    @SerializedName("port") val port: Int = 0,
    @SerializedName("fallbackHosts") val fallbackHosts: List<String> = emptyList()
)

// ---------- portForwardPresets ----------
data class PortForwardSectionData(
    @SerializedName("rules") val rules: List<PortForwardRule> = emptyList()
)

/**
 * A preset is offered for a node when its hostname is in [hostnames] or any role contains one of [roleKeywords].
 * Rules with [fallbackOnly] are offered only when no other rule matched.
 */
data class PortForwardRule(
    @SerializedName("label") val label: String = "",
    @SerializedName("remoteHost") val remoteHost: String = "127.0.0.1",
    @SerializedName("remotePort") val remotePort: Int = 0,
    @SerializedName("scheme") val scheme: String = "http",
    @SerializedName("hostnames") val hostnames: List<String> = emptyList(),
    @SerializedName("roleKeywords") val roleKeywords: List<String> = emptyList(),
    @SerializedName("fallbackOnly") val fallbackOnly: Boolean = false
)

// ---------- regionRules ----------
data class RegionRulesSectionData(
    /** First matching rule wins when a new host is auto-detected (Fleet "add node" probe). */
    @SerializedName("detect") val detect: List<RegionDetectRule> = emptyList(),
    @SerializedName("defaultRegion") val defaultRegion: String = "custom-region",
    @SerializedName("regions") val regions: List<RegionInfo> = emptyList(),
    /** Incident triage ordering of short codes. */
    @SerializedName("triageOrder") val triageOrder: List<String> = emptyList(),
    /** Hostname prefix -> short code used by incident triage for hosts not in the fleet. */
    @SerializedName("triagePrefixes") val triagePrefixes: List<PrefixShortCode> = emptyList(),
    @SerializedName("triageDefaultShortCode") val triageDefaultShortCode: String = "",
    /** DNS record prefix -> fleet hostname, when they differ (e.g. a NAS published under another name). */
    @SerializedName("domainHostAliases") val domainHostAliases: Map<String, String> = emptyMap()
)

data class RegionDetectRule(
    @SerializedName("region") val region: String = "",
    @SerializedName("ipPrefixes") val ipPrefixes: List<String> = emptyList(),
    @SerializedName("nameContains") val nameContains: List<String> = emptyList()
)

data class RegionInfo(
    @SerializedName("code") val code: String = "",
    @SerializedName("displayName") val displayName: String = "",
    @SerializedName("shortCode") val shortCode: String = "",
    @SerializedName("ociRegion") val ociRegion: String = ""
)

data class PrefixShortCode(
    @SerializedName("prefix") val prefix: String = "",
    @SerializedName("shortCode") val shortCode: String = ""
)

// ---------- ssh.settings ----------
data class SshSettingsSectionData(
    @SerializedName("routingMode") val routingMode: String = "dual",
    @SerializedName("idleTimeoutMinutes") val idleTimeoutMinutes: Int = 30,
    /** Informational only (never imported): whether the secrets block carries a global key / password. */
    @SerializedName("hasGlobalPrivateKey") val hasGlobalPrivateKey: Boolean = false,
    @SerializedName("hasGlobalPassword") val hasGlobalPassword: Boolean = false
)

// ---------- ssh.snippets ----------
data class SnippetsSectionData(
    @SerializedName("items") val items: List<SnippetItem> = emptyList()
)

data class SnippetItem(
    @SerializedName("uuid") val uuid: String = "",
    @SerializedName("id") val id: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("command") val command: String = "",
    @SerializedName("description") val description: String = "",
    @SerializedName("isDestructive") val isDestructive: Boolean = false
)

// ---------- ssh.bookmarks ----------
data class BookmarksSectionData(
    @SerializedName("items") val items: List<BookmarkItem> = emptyList()
)

data class BookmarkItem(
    @SerializedName("uuid") val uuid: String = "",
    @SerializedName("user") val user: String = "",
    @SerializedName("host") val host: String = "",
    @SerializedName("port") val port: Int = 22
)

// ---------- ssh.startupCommands ----------
data class StartupCommandsSectionData(
    /** Per-host startup commands: hostname -> command. */
    @SerializedName("commands") val commands: Map<String, String> = emptyMap()
)

// ---------- ssh.hostOverrides ----------
data class HostOverridesSectionData(
    @SerializedName("items") val items: List<HostOverrideItem> = emptyList()
)

data class HostOverrideItem(
    @SerializedName("hostname") val hostname: String = "",
    @SerializedName("authMode") val authMode: String = "global"
)

// ---------- ssh.knownHosts ----------
data class KnownHostsSectionData(
    @SerializedName("strictHostKeyChecking") val strictHostKeyChecking: Boolean = false,
    @SerializedName("entries") val entries: List<String> = emptyList()
)

// ---------- vpn ----------
data class VpnSectionData(
    @SerializedName("profiles") val profiles: List<VpnProfileItem> = emptyList(),
    @SerializedName("activeProfileId") val activeProfileId: String = "",
    /** All non-profile VpnSettings fields, as stored (routing, AdBlock, per-app, switch rule, tunnel...). */
    @SerializedName("settings") val settings: com.google.gson.JsonObject = com.google.gson.JsonObject()
)

data class VpnProfileItem(
    @SerializedName("uuid") val uuid: String = "",
    @SerializedName("id") val id: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("nodeHostname") val nodeHostname: String = "",
    @SerializedName("routingModeOverride") val routingModeOverride: String? = null,
    @SerializedName("adBlockOverride") val adBlockOverride: Boolean? = null,
    @SerializedName("countryCode") val countryCode: String = "",
    @SerializedName("cdnAddressOverride") val cdnAddressOverride: String = "",
    @SerializedName("cdnPortOverride") val cdnPortOverride: Int = 0,
    /** Informational, derived from the URI (protocol://host:port); never imported. */
    @SerializedName("endpoint") val endpoint: String = ""
)

// ---------- cloudReIp ----------
data class CloudReIpConfigData(
    @SerializedName("ociAccounts") val ociAccounts: List<OciAccountItem> = emptyList(),
    @SerializedName("gcp") val gcp: GcpItem = GcpItem()
)

data class OciAccountItem(
    @SerializedName("key") val key: String = "",
    @SerializedName("region") val region: String = "",
    @SerializedName("tenancyOcid") val tenancyOcid: String = "",
    @SerializedName("userOcid") val userOcid: String = "",
    @SerializedName("fingerprint") val fingerprint: String = "",
    @SerializedName("compartmentOcid") val compartmentOcid: String = ""
)

data class GcpItem(
    @SerializedName("zone") val zone: String = "",
    @SerializedName("instanceName") val instanceName: String = "",
    @SerializedName("accessConfigName") val accessConfigName: String = "External NAT",
    /** Fleet hostnames / regions treated as GCP instances by Cloud Re-IP. */
    @SerializedName("nodeHostnames") val nodeHostnames: List<String> = emptyList(),
    @SerializedName("nodeRegions") val nodeRegions: List<String> = emptyList()
)

// ---------- tailscale ----------
data class TailscaleSectionData(
    @SerializedName("tailnet") val tailnet: String = "-",
    @SerializedName("oauthClientId") val oauthClientId: String = ""
)

// ---------- security ----------
data class SecuritySectionData(
    @SerializedName("lockEnabled") val lockEnabled: Boolean = true,
    @SerializedName("autoLockTimeoutSeconds") val autoLockTimeoutSeconds: Int = 120,
    /** `APP` or `SERVER_TOOLS`; null in files before 1.1.0-rc.3, which leaves the setting alone. */
    @SerializedName("lockScope") val lockScope: String? = null
)

// ---------- sync ----------
data class SyncSectionData(
    @SerializedName("periodicSyncEnabled") val periodicSyncEnabled: Boolean = false,
    @SerializedName("intervalMinutes") val intervalMinutes: Int = 15,
    @SerializedName("wifiOnly") val wifiOnly: Boolean = false,
    @SerializedName("backgroundNotificationsEnabled") val backgroundNotificationsEnabled: Boolean = true
)

// ---------- ui ----------
data class UiSectionData(
    @SerializedName("themeMode") val themeMode: String = "SYSTEM",
    @SerializedName("liveRefreshSeconds") val liveRefreshSeconds: Int = 0,
    @SerializedName("terminalFontSizeSp") val terminalFontSizeSp: Int = 12,
    /** Null in files before 1.1.0-rc.3, which leaves both settings alone. */
    @SerializedName("showServerTools") val showServerTools: Boolean? = null,
    @SerializedName("keepServerChecks") val keepServerChecks: Boolean? = null
)

// ---------- secrets (decrypted) ----------
data class ConfigSecretsPayload(
    @SerializedName("ssh.credentials") val sshCredentials: SshCredentialSecret? = null,
    @SerializedName("ssh.hostOverrides") val hostOverrides: Map<String, SshCredentialSecret>? = null,
    @SerializedName("fleet.dns") val dns: DnsSecret? = null,
    @SerializedName("vpn") val vpn: VpnSecret? = null,
    @SerializedName("cloudReIp") val cloudReIp: CloudReIpCredentials? = null,
    @SerializedName("tailscale") val tailscale: TailscaleSecret? = null,
    @SerializedName("security") val security: SecuritySecret? = null
)

data class SshCredentialSecret(
    @SerializedName("privateKey") val privateKey: String = "",
    @SerializedName("password") val password: String = "",
    @SerializedName("keyPassphrase") val keyPassphrase: String = ""
)

data class DnsSecret(@SerializedName("cloudflareApiToken") val cloudflareApiToken: String = "")

data class VpnSecret(
    /** profile id -> full share URI (vless://, vmess://, trojan://, ss://) including credentials. */
    @SerializedName("profileUris") val profileUris: Map<String, String> = emptyMap(),
    /** Addresses of custom AdBlock lists that contain a login or token. Absent in files before 1.0.0-rc.22. */
    @SerializedName("adBlockListUrls") val adBlockListUrls: List<String>? = null
)

data class CloudReIpCredentials(
    /** OCI account key -> PEM API private key. */
    @SerializedName("ociPrivateKeys") val ociPrivateKeys: Map<String, String> = emptyMap(),
    @SerializedName("gcpServiceAccountJson") val gcpServiceAccountJson: String = ""
)

data class TailscaleSecret(
    @SerializedName("oauthClientSecret") val oauthClientSecret: String = "",
    @SerializedName("apiKey") val apiKey: String = ""
)

data class SecuritySecret(
    /** PBKDF2 PIN hash material exactly as stored; absent = default PIN. */
    @SerializedName("pinHash") val pinHash: String = "",
    @SerializedName("pinSalt") val pinSalt: String = "",
    @SerializedName("pinLength") val pinLength: Int = 0
)
