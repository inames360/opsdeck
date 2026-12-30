package com.opsdeck.app.config

import android.content.Context
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeIds
import com.opsdeck.app.model.SafeLog
import com.google.gson.annotations.SerializedName

/**
 * App-level configuration that used to be hardcoded (built-in inventory, AI gateway targets, region rules,
 * port-forward presets, GCP node mapping, DNS domain).
 * Persisted in the secure preferences under `catalog_*` keys and populated by a config import (first-launch seed,
 * user import, or "Reset to built-in data").
 */
data class AppCatalogData(
    val nodes: NodesSectionData = NodesSectionData(),
    val dnsDomain: String = "",
    val aiGateway: AiGatewaySectionData = AiGatewaySectionData(),
    val portForward: PortForwardSectionData = PortForwardSectionData(),
    val regionRules: RegionRulesSectionData = RegionRulesSectionData(),
    val gcp: GcpNodeMapping = GcpNodeMapping()
) {
    /** Built-in (protected) fleet nodes. */
    val baseNodes: List<FleetNode> by lazy {
        NodeIds.forCatalog(nodes.items.filter { it.builtIn && it.hostname.isNotBlank() }.map { item ->
            val dns = DnsRecordItem(hostname = item.hostname, status = "match")
            SectionMappers.itemToNode(item, dns = null, existing = null).copy(
                cloudflareDns = baseDns[item.hostname.lowercase()]?.let { r ->
                    com.opsdeck.app.model.CloudflareDnsInfo(r.status, r.record, r.dnsIp, r.proxied, r.ttl)
                } ?: com.opsdeck.app.model.CloudflareDnsInfo(dns.status, "", "")
            )
        })
    }

    /** DNS records of built-in nodes, kept with the catalog so the base inventory is complete on its own. */
    @Transient
    var baseDns: Map<String, DnsRecordItem> = emptyMap()
        internal set

    val baseHostnameKeys: Set<String> by lazy { baseNodes.map { it.hostname.lowercase() }.toSet() }
}

data class GcpNodeMapping(
    @SerializedName("nodeHostnames") val nodeHostnames: List<String> = emptyList(),
    @SerializedName("nodeRegions") val nodeRegions: List<String> = emptyList()
)

/** Built-in node list + their DNS records as stored under [AppCatalog.KEY_FLEET]. */
data class CatalogFleet(
    @SerializedName("nodes") val nodes: NodesSectionData = NodesSectionData(),
    @SerializedName("dnsRecords") val dnsRecords: List<DnsRecordItem> = emptyList()
)

object AppCatalog {
    const val KEY_FLEET = "catalog_fleet_json"
    const val KEY_DNS_DOMAIN = "catalog_dns_domain"
    const val KEY_AI_GATEWAY = "catalog_ai_gateway_json"
    const val KEY_PORT_FORWARD = "catalog_port_forward_json"
    const val KEY_REGION_RULES = "catalog_region_rules_json"
    const val KEY_GCP = "catalog_gcp_json"
    val ALL_KEYS = listOf(
        KEY_FLEET, KEY_DNS_DOMAIN, KEY_AI_GATEWAY, KEY_PORT_FORWARD, KEY_REGION_RULES,
        KEY_GCP
    )

    /**
     * Fallback used when nothing has been stored yet (and in JVM unit tests, which have no Context).
     * Replaceable so tests can install a fixture catalog.
     */
    @Volatile
    var fallbackProvider: () -> AppCatalogData = {
        // JVM unit tests (no Context) point this at a sample config file; on a device it is never set.
        System.getProperty(TEST_CATALOG_PROPERTY)?.let { path ->
            runCatching { fromConfigJson(java.io.File(path).readText()) }.getOrNull()
        } ?: AppCatalogData()
    }

    const val TEST_CATALOG_PROPERTY = "opsdeck.testCatalogSeed"

