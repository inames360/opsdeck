package com.opsdeck.app.vpn

import com.opsdeck.app.model.HttpTransport

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.security.MessageDigest

@Immutable
data class AdBlockFilterList(
    val id: String,
    val name: String,
    val description: String,
    val url: String,
    val defaultEnabled: Boolean = false,
    val bundledDomains: List<String> = emptyList()
)

data class AdBlockListStatus(
    val listId: String,
    val name: String,
    val domainCount: Int,
    val success: Boolean,
    val error: String = "",
    val totalEligibleCount: Int = domainCount
)

data class ParsedFilterList(
    val domains: List<String>,
    val totalEligibleCount: Int,
    val rawEligibleCount: Int = totalEligibleCount,
    val allowlistedDomains: Set<String> = emptySet()
)

data class CachedDomainLoadResult(
    val domains: List<String>,
    val capReached: Boolean
)

data class ManualUpdateOutcome(
    val okCount: Int,
    val totalCount: Int,
    val shouldMarkFresh: Boolean,
    val hasRemoteLists: Boolean
)

data class AdBlockUpdateSummary(
    val results: List<AdBlockListStatus>,
    val totalUniqueDomains: Int,
    val updatedAtMs: Long
)

/**
 * Manages selectable AdBlock filter lists (EasyList, EasyList China, EasyPrivacy,
 * OISD Small, StevenBlack Hosts, Peter Lowe, and custom URLs) with fast disk caching so
 * always-on Xray VPN startup stays instant and low-power.
 */
object AdBlockListManager {

    const val LIST_GLOBAL_AD_FREE = "global_ad_free"
    const val LIST_CN_AD_FREE = "cn_ad_free"
    const val LIST_CN_APP_BYTEDANCE = LIST_CN_AD_FREE
    const val LIST_EASYLIST = "easylist"
    const val LIST_AWAVENUE_ADS = "awavenue_ads"
    const val LIST_EASYLIST_CHINA = "easylist_china"
    const val LIST_ANTI_AD = "anti_ad"
    const val LIST_EASYPRIVACY = "easyprivacy"
    const val LIST_OISD_SMALL = "oisd_small"
    const val LIST_STEVENBLACK = "stevenblack"
    const val LIST_PETER_LOWE = "peter_lowe"

    /**
     * Curated, low-false-positive global mobile/web ad domain set (see [AdBlockBuiltinDomains.GLOBAL]).
     */
    val BUILTIN_GLOBAL_AD_DOMAINS: List<String> = AdBlockBuiltinDomains.GLOBAL

    /** Accurate deduplicated rule count active when Global Ad-Free is enabled (includes Xray defaults). */
    val GLOBAL_AD_FREE_EFFECTIVE_COUNT: Int by lazy {
        (BUILTIN_GLOBAL_AD_DOMAINS + XrayConfigBuilder.DEFAULT_ADBLOCK_DOMAINS).distinct().size
    }

    /**
     * Curated, low-false-positive Chinese mobile app ad domain set (see [AdBlockBuiltinDomains.CN]).
     */
    val BUILTIN_CN_AD_DOMAINS: List<String> = AdBlockBuiltinDomains.CN

    val BUILTIN_CN_REGEX_PATTERNS: List<String> = AdBlockBuiltinDomains.CN_REGEX_PATTERNS

    // Backward-compatible alias for earlier callers/tests
    val BUILTIN_CN_APP_AD_DOMAINS: List<String> = BUILTIN_CN_AD_DOMAINS

