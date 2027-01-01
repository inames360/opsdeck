package com.opsdeck.app.config

import com.opsdeck.app.model.CloudReIpSettings
import com.opsdeck.app.model.CloudflareDnsInfo
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.GcpCloudAccount
import com.opsdeck.app.model.HostSshAuthMode
import com.opsdeck.app.model.HostSshOverride
import com.opsdeck.app.model.NodeIds
import com.opsdeck.app.model.OciCloudInfo
import com.opsdeck.app.model.OciRegionAccount
import com.opsdeck.app.model.SshQuickConnectTarget
import com.opsdeck.app.model.SshSnippet
import com.opsdeck.app.model.SshSnippetStore
import com.opsdeck.app.model.TailscaleApiSettings
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.withPresentUsualRoutes
import com.google.gson.JsonObject

/**
 * Pure conversions between app models and section payloads. No Android Context, no I/O.
 * Every function is total: malformed or missing input falls back to safe defaults, never throws.
 */
object SectionMappers {

    /** Serializes with nulls so "known but null" fields stay distinguishable from unknown ones. */
    private val nullSafeGson = com.opsdeck.app.model.JsonCodecs.nullSafe

    /** VpnSettings fields that are runtime state, never part of the config. */
    val VPN_RUNTIME_SETTINGS_FIELDS = setOf("adBlockLastUpdatedMs", "placeKept")
    private val VPN_SECTION_EXCLUDED = setOf("profiles", "activeProfileId") + VPN_RUNTIME_SETTINGS_FIELDS

    // ---------- fleet ----------
    fun nodeToItem(node: FleetNode, uuid: String, builtIn: Boolean): NodeItem = NodeItem(
        uuid = uuid,
        hostname = node.hostname,
        builtIn = builtIn,
        tailscaleIp = node.tailscaleIp,
        publicIp = node.publicIp,
        privateIp = node.oraclePrivateIp,
        region = node.region,
        architecture = node.architecture,
        kernel = node.kernel,
        roles = node.roles,
        sshPort = node.sshPort.takeIf { it in 1..65535 } ?: 22,
        sshUser = node.sshUser,
        provider = node.provider,
        sshAuthMode = node.sshAuthMode,
        notes = node.notes,
        wakeOnLanMac = node.wakeOnLanMac,
        oci = NodeOciInfo(
            shape = node.ociCloudInfo.shape,
            availabilityDomain = node.ociCloudInfo.availabilityDomain,
            bandwidthGbps = node.ociCloudInfo.bandwidthGbps,
            freeTier = node.ociCloudInfo.freeTier
        )
    )

    fun nodeToDnsRecord(node: FleetNode): DnsRecordItem = DnsRecordItem(
        hostname = node.hostname,
        record = node.cloudflareDns.record,
        dnsIp = node.cloudflareDns.dnsIp,
        proxied = node.cloudflareDns.proxied,
        ttl = node.cloudflareDns.ttl,
        status = node.cloudflareDns.status
    )

    /** Builds a node from config, keeping telemetry fields of [existing] (same hostname) when present. Its ID is the `uuid`. */
    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
    fun itemToNode(item: NodeItem, dns: DnsRecordItem?, existing: FleetNode?): FleetNode {
        val base = existing ?: FleetNode(hostname = item.hostname)
        val oci = item.oci ?: NodeOciInfo()
        val dnsInfo = when {
            dns != null -> CloudflareDnsInfo(
                status = dns.status ?: "match",
                record = dns.record ?: "",
                dnsIp = dns.dnsIp ?: "",
                proxied = dns.proxied,
                ttl = dns.ttl
            )
            existing != null -> existing.cloudflareDns
            else -> CloudflareDnsInfo("missing", "", "")
        }
        return base.copy(
            hostname = item.hostname,
            tailscaleIp = item.tailscaleIp ?: "",
            publicIp = item.publicIp ?: "",
            oraclePrivateIp = item.privateIp ?: "",
            region = item.region ?: "",
            architecture = item.architecture ?: "",
            kernel = item.kernel ?: "",
            roles = (item.roles ?: emptyList()).filterNotNull(),
            sshPort = item.sshPort.takeIf { it in 1..65535 } ?: 22,
            sshUser = item.sshUser ?: "",
            provider = item.provider ?: "",
            sshAuthMode = HostSshAuthMode.fromKey(item.sshAuthMode).storageKey,
            notes = item.notes ?: "",
            wakeOnLanMac = item.wakeOnLanMac ?: "",
            cloudflareDns = dnsInfo,
            ociCloudInfo = OciCloudInfo(
                shape = oci.shape ?: "",
                availabilityDomain = oci.availabilityDomain ?: "",
                bandwidthGbps = oci.bandwidthGbps,
                freeTier = oci.freeTier
            ),
            id = NodeIds.clean(item.uuid).ifEmpty { base.id }
        )
    }