    /** Builds the catalog a config document would produce when imported (without touching storage). */
    fun fromConfigJson(raw: String): AppCatalogData {
        val env = ConfigParser.parse(raw, verifyChecksum = false).envelope.let { ConfigMigrations.migrate(it).envelope }
        val gson = ConfigJson.compact
        fun <T> data(section: ConfigSection, type: Class<T>): T? =
            env.sectionData(section.key)?.let { runCatching { gson.fromJson(it, type) }.getOrNull() }
        val nodes = data(ConfigSection.FLEET_NODES, NodesSectionData::class.java) ?: NodesSectionData()
        val builtIn = nodes.items.filter { it.builtIn }
        val dns = data(ConfigSection.FLEET_DNS, DnsSectionData::class.java) ?: DnsSectionData()
        val cloud = data(ConfigSection.CLOUD_RE_IP, CloudReIpConfigData::class.java)
        val builtInHosts = builtIn.map { it.hostname.lowercase() }.toSet()
        return AppCatalogData(
            nodes = nodes.copy(items = builtIn),
            dnsDomain = dns.domain,
            aiGateway = data(ConfigSection.AI_GATEWAY, AiGatewaySectionData::class.java) ?: AiGatewaySectionData(),
            portForward = data(ConfigSection.PORT_FORWARD_PRESETS, PortForwardSectionData::class.java) ?: PortForwardSectionData(),
            regionRules = data(ConfigSection.REGION_RULES, RegionRulesSectionData::class.java) ?: RegionRulesSectionData(),
            gcp = GcpNodeMapping(cloud?.gcp?.nodeHostnames ?: emptyList(), cloud?.gcp?.nodeRegions ?: emptyList())
        ).also { c -> c.baseDns = dns.records.filter { it.hostname.lowercase() in builtInHosts }.associateBy { it.hostname.lowercase() } }
    }

    @Volatile
    private var loaded: AppCatalogData? = null

    /** The catalog in effect. Never blocks on I/O after the first [load]; never throws. */
    val current: AppCatalogData
        get() = loaded ?: synchronized(this) {
            loaded ?: (appContextRef?.let { readFrom(it) } ?: fallbackProvider()).also { loaded = it }
        }

    @Volatile
    private var appContextRef: Context? = null

    internal fun appContextOrNull(): Context? = appContextRef

    /** Called once per process by [AppContainer]; loading is lazy. */
    fun attach(context: Context) {
        appContextRef = context.applicationContext ?: context
    }

    /** Re-reads the stored catalog (after an import). */
    fun reload(context: Context) {
        attach(context)
        synchronized(this) { loaded = readFrom(context) }
        _revision.value = _revision.value + 1
        // Its nodes are part of the list, and an import also wrote the nodes of the user
        AppContainer.get(context).fleetStore.reload()
    }

    private val _revision = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /** Bumped on every reload, so UI caches that derive values from the catalog (region labels, filters) refresh. */
    val revision: kotlinx.coroutines.flow.StateFlow<Long> = _revision

    /** Region short codes in display order: triage order first, then any other configured region. */
    fun regionOrder(): List<String> {
        val rules = current.regionRules
        return (rules.triageOrder + rules.regions.map { it.shortCode })
            .map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct()
    }

    /** Test hook: forget anything cached so the next access re-resolves. */
    fun resetForTests() {
        synchronized(this) {
            loaded = null
            appContextRef = null
        }
    }

    private fun readFrom(context: Context): AppCatalogData {
        val fallback by lazy { fallbackProvider() }
        return try {
            val prefs = AppContainer.get(context).securityPreferences
            fun <T> part(key: String, type: Class<T>, pick: (AppCatalogData) -> T): T {
                val raw = prefs.getConfigValue(key)
                if (raw.isNullOrBlank()) return pick(fallback)
                return runCatching { ConfigJson.compact.fromJson(raw, type) }.getOrNull() ?: pick(fallback)
            }
            val fleetRaw = prefs.getConfigValue(KEY_FLEET)
            val fleet: CatalogFleet = fleetRaw?.takeIf { it.isNotBlank() }
                ?.let { runCatching { ConfigJson.compact.fromJson(it, CatalogFleet::class.java) }.getOrNull() }
                ?: CatalogFleet(fallback.nodes, fallback.baseDns.values.toList())
            AppCatalogData(
                nodes = fleet.nodes,
                dnsDomain = prefs.getConfigValue(KEY_DNS_DOMAIN) ?: fallback.dnsDomain,
                aiGateway = part(KEY_AI_GATEWAY, AiGatewaySectionData::class.java) { it.aiGateway },
                portForward = part(KEY_PORT_FORWARD, PortForwardSectionData::class.java) { it.portForward },
                regionRules = part(KEY_REGION_RULES, RegionRulesSectionData::class.java) { it.regionRules },
                gcp = part(KEY_GCP, GcpNodeMapping::class.java) { it.gcp }
            ).also { data -> data.baseDns = fleet.dnsRecords.associateBy { it.hostname.lowercase() } }
        } catch (t: Throwable) {
            SafeLog.w("AppCatalog", "load failed, using fallback", t)
            fallback
        }
    }
}