    val BUILTIN_LISTS: List<AdBlockFilterList> = listOf(
        AdBlockFilterList(
            id = LIST_GLOBAL_AD_FREE,
            name = "Global Ad-Free",
            description = "Offline Google/Meta & international mobile ad SDKs",
            url = "",
            defaultEnabled = true,
            bundledDomains = BUILTIN_GLOBAL_AD_DOMAINS
        ),
        AdBlockFilterList(
            id = LIST_CN_AD_FREE,
            name = "CN Apps Ad-Free",
            description = "Offline Douyin/ByteDance, Kuaishou, Xiaohongshu, Tencent, Baidu, Alibaba, JD & CN SDKs",
            url = "",
            defaultEnabled = true,
            bundledDomains = BUILTIN_CN_AD_DOMAINS
        ),
        AdBlockFilterList(
            id = LIST_AWAVENUE_ADS,
            name = "AWAvenue Ads Rule (Chinese Apps)",
            description = "Community mobile app ad-blocking filter for Chinese apps (AWAvenue)",
            url = "https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/AWAvenue-Ads-Rule.txt",
            defaultEnabled = true
        ),
        AdBlockFilterList(
            id = LIST_EASYLIST,
            name = "EasyList (Web)",
            description = "Primary international web ad-blocking filter list",
            url = "https://easylist.to/easylist/easylist.txt",
            defaultEnabled = true
        ),
        AdBlockFilterList(
            id = LIST_EASYLIST_CHINA,
            name = "EasyList China",
            description = "Chinese sites ad-blocking list (github.com/easylist/easylistchina)",
            url = "https://raw.githubusercontent.com/easylist/easylistchina/master/easylistchina.txt",
            defaultEnabled = false
        ),
        AdBlockFilterList(
            id = LIST_ANTI_AD,
            name = "anti-AD (Chinese Apps & Web)",
            description = "Comprehensive Chinese mobile app & web ad-blocking list (anti-ad.net)",
            url = "https://anti-ad.net/adguard.txt",
            defaultEnabled = false
        ),
        AdBlockFilterList(
            id = LIST_EASYPRIVACY,
            name = "EasyPrivacy",
            description = "Blocks trackers, analytics, and telemetry beacons",
            url = "https://easylist.to/easylist/easyprivacy.txt",
            defaultEnabled = false
        ),
        AdBlockFilterList(
            id = LIST_OISD_SMALL,
            name = "OISD Small (Low Battery)",
            description = "Compact high-precision blocklist optimized for low RAM & battery",
            url = "https://small.oisd.nl/domainswild2",
            defaultEnabled = false
        ),
        AdBlockFilterList(
            id = LIST_STEVENBLACK,
            name = "StevenBlack Unified Hosts",
            description = "Adware + malware unified hosts file",
            url = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts",
            defaultEnabled = false
        ),
        AdBlockFilterList(
            id = LIST_PETER_LOWE,
            name = "Peter Lowe's Ad & Tracking List",
            description = "Ultra-lightweight ad server blocklist",
            url = "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext",
            defaultEnabled = false
        )
    )

    val DEFAULT_ENABLED_LIST_IDS: List<String> = listOf(LIST_GLOBAL_AD_FREE, LIST_CN_AD_FREE, LIST_AWAVENUE_ADS, LIST_EASYLIST)

    const val STALE_THRESHOLD_MS = 7L * 24 * 3600_000L
    const val AUTO_REFRESH_MIN_AGE_MS = 48L * 3600_000L