    // ---------- snippets / bookmarks ----------
    fun snippetToItem(s: SshSnippet): SnippetItem = SnippetItem(
        uuid = StableIds.forSnippet(s.id), id = s.id, name = s.name, command = s.command,
        description = s.description, isDestructive = s.isDestructive
    )

    /** Whether a command asks before it runs is judged here from the command, never taken from the file. */
    @Suppress("USELESS_ELVIS")
    fun itemToSnippet(i: SnippetItem): SshSnippet = SshSnippet(
        id = (i.id ?: "").ifBlank { i.uuid ?: "" },
        name = i.name ?: "",
        command = i.command ?: "",
        description = i.description ?: "",
        isDestructive = SshSnippetStore.looksDestructive(i.command ?: ""),
        isBuiltIn = false
    )

    fun bookmarkToItem(t: SshQuickConnectTarget, uuid: String): BookmarkItem =
        BookmarkItem(uuid = uuid, user = t.user, host = t.host, port = t.port.takeIf { it in 1..65535 } ?: 22)

    @Suppress("USELESS_ELVIS")
    fun itemToBookmark(i: BookmarkItem): SshQuickConnectTarget =
        SshQuickConnectTarget(user = i.user ?: "", host = i.host ?: "", port = i.port.takeIf { it in 1..65535 } ?: 22)

    // ---------- ssh host overrides ----------
    fun overridesToSection(overrides: Map<String, HostSshOverride>): Pair<HostOverridesSectionData, Map<String, SshCredentialSecret>> {
        val sorted = overrides.toSortedMap()
        val items = sorted.map { (host, o) -> HostOverrideItem(hostname = host, authMode = o.authMode.storageKey) }
        val secrets = sorted
            .filter { (_, o) -> o.password.isNotEmpty() || o.privateKey.isNotBlank() || o.keyPassphrase.isNotEmpty() }
            .mapValues { (_, o) -> SshCredentialSecret(privateKey = o.privateKey, password = o.password, keyPassphrase = o.keyPassphrase) }
        return HostOverridesSectionData(items) to secrets
    }

    @Suppress("USELESS_ELVIS")
    fun sectionToOverrides(
        data: HostOverridesSectionData,
        secrets: Map<String, SshCredentialSecret>?,
        existing: Map<String, HostSshOverride>
    ): Map<String, HostSshOverride> = (data.items ?: emptyList()).filterNotNull().mapNotNull { item ->
        val host = (item.hostname ?: "").trim().lowercase()
        if (host.isEmpty()) return@mapNotNull null
        val mode = HostSshAuthMode.fromKey(item.authMode)
        val secret = secrets?.get(host) ?: secrets?.get(item.hostname)
        val prior = existing[host]
        val key = secret?.takeIf { !it.privateKey.isNullOrBlank() }
        host to HostSshOverride(
            authMode = mode,
            // Without secrets in the file the device keeps its current credentials for that host
            password = secret?.password?.ifEmpty { null } ?: prior?.password ?: "",
            privateKey = key?.privateKey ?: prior?.privateKey ?: "",
            // The passphrase belongs to its key
            keyPassphrase = if (key != null) key.keyPassphrase ?: "" else prior?.keyPassphrase ?: ""
        )
    }.toMap()

    // ---------- vpn ----------
    fun vpnToSection(settings: VpnSettings): Pair<VpnSectionData, VpnSecret> {
        val tree = nullSafeGson.toJsonTree(settings).asJsonObject
        VPN_SECTION_EXCLUDED.forEach { tree.remove(it) }
        val (privateLists, publicLists) = settings.customAdBlockListUrls.partition(::hasCredentials)
        tree.add("customAdBlockListUrls", nullSafeGson.toJsonTree(publicLists))
        val profiles = settings.profiles.map { p ->
            VpnProfileItem(
                uuid = StableIds.forVpnProfile(p.id),
                id = p.id,
                name = p.name,
                nodeHostname = p.nodeHostname,
                routingModeOverride = p.routingModeOverride?.name,
                adBlockOverride = p.adBlockOverride,
                countryCode = p.countryCode,
                cdnAddressOverride = p.cdnAddressOverride,
                cdnPortOverride = p.cdnPortOverride,
                endpoint = endpointOf(p.vlessUri)
            )
        }
        val uris = settings.profiles.filter { it.vlessUri.isNotBlank() }.associate { it.id to it.vlessUri }
        return VpnSectionData(
            profiles = profiles,
            activeProfileId = settings.activeProfileId.orEmpty(),
            settings = tree
        ) to VpnSecret(uris, privateLists.ifEmpty { null })
    }

