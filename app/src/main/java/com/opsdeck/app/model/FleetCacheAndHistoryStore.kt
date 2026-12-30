package com.opsdeck.app.model

import androidx.core.content.edit
import android.content.Context
import com.google.gson.reflect.TypeToken
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Persistence and sanitization store for per-host benchmark history, AI Gateway health cache,
 * and SSL certificate inventory cache, extracted from [FleetDataRepository].
 */
internal object FleetCacheAndHistoryStore {
    private val gson get() = JsonCodecs.compact
    private val BENCHMARK_HISTORY_MAP_TYPE = object : TypeToken<Map<String, List<BenchmarkRecord>>>() {}.type
    private val SSL_CERT_LIST_TYPE = object : TypeToken<List<SslCertificateInfo?>>() {}.type

    private val lock = ReentrantLock()

    @Volatile
    private var cachedAiGateway: AiGatewayStatus? = null

    @Volatile
    private var aiCachePersisted: Boolean = false

    @Volatile
    private var cachedSslCerts: List<SslCertificateInfo>? = null

    @Volatile
    private var sslCachePersisted: Boolean = false

    private fun <T : Any> T?.orDefault(default: T): T = this ?: default

    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
    internal fun sanitizeBenchmarkRecord(raw: BenchmarkRecord?): BenchmarkRecord? {
        if (raw == null) return null
        val up = if (raw.appToServerMbps.isFinite() && raw.appToServerMbps >= 0.0) raw.appToServerMbps else 0.0
        val down = if (raw.serverToAppMbps.isFinite() && raw.serverToAppMbps >= 0.0) raw.serverToAppMbps else 0.0
        return BenchmarkRecord(
            timestamp = raw.timestamp.coerceAtLeast(0L),
            appToServerMbps = up,
            serverToAppMbps = down,
            pingMs = raw.pingMs.coerceAtLeast(-1),
            hopCount = raw.hopCount.coerceAtLeast(0),
            city = ((raw.city as String?) ?: "").ifBlank { "Unknown" }
        )
    }

