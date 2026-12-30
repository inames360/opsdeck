package com.opsdeck.app.model

import com.opsdeck.app.model.HttpTransport.safeLong
import com.opsdeck.app.model.HttpTransport.safeString
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URLEncoder

/**
 * Tailscale Control Plane API v2 client for managing the tailnet policy file (HuJSON ACL + `derpMap`).
 *
 * Uses OAuth2 client credentials (`POST /api/v2/oauth/token` with `policy_file` scope) when configured,
 * falling back to a personal API access token (`tskey-api-...`). Preserves HuJSON comments and formatting
 * when updating `derpMap` IPv4 entries during Re-IP.
 */
object TailscaleAclClient {
    const val ADMIN_ACLS_URL = "https://login.tailscale.com/admin/acls/file"
    private const val API_BASE = "https://api.tailscale.com/api/v2"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000

    private data class CachedOAuthToken(
        val clientId: String,
        val clientSecretHash: Int,
        val accessToken: String,
        val expiresAtMs: Long
    )

    @Volatile
    private var cachedToken: CachedOAuthToken? = null

    /**
     * Returns true if the node declares a Tailscale DERP relay role/service/container (never inferred from its
     * hostname), so its public IP may be referenced in the Tailscale Admin `derpMap`.
     * Plain exit nodes without a relay role are excluded.
     */
    fun isDerpNode(node: FleetNode): Boolean {
        val tokens = buildList {
            node.roles.forEach { add(it.trim().lowercase()) }
            node.services.forEach { add(it.name.trim().lowercase()) }
            node.containers.forEach {
                add(it.name.trim().lowercase())
                add(it.image.trim().lowercase())
            }
        }
        return tokens.any { token ->
            token.contains("derp") || token.contains("tailscale-relay")
        }
    }

    fun clearTokenCache() {
        cachedToken = null
    }

    internal fun isRetryableReadStatus(httpCode: Int): Boolean =
        httpCode == 429 || httpCode in 500..599