    private val CREDENTIAL_PARAMETER = Regex("[?&][^=&]*(token|key|auth|secret|pass|sig)[^=&]*=", RegexOption.IGNORE_CASE)

    /** True for a list address with a login (`user:password@`) or a token in it. */
    internal fun hasCredentials(url: String): Boolean =
        '@' in url.substringAfter("://", "").substringBefore('/').substringBefore('?') || CREDENTIAL_PARAMETER.containsMatchIn(url)

    /**
     * Rebuilds VpnSettings. Profiles whose URI is neither in [secret] nor on the device are returned in
     * [VpnImportResult.skippedProfileIds] (a profile without credentials cannot connect).
     */
    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
    fun sectionToVpn(
        data: VpnSectionData,
        secret: VpnSecret?,
        existing: VpnSettings,
        sanitize: (VpnSettings) -> VpnSettings = { it }
    ): VpnImportResult {
        val merged: JsonObject = nullSafeGson.toJsonTree(existing).asJsonObject
        (data.settings ?: JsonObject()).entrySet().forEach { (k, v) ->
            if (k !in VPN_SECTION_EXCLUDED) merged.add(k, v)
        }
        merged.add("profiles", com.google.gson.JsonArray())
        // Unknown enum names (newer writer) or explicit nulls decode to null fields: repair them before copy()
        val decoded = runCatching { nullSafeGson.fromJson(merged, VpnSettings::class.java) }.getOrNull()
            ?.let { runCatching { sanitize(it) }.getOrNull() } ?: existing
        val existingById = existing.profiles.associateBy { it.id }
        val skipped = mutableListOf<String>()
        val skippedNames = mutableListOf<String>()
        val profiles = (data.profiles ?: emptyList()).filterNotNull().mapNotNull { item ->
            val id = (item.id ?: "").ifBlank { item.uuid ?: "" }
            if (id.isBlank()) return@mapNotNull null
            val prior = existingById[id]
            val uri = secret?.profileUris?.get(id)?.takeIf { it.isNotBlank() } ?: prior?.vlessUri?.takeIf { it.isNotBlank() }
            if (uri == null) {
                skipped += id
                skippedNames += (item.name ?: "").ifBlank { id }
                return@mapNotNull null
            }
            VpnProfile(
                id = id,
                name = (item.name ?: "").ifBlank { id },
                vlessUri = uri,
                nodeHostname = item.nodeHostname ?: "",
                routingModeOverride = item.routingModeOverride?.let { name -> VpnRoutingMode.entries.firstOrNull { it.name == name } },
                adBlockOverride = item.adBlockOverride,
                countryCode = item.countryCode ?: "",
                lastRealDelayMs = prior?.lastRealDelayMs ?: -1L,
                lastDelayCheckedAtMs = prior?.lastDelayCheckedAtMs ?: 0L,
                cdnAddressOverride = item.cdnAddressOverride ?: "",
                cdnPortOverride = item.cdnPortOverride.coerceIn(0, 65535)
            )
        }
        // A plain file names its servers but cannot bring one back. It must not take away the ones on the phone either.
        val dedupedProfiles = if (profiles.isEmpty() && skipped.isNotEmpty()) existing.profiles
        else profiles.asReversed().distinctBy { it.id }.asReversed()
        val finalActive = (data.activeProfileId ?: "").takeIf { id -> dedupedProfiles.any { it.id == id } }
            ?: existing.activeProfileId?.takeIf { id -> dedupedProfiles.any { it.id == id } }
            ?: dedupedProfiles.firstOrNull()?.id
        val result = decoded.copy(
            profiles = dedupedProfiles,
            activeProfileId = finalActive,
            customAdBlockListUrls = (
                decoded.customAdBlockListUrls + secret?.adBlockListUrls.orEmpty() + existing.customAdBlockListUrls.filter(::hasCredentials)
                ).distinct(),
            adBlockLastUpdatedMs = existing.adBlockLastUpdatedMs,
            placeKept = existing.placeKept
        ).let { if (hasRoutesOfOlderVersion(data.settings)) it.withPresentUsualRoutes() else it }
        return VpnImportResult(result, skipped, skippedNames)
    }

    /** Which routes are the automatic ones depends on the servers, so that waits until the file's servers are in. */
    private fun hasRoutesOfOlderVersion(settings: JsonObject?): Boolean =
        settings != null && settings.has("trafficRoutes") &&
            (runCatching { settings.get("schemaVersion")?.asInt }.getOrNull() ?: VpnSettings.CURRENT_SCHEMA_VERSION) < VpnSettings.SCHEMA_PRESENT_ROUTES