    fun getBenchmarkHistory(context: Context?, hostname: String?): List<BenchmarkRecord> {
        if (context == null || hostname.isNullOrBlank()) return emptyList()
        val prefs = AppContainer.get(context).securityPreferences
        val json = prefs.benchmarkHistoryJson
        val cleanHost = hostname.trim()
        val key = cleanHost.lowercase()
        return try {
            val map: Map<String?, List<BenchmarkRecord?>?> = gson.fromJson(json, BENCHMARK_HISTORY_MAP_TYPE) ?: emptyMap()
            val records = map[key]
                ?: map.entries.firstOrNull { it.key?.equals(cleanHost, ignoreCase = true) == true }?.value
                ?: emptyList()
            records.mapNotNull { sanitizeBenchmarkRecord(it) }
        } catch (e: Exception) {
            SafeLog.d("FleetCacheAndHistoryStore", "getBenchmarkHistory: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    fun getAllBenchmarkHistory(context: Context?): Map<String, List<BenchmarkRecord>> {
        if (context == null) return emptyMap()
        return try {
            val raw = gson.fromJson<Map<String?, List<BenchmarkRecord?>?>>(
                AppContainer.get(context).securityPreferences.benchmarkHistoryJson,
                BENCHMARK_HISTORY_MAP_TYPE
            ) ?: emptyMap()
            raw.entries.mapNotNull { (k, list) ->
                val hostKey = k?.trim().orEmpty()
                if (hostKey.isEmpty()) null else hostKey to list.orEmpty().mapNotNull { sanitizeBenchmarkRecord(it) }
            }.toMap()
        } catch (e: Exception) {
            SafeLog.d("FleetCacheAndHistoryStore", "getAllBenchmarkHistory: ${e.javaClass.simpleName}")
            emptyMap()
        }
    }

    fun saveBenchmarkRecord(context: Context?, hostname: String?, record: BenchmarkRecord?) {
        if (context == null || hostname.isNullOrBlank() || record == null) return
        val prefs = AppContainer.get(context).securityPreferences
        val cleanHost = hostname.trim()
        val key = cleanHost.lowercase()
        lock.withLock {
            val json = prefs.benchmarkHistoryJson
            val map = try {
                gson.fromJson<Map<String, List<BenchmarkRecord>>>(json, BENCHMARK_HISTORY_MAP_TYPE)?.toMutableMap() ?: mutableMapOf()
            } catch (e: Exception) {
                SafeLog.d("FleetCacheAndHistoryStore", "saveBenchmarkRecord: ${e.javaClass.simpleName}")
                mutableMapOf()
            }
            val legacyKeys = map.keys.filter { it != key && it.equals(cleanHost, ignoreCase = true) }
            val existingList = (map[key] ?: legacyKeys.firstNotNullOfOrNull { map[it] }).orEmpty().toMutableList()
            legacyKeys.forEach { map.remove(it) }
            existingList.add(0, record)
            if (existingList.size > 20) {
                existingList.removeAt(existingList.lastIndex)
            }
            map[key] = existingList
            prefs.benchmarkHistoryJson = gson.toJson(map)
        }
    }

    /** The speed tests of a node that was renamed. Older ones of a former node with the new name go. */
    fun renameBenchmarkHistory(context: Context, oldName: String, newName: String) =
        editBenchmarkHistory(context) { map ->
            val moved = map.keys.filter { it.trim().equals(oldName, ignoreCase = true) }.mapNotNull { map.remove(it) }.firstOrNull()
            if (moved != null) {
                map.keys.removeAll { it.trim().equals(newName, ignoreCase = true) }
                map[newName.lowercase()] = moved
            }
            moved != null
        }

    fun removeBenchmarkHistory(context: Context, hostname: String) =
        editBenchmarkHistory(context) { map -> map.keys.removeAll { it.trim().equals(hostname, ignoreCase = true) } }

    /** [edit] returns whether it changed something. */
    private fun editBenchmarkHistory(
        context: Context,
        edit: (MutableMap<String, List<BenchmarkRecord>>) -> Boolean
    ) {
        val prefs = AppContainer.get(context).securityPreferences
        lock.withLock {
            try {
                val map = gson.fromJson<Map<String, List<BenchmarkRecord>>>(prefs.benchmarkHistoryJson, BENCHMARK_HISTORY_MAP_TYPE)
                    ?.toMutableMap() ?: return
                if (edit(map)) prefs.benchmarkHistoryJson = gson.toJson(map)
            } catch (e: Exception) {
                SafeLog.w("FleetCacheAndHistoryStore", "editBenchmarkHistory", e)
            }
        }
    }

    fun saveAiGatewayCache(context: Context?, status: AiGatewayStatus?) {
        if (context == null || status == null) return
        if (aiCachePersisted && cachedAiGateway == status) return
        cachedAiGateway = status
        try {
            val json = gson.toJson(status)
            context.getSharedPreferences("ai_gateway_cache", Context.MODE_PRIVATE)
                .edit { putString("ai_status_json", json) }
            aiCachePersisted = true
        } catch (e: Exception) {
            SafeLog.w("FleetCacheAndHistoryStore", "saveAiGatewayCache", e)
        }
    }

    /** The status names the node when it cannot be reached. */
    fun renameInAiGatewayCache(context: Context, oldName: String, newName: String) {
        val status = getAiGatewayCache(context)
        fun renamed(host: String) = if (namesNode(host, oldName)) newName + host.substring(oldName.length) else host
        saveAiGatewayCache(context, status.copy(liteLlmHost = renamed(status.liteLlmHost), ollamaHost = renamed(status.ollamaHost)))
    }

    /** Afterwards the gateway counts as not checked. */
    fun removeFromAiGatewayCache(context: Context, hostname: String) {
        val status = getAiGatewayCache(context)
        if (namesNode(status.liteLlmHost, hostname) || namesNode(status.ollamaHost, hostname)) saveAiGatewayCache(context, AiGatewayStatus())
    }

    /** See [AiGatewayLabels] for what can follow the name. */
    private fun namesNode(host: String, name: String): Boolean =
        host.startsWith(name, ignoreCase = true) && host.substring(name.length).let { it.isEmpty() || it.startsWith(":") || it.startsWith(" (") }

    fun sanitizeAiGatewayStatus(raw: AiGatewayStatus?): AiGatewayStatus {
        if (raw == null) return AiGatewayStatus()
        @Suppress("SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
        val safeModels = raw.models.orDefault(emptyList()).mapNotNull { m ->
            if (m == null) return@mapNotNull null
            val id = m.id.orDefault("")
            if (id.isBlank()) null else m.copy(
                id = id,
                name = m.name.orDefault(id),
                provider = m.provider.orDefault("LiteLLM"),
                status = m.status.orDefault(HealthStatus.UNAVAILABLE)
            )
        }
        return raw.copy(
            liteLlmStatus = raw.liteLlmStatus.orDefault(HealthStatus.UNAVAILABLE),
            liteLlmHost = raw.liteLlmHost.orDefault(AiGatewayLabels.liteLlm()),
            ollamaStatus = raw.ollamaStatus.orDefault(HealthStatus.UNAVAILABLE),
            ollamaHost = raw.ollamaHost.orDefault(AiGatewayLabels.ollama()),
            models = safeModels
        )
    }

    fun sanitizeSslCertInfo(raw: SslCertificateInfo?): SslCertificateInfo? {
        val domain = raw?.domain.orDefault("").trim()
        if (raw == null || domain.isEmpty()) return null
        return raw.copy(
            domain = domain,
            issuer = raw.issuer.orDefault("Unknown")
        )
    }

    fun getAiGatewayCache(context: Context?): AiGatewayStatus {
        if (context == null) return AiGatewayStatus()
        cachedAiGateway?.let { return it }
        return try {
            val json = context.getSharedPreferences("ai_gateway_cache", Context.MODE_PRIVATE)
                .getString("ai_status_json", null) ?: return AiGatewayStatus()
            sanitizeAiGatewayStatus(gson.fromJson(json, AiGatewayStatus::class.java)).also { cachedAiGateway = it }
        } catch (e: Exception) {
            SafeLog.d("FleetCacheAndHistoryStore", "getAiGatewayCache: ${e.javaClass.simpleName}")
            AiGatewayStatus()
        }
    }

    fun saveSslCertificatesCache(context: Context?, certs: List<SslCertificateInfo>?) {
        if (context == null || certs == null) return
        if (sslCachePersisted && cachedSslCerts == certs) return
        cachedSslCerts = certs
        try {
            val json = gson.toJson(certs)
            context.getSharedPreferences("ssl_certs_cache", Context.MODE_PRIVATE)
                .edit()
                .putString("ssl_certs_json", json)
                .putInt("ssl_certs_schema", 3)
                .apply()
            sslCachePersisted = true
        } catch (e: Exception) {
            SafeLog.w("FleetCacheAndHistoryStore", "saveSslCertificatesCache", e)
        }
    }

    fun getSslCertificatesCache(context: Context?): List<SslCertificateInfo> {
        if (context == null) return emptyList()
        cachedSslCerts?.let { return it }
        return try {
            val prefs = context.getSharedPreferences("ssl_certs_cache", Context.MODE_PRIVATE)
            val json = prefs.getString("ssl_certs_json", null) ?: return emptyList()
            val schema = prefs.getInt("ssl_certs_schema", 1)
            gson.fromJson<List<SslCertificateInfo?>>(json, SSL_CERT_LIST_TYPE)
                .orEmpty()
                .mapNotNull { sanitizeSslCertInfo(it) }
                .map { if (schema >= 2) it else it.copy(isTrustedChain = true, trustWarning = null) }
                // Older versions did not note whether there was ever a website under the name of a node
                .let { if (schema >= 3) it else AiGatewayProbeEngine.markNamesWithoutWebsite(it, known = emptyList()) }
                .also { cachedSslCerts = it }
        } catch (e: Exception) {
            SafeLog.d("FleetCacheAndHistoryStore", "getSslCertificatesCache: ${e.javaClass.simpleName}")
            emptyList()
        }
    }
}