    fun isStale(lastUpdatedMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean =
        lastUpdatedMs <= 0L || (nowMs - lastUpdatedMs) >= STALE_THRESHOLD_MS

    fun formatFreshnessLabel(lastUpdatedMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (lastUpdatedMs <= 0L) return "Not downloaded yet"
        val ageMs = (nowMs - lastUpdatedMs).coerceAtLeast(0L)
        val hours = ageMs / 3600_000L
        val days = ageMs / (24L * 3600_000L)
        return when {
            ageMs >= STALE_THRESHOLD_MS -> "Stale · ${days}d ago"
            hours < 1L -> "Fresh · updated just now"
            days < 1L -> "Fresh · updated ${hours}h ago"
            else -> "Fresh · updated ${days}d ago"
        }
    }

    // 55,000 domains ≈ 1.2 MB on disk and ~3–5 MB steady-state in Go Xray's domain trie (~2% of ~230 MB PSS),
    // keeping all ~52,900 eligible EasyList domain rules (geosite ads off) without truncation.
    internal const val MAX_DOMAINS_PER_LIST = 55_000
    internal const val MAX_TOTAL_DOMAINS = 60_000
    internal const val CACHE_FORMAT_VERSION = 2
    private const val META_FORMAT_PREFIX = "# format_v="
    private const val META_GEOSITE_DEDUPED_PREFIX = "# geosite_deduped="
    private const val META_ELIGIBLE_PREFIX = "# total_eligible="
    private const val META_RAW_ELIGIBLE_PREFIX = "# raw_eligible="
    private const val META_ALLOW_PREFIX = "# allow="
    internal const val ALLOW_META_PREFIX = META_ALLOW_PREFIX
    private val REMOTE_LOAD_PRIORITY: Map<String, Int> = mapOf(
        LIST_AWAVENUE_ADS to 0,
        LIST_EASYLIST_CHINA to 1,
        LIST_PETER_LOWE to 2,
        LIST_OISD_SMALL to 3,
        LIST_EASYLIST to 4,
        LIST_ANTI_AD to 5,
        LIST_EASYPRIVACY to 6,
        LIST_STEVENBLACK to 7
    )
    private const val MAX_PERSISTED_ALLOWLIST_PER_LIST = 2_000
    private const val MAX_IN_MEMORY_SNAPSHOT_DOMAINS = 2_000
    private val DOMAIN_REGEX = Regex("""^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+(?:[a-z]{2,}|xn--[a-z0-9-]{2,})$""")
    /** `##`, `#@#`, `#?#` and the `#$#`, `#%#` … of AdGuard: these change a page and do not block the site. */
    private val COSMETIC_REGEX = Regex("""#[@$%?]*#""")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val SAFE_LIST_ID_REGEX = Regex("[^a-zA-Z0-9_-]")
    private val ALLOWED_GLOBAL_OPTIONS = setOf("important", "all", "document", "doc", "empty", "third-party", "3p")
    private val IGNORED_HOSTS = setOf("localhost", "localhost.localdomain", "local", "broadcasthost", "ip6-localhost", "ip6-loopback")

    private data class CachedDomainSnapshot(
        val key: String,
        val domains: List<String>
    )

    @Volatile
    private var cachedDomainSnapshot: CachedDomainSnapshot? = null

    fun invalidateDomainCache() {
        cachedDomainSnapshot = null
    }

    /**
     * Extracts clean, domain-level blocking rules from Adblock Plus (EasyList / EasyList China),
     * Hosts (`0.0.0.0 domain` / `127.0.0.1 domain`), or wildcard/plain domain lists (`*.domain`).
     *
     * Skips exception rules (`@@`), cosmetic element-hiding rules (`##`), comments (`!`, `#`),
     * and path-specific ABP rules (`||example.com/ads.js`) so legitimate root domains are never over-blocked.
     */
    fun parseFilterListDomains(rawText: String, maxDomains: Int = MAX_DOMAINS_PER_LIST): List<String> =
        parseFilterListWithStats(rawText, maxDomains).domains

    /**
     * Parses all eligible domain rules from [rawText] without stopping early in alphabetical file order.
     * When the deduplicated eligible set exceeds [maxDomains], selects [maxDomains] deterministically
     * across the full list via uniform striding so coverage spans A–Z evenly, and reports the full
     * [ParsedFilterList.totalEligibleCount] so the UI can show `kept X of Y`.
     */
    fun parseFilterListWithStats(
        rawText: String,
        maxDomains: Int = MAX_DOMAINS_PER_LIST,
        excludeMatchedBy: GeositeAdsSet = GeositeAdsSet.EMPTY
    ): ParsedFilterList {
        val cap = maxDomains.coerceAtLeast(1)
        val allEligible = LinkedHashSet<String>(minOf(cap, 16_384))
        val allowlisted = HashSet<String>()
        var rawEligibleCount = 0
        for (rawLine in rawText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("!") || line.startsWith("#") || line.startsWith("[")) continue
            if (line.contains('#') && COSMETIC_REGEX.containsMatchIn(line)) continue
            if (line.startsWith("@@")) {
                // Honor global domain allowlist exceptions (e.g. @@||example.com^) so upstream unblocks take effect
                val inner = line.substring(2).trim()
                if (inner.startsWith("||")) {
                    forEachExtractedDomain(inner) { candidate ->
                        if (DOMAIN_REGEX.matches(candidate)) allowlisted.add(candidate)
                    }
                }
                continue
            }

            forEachExtractedDomain(line) { candidate ->
                if (candidate !in IGNORED_HOSTS && DOMAIN_REGEX.matches(candidate) && !AdBlockListSafety.isUnsafeListRule(candidate)) {
                    rawEligibleCount++
                    if (!excludeMatchedBy.matchesSubtree(candidate)) {
                        allEligible.add(candidate)
                    }
                }
            }
        }
        if (allowlisted.isNotEmpty()) {
            allEligible.removeAll { domain -> isAllowedBySubtree(domain, allowlisted) }
        }
        // A rule covers its subdomains, so www.x next to x only takes up room below the cap
        val list = allEligible.filterNot { isCoveredByParent(it, allEligible) }
        val total = list.size
        if (total <= cap) {
            return ParsedFilterList(
                domains = list,
                totalEligibleCount = total,
                rawEligibleCount = rawEligibleCount,
                allowlistedDomains = allowlisted
            )
        }
        // Deterministic even-stride selection across the entire list (avoids alphabetical 0..g bias).
        val sampled = ArrayList<String>(cap)
        for (i in 0 until cap) {
            val idx = ((i.toLong() * total) / cap).toInt().coerceIn(0, total - 1)
            sampled.add(list[idx])
        }
        return ParsedFilterList(
            domains = sampled,
            totalEligibleCount = total,
            rawEligibleCount = rawEligibleCount,
            allowlistedDomains = allowlisted
        )
    }

    internal fun applyAllowlistFilter(domains: Collection<String>, allowlisted: Set<String>): List<String> {
        if (allowlisted.isEmpty()) return domains.toList()
        return domains.filterNot { isAllowedBySubtree(it, allowlisted) }
    }

    internal fun isDomainMatchedBySubtree(domain: String, domains: Set<String>): Boolean =
        isAllowedBySubtree(domain, domains)

    private fun isCoveredByParent(domain: String, domains: Set<String>): Boolean {
        val dot = domain.indexOf('.')
        return dot > 0 && isAllowedBySubtree(domain.substring(dot + 1), domains)
    }

    private fun isAllowedBySubtree(domain: String, allowlisted: Set<String>): Boolean {
        if (domain in allowlisted) return true
        var idx = domain.indexOf('.')
        while (idx > 0 && idx + 1 < domain.length) {
            if (domain.substring(idx + 1) in allowlisted) return true
            idx = domain.indexOf('.', idx + 1)
        }
        return false
    }

