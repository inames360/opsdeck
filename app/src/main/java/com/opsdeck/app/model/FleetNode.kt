package com.opsdeck.app.model

import androidx.compose.runtime.Immutable

@Immutable
data class NodeResources(
    val load: Double = -1.0,
    val memoryAvailableMb: Int = -1,
    val diskFree: String = "--",
    val dockerContainers: Int = 0,
    val uptime: String = "--",
    val swapUsedMb: Int = -1,
    val swapTotalMb: Int = -1,
    val failedServicesCount: Int = 0,
    val failedSshLogins: Int = 0,
    val rebootRequired: Boolean = false,
    // Live-sampled metrics (-1 = not reported by this host, e.g. no thermal sensors on a cloud VM)
    val cpuPercent: Double = -1.0,
    val cpuCores: Int = -1,
    val memoryTotalMb: Int = -1,
    val diskUsedPercent: Int = -1,
    val temperatureC: Double = -1.0,
    val netRxBytesPerSec: Long = -1L,
    val netTxBytesPerSec: Long = -1L,
    val probedAtMs: Long = 0L,
    val ufwStatus: String = "Inactive",
    val ufwRules: List<String> = emptyList()
) {
    /** Used memory as 0..1, or null when total/available memory is unknown. */
    val memoryUsedFraction: Float?
        get() = if (memoryTotalMb > 0 && memoryAvailableMb >= 0) {
            ((memoryTotalMb - memoryAvailableMb).toFloat() / memoryTotalMb).coerceIn(0f, 1f)
        } else null

    /** CPU busy as 0..1: measured CPU% when available, else 1-minute load per core. */
    val cpuFraction: Float?
        get() = when {
            cpuPercent >= 0 -> (cpuPercent / 100.0).toFloat().coerceIn(0f, 1f)
            load >= 0 && cpuCores > 0 -> (load / cpuCores).toFloat().coerceIn(0f, 1f)
            else -> null
        }

    val diskUsedFraction: Float?
        get() = if (diskUsedPercent in 0..100) diskUsedPercent / 100f else null
}

@Immutable
data class NodeNetworkSpeed(
    val uploadSpeedMbS: Double = 0.0,
    val downloadSpeedMbS: Double = 0.0,
    val pingMs: Int = -1,
    val hopCount: Int = -1,
    val vpnStatus: String = "Unverified",
    val proxyMode: String = "Unverified",
    val lastMeasuredRoute: String = "Auto"
)

@Immutable
data class DockerContainer(
    val id: String,
    val name: String,
    val image: String,
    val status: String,
    val ports: String,
    val cpuUsage: String,
    val memUsage: String
)

@Immutable
data class NodeService(
    val name: String,
    val category: String,
    val status: String,
    val port: Int,
    val details: String
)

@Immutable
data class CloudflareDnsInfo(
    val status: String,
    val record: String,
    val dnsIp: String = "",
    val proxied: Boolean = false,
    val ttl: Int = 1
) {
    val isVerifiedMatch: Boolean
        get() = status.equals("match", ignoreCase = true)

    val isMismatch: Boolean
        get() = status.startsWith("mismatch", ignoreCase = true)

    /** The record points elsewhere or does not exist. Without a record name there is nothing to be wrong. */
    val isWrong: Boolean
        get() = isMismatch || (record.isNotBlank() && status.contains("missing", ignoreCase = true))
}

@Immutable
data class OciCloudInfo(
    val shape: String = "",
    val availabilityDomain: String = "",
    val bandwidthGbps: Double = -1.0,
    val freeTier: Boolean = false
) {
    val isOci: Boolean
        get() = shape.isNotBlank() || availabilityDomain.isNotBlank()
}

@Immutable
data class FleetNode(
    val hostname: String,
    val tailscaleIp: String = "",
    val publicIp: String = "",
    val oraclePrivateIp: String = "",
    val region: String = "custom-region",
    val architecture: String = "x86_64",
    val kernel: String = "Linux",
    val roles: List<String> = emptyList(),
    val sshPort: Int = com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshPort,
    val sshUser: String = com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshUser,
    val resources: NodeResources = NodeResources(),
    val networkSpeed: NodeNetworkSpeed = NodeNetworkSpeed(),
    val containers: List<DockerContainer> = emptyList(),
    val services: List<NodeService> = emptyList(),
    val cloudflareDns: CloudflareDnsInfo = CloudflareDnsInfo("match", "", ""),
    val status: String = "unprobed",
    val provider: String = "custom",
    val ociCloudInfo: OciCloudInfo = OciCloudInfo(),
    val sshAuthMode: String = HostSshAuthMode.GLOBAL_DEFAULT.storageKey,
    val notes: String = "",
    /** Wake-on-LAN MAC address for nodes that can be powered off; blank when unknown. */
    val wakeOnLanMac: String = "",
    /** Never changes, also when the name does. Blank only until the node is saved, see [NodeIds]. */
    val id: String = ""
) {
    val regionDisplayName: String
        get() = com.opsdeck.app.config.AppCatalog.current.regionRules.regions.firstOrNull { it.code == region }?.displayName?.takeIf { it.isNotBlank() } ?: region

    val regionShortCode: String
        get() = com.opsdeck.app.config.AppCatalog.current.regionRules.regions.firstOrNull { it.code == region }?.shortCode?.takeIf { it.isNotBlank() }
            ?: region.take(2).uppercase()

    val formattedSshCommand: String
        get() {
            val targetHost = if (SshRuntimeContext.routingMode == "public" && publicIp.isNotBlank()) {
                publicIp
            } else {
                tailscaleIp.ifBlank { publicIp }
            }
            return "ssh -p $sshPort $sshUser@$targetHost"
        }
}

@Immutable
data class FleetKpi(
    val totalNodes: Int = 0,
    val onlineNodes: Int = 0,
    val totalAvailableMemoryGb: Double = 0.0,
    val activeProxyEdges: Int = 0,
    val dnsMatches: Int = 0,
    val averageCpuLoad: Double = 0.0
)

/**
 * Per-host SSH authentication mode for custom servers.
 * Secrets (password / private key / passphrase) are NEVER stored in FleetNode JSON;
 * they live exclusively in [SecurityPreferences] (EncryptedSharedPreferences).
 */
enum class HostSshAuthMode(val storageKey: String, val label: String) {
    GLOBAL_DEFAULT("global", "Global"),
    PASSWORD_ONLY("password", "Password"),
    KEY_ONLY("key", "SSH Key"),
    KEY_AND_PASSWORD("key_and_password", "Key + PW");

    companion object {
        fun fromKey(raw: String?): HostSshAuthMode =
            entries.find { it.storageKey.equals(raw?.trim(), ignoreCase = true) } ?: GLOBAL_DEFAULT
    }
}

@Immutable
data class HostSshOverride(
    val authMode: HostSshAuthMode = HostSshAuthMode.GLOBAL_DEFAULT,
    val password: String = "",
    val privateKey: String = "",
    val keyPassphrase: String = ""
) {
    val hasCustomAuth: Boolean
        get() = authMode != HostSshAuthMode.GLOBAL_DEFAULT && (password.isNotEmpty() || privateKey.isNotBlank())
}