    suspend fun fetchPolicy(settings: TailscaleApiSettings): Result<TailscaleAclDocument> = withContext(Dispatchers.IO) {
        if (!settings.isConfigured) {
            return@withContext Result.failure(
                IllegalStateException("Configure Tailscale OAuth2 or API key in Settings › Tailscale first.")
            )
        }
        try {
            val tailnet = encodePathSegment(settings.effectiveTailnet)
            val url = "$API_BASE/tailnet/$tailnet/acl"
            var resp: HttpTransport.HttpResponse? = null
            var lastErr: IOException? = null
            // Idempotent GET only: retry once on transient network blip or 429/5xx.
            for (attempt in 1..2) {
                try {
                    val candidate = executeAuthorizedRequest(
                        settings = settings,
                        method = "GET",
                        url = url,
                        accept = "application/hujson"
                    )
                    resp = candidate
                    lastErr = null
                    if (attempt == 1 && isRetryableReadStatus(candidate.code)) {
                        delay(400L)
                        continue
                    }
                    break
                } catch (e: IOException) {
                    lastErr = e
                    if (attempt == 1) {
                        delay(400L)
                    } else {
                        throw e
                    }
                }
            }
            val finalResp = resp ?: throw (lastErr ?: IOException("Tailscale GET /acl returned no response"))
            if (finalResp.code !in 200..299) {
                return@withContext Result.failure(
                    IOException("Tailscale GET /acl failed (HTTP ${finalResp.code}): ${extractApiError(finalResp.body)}")
                )
            }
            Result.success(
                TailscaleAclDocument(
                    hujson = finalResp.body,
                    etag = finalResp.etag,
                    derpEntries = parseDerpEntries(finalResp.body)
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w("TailscaleAclClient", "fetchPolicy failed", e)
            Result.failure(e)
        }
    }

    suspend fun validatePolicy(
        settings: TailscaleApiSettings,
        hujson: String
    ): Result<TailscaleAclValidationResult> = withContext(Dispatchers.IO) {
        if (!settings.isConfigured) {
            return@withContext Result.failure(
                IllegalStateException("Configure Tailscale OAuth2 or API key in Settings › Tailscale first.")
            )
        }
        if (hujson.isBlank()) {
            return@withContext Result.success(
                TailscaleAclValidationResult(valid = false, message = "Policy HuJSON cannot be blank.")
            )
        }
        try {
            val tailnet = encodePathSegment(settings.effectiveTailnet)
            val resp = executeAuthorizedRequest(
                settings = settings,
                method = "POST",
                url = "$API_BASE/tailnet/$tailnet/acl/validate",
                contentType = "application/hujson",
                accept = "application/json",
                body = hujson
            )
            if (resp.code in 200..299) {
                val parsedErr = extractValidationMessage(resp.body)
                if (parsedErr.isNullOrBlank()) {
                    Result.success(TailscaleAclValidationResult(valid = true, message = "Policy syntax and ACL tests passed."))
                } else {
                    Result.success(TailscaleAclValidationResult(valid = false, message = parsedErr))
                }
            } else {
                Result.success(
                    TailscaleAclValidationResult(
                        valid = false,
                        message = "Validation failed (HTTP ${resp.code}): ${extractApiError(resp.body)}"
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w("TailscaleAclClient", "validatePolicy failed", e)
            Result.failure(e)
        }
    }

    suspend fun savePolicy(
        settings: TailscaleApiSettings,
        hujson: String,
        etag: String?
    ): Result<TailscaleAclDocument> = withContext(Dispatchers.IO) {
        if (!settings.isConfigured) {
            return@withContext Result.failure(
                IllegalStateException("Configure Tailscale OAuth2 or API key in Settings › Tailscale first.")
            )
        }
        if (hujson.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Policy HuJSON cannot be blank."))
        }
        try {
            val tailnet = encodePathSegment(settings.effectiveTailnet)
            val resp = executeAuthorizedRequest(
                settings = settings,
                method = "POST",
                url = "$API_BASE/tailnet/$tailnet/acl",
                contentType = "application/hujson",
                accept = "application/hujson",
                ifMatch = etag?.trim()?.takeIf { it.isNotBlank() },
                body = hujson
            )
            if (resp.code == 412) {
                return@withContext Result.failure(
                    IOException("Conflict (HTTP 412): Policy was edited elsewhere. Reload the latest policy and retry.")
                )
            }
            if (resp.code !in 200..299) {
                return@withContext Result.failure(
                    IOException("Tailscale POST /acl failed (HTTP ${resp.code}): ${extractApiError(resp.body)}")
                )
            }
            val finalBody = resp.body.ifBlank { hujson }
            Result.success(
                TailscaleAclDocument(
                    hujson = finalBody,
                    etag = resp.etag,
                    derpEntries = parseDerpEntries(finalBody)
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w("TailscaleAclClient", "savePolicy failed", e)
            Result.failure(e)
        }
    }

    /**
     * Fetches the live tailnet policy, replaces the matching DERP node's `"IPv4"` in `derpMap`,
     * validates the updated HuJSON via `/acl/validate`, and saves it with `If-Match` ETag safety.
     */
    suspend fun autoUpdateDerpMapIp(
        settings: TailscaleApiSettings,
        node: FleetNode,
        oldIp: String,
        newIp: String
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!settings.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Tailscale API credentials are not configured."))
        }
        val doc = fetchPolicy(settings).getOrElse { return@withContext Result.failure(it) }
        val hostHints = listOfNotNull(
            node.cloudflareDns.record.trim().takeIf { it.isNotBlank() },
            node.hostname.trim().takeIf { it.isNotBlank() }
        )
        val update = replaceDerpMapIpv4(
            hujson = doc.hujson,
            oldIp = oldIp,
            newIp = newIp,
            hostHints = hostHints
        )
        if (update.isAlreadyCurrent) return@withContext Result.success(update.message)
        if (!update.updated) {
            return@withContext Result.failure(IllegalStateException(update.message))
        }
        val validation = validatePolicy(settings, update.newHujson).getOrElse {
            return@withContext Result.failure(it)
        }
        if (!validation.valid) {
            return@withContext Result.failure(IllegalStateException("ACL validation rejected update: ${validation.message}"))
        }
        savePolicy(settings, update.newHujson, doc.etag).getOrElse {
            return@withContext Result.failure(it)
        }
        Result.success(update.message)
    }

    /**
     * Parses `derpMap` node objects from a HuJSON policy file for display in the ACL Manager.
     */
    fun parseDerpEntries(hujson: String): List<TailscaleDerpEntry> {
        val derpRange = findObjectValueRange(hujson, "derpMap") ?: return emptyList()
        val derpBody = hujson.substring(derpRange.first, derpRange.last + 1)
        val entries = mutableListOf<TailscaleDerpEntry>()
        for (objRange in findLeafObjects(derpBody)) {
            val snippet = derpBody.substring(objRange.first, objRange.last + 1)
            val hostName = extractJsonStringField(snippet, "HostName")
            val ipv4 = extractJsonStringField(snippet, "IPv4")
            if (hostName.isNotBlank() || ipv4.isNotBlank()) {
                val name = extractJsonStringField(snippet, "Name")
                val derpPort = extractJsonNumberField(snippet, "DERPPort")
                entries.add(
                    TailscaleDerpEntry(
                        name = name,
                        hostName = hostName,
                        ipv4 = ipv4,
                        derpPort = derpPort
                    )
                )
            }
        }
        return entries
    }

    /**
     * Replaces `"IPv4"` inside the matching `derpMap` node entry without altering HuJSON comments,
     * indentation, or unrelated IPs elsewhere in the policy file.
     */
    fun replaceDerpMapIpv4(
        hujson: String,
        oldIp: String,
        newIp: String,
        hostHints: List<String> = emptyList()
    ): TailscaleDerpUpdateResult {
        val cleanOldIp = oldIp.trim()
        val cleanNewIp = newIp.trim()
        val cleanHints = hostHints.map { it.trim().lowercase() }.filter { it.isNotBlank() }

        val derpRange = findObjectValueRange(hujson, "derpMap")
            ?: return TailscaleDerpUpdateResult(
                updated = false,
                newHujson = hujson,
                matchedHost = "",
                previousIpv4 = "",
                message = "No derpMap block found in Tailscale policy file."
            )

        val derpBody = hujson.substring(derpRange.first, derpRange.last + 1)
        val leafObjects = findLeafObjects(derpBody)

        var matchedObjRange: IntRange? = null
        var matchedHost = ""
        var bestRank = Int.MAX_VALUE

        // The entry with the old IP is the right one. A similar name (bravo and bravo.example.net) counts only without it.
        for (objRange in leafObjects) {
            val snippet = derpBody.substring(objRange.first, objRange.last + 1)
            val hostName = extractJsonStringField(snippet, "HostName")
            val ipv4 = extractJsonStringField(snippet, "IPv4")
            val hostLower = hostName.lowercase()

            val isSameHost = hostLower in cleanHints
            val isSimilarHost = cleanHints.any { hint -> hostLower.startsWith("$hint.") || hint.startsWith("$hostLower.") }
            val isOldIp = cleanOldIp.isNotBlank() && ipv4.equals(cleanOldIp, ignoreCase = true)
            val rank = when {
                isOldIp && isSameHost -> 0
                isOldIp && isSimilarHost -> 1
                isOldIp -> 2
                isSameHost -> 3
                isSimilarHost -> 4
                else -> continue
            }

            if (rank < bestRank) {
                bestRank = rank
                matchedObjRange = objRange
                matchedHost = hostName.ifBlank { extractJsonStringField(snippet, "Name") }
            }
        }

        if (matchedObjRange == null) {
            return TailscaleDerpUpdateResult(
                updated = false,
                newHujson = hujson,
                matchedHost = "",
                previousIpv4 = "",
                message = "No matching node entry found in Tailscale derpMap for ${cleanHints.firstOrNull() ?: cleanOldIp}."
            )
        }

        val objSnippet = derpBody.substring(matchedObjRange.first, matchedObjRange.last + 1)
        val strippedObjSnippet = stripCommentsPreservingLength(objSnippet)
        val ipv4Match = IPV4_FIELD_REGEX.find(strippedObjSnippet)
        if (ipv4Match == null) {
            return TailscaleDerpUpdateResult(
                updated = false,
                newHujson = hujson,
                matchedHost = matchedHost,
                previousIpv4 = "",
                message = "DERP node '$matchedHost' has no hardcoded IPv4 in derpMap (DNS-only mode)."
            )
        }

        val currentVal = ipv4Match.groupValues[2]
        if (currentVal.equals(cleanNewIp, ignoreCase = true)) {
            return TailscaleDerpUpdateResult(
                updated = false,
                newHujson = hujson,
                matchedHost = matchedHost,
                previousIpv4 = currentVal,
                message = "DERP node '$matchedHost' in derpMap already points to $cleanNewIp.",
                isAlreadyCurrent = true
            )
        }

        val valueRangeInObj = ipv4Match.groups[2]?.range
            ?: return TailscaleDerpUpdateResult(
                updated = false,
                newHujson = hujson,
                matchedHost = matchedHost,
                previousIpv4 = currentVal,
                message = "Could not locate IPv4 value span in derpMap."
            )

        val absStart = derpRange.first + matchedObjRange.first + valueRangeInObj.first
        val absEndExclusive = derpRange.first + matchedObjRange.first + valueRangeInObj.last + 1
        val updatedHujson = buildString(hujson.length + 16) {
            append(hujson, 0, absStart)
            append(cleanNewIp)
            append(hujson, absEndExclusive, hujson.length)
        }

        return TailscaleDerpUpdateResult(
            updated = true,
            newHujson = updatedHujson,
            matchedHost = matchedHost,
            previousIpv4 = currentVal,
            message = "Updated Tailscale derpMap '$matchedHost' IPv4: $currentVal -> $cleanNewIp."
        )
    }

    /** Online/total device counts for the tailnet (`GET /tailnet/{tailnet}/devices`). Read-only. */
    suspend fun fetchPeerSummary(settings: TailscaleApiSettings): Result<TailscalePeerSummary> = withContext(Dispatchers.IO) {
        if (!settings.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Tailscale API not configured."))
        }
        try {
            val url = "$API_BASE/tailnet/${encodePathSegment(settings.effectiveTailnet)}/devices"
            val resp = executeAuthorizedRequest(settings = settings, method = "GET", url = url)
            if (!resp.isSuccessful) {
                return@withContext Result.failure(
                    IOException("Tailscale GET /devices failed (HTTP ${resp.code}): ${extractApiError(resp.body)}")
                )
            }
            Result.success(TailscaleStatusParser.summarizeDevices(resp.body, System.currentTimeMillis()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w("TailscaleAclClient", "fetchPeerSummary failed", e)
            Result.failure(e)
        }
    }

    private fun resolveBearerToken(settings: TailscaleApiSettings): String {
        if (settings.isOAuthConfigured) {
            val now = System.currentTimeMillis()
            val cleanId = settings.oauthClientId.trim()
            val secretHash = settings.oauthClientSecret.trim().hashCode()
            val cached = cachedToken
            if (cached != null &&
                cached.clientId == cleanId &&
                cached.clientSecretHash == secretHash &&
                now < cached.expiresAtMs - 60_000L
            ) {
                return cached.accessToken
            }
            val form = "grant_type=client_credentials" +
                "&client_id=${URLEncoder.encode(cleanId, "UTF-8")}" +
                "&client_secret=${URLEncoder.encode(settings.oauthClientSecret.trim(), "UTF-8")}"
            val resp = HttpTransport.execute(
                method = "POST",
                url = "$API_BASE/oauth/token",
                headers = mapOf("Accept" to "application/json"),
                body = form.toByteArray(Charsets.UTF_8),
                contentType = "application/x-www-form-urlencoded",
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                readTimeoutMs = READ_TIMEOUT_MS
            )
            if (!resp.isSuccessful) {
                throw IOException("Tailscale OAuth token exchange failed (HTTP ${resp.code}): ${extractApiError(resp.body)}")
            }
            val json = JsonParser.parseString(resp.body).takeIf { it.isJsonObject }?.asJsonObject ?: throw IllegalStateException("Unexpected non-object OAuth token response")
            val accessToken = json.safeString("access_token")
            if (accessToken.isBlank()) {
                throw IOException("Tailscale OAuth response did not include access_token.")
            }
            val expiresInSec = json.safeLong("expires_in") ?: 3600L
            cachedToken = CachedOAuthToken(
                clientId = cleanId,
                clientSecretHash = secretHash,
                accessToken = accessToken,
                expiresAtMs = now + expiresInSec * 1000L
            )
            return accessToken
        }
        if (settings.isApiKeyConfigured) {
            return settings.apiKey.trim()
        }
        throw IllegalStateException("Configure Tailscale OAuth Client or API Token in Settings first.")
    }

    private fun executeAuthorizedRequest(
        settings: TailscaleApiSettings,
        method: String,
        url: String,
        contentType: String? = null,
        accept: String = "application/json",
        ifMatch: String? = null,
        body: String? = null
    ): HttpTransport.HttpResponse {
        val firstToken = resolveBearerToken(settings)
        val firstResp = executeRequest(
            method = method,
            url = url,
            bearerToken = firstToken,
            contentType = contentType,
            accept = accept,
            ifMatch = ifMatch,
            body = body
        )
        if (firstResp.code == 401 && settings.isOAuthConfigured) {
            clearTokenCache()
            val refreshedToken = resolveBearerToken(settings)
            return executeRequest(
                method = method,
                url = url,
                bearerToken = refreshedToken,
                contentType = contentType,
                accept = accept,
                ifMatch = ifMatch,
                body = body
            )
        }
        return firstResp
    }

    private fun executeRequest(
        method: String,
        url: String,
        bearerToken: String,
        contentType: String? = null,
        accept: String = "application/json",
        ifMatch: String? = null,
        body: String? = null
    ): HttpTransport.HttpResponse {
        val hdrs = buildMap {
            put("Authorization", "Bearer $bearerToken")
            put("Accept", accept)
            if (!ifMatch.isNullOrBlank()) put("If-Match", ifMatch)
        }
        return HttpTransport.execute(
            method = method,
            url = url,
            headers = hdrs,
            body = body?.toByteArray(Charsets.UTF_8),
            contentType = contentType,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = READ_TIMEOUT_MS
        )
    }

    private fun encodePathSegment(segment: String): String = HttpTransport.encodePathSegment(segment)

    private fun extractApiError(body: String): String = HttpTransport.extractJsonError(body)

    private fun extractValidationMessage(body: String): String? {
        if (body.isBlank()) return null
        return try {
            val elem = JsonParser.parseString(body)
            if (!elem.isJsonObject) return null
            val obj = elem.asJsonObject
            val msg = obj.safeString("message")
            if (msg.isNotBlank()) return msg
            val data = obj.get("data")
            if (data != null && data.isJsonArray && data.asJsonArray.size() > 0) {
                return data.asJsonArray.joinToString("; ") { it.toString() }.take(240)
            }
            null
        } catch (e: Exception) {
            SafeLog.d("TailscaleAclClient", "L495: ${e.javaClass.simpleName}")
            null
        }
    }

    private val IPV4_FIELD_REGEX = Regex("""("IPv4"\s*:\s*")([^"]*)(")""")

    private fun stripCommentsPreservingLength(text: String): String {
        val out = CharArray(text.length)
        var i = 0
        val n = text.length
        while (i < n) {
            when {
                text[i] == '"' -> {
                    val end = skipString(text, i)
                    while (i < end) {
                        out[i] = text[i]
                        i++
                    }
                }
                text[i] == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    val end = skipLineComment(text, i)
                    while (i < end) {
                        out[i] = if (text[i] == '\n') '\n' else ' '
                        i++
                    }
                }
                text[i] == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    val end = skipBlockComment(text, i)
                    while (i < end) {
                        out[i] = if (text[i] == '\n') '\n' else ' '
                        i++
                    }
                }
                else -> {
                    out[i] = text[i]
                    i++
                }
            }
        }
        return String(out)
    }

    private fun extractJsonStringField(snippet: String, field: String): String {
        val cleanSnippet = stripCommentsPreservingLength(snippet)
        val regex = Regex("""(?:"${Regex.escape(field)}")\s*:\s*"([^"]*)"""")
        return regex.find(cleanSnippet)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun extractJsonNumberField(snippet: String, field: String): String {
        val cleanSnippet = stripCommentsPreservingLength(snippet)
        val regex = Regex("""(?:"${Regex.escape(field)}")\s*:\s*(-?\d+)""")
        return regex.find(cleanSnippet)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    /**
     * Finds the `{ ... }` range of a named object property (e.g. `"derpMap": { ... }`)
     * while respecting JSON strings and HuJSON `//` and `/* */` comments.
     */
    private fun findObjectValueRange(text: String, key: String): IntRange? {
        val cleanText = stripCommentsPreservingLength(text)
        val keyRegex = Regex("""(?:"${Regex.escape(key)}")\s*:\s*\{""")
        val match = keyRegex.find(cleanText) ?: return null
        val openBraceIdx = cleanText.indexOf('{', match.range.first)
        if (openBraceIdx < 0) return null
        val closeBraceIdx = findMatchingBrace(text, openBraceIdx) ?: return null
        return openBraceIdx..closeBraceIdx
    }

    /**
     * Finds all leaf `{ ... }` objects (objects containing no nested `{`) inside a HuJSON block.
     */
    private fun findLeafObjects(text: String): List<IntRange> {
        val result = mutableListOf<IntRange>()
        var i = 0
        val n = text.length
        while (i < n) {
            when {
                text[i] == '"' -> i = skipString(text, i)
                text[i] == '/' && i + 1 < n && text[i + 1] == '/' -> i = skipLineComment(text, i)
                text[i] == '/' && i + 1 < n && text[i + 1] == '*' -> i = skipBlockComment(text, i)
                text[i] == '{' -> {
                    val end = findMatchingBrace(text, i)
                    if (end != null) {
                        if (!containsUnquotedBrace(text, i + 1, end)) {
                            result.add(i..end)
                            i = end + 1
                            continue
                        }
                    }
                    i++
                }
                else -> i++
            }
        }
        return result
    }

    private fun containsUnquotedBrace(text: String, start: Int, endExclusive: Int): Boolean {
        var i = start
        while (i < endExclusive) {
            when {
                text[i] == '"' -> i = skipString(text, i)
                text[i] == '/' && i + 1 < endExclusive && text[i + 1] == '/' -> i = skipLineComment(text, i)
                text[i] == '/' && i + 1 < endExclusive && text[i + 1] == '*' -> i = skipBlockComment(text, i)
                text[i] == '{' -> return true
                else -> i++
            }
        }
        return false
    }

    private fun findMatchingBrace(text: String, openIndex: Int): Int? {
        var depth = 0
        var i = openIndex
        val n = text.length
        while (i < n) {
            when {
                text[i] == '"' -> i = skipString(text, i)
                text[i] == '/' && i + 1 < n && text[i + 1] == '/' -> i = skipLineComment(text, i)
                text[i] == '/' && i + 1 < n && text[i + 1] == '*' -> i = skipBlockComment(text, i)
                text[i] == '{' -> {
                    depth++
                    i++
                }
                text[i] == '}' -> {
                    depth--
                    if (depth == 0) return i
                    i++
                }
                else -> i++
            }
        }
        return null
    }

    private fun skipString(text: String, start: Int): Int {
        var i = start + 1
        val n = text.length
        while (i < n) {
            if (text[i] == '\\') {
                i += 2
            } else if (text[i] == '"') {
                return i + 1
            } else {
                i++
            }
        }
        return n
    }

    private fun skipLineComment(text: String, start: Int): Int {
        val nl = text.indexOf('\n', start + 2)
        return if (nl < 0) text.length else nl + 1
    }

    private fun skipBlockComment(text: String, start: Int): Int {
        val end = text.indexOf("*/", start + 2)
        return if (end < 0) text.length else end + 2
    }
}