    internal fun looksLikeHtmlErrorPage(rawText: String): Boolean {
        val prefix = rawText.trimStart().take(64).lowercase()
        return prefix.startsWith("<!doctype html") ||
            prefix.startsWith("<html") ||
            prefix.startsWith("<head") ||
            prefix.startsWith("<body") ||
            prefix.startsWith("<?xml")
    }

    private inline fun forEachExtractedDomain(line: String, onCandidate: (String) -> Unit) {
        // 1. Adblock Plus domain anchor rule: ||example.com^ or ||example.com^$important
        if (line.startsWith("||")) {
            val body = line.substring(2)
            val caretIdx = body.indexOf('^')
            if (caretIdx <= 0) return
            // AdGuard ends most of its exceptions with "^|"
            val afterCaret = body.substring(caretIdx + 1).removePrefix("|")
            if (afterCaret.isNotEmpty()) {
                if (!afterCaret.startsWith("$")) return
                val rawOptions = afterCaret.substring(1).lowercase().split(',')
                if (rawOptions.any { opt ->
                        val clean = opt.trim()
                        clean.isEmpty() || clean !in ALLOWED_GLOBAL_OPTIONS
                    }
                ) {
                    return
                }
            }
            val host = body.substring(0, caretIdx).lowercase().trim().trimEnd('.')
            if (host.contains("/") || host.contains("*") || host.contains(":")) return
            onCandidate(host)
            return
        }

        // 2. Hosts file rule: 0.0.0.0 a.example.com b.example.com or 127.0.0.1 ads.example.com
        val noComment = line.substringBefore("#").trim()
        val parts = noComment.split(WHITESPACE_REGEX)
        if (parts.size >= 2 && (parts[0] == "0.0.0.0" || parts[0] == "127.0.0.1" || parts[0] == "::1" || parts[0] == "::")) {
            for (i in 1 until parts.size) {
                val token = parts[i].lowercase().trim().trimEnd('.')
                if (token.isNotEmpty()) onCandidate(token)
            }
            return
        }

        // 3. Wildcard or plain domain list (e.g., OISD domainswild2: *.example.com or example.com)
        if (parts.size == 1 && !noComment.contains("/") && !noComment.contains("$")) {
            val cleaned = noComment.removePrefix("*.").removePrefix(".").lowercase().trim().trimEnd('.')
            if (cleaned.contains(".")) onCandidate(cleaned)
        }
    }

