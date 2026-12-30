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
import java.util.concurrent.atomic.AtomicReference

/**
 * Single-responsibility Cloudflare Zone DNS v4 client extracted from [FleetDataRepository].
 * Handles A-record listing, record ID lookup, PATCH/POST upserts, and parallel fleet DNS verification.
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

    /**
     * Verifies DNS records and upserts mismatched/missing A records to Cloudflare (user-initiated only).
     * [onProblem] gets the first reason why a record could not be read or corrected. [allNodes] are the nodes of the app
     * when only some are checked: a name that belongs to another one too is not changed.
     */
    suspend fun verifyAndSyncDns(nodes: List<FleetNode>, allNodes: List<FleetNode> = nodes, onProblem: (String) -> Unit = {}): List<FleetNode> =
        verifyDnsInternal(nodes, allowWrite = true, allNodes = allNodes, onProblem = onProblem)

    /** DNS names of several nodes with different addresses. Correcting such a record would take it from the other node. */
    internal fun sharedRecordNames(nodes: List<FleetNode>): Set<String> = nodes
        .filter { it.cloudflareDns.record.isNotBlank() && it.publicIp.isNotBlank() }
        .groupBy({ it.cloudflareDns.record.trim().lowercase() }, { it.publicIp.trim().lowercase() })
        .filterValues { it.distinct().size > 1 }
        .keys

    private suspend fun verifyDnsInternal(
        nodes: List<FleetNode>,
        allowWrite: Boolean,
        allNodes: List<FleetNode> = nodes,
        onProblem: (String) -> Unit = {}
    ): List<FleetNode> = coroutineScope {
        val problem = AtomicReference<String?>(null)
        val snapshot = fetchZoneRecordsResult { problem.compareAndSet(null, it) }
        val sharedNames = sharedRecordNames(allNodes)
        val cfRecordsMap = snapshot?.records
        // An incomplete zone listing (failed page / page cap) cannot prove a record is absent,
        // so absent names become "unverified" and no writes are derived from it.
        val zoneComplete = snapshot?.complete == true
        val checked = nodes.map { node ->
            async(Dispatchers.IO) {
                val recordName = node.cloudflareDns.record.trim()
                if (recordName.isEmpty()) return@async node

                val publicIsValidIp = IpAddressValidator.isValidIpv4(node.publicIp) ||
                    IpAddressValidator.isValidIpv6(node.publicIp)
                // A node added by a domain is reached by whatever that domain leads to, so there is no IP to write
                val isOwnName = node.publicIp.trim().equals(recordName, ignoreCase = true)
                val expectedIp = when {
                    publicIsValidIp -> node.publicIp
                    isOwnName || node.publicIp.isBlank() -> ""
                    else -> node.currentPublicIp()
                }
                val cannotCompare = expectedIp.isBlank() && !isOwnName && node.publicIp.isNotBlank()
                // A name can have several addresses, and Cloudflare may stand in front of it
                val zoneRecords = snapshot?.all?.get(recordName.lowercase()).orEmpty()
                val ownRecord = zoneRecords.find { it.ip.equals(expectedIp, ignoreCase = true) }
                val cfIp = ownRecord?.ip ?: cfRecordsMap?.get(recordName.lowercase())
                val cfMatches = cfIp != null && !cannotCompare && (expectedIp.isBlank() || cfIp.equals(expectedIp, ignoreCase = true))
                val resolved = RealNetworkProbeEngine.resolveDns(recordName)
                val isResolvedIp = resolved.isNotBlank() && resolved != recordName &&
                    (IpAddressValidator.isValidIpv4(resolved) || IpAddressValidator.isValidIpv6(resolved))

                val needsSync = zoneComplete && (
                    (cfIp == null && !isResolvedIp && publicIsValidIp) ||
                    (cfIp != null && !cfMatches && publicIsValidIp) ||
                    (cfIp == null && isResolvedIp && publicIsValidIp && !resolved.equals(node.publicIp, ignoreCase = true) && !node.cloudflareDns.proxied))
                val upserted = when {
                    !allowWrite || !needsSync -> false
                    recordName.lowercase() in sharedNames -> {
                        problem.compareAndSet(null, "$recordName is the DNS name of more than one node, so it was not changed. Set it in Cloudflare.")
                        false
                    }
                    else -> when (val result = upsertARecord(recordName, node.publicIp, node.cloudflareDns.proxied)) {
                        is DnsUpsertResult.Success -> true
                        is DnsUpsertResult.Failed -> {
                            problem.compareAndSet(null, "$recordName was not changed (${result.reason})")
                            false
                        }
                    }
                }

                val effectiveDnsIp = if (upserted) node.publicIp else cfIp ?: if (isResolvedIp) resolved else node.cloudflareDns.dnsIp
                val isMatch = cfMatches || upserted ||
                    (cfIp == null && isResolvedIp && (node.cloudflareDns.proxied || resolved.equals(expectedIp, ignoreCase = true) || isOwnName))

                node.copy(
                    cloudflareDns = node.cloudflareDns.copy(
                        status = when {
                            isMatch -> "match"
                            cannotCompare && (cfIp != null || isResolvedIp) -> "unverified"
                            cfIp != null -> "mismatch ($cfIp)"
                            isResolvedIp -> "mismatch ($resolved)"
                            cfRecordsMap == null || !zoneComplete -> "unverified"
                            else -> "missing"
                        },
                        dnsIp = effectiveDnsIp,
                        proxied = (ownRecord ?: zoneRecords.firstOrNull())?.proxied ?: node.cloudflareDns.proxied
                    )
                )
            }
        }.awaitAll()
        problem.get()?.let(onProblem)
        checked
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

    /** Every A and AAAA record of a listing by its name. */
    internal fun parseZoneRecords(rawJson: String?): Map<String, List<ZoneRecord>> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        return runCatching {
            JsonParser.parseString(rawJson).asJsonObject.getAsJsonArray("result").mapNotNull { element ->
                val obj = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                fun text(key: String) = obj.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                if (text("type").uppercase() !in setOf("A", "AAAA") || text("name").isEmpty()) return@mapNotNull null
                text("name").lowercase() to ZoneRecord(text("content"), text("proxied") == "true")
            }.groupBy({ it.first }, { it.second })
        }.getOrDefault(emptyMap())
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
        val complete: Boolean,
        val all: Map<String, List<ZoneRecord>> = emptyMap()
    )

    data class ZoneRecord(val ip: String, val proxied: Boolean)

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

    /**
     * Returns null when the zone could not be read at all (no credentials, timeout, first page failed).
     * [onFailure] gets the reason first when something could not be read, except for missing credentials.
     */
    internal suspend fun fetchZoneRecordsResult(onFailure: (String) -> Unit = {}): ZoneRecordsSnapshot? = withContext(Dispatchers.IO) {
        val (token, zoneId) = credentials()
        if (token.isBlank() || zoneId.isBlank()) return@withContext null
        withTimeoutOrNull(15_000L) {
            val allRecords = mutableMapOf<String, String>()
            val byName = mutableMapOf<String, List<ZoneRecord>>()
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
                        SafeLog.w("CloudflareDnsClient", "fetchZoneRecords(page=$page) HTTP ${resp.code}: ${cloudflareErrorText(resp.body)}")
                        onFailure(zoneRefusedMessage(resp.code, resp.body))
                        hadFailure = true
                        break
                    }
                    allRecords.putAll(parseDnsRecordsJson(resp.body))
                    parseZoneRecords(resp.body).forEach { (name, records) -> byName[name] = byName[name].orEmpty() + records }
                    totalPages = parseTotalPages(resp.body)
                    page++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    SafeLog.w("CloudflareDnsClient", "fetchZoneRecordsSafe(page=$page)", e)
                    onFailure("Could not reach Cloudflare (${e.localizedMessage ?: e.javaClass.simpleName})")
                    hadFailure = true
                    break
                }
            }
            val hitPageCap = totalPages > MAX_ZONE_PAGES
            if (hitPageCap) {
                SafeLog.w("CloudflareDnsClient", "Zone has $totalPages pages; only $MAX_ZONE_PAGES read — listing incomplete")
                onFailure("This Cloudflare zone has too many records to read them all, so nothing was changed")
            }
            if (hadFailure && allRecords.isEmpty()) null
            else ZoneRecordsSnapshot(records = allRecords, complete = !hadFailure && !hitPageCap, all = byName)
        } ?: run {
            // Also after a failure that was reported above; the first reason counts
            onFailure("Cloudflare did not answer in time")
            null
        }
    }

    /** Why the records could not be read, with what to do when the key or the zone is the cause. */
    internal fun zoneRefusedMessage(code: Int, body: String?): String {
        val hint = if (code in 400..404) ". Check the token and Zone ID in Settings" else ""
        return "Cloudflare did not list the records (HTTP $code: ${cloudflareErrorText(body)})$hint"
    }

    /** Cloudflare puts its reason into a list named "errors". */
    private fun cloudflareErrorText(body: String?): String = runCatching {
        JsonParser.parseString(body.orEmpty()).asJsonObject.getAsJsonArray("errors").get(0).asJsonObject.get("message").asString
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: HttpTransport.extractJsonError(body.orEmpty())

    /** Parses a `GET dns_records?type=&name=` response into a typed lookup result. */
    internal fun parseLookupResponse(code: Int, body: String?): DnsLookupResult {
        if (code !in 200..299) {
            return DnsLookupResult.Failed("HTTP $code: ${cloudflareErrorText(body)}")
        }
        return try {
            val root = JsonParser.parseString(body.orEmpty())
            if (!root.isJsonObject) return DnsLookupResult.Failed("Non-JSON lookup response")
            val obj = root.asJsonObject
            val successEl = obj.get("success")
            if (successEl != null && successEl.isJsonPrimitive && !successEl.asBoolean) {
                return DnsLookupResult.Failed("API error: ${cloudflareErrorText(body)}")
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

    /** Validates both HTTP status and Cloudflare JSON `"success"` flag on PATCH/POST upsert responses. */
    internal fun parseUpsertResponse(
        code: Int,
        body: String?,
        created: Boolean,
        duplicateCount: Int
    ): DnsUpsertResult {
        if (code !in 200..299) {
            return DnsUpsertResult.Failed("HTTP $code: ${cloudflareErrorText(body)}")
        }
        val raw = body.orEmpty()
        if (raw.isNotBlank()) {
            val successFlag = runCatching {
                JsonParser.parseString(raw).takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("success")?.takeIf { it.isJsonPrimitive }?.asBoolean
            }.getOrNull()
            if (successFlag == false) {
                return DnsUpsertResult.Failed("API error: ${cloudflareErrorText(raw)}")
            }
        }
        return DnsUpsertResult.Success(created = created, duplicateCount = duplicateCount)
    }

    /** Cloudflare adds the zone to a name from another domain. Returns the ID of such a new record, else null. */
    internal fun misplacedRecordId(body: String?, wantedName: String): String? = runCatching {
        val result = JsonParser.parseString(body.orEmpty()).asJsonObject.getAsJsonObject("result")
        val name = result.get("name").asString.trim().trimEnd('.')
        result.get("id").asString.takeIf { it.isNotBlank() && name.startsWith(wantedName.trim().trimEnd('.') + ".", ignoreCase = true) }
    }.getOrNull()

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

    /**
     * The record to change to [newIp], or null when that is unclear. Several records with one name are different
     * servers, so only the one with [previousIp] may change.
     */
    internal fun recordToUpdate(records: List<DnsRecordRef>, newIp: String, previousIp: String): DnsRecordRef? =
        records.singleOrNull()
            ?: records.find { it.content.equals(newIp, ignoreCase = true) }
            ?: records.filter { previousIp.isNotBlank() && it.content.equals(previousIp.trim(), ignoreCase = true) }.singleOrNull()

    /**
     * Creates or updates the A/AAAA record for [recordName]. Never creates a record when the lookup failed (that
     * would duplicate an existing record). An existing record keeps its proxy setting, TTL and comment; [proxied] is
     * only for a new one.
     */
    suspend fun upsertARecord(
        recordName: String,
        ipAddress: String,
        proxied: Boolean,
        previousIp: String = ""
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
            val target = existing?.let { recordToUpdate(it, cleanIp, previousIp) }
            if (existing != null && target == null) {
                return@withTimeoutOrNull DnsUpsertResult.Failed(
                    "${existing.size} $recordType records share this name and none can be matched to the old address. Change the right one in Cloudflare."
                )
            }
            val duplicateCount = (existing?.size ?: 0) - 1
            if (target != null && target.content.equals(cleanIp, ignoreCase = true)) {
                return@withTimeoutOrNull DnsUpsertResult.Success(created = false, duplicateCount = duplicateCount)
            }
            try {
                val endpoint = if (target != null) {
                    "https://api.cloudflare.com/client/v4/zones/${HttpTransport.encodePathSegment(zoneId.trim())}/dns_records/${HttpTransport.encodePathSegment(target.id)}"
                } else {
                    "https://api.cloudflare.com/client/v4/zones/${HttpTransport.encodePathSegment(zoneId.trim())}/dns_records"
                }
                val payloadObj = JsonObject().apply {
                    addProperty("content", cleanIp)
                    if (target == null) {
                        addProperty("type", recordType)
                        addProperty("name", cleanRecord)
                        addProperty("ttl", 1)
                        addProperty("proxied", proxied)
                    }
                }
                val payload = FleetDataRepository.gson.toJson(payloadObj)
                val resp = HttpTransport.executeSuspend(
                    method = if (target != null) "PATCH" else "POST",
                    url = endpoint,
                    headers = mapOf("Authorization" to "Bearer $token"),
                    body = payload.toByteArray(Charsets.UTF_8),
                    contentType = "application/json",
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 6_000
                )
                if (target == null) {
                    misplacedRecordId(resp.body, cleanRecord)?.let { id ->
                        val removed = HttpTransport.executeSuspend(
                            method = "DELETE",
                            url = "$endpoint/${HttpTransport.encodePathSegment(id)}",
                            headers = mapOf("Authorization" to "Bearer $token"),
                            contentType = "application/json",
                            connectTimeoutMs = 5_000,
                            readTimeoutMs = 6_000
                        ).isSuccessful
                        val rest = if (removed) "Nothing was changed." else "Delete the wrong record '$cleanRecord.…' in Cloudflare."
                        return@withTimeoutOrNull DnsUpsertResult.Failed("'$cleanRecord' does not belong to the domain of this Cloudflare zone. $rest")
                    }
                }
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
