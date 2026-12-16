package com.opsdeck.app.model

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder

/**
 * Single-responsibility Cloudflare Zone DNS v4 client extracted from [FleetDataRepository].
 * Handles A-record listing, record ID lookup, PUT/POST upserts, and parallel fleet DNS verification.
 */
object CloudflareDnsClient {

    private val IPV4_REGEX = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    private fun credentials(): Pair<String, String> {
        val ctx = SshRuntimeContext.appContext ?: return Pair("", "")
        val prefs = com.opsdeck.app.model.AppContainer.get(ctx).securityPreferences
        return Pair(prefs.cloudflareApiToken, prefs.cloudflareZoneId)
    }

    /** Read-only DNS verification (never writes to Cloudflare). Safe for background workers. */
    suspend fun verifyDnsReadOnly(nodes: List<FleetNode>): List<FleetNode> =
        verifyDnsInternal(nodes, allowWrite = false)

    /** Verifies DNS records and upserts mismatched/missing A records to Cloudflare (user-initiated only). */
    suspend fun verifyAndSyncDns(nodes: List<FleetNode>): List<FleetNode> =
        verifyDnsInternal(nodes, allowWrite = true)

    private suspend fun verifyDnsInternal(nodes: List<FleetNode>, allowWrite: Boolean): List<FleetNode> = coroutineScope {
        val snapshot = fetchZoneRecordsResult()
        val cfRecordsMap = snapshot?.records
        // An incomplete zone listing (failed page / page cap) cannot prove a record is absent,
        // so absent names become "unverified" and no writes are derived from it.
        val zoneComplete = snapshot?.complete == true
        nodes.map { node ->
            async(Dispatchers.IO) {
                val recordName = node.cloudflareDns.record.trim()
                if (recordName.isEmpty()) return@async node

                val publicIsValidIp = IpAddressValidator.isValidIpv4(node.publicIp) ||
                    IpAddressValidator.isValidIpv6(node.publicIp)
                val cfIp = cfRecordsMap?.get(recordName.lowercase())
                val cfMatches = cfIp != null && (!publicIsValidIp || cfIp.equals(node.publicIp, ignoreCase = true))
                val resolved = RealNetworkProbeEngine.resolveDns(recordName)
                val isResolvedIp = resolved.isNotBlank() && resolved != recordName &&
                    (IpAddressValidator.isValidIpv4(resolved) || IpAddressValidator.isValidIpv6(resolved))

                val needsSync = zoneComplete && (
                    (cfIp == null && !isResolvedIp && publicIsValidIp) ||
                    (cfIp != null && !cfMatches && publicIsValidIp) ||
                    (cfIp == null && isResolvedIp && publicIsValidIp && !resolved.equals(node.publicIp, ignoreCase = true) && !node.cloudflareDns.proxied))
                val upserted = if (allowWrite && needsSync) {
                    upsertARecordSafe(
                        recordName = recordName,
                        ipAddress = node.publicIp,
                        proxied = node.cloudflareDns.proxied
                    )
                } else {
                    false
                }

                val effectiveDnsIp = if (upserted) node.publicIp else cfIp ?: if (isResolvedIp) resolved else node.cloudflareDns.dnsIp
                val isMatch = cfMatches || upserted ||
                    (cfIp == null && isResolvedIp && (node.cloudflareDns.proxied || resolved.equals(node.publicIp, ignoreCase = true) || node.publicIp == recordName))

                node.copy(
                    cloudflareDns = node.cloudflareDns.copy(
                        status = when {
                            isMatch -> "match"
                            cfIp != null -> "mismatch ($cfIp)"
                            isResolvedIp -> "mismatch ($resolved)"
                            cfRecordsMap == null || !zoneComplete -> "unverified"
                            else -> "missing"
                        },
                        dnsIp = effectiveDnsIp
                    )
                )
            }
        }.awaitAll()
    }