    /**
     * Normalizes user-entered custom AdBlock domain input (stripping schemes, paths, queries, ports,
     * and trailing dots) and rejects wildcards, control chars, IP literals, and invalid domains.
     */
    fun normalizeCustomDomain(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isISOControl() || it.isWhitespace() }) return null
        if (trimmed.contains("*")) return null
        val noScheme = trimmed
            .removePrefix("domain:")
            .substringAfter("://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore(':')
            .trim()
            .trimEnd('.')
            .lowercase()
        if (noScheme.isEmpty() || noScheme in IGNORED_HOSTS) return null
        return if (DOMAIN_REGEX.matches(noScheme)) noScheme else null
    }

    private val BUILTIN_DOMAIN_SET: Set<String> by lazy {
        HashSet<String>(BUILTIN_GLOBAL_AD_DOMAINS.size + BUILTIN_CN_AD_DOMAINS.size + XrayConfigBuilder.DEFAULT_ADBLOCK_DOMAINS.size).apply {
            addAll(BUILTIN_GLOBAL_AD_DOMAINS)
            addAll(BUILTIN_CN_AD_DOMAINS)
            addAll(XrayConfigBuilder.DEFAULT_ADBLOCK_DOMAINS)
        }
    }

    fun isCustomDomainCoveredByBuiltin(domain: String): Boolean {
        val clean = normalizeCustomDomain(domain) ?: return false
        return isAllowedBySubtree(clean, BUILTIN_DOMAIN_SET) || AdBlockBuiltinDomains.matchesCnRegex(clean)
    }

    internal fun normalizedAllowedSet(settings: VpnSettings): Set<String> =
        settings.effectiveAllowedDomains.mapNotNull { normalizeCustomDomain(it) }.toSet()

    private fun cacheDir(context: Context): File =
        File(context.filesDir, "adblock_cache").apply { mkdirs() }

    internal fun cacheFileForListId(context: Context, listId: String): File =
        cacheFileForId(context, listId)

    internal fun cacheFileForId(context: Context, listId: String): File =
        File(cacheDir(context), "${listId.replace(SAFE_LIST_ID_REGEX, "_")}.domains")

    fun customListId(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.trim().toByteArray(Charsets.UTF_8))
        val hex = digest.take(6).joinToString("") { "%02x".format(it) }
        return "custom_$hex"
    }

    /**
     * Returns true if any enabled downloadable/custom list already has a cache file written by an
     * older parser format (missing `# format_v=2`), so background Wi-Fi refresh upgrades it promptly.
     */
    fun hasOutdatedCacheFormat(
        context: Context,
        enabledListIds: List<String>,
        customUrls: List<String> = emptyList(),
        geositeAdsEnabled: Boolean = true
    ): Boolean = outdatedRemoteListIds(context, enabledListIds, customUrls, geositeAdsEnabled).isNotEmpty()

    /** The lists to fetch again because of their format. One that failed a short time ago waits like a missing one. */
    internal fun outdatedRemoteListIds(
        context: Context,
        enabledListIds: List<String>,
        customUrls: List<String> = emptyList(),
        geositeAdsEnabled: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> = buildList {
        val attempts = AdBlockListAttempts.read(context)
        val expectedHeader = "$META_FORMAT_PREFIX$CACHE_FORMAT_VERSION"
        val downloadableIds = BUILTIN_LISTS.filter { it.id in enabledListIds && it.url.isNotBlank() }.map { it.id }
        val customIds = customUrls.filter { it.isNotBlank() }.map { customListId(it) }
        for (id in downloadableIds + customIds) {
            val file = cacheFileForId(context, id)
            if (!file.exists()) continue
            var formatLine = ""
            var geositeDedupedLine: String? = null
            runCatching {
                file.bufferedReader(Charsets.UTF_8).use { reader ->
                    for (i in 0 until 4) {
                        val line = reader.readLine()?.trim() ?: break
                        if (line.isEmpty() || !line.startsWith("#")) break
                        if (i == 0) formatLine = line
                        else if (line.startsWith(META_GEOSITE_DEDUPED_PREFIX)) geositeDedupedLine = line
                    }
                }
            }
            val isOutdated = formatLine != expectedHeader ||
                (!geositeAdsEnabled && geositeDedupedLine != "${META_GEOSITE_DEDUPED_PREFIX}0")
            if (isOutdated && !AdBlockListAttempts.failedRecently(attempts[id], nowMs)) add(id)
        }
    }

    /** True when an enabled remote list has no cache and did not fail in the last 12 h (see [AdBlockListAttempts]). */
    fun hasMissingRemoteCache(
        context: Context,
        enabledListIds: List<String>,
        customUrls: List<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = missingRemoteListIds(context, enabledListIds, customUrls, nowMs).isNotEmpty()

    internal fun remoteListIds(enabledListIds: List<String>, customUrls: List<String>): List<String> =
        BUILTIN_LISTS.filter { it.id in enabledListIds && it.url.isNotBlank() }.map { it.id } +
            customUrls.filter { it.isNotBlank() }.map { customListId(it) }

    /** Enabled remote lists without a cache file, regardless of earlier failures. */
    internal fun uncachedRemoteListIds(context: Context, enabledListIds: List<String>, customUrls: List<String>): List<String> =
        remoteListIds(enabledListIds, customUrls).filter { id -> !cacheFileForId(context, id).exists() }

    /** Enabled remote lists that are missing a cache and are not inside their failure quiet window. */
    internal fun missingRemoteListIds(
        context: Context,
        enabledListIds: List<String>,
        customUrls: List<String>,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> {
        val attempts = AdBlockListAttempts.read(context)
        return uncachedRemoteListIds(context, enabledListIds, customUrls)
            .filterNot { AdBlockListAttempts.failedRecently(attempts[it], nowMs) }
    }

    /** Enabled remote lists whose last download attempt failed. */
    internal fun failedRemoteListIds(context: Context, enabledListIds: List<String>, customUrls: List<String>): List<String> {
        val attempts = AdBlockListAttempts.read(context)
        return remoteListIds(enabledListIds, customUrls).filter { (attempts[it]?.failureCount ?: 0) > 0 }
    }

    /** Rule count before geosite dedupe from the last good download, or 0 when unknown (no cache or an older cache). */
    private fun readRawEligibleCount(file: File): Int = runCatching {
        file.useLines { lines ->
            lines.takeWhile { it.startsWith("#") }
                .firstOrNull { it.startsWith(META_RAW_ELIGIBLE_PREFIX) }
                ?.removePrefix(META_RAW_ELIGIBLE_PREFIX)?.trim()?.toIntOrNull()
        }
    }.getOrNull() ?: 0

    fun getCachedDomainCount(context: Context, listId: String): Int =
        getCachedDomainStats(context, listId).first

    /** Returns `(keptCount, totalEligibleCount)` for a built-in or cached filter list. */
    fun getCachedDomainStats(context: Context, listId: String): Pair<Int, Int> {
        val bundled = BUILTIN_LISTS.find { it.id == listId }?.bundledDomains.orEmpty()
        if (bundled.isNotEmpty()) return bundled.size to bundled.size
        val file = cacheFileForId(context, listId)
        if (!file.exists()) return 0 to 0
        return runCatching {
            var kept = 0
            var totalEligible: Int? = null
            file.useLines { lines ->
                lines.forEach { raw ->
                    val line = raw.trim()
                    if (line.isEmpty()) return@forEach
                    if (line.startsWith(META_ELIGIBLE_PREFIX)) {
                        totalEligible = line.removePrefix(META_ELIGIBLE_PREFIX).trim().toIntOrNull()
                    } else if (!line.startsWith("#")) {
                        kept++
                    }
                }
            }
            kept to (totalEligible?.coerceAtLeast(kept) ?: kept)
        }.getOrDefault(0 to 0)
    }

    /**
     * Evaluates a manual "Update lists" run so offline bundled lists never falsely mark failed remote lists as fresh.
     */
    fun evaluateManualUpdateOutcome(results: List<AdBlockListStatus>): ManualUpdateOutcome {
        val remoteResults = results.filter { r ->
            BUILTIN_LISTS.find { it.id == r.listId }?.url?.isNotBlank() != false
        }
        return if (remoteResults.isNotEmpty()) {
            val remoteOk = remoteResults.count { it.success }
            ManualUpdateOutcome(
                okCount = remoteOk,
                totalCount = remoteResults.size,
                shouldMarkFresh = remoteOk > 0,
                hasRemoteLists = true
            )
        } else {
            ManualUpdateOutcome(
                okCount = results.count { it.success },
                totalCount = results.size,
                shouldMarkFresh = false,
                hasRemoteLists = false
            )
        }
    }

    /** Removes cached `custom_*.domains` files whose URLs are no longer in [activeCustomUrls]. */
    fun pruneUnusedCustomCaches(context: Context, activeCustomUrls: List<String>) {
        val dir = cacheDir(context)
        val keep = activeCustomUrls.asSequence()
            .filter { it.isNotBlank() }
            .map { "${customListId(it).replace(SAFE_LIST_ID_REGEX, "_")}.domains" }
            .toHashSet()
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith("custom_") && file.name.endsWith(".domains") && file.name !in keep) {
                runCatching { file.delete() }
            }
        }
    }

    /**
     * Loads deduplicated cached domains for all enabled built-in and custom lists, applying cross-list `@@`
     * exceptions and user [customAllowedDomains], and reporting whether [maxTotalDomains] truncated later lists.
     */
    fun loadCachedDomainsWithStatus(
        context: Context,
        enabledListIds: List<String>,
        customUrls: List<String> = emptyList(),
        maxTotalDomains: Int = MAX_TOTAL_DOMAINS,
        customAllowedDomains: List<String> = emptyList()
    ): CachedDomainLoadResult {
        val bundledMerged = LinkedHashSet<String>(minOf(maxTotalDomains, 512))
        val remoteMerged = LinkedHashSet<String>(minOf(maxTotalDomains, 16_384))
        val userAllow = HashSet<String>().apply {
            customAllowedDomains.forEach { raw -> normalizeCustomDomain(raw)?.let { add(it) } }
        }
        val remoteCrossListAllow = HashSet<String>()
        var capReached = false
        val bundledById = BUILTIN_LISTS.associate { it.id to it.bundledDomains }
        val (bundledIds, remoteIds) = enabledListIds.partition { bundledById[it].orEmpty().isNotEmpty() }
        val sortedRemoteIds = remoteIds.sortedBy { REMOTE_LOAD_PRIORITY[it] ?: 100 }
        for (id in bundledIds) {
            for (d in bundledById[id].orEmpty()) {
                if (bundledMerged.size >= maxTotalDomains) {
                    if (d !in bundledMerged) capReached = true
                    continue
                }
                bundledMerged.add(d)
            }
        }
        for (id in customUrls.map { customListId(it) } + sortedRemoteIds) {
            val file = cacheFileForId(context, id)
            if (!file.exists()) continue
            runCatching {
                file.useLines { lines ->
                    for (line in lines) {
                        val clean = line.trim()
                        if (clean.isEmpty()) continue
                        if (clean.startsWith(META_ALLOW_PREFIX)) {
                            val allowDom = clean.removePrefix(META_ALLOW_PREFIX).trim()
                            if (allowDom.isNotEmpty()) remoteCrossListAllow.add(allowDom)
                            continue
                        }
                        if (clean.startsWith("#")) continue
                        if (isAllowedBySubtree(clean, bundledMerged) || isCoveredByParent(clean, remoteMerged) || AdBlockListSafety.isUnsafeListRule(clean)) continue
                        if (bundledMerged.size + remoteMerged.size >= maxTotalDomains) {
                            if (clean !in remoteMerged) capReached = true
                            continue
                        }
                        remoteMerged.add(clean)
                    }
                }
            }
        }
        if (remoteCrossListAllow.isNotEmpty()) {
            remoteMerged.removeAll { isAllowedBySubtree(it, remoteCrossListAllow) }
        }
        val combined = LinkedHashSet<String>(bundledMerged.size + remoteMerged.size).apply {
            addAll(bundledMerged)
            addAll(remoteMerged)
        }
        if (userAllow.isNotEmpty()) {
            combined.removeAll { isAllowedBySubtree(it, userAllow) }
        }
        return CachedDomainLoadResult(domains = combined.toList(), capReached = capReached)
    }

    /**
     * Loads deduplicated cached domains for all enabled built-in and custom lists.
     * Pure local file read — zero network traffic on VPN connect for fast startup & low battery.
     */
    fun loadCachedDomains(
        context: Context,
        enabledListIds: List<String>,
        customUrls: List<String> = emptyList(),
        maxTotalDomains: Int = MAX_TOTAL_DOMAINS,
        customAllowedDomains: List<String> = emptyList()
    ): List<String> {
        val allowKey = customAllowedDomains.joinToString(",")
        val cacheKey = "${enabledListIds.joinToString(",")}|${customUrls.joinToString(",")}|$maxTotalDomains|$allowKey"
        cachedDomainSnapshot?.takeIf { it.key == cacheKey }?.let { return it.domains }
        val result = loadCachedDomainsWithStatus(
            context = context,
            enabledListIds = enabledListIds,
            customUrls = customUrls,
            maxTotalDomains = maxTotalDomains,
            customAllowedDomains = customAllowedDomains
        ).domains
        if (result.size <= MAX_IN_MEMORY_SNAPSHOT_DOMAINS) {
            cachedDomainSnapshot = CachedDomainSnapshot(cacheKey, result)
        } else {
            cachedDomainSnapshot = null
        }
        return result
    }

    /**
     * Downloads and caches all enabled AdBlock filter lists concurrently on [Dispatchers.IO].
     */
    suspend fun updateEnabledLists(
        context: Context,
        enabledListIds: List<String>,
        customUrls: List<String> = emptyList(),
        onlyListIds: Set<String>? = null,
        excludeGeositeAds: Boolean = true
    ): AdBlockUpdateSummary = withContext(Dispatchers.IO) {
        val targets = mutableListOf<AdBlockFilterList>()
        BUILTIN_LISTS.filter { it.id in enabledListIds }.forEach { targets.add(it) }
        customUrls.filter { it.isNotBlank() }.forEach { rawUrl ->
            val url = rawUrl.trim()
            targets.add(
                AdBlockFilterList(
                    id = customListId(url),
                    name = url.substringAfter("://").take(36),
                    description = "Custom filter list",
                    url = url
                )
            )
        }

        // Retries download only the lists that failed (or are missing), never every list again
        if (onlyListIds != null) targets.retainAll { it.id in onlyListIds }

        // Extract geosite:category-ads-all once per update when enabled so EasyList/remote lists don't duplicate
        // rules already handled natively by Xray's geosite.dat (significantly cuts Go domain-matcher PSS).
        val geositeAds = if (excludeGeositeAds) {
            // A missing/corrupt geosite.dat must not abort the whole list update
            runCatching {
                VpnServiceRuntimeSupport.ensureGeoAssetsExtracted(context, context.filesDir)
                GeositeAdsReader.loadOrBuildAdsSet(context)
            }.getOrDefault(GeositeAdsSet.EMPTY)
        } else {
            GeositeAdsSet.EMPTY
        }

        // At most two downloads at once: each body is held whole in memory while it is parsed.
        val downloadGate = Semaphore(2)
        val statuses = coroutineScope {
            targets.map { list ->
                async { downloadGate.withPermit {
                    if (list.bundledDomains.isNotEmpty() && list.url.isBlank()) {
                        return@async AdBlockListStatus(
                            listId = list.id,
                            name = list.name,
                            domainCount = list.bundledDomains.size,
                            success = true
                        )
                    }
                    try {
                        val rawText = downloadWithMirror(list)
                        if (looksLikeHtmlErrorPage(rawText)) {
                            throw IllegalStateException("Received HTML/captive-portal page instead of filter list; keeping previous cache")
                        }
                        val parsed = parseFilterListWithStats(rawText, MAX_DOMAINS_PER_LIST, excludeMatchedBy = geositeAds)
                        val domains = parsed.domains
                        if (domains.isEmpty() && parsed.rawEligibleCount == 0) {
                            throw IllegalStateException("Parsed 0 valid domains; keeping previous cache")
                        }
                        val targetFile = cacheFileForId(context, list.id)
                        val previousRaw = readRawEligibleCount(targetFile)
                        if (AdBlockListSafety.isSuspiciousShrink(previousRaw, parsed.rawEligibleCount, System.currentTimeMillis() - targetFile.lastModified())) {
                            throw IllegalStateException("List shrank from $previousRaw to ${parsed.rawEligibleCount} rules; keeping previous cache")
                        }
                        // Unique temp file: the background refresh worker and a manual "Update lists" may run together
                        val tmpFile = File.createTempFile(targetFile.name, ".tmp", targetFile.parentFile)
                        try {
                            tmpFile.bufferedWriter(Charsets.UTF_8).use { writer ->
                                writer.write(META_FORMAT_PREFIX)
                                writer.write(CACHE_FORMAT_VERSION.toString())
                                writer.newLine()
                                writer.write(META_GEOSITE_DEDUPED_PREFIX)
                                writer.write(if (excludeGeositeAds) "1" else "0")
                                writer.newLine()
                                writer.write(META_RAW_ELIGIBLE_PREFIX)
                                writer.write(parsed.rawEligibleCount.toString())
                                writer.newLine()
                                if (parsed.totalEligibleCount > domains.size) {
                                    writer.write(META_ELIGIBLE_PREFIX)
                                    writer.write(parsed.totalEligibleCount.toString())
                                    writer.newLine()
                                }
                                parsed.allowlistedDomains.asSequence()
                                    .sorted()
                                    .take(MAX_PERSISTED_ALLOWLIST_PER_LIST)
                                    .forEach { allowed ->
                                        writer.write(META_ALLOW_PREFIX)
                                        writer.write(allowed)
                                        writer.newLine()
                                    }
                                for (i in domains.indices) {
                                    writer.write(domains[i])
                                    writer.newLine()
                                }
                            }
                            if (!tmpFile.renameTo(targetFile)) {
                                tmpFile.copyTo(targetFile, overwrite = true)
                            }
                        } finally {
                            if (tmpFile.exists()) tmpFile.delete()
                        }
                        AdBlockListStatus(
                            listId = list.id,
                            name = list.name,
                            domainCount = domains.size,
                            success = true,
                            totalEligibleCount = parsed.totalEligibleCount
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AdBlockListStatus(
                            listId = list.id,
                            name = list.name,
                            domainCount = getCachedDomainCount(context, list.id),
                            success = false,
                            error = e.localizedMessage ?: "Download failed"
                        )
                    }
                }
                }
            }.awaitAll()
        }

        AdBlockListAttempts.record(
            context,
            statuses.filter { st -> targets.any { it.id == st.listId && it.url.isNotBlank() } }.associate { it.listId to it.success }
        )
        invalidateDomainCache()
        val totalUnique = loadCachedDomains(context, enabledListIds, customUrls).size
        AdBlockUpdateSummary(
            results = statuses,
            totalUniqueDomains = totalUnique,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    private const val MAX_DOWNLOAD_BYTES = 8 * 1024 * 1024

    internal fun isValidRemoteListUrl(rawUrl: String): Boolean {
        val clean = rawUrl.trim()
        if (clean.isEmpty() || clean.any { it <= ' ' }) return false
        if (!clean.startsWith("https://", ignoreCase = true) && !clean.startsWith("http://", ignoreCase = true)) return false
        val host = clean.substringAfter("://").takeWhile { it !in "/?#" }.substringAfterLast('@')
        // An IPv6 address, or a name with a dot in it
        return host.startsWith("[") || host.substringBefore(':').split('.').let { parts -> parts.size > 1 && parts.none { it.isEmpty() } }
    }

    /** Test-only hook replacing the HTTP download of a filter list. */
    @Volatile
    internal var downloadOverride: (suspend (String) -> String)? = null

    /** GitHub's raw host is blocked in China; jsDelivr serves the same files. Only for the app's own lists. */
    internal fun mirrorUrl(url: String): String? =
        GITHUB_RAW_REGEX.matchEntire(url)?.destructured?.let { (repo, branch, path) -> "https://cdn.jsdelivr.net/gh/$repo@$branch/$path" }

    private val GITHUB_RAW_REGEX = Regex("""https://raw\.githubusercontent\.com/([^/]+/[^/]+)/([^/]+)/(.+)""")

    private suspend fun downloadWithMirror(list: AdBlockFilterList): String {
        val mirror = mirrorUrl(list.url).takeIf { BUILTIN_LISTS.any { it.id == list.id } } ?: return downloadText(list.url)
        return try {
            downloadText(list.url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            com.opsdeck.app.model.SafeLog.d("AdBlockListManager", "${list.id}: using the mirror after ${e.javaClass.simpleName}")
            downloadText(mirror)
        }
    }

    private suspend fun downloadText(urlString: String): String {
        currentCoroutineContext().ensureActive()
        downloadOverride?.let { return it(urlString.trim()) }
        val cleanUrl = urlString.trim()
        require(isValidRemoteListUrl(cleanUrl)) { "This is not a complete web address" }
        val resp = HttpTransport.executeSuspend(
            method = "GET",
            // Android blocks unencrypted downloads of this app, and most servers offer the same list encrypted
            url = if (cleanUrl.startsWith("http://", ignoreCase = true)) "https://" + cleanUrl.substring("http://".length) else cleanUrl,
            headers = mapOf("User-Agent" to "OpsDeck-AdBlock/1.0"),
            connectTimeoutMs = 12_000,
            readTimeoutMs = 20_000,
            maxResponseBytes = MAX_DOWNLOAD_BYTES
        )
        if (!resp.isSuccessful) {
            throw IllegalStateException("HTTP ${resp.code}")
        }
        if (resp.truncated) {
            // A cut list would lose its tail and could turn the last partial line into a different domain
            throw IllegalStateException("List is larger than ${MAX_DOWNLOAD_BYTES / (1024 * 1024)} MB; keeping previous cache")
        }
        return resp.body
    }
}
