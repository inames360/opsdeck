package com.opsdeck.app.model

/**
 * Built-in (protected) fleet inventory. Loaded from the config catalog (first-launch seed / config import),
 * never hardcoded.
 */
object FleetInventory {
    val INITIAL_NODES: List<FleetNode> get() = com.opsdeck.app.config.AppCatalog.current.baseNodes

    val BASE_HOSTNAME_KEYS: Set<String> get() = com.opsdeck.app.config.AppCatalog.current.baseHostnameKeys

    fun exportFleetJson(nodes: List<FleetNode>): String =
        FleetDataRepository.gson.toJson(nodes)

    fun importFleetJson(rawJson: String): Result<List<FleetNode>> = runCatching {
        val type = object : com.google.gson.reflect.TypeToken<List<FleetNode>>() {}.type
        val parsed: List<FleetNode> = try {
            FleetDataRepository.gson.fromJson<List<FleetNode>?>(rawJson, type)
        } catch (e: com.google.gson.JsonParseException) {
            throw IllegalArgumentException("This is not a node list. For a full OpsDeck export use \"Import from a file\"", e)
        } ?: throw IllegalArgumentException("Fleet JSON was empty")
        val valid = parsed.mapNotNull { raw ->
            @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
            if (raw == null || raw.hostname.isNullOrBlank()) null
            else FleetDataRepository.sanitizeDecodedNode(
                raw.copy(
                    hostname = raw.hostname.trim(),
                    tailscaleIp = (raw.tailscaleIp ?: "").trim(),
                    publicIp = (raw.publicIp ?: "").trim(),
                    oraclePrivateIp = (raw.oraclePrivateIp ?: "").trim(),
                    region = (raw.region ?: "custom-region").ifBlank { "custom-region" },
                    architecture = (raw.architecture ?: "x86_64").ifBlank { "x86_64" },
                    kernel = (raw.kernel ?: "Linux").ifBlank { "Linux" },
                    roles = (raw.roles ?: emptyList()).filter { !it.isNullOrBlank() },
                    sshPort = if (raw.sshPort in 1..65535) raw.sshPort else 22,
                    sshUser = (raw.sshUser ?: "").ifBlank { com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshUser.ifBlank { "root" } },
                    resources = raw.resources ?: NodeResources(),
                    networkSpeed = raw.networkSpeed ?: NodeNetworkSpeed(),
                    containers = raw.containers ?: emptyList(),
                    services = raw.services ?: emptyList(),
                    cloudflareDns = raw.cloudflareDns ?: CloudflareDnsInfo("unverified", "", ""),
                    status = (raw.status ?: "unprobed").ifBlank { "unprobed" },
                    provider = (raw.provider ?: "custom").ifBlank { "custom" },
                    ociCloudInfo = raw.ociCloudInfo ?: OciCloudInfo(),
                    sshAuthMode = (raw.sshAuthMode ?: HostSshAuthMode.GLOBAL_DEFAULT.storageKey).ifBlank { HostSshAuthMode.GLOBAL_DEFAULT.storageKey },
                    notes = raw.notes ?: "",
                    // Gson leaves fields absent from older exports null; copy() would throw on them
                    wakeOnLanMac = (raw.wakeOnLanMac as String?) ?: "",
                    id = (raw.id as String?) ?: ""
                )
            )
        }
        if (valid.isEmpty()) throw IllegalArgumentException("No valid fleet nodes found in JSON")
        // Duplicate hostnames would crash keyed LazyColumns (FleetScreen / NodePicker); keep the last entry
        valid.asReversed().distinctBy { it.hostname.lowercase() }.asReversed()
    }
}