    data class VpnImportResult(val settings: VpnSettings, val skippedProfileIds: List<String>, val skippedProfileNames: List<String> = skippedProfileIds)

    fun endpointOf(uri: String): String {
        val trimmed = uri.trim()
        val scheme = trimmed.substringBefore("://", "").lowercase()
        if (scheme.isEmpty()) return ""
        if (scheme == "vmess") return "vmess://"
        val afterAt = trimmed.substringAfter("://").substringAfterLast('@', "")
        val hostPort = afterAt.substringBefore('?').substringBefore('#').substringBefore('/')
        return if (hostPort.isBlank()) "$scheme://" else "$scheme://$hostPort"
    }

    // ---------- cloud re-ip ----------
    fun cloudToSection(
        settings: CloudReIpSettings,
        gcpNodeHostnames: List<String>,
        gcpNodeRegions: List<String>
    ): Pair<CloudReIpConfigData, CloudReIpCredentials> {
        val oci = settings.ociAccounts.toSortedMap().map { (key, a) ->
            OciAccountItem(
                key = key, region = a.region, tenancyOcid = a.tenancyOcid, userOcid = a.userOcid,
                fingerprint = a.fingerprint, compartmentOcid = a.compartmentOcid
            )
        }
        val g = settings.gcpAccount
        val data = CloudReIpConfigData(
            ociAccounts = oci,
            gcp = GcpItem(
                zone = g.zone, instanceName = g.instanceName, accessConfigName = g.accessConfigName,
                nodeHostnames = gcpNodeHostnames, nodeRegions = gcpNodeRegions
            )
        )
        val secret = CloudReIpCredentials(
            ociPrivateKeys = settings.ociAccounts.filterValues { it.privateKeyPem.isNotBlank() }.mapValues { it.value.privateKeyPem },
            gcpServiceAccountJson = g.serviceAccountJson
        )
        return data to secret
    }

    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
    fun sectionToCloud(data: CloudReIpConfigData, secret: CloudReIpCredentials?, existing: CloudReIpSettings): CloudReIpSettings {
        val accounts = LinkedHashMap<String, OciRegionAccount>()
        (data.ociAccounts ?: emptyList()).filterNotNull().forEach { a ->
            val key = (a.key ?: "").trim().lowercase().ifBlank { (a.region ?: "").trim().lowercase() }
            if (key.isEmpty()) return@forEach
            val pem = secret?.ociPrivateKeys?.get(key)?.takeIf { it.isNotBlank() } ?: existing.ociAccounts[key]?.privateKeyPem ?: ""
            accounts[key] = OciRegionAccount(
                region = a.region ?: "", tenancyOcid = a.tenancyOcid ?: "", userOcid = a.userOcid ?: "",
                fingerprint = a.fingerprint ?: "", privateKeyPem = pem, compartmentOcid = a.compartmentOcid ?: ""
            )
        }
        val g = data.gcp ?: GcpItem()
        val saJson = secret?.gcpServiceAccountJson?.takeIf { it.isNotBlank() } ?: existing.gcpAccount.serviceAccountJson
        return CloudReIpSettings(
            ociAccounts = accounts,
            gcpAccount = GcpCloudAccount(
                serviceAccountJson = saJson,
                zone = g.zone ?: "",
                instanceName = g.instanceName ?: "",
                accessConfigName = (g.accessConfigName ?: "").ifBlank { "External NAT" }
            )
        )
    }

    // ---------- tailscale ----------
    fun tailscaleToSection(s: TailscaleApiSettings): Pair<TailscaleSectionData, TailscaleSecret> =
        TailscaleSectionData(tailnet = s.tailnet, oauthClientId = s.oauthClientId) to
            TailscaleSecret(oauthClientSecret = s.oauthClientSecret, apiKey = s.apiKey)

    @Suppress("USELESS_ELVIS")
    fun sectionToTailscale(d: TailscaleSectionData, secret: TailscaleSecret?, existing: TailscaleApiSettings): TailscaleApiSettings =
        TailscaleApiSettings(
            tailnet = (d.tailnet ?: "").ifBlank { "-" },
            oauthClientId = d.oauthClientId ?: "",
            oauthClientSecret = secret?.oauthClientSecret?.takeIf { it.isNotBlank() } ?: existing.oauthClientSecret,
            apiKey = secret?.apiKey?.takeIf { it.isNotBlank() } ?: existing.apiKey
        )
}