    internal fun parseDnsRecordsJson(rawJson: String?): Map<String, String> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        return try {
            val root = JsonParser.parseString(rawJson)
            if (!root.isJsonObject) return emptyMap()
            val resultArray = root.asJsonObject.get("result")
            if (resultArray == null || !resultArray.isJsonArray) return emptyMap()
            val records = mutableMapOf<String, String>()
            for (element in resultArray.asJsonArray) {
                if (!element.isJsonObject) continue
                val obj = element.asJsonObject
                val typeEl = obj.get("type")
                val recType = if (typeEl != null && typeEl.isJsonPrimitive) typeEl.asString.trim().uppercase() else ""
                if (recType.isNotEmpty() && recType != "A" && recType != "AAAA") continue
                val nameEl = obj.get("name")
                val contentEl = obj.get("content")
                val name = if (nameEl != null && nameEl.isJsonPrimitive) nameEl.asString.trim().lowercase() else ""
                val ip = if (contentEl != null && contentEl.isJsonPrimitive) contentEl.asString.trim() else ""
                if (name.isNotEmpty() && ip.isNotEmpty()) {
                    if (recType == "A" || !records.containsKey(name)) {
                        records[name] = ip
                    }
                }
            }
            records
        } catch (e: Exception) {
            SafeLog.w("CloudflareDnsClient", "parseDnsRecordsJson", e)
            emptyMap()
        }
    }

    internal fun parseTotalPages(rawJson: String?): Int {
        if (rawJson.isNullOrBlank()) return 1
        return runCatching {
            val root = JsonParser.parseString(rawJson)
            val info = root.takeIf { it.isJsonObject }?.asJsonObject?.get("result_info")?.takeIf { it.isJsonObject }?.asJsonObject
            info?.get("total_pages")?.takeIf { it.isJsonPrimitive }?.asInt?.coerceIn(1, 20) ?: 1
        }.getOrDefault(1)
    }

    /** Zone A/AAAA listing. [complete] is false when any page failed or the page cap was hit. */
    data class ZoneRecordsSnapshot(
        val records: Map<String, String>,
        val complete: Boolean
    )

    data class DnsRecordRef(val id: String, val ttl: Int, val content: String)

    /** Outcome of a by-name record lookup. [Failed] must never be treated as "absent". */
    sealed class DnsLookupResult {
        data class Found(val records: List<DnsRecordRef>) : DnsLookupResult()
        object NotFound : DnsLookupResult()
        data class Failed(val reason: String) : DnsLookupResult()
    }

    sealed class DnsUpsertResult {
        abstract val isSuccess: Boolean

        /** [duplicateCount] = extra records with the same name/type that were left untouched (not deleted). */
        data class Success(val created: Boolean, val duplicateCount: Int = 0) : DnsUpsertResult() {
            override val isSuccess: Boolean get() = true
        }

        data class Failed(val reason: String) : DnsUpsertResult() {
            override val isSuccess: Boolean get() = false
        }
    }

    internal const val MAX_ZONE_PAGES = 10

    suspend fun fetchZoneRecordsSafe(): Map<String, String> = fetchZoneRecordsResult()?.records.orEmpty()

    /** Returns null when the zone could not be read at all (no credentials, timeout, first page failed). */
    internal suspend fun fetchZoneRecordsResult(): ZoneRecordsSnapshot? = withContext(Dispatchers.IO) {
        val (token, zoneId) = credentials()
        if (token.isBlank() || zoneId.isBlank()) return@withContext null
        withTimeoutOrNull(15_000L) {
            val allRecords = mutableMapOf<String, String>()
            var page = 1
            var totalPages = 1
            var hadFailure = false
            while (page <= totalPages && page <= MAX_ZONE_PAGES) {
                try {
                    val resp = HttpTransport.executeSuspend(
                        method = "GET",
                        url = "https://api.cloudflare.com/client/v4/zones/${HttpTransport.encodePathSegment(zoneId.trim())}/dns_records?per_page=100&page=$page",
                        headers = mapOf("Authorization" to "Bearer $token"),
                        contentType = "application/json",
                        connectTimeoutMs = 3000,
                        readTimeoutMs = 3000
                    )
                    if (!resp.isSuccessful) {
                        SafeLog.w("CloudflareDnsClient", "fetchZoneRecords(page=$page) HTTP ${resp.code}: ${HttpTransport.extractJsonError(resp.body)}")
                        hadFailure = true
                        break
                    }
                    allRecords.putAll(parseDnsRecordsJson(resp.body))
                    totalPages = parseTotalPages(resp.body)
                    page++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    SafeLog.w("CloudflareDnsClient", "fetchZoneRecordsSafe(page=$page)", e)
                    hadFailure = true
                    break
                }
            }
            val hitPageCap = totalPages > MAX_ZONE_PAGES
            if (hitPageCap) {
                SafeLog.w("CloudflareDnsClient", "Zone has $totalPages pages; only $MAX_ZONE_PAGES read — listing incomplete")
            }
            if (hadFailure && allRecords.isEmpty()) null
            else ZoneRecordsSnapshot(records = allRecords, complete = !hadFailure && !hitPageCap)
        }
    }

    /** Parses a `GET dns_records?type=&name=` response into a typed lookup result. */
    internal fun parseLookupResponse(code: Int, body: String?): DnsLookupResult {
        if (code !in 200..299) {
            return DnsLookupResult.Failed("HTTP $code: ${HttpTransport.extractJsonError(body.orEmpty())}")
        }
        return try {
            val root = JsonParser.parseString(body.orEmpty())
            if (!root.isJsonObject) return DnsLookupResult.Failed("Non-JSON lookup response")
            val obj = root.asJsonObject
            val successEl = obj.get("success")
            if (successEl != null && successEl.isJsonPrimitive && !successEl.asBoolean) {
                return DnsLookupResult.Failed("API error: ${HttpTransport.extractJsonError(body.orEmpty())}")
            }
            val resultArr = obj.get("result")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: return DnsLookupResult.Failed("Lookup response missing result array")
            val refs = resultArr.mapNotNull { el ->
                val rec = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val id = rec.get("id")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                if (id.isBlank()) return@mapNotNull null
                val ttl = rec.get("ttl")?.takeIf { it.isJsonPrimitive }
                    ?.let { runCatching { it.asInt }.getOrNull() }?.coerceAtLeast(1) ?: 1
                val content = rec.get("content")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                DnsRecordRef(id, ttl, content)
            }
            if (refs.isEmpty()) DnsLookupResult.NotFound else DnsLookupResult.Found(refs)
        } catch (e: Exception) {
            DnsLookupResult.Failed("Malformed lookup response: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Validates both HTTP status and Cloudflare JSON `"success"` flag on PUT/POST upsert responses. */
    internal fun parseUpsertResponse(
        code: Int,
        body: String?,
        created: Boolean,
        duplicateCount: Int
    ): DnsUpsertResult {
        if (code !in 200..299) {
            return DnsUpsertResult.Failed("HTTP $code: ${HttpTransport.extractJsonError(body.orEmpty())}")
        }
        val raw = body.orEmpty()
        if (raw.isNotBlank()) {
            val successFlag = runCatching {
                JsonParser.parseString(raw).takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("success")?.takeIf { it.isJsonPrimitive }?.asBoolean
            }.getOrNull()
            if (successFlag == false) {
                return DnsUpsertResult.Failed("API error: ${HttpTransport.extractJsonError(raw)}")
            }
        }
        return DnsUpsertResult.Success(created = created, duplicateCount = duplicateCount)
    }

    private suspend fun lookupExistingRecords(
        zoneId: String,
        token: String,
        recordName: String,
        recordType: String
    ): DnsLookupResult = withContext(Dispatchers.IO) {
        try {
            val encodedName = URLEncoder.encode(recordName.trim(), "UTF-8")
            val resp = HttpTransport.executeSuspend(
                method = "GET",
                url = "https://api.cloudflare.com/client/v4/zones/${HttpTransport.encodePathSegment(zoneId.trim())}/dns_records?type=$recordType&name=$encodedName",
                headers = mapOf("Authorization" to "Bearer $token"),
                contentType = "application/json",
                connectTimeoutMs = 5_000,
                readTimeoutMs = 6_000
            )
            parseLookupResponse(resp.code, resp.body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w("CloudflareDnsClient", "lookupExistingRecords", e)
            DnsLookupResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Boolean-compatible wrapper around [upsertARecord]. */
    suspend fun upsertARecordSafe(
        recordName: String,
        ipAddress: String,
        proxied: Boolean
    ): Boolean = upsertARecord(recordName, ipAddress, proxied).isSuccess

    /**
     * Creates or updates the A/AAAA record for [recordName]. Never creates a record when the lookup
     * failed (that would duplicate an existing record). When several records share the name, only the
     * first is updated and the extras are reported via [DnsUpsertResult.Success.duplicateCount].
     */
    suspend fun upsertARecord(
        recordName: String,
        ipAddress: String,
        proxied: Boolean
    ): DnsUpsertResult = withContext(Dispatchers.IO) {
        val (token, zoneId) = credentials()
        if (token.isBlank() || zoneId.isBlank()) {
            return@withContext DnsUpsertResult.Failed("Cloudflare API token or zone ID not configured")
        }
        val cleanRecord = recordName.trim()
        if (cleanRecord.isBlank()) {
            return@withContext DnsUpsertResult.Failed("DNS record name is blank")
        }
        val cleanIp = ipAddress.trim()
        val isIpv6 = IpAddressValidator.isValidIpv6(cleanIp)
        if (!isIpv6 && !IpAddressValidator.isValidIpv4(cleanIp)) {
            return@withContext DnsUpsertResult.Failed("Invalid IP address for DNS record: '$cleanIp'")
        }
        val recordType = if (isIpv6) "AAAA" else "A"
        withTimeoutOrNull(15_000L) {
            val existing = when (val lookup = lookupExistingRecords(zoneId, token, recordName, recordType)) {
                is DnsLookupResult.Failed -> {
                    SafeLog.w("CloudflareDnsClient", "upsert $recordName aborted: lookup failed (${lookup.reason})")
                    return@withTimeoutOrNull DnsUpsertResult.Failed(
                        "Could not check existing $recordType record (${lookup.reason}); not creating to avoid a duplicate."
                    )
                }
                DnsLookupResult.NotFound -> null
                is DnsLookupResult.Found -> lookup.records
            }
            val target = existing?.firstOrNull()
            val existingCount = existing?.size ?: 0
            val duplicateCount = existingCount - 1
            if (duplicateCount > 0) {
                SafeLog.w(
                    "CloudflareDnsClient",
                    "$recordName has $existingCount $recordType records; updating the first only, $duplicateCount duplicate(s) left untouched"
                )
            }
            try {
                val endpoint = if (target != null) {
                    "https://api.cloudflare.com/client/v4/zones/${HttpTransport.encodePathSegment(zoneId.trim())}/dns_records/${HttpTransport.encodePathSegment(target.id)}"
                } else {
                    "https://api.cloudflare.com/client/v4/zones/${HttpTransport.encodePathSegment(zoneId.trim())}/dns_records"
                }
                val payloadObj = JsonObject().apply {
                    addProperty("type", recordType)
                    addProperty("name", recordName.trim())
                    addProperty("content", cleanIp)
                    addProperty("ttl", target?.ttl ?: 1)
                    addProperty("proxied", proxied)
                }
                val payload = FleetDataRepository.gson.toJson(payloadObj)
                val resp = HttpTransport.executeSuspend(
                    method = if (target != null) "PUT" else "POST",
                    url = endpoint,
                    headers = mapOf("Authorization" to "Bearer $token"),
                    body = payload.toByteArray(Charsets.UTF_8),
                    contentType = "application/json",
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 6_000
                )
                parseUpsertResponse(resp.code, resp.body, created = target == null, duplicateCount = duplicateCount.coerceAtLeast(0)).also { res ->
                    if (res is DnsUpsertResult.Failed) {
                        SafeLog.w("CloudflareDnsClient", "upsert $recordName failed: ${res.reason}")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.w("CloudflareDnsClient", "upsertARecord", e)
                DnsUpsertResult.Failed(e.message ?: e.javaClass.simpleName)
            }
        } ?: DnsUpsertResult.Failed("Timed out talking to Cloudflare (the change may or may not have been applied)")
    }
}
