package com.opsdeck.app.vpn

import com.opsdeck.app.model.Base64Compat
import com.opsdeck.app.model.HttpTransport
import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Multi-protocol VPN subscription & bulk URI importer supporting:
 * - Plain-text single or multi-line `vless://`, `vmess://`, `trojan://`, `ss://` lists
 * - Standard Base64-encoded Xray/v2ray subscription payloads
 * - Remote HTTP/HTTPS subscription URLs with 1 MB safety cap
 */
object VpnSubscriptionImporter {
    private val WHITESPACE_REGEX = Regex("\\s+")

    private const val TAG = "VpnSubImport"
    private const val MAX_BODY_BYTES = 1_048_576 // 1 MB safety cap
    internal const val MAX_IMPORT_PROFILES = 200
    private val SUPPORTED_PREFIXES = listOf("vless://", "vmess://", "trojan://", "ss://")

    fun parseSubscriptionPayload(rawPayload: String): List<VpnProfile> {
        val trimmed = rawPayload.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) return emptyList()

        val directLines = extractValidUris(trimmed)
        val uris = if (directLines.isNotEmpty()) {
            directLines
        } else {
            val decoded = runCatching { Base64Compat.decodeToString(trimmed.replace(WHITESPACE_REGEX, "")) }.getOrDefault("")
            extractValidUris(decoded)
        }

        val seenKeys = HashSet<String>()
        val result = ArrayList<VpnProfile>(minOf(uris.size, MAX_IMPORT_PROFILES))
        for (uri in uris) {
            if (result.size >= MAX_IMPORT_PROFILES) break
            val parsed = XrayConfigBuilder.parseProxyUri(uri) ?: continue
            val canonicalKey = canonicalProfileKey(parsed)
            if (!seenKeys.add(canonicalKey)) continue
            val displayName = parsed.remark.ifBlank { "${parsed.address}:${parsed.port}" }
            val draft = VpnProfile(
                id = UUID.randomUUID().toString(),
                name = displayName,
                vlessUri = uri
            )
            result.add(draft.copy(countryCode = VpnServerSwitchEngine.countryCodeToSave(draft)))
        }
        return result
    }

    /**
     * Canonical deduplication identity including SNI/Host/path/serviceName/flow while ignoring volatile
     * `#remark` fragments so subscription refreshes never duplicate existing servers or drop CDN siblings.
     */
    fun canonicalProfileKey(rawUri: String): String {
        val parsed = XrayConfigBuilder.parseProxyUri(rawUri)
        return if (parsed != null) canonicalProfileKey(parsed) else rawUri.substringBefore('#').trim()
    }

    internal fun canonicalProfileKey(parsed: ParsedVlessConfig): String = listOf(
        parsed.protocol.lowercase(),
        parsed.address.trim().lowercase(),
        parsed.port.toString(),
        parsed.uuid.trim(),
        parsed.network.lowercase(),
        parsed.security.lowercase(),
        parsed.sni.trim().lowercase(),
        parsed.hostHeader.trim().lowercase(),
        parsed.path.trim(),
        parsed.serviceName.trim(),
        parsed.flow.trim().lowercase()
    ).joinToString("|")

    data class ImportMerge(val profiles: List<VpnProfile>, val added: List<VpnProfile>, val updatedIds: Set<String>)

    /**
     * Adds new servers and repairs saved ones: a server that is already saved but whose keys or options changed
     * (rotated REALITY key, new cipher...) gets the new link and keeps its id, name and the user's own settings.
     * A different browser fingerprint alone is the user's edit, not a change of the server.
     */
    fun mergeImported(existing: List<VpnProfile>, imported: List<VpnProfile>): ImportMerge {
        val merged = existing.toMutableList()
        val indexByKey = HashMap<String, Int>()
        existing.forEachIndexed { i, p -> indexByKey.putIfAbsent(canonicalProfileKey(p.vlessUri), i) }
        val added = ArrayList<VpnProfile>()
        val updatedIds = LinkedHashSet<String>()
        fun serverSide(uri: String) = XrayConfigBuilder.parseProxyUri(uri)?.copy(remark = "", fingerprint = "")
        imported.forEach { incoming ->
            val index = indexByKey[canonicalProfileKey(incoming.vlessUri)]
            if (index == null) {
                added += incoming
            } else if (serverSide(merged[index].vlessUri) != serverSide(incoming.vlessUri)) {
                merged[index] = merged[index].copy(vlessUri = incoming.vlessUri, lastRealDelayMs = -1L, lastDelayCheckedAtMs = 0L)
                updatedIds += merged[index].id
            }
        }
        return ImportMerge(merged + added, added, updatedIds)
    }

    private fun extractValidUris(text: String): List<String> =
        text.lines()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() && SUPPORTED_PREFIXES.any { prefix -> line.startsWith(prefix, ignoreCase = true) }
            }

    suspend fun fetchSubscriptionUrl(rawUrl: String): Result<List<VpnProfile>> = withContext(Dispatchers.IO) {
        val cleanUrl = rawUrl.trim()
        // The app blocks unencrypted traffic, and a subscription link contains the servers' credentials
        if (!cleanUrl.startsWith("https://", ignoreCase = true)) {
            return@withContext Result.failure(IllegalArgumentException("Subscription URL must start with https://"))
        }
        try {
            val resp = HttpTransport.executeSuspend(
                method = "GET",
                url = cleanUrl,
                headers = mapOf("User-Agent" to "v2rayNG/1.10"),
                connectTimeoutMs = 10_000,
                readTimeoutMs = 15_000,
                maxResponseBytes = MAX_BODY_BYTES
            )
            if (!resp.isSuccessful) {
                val msg = "HTTP ${resp.code} from subscription server"
                SafeLog.w(TAG, msg)
                return@withContext Result.failure(IllegalStateException(msg))
            }
            val profiles = parseSubscriptionPayload(resp.body)
            if (profiles.isEmpty()) {
                Result.failure(IllegalStateException("No valid vless/vmess/trojan/ss links found in subscription"))
            } else {
                SafeLog.i(TAG, "Fetched ${profiles.size} profile(s) from subscription URL")
                Result.success(profiles)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w(TAG, "fetchSubscriptionUrl", e)
            Result.failure(e)
        }
    }
}

/**
 * Adds the servers found on nodes ([uriByHost]: node name to share link). A server that is already saved is linked to
 * its node instead of added twice.
 */
fun VpnSettings.withNodeServers(uriByHost: Map<String, String>): VpnSettings {
    var servers = profiles
    uriByHost.forEach { (host, uri) ->
        val found = VpnSubscriptionImporter.parseSubscriptionPayload(uri).firstOrNull() ?: return@forEach
        val key = VpnSubscriptionImporter.canonicalProfileKey(found.vlessUri)
        val known = servers.find { VpnSubscriptionImporter.canonicalProfileKey(it.vlessUri) == key }
        // Also for a known server: the node's own link has the current REALITY key
        servers = VpnSubscriptionImporter.mergeImported(servers, listOf(found.copy(nodeHostname = host))).profiles
        if (known != null && known.nodeHostname.isBlank()) servers = servers.map { if (it.id == known.id) it.copy(nodeHostname = host) else it }
    }
    return if (servers == profiles) this else copy(profiles = servers, activeProfileId = activeProfileId ?: servers.first().id)
}
