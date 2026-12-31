package com.opsdeck.app.vpn

import android.content.Context
import androidx.compose.runtime.Immutable
import java.util.Locale

enum class AdBlockDomainVerdict {
    INVALID,
    ALLOWED_BY_USER,
    BLOCKED_CUSTOM,
    BLOCKED_FILTER,
    NOT_BLOCKED
}

@Immutable
data class AdBlockDomainInspection(
    val normalizedDomain: String,
    val verdict: AdBlockDomainVerdict,
    val matchedSources: List<String> = emptyList()
)

/**
 * Pure domain lookup tester explaining whether a domain would be blocked under the current
 * [VpnSettings], which rule sources match it, and whether the user allowlist or upstream `@@`
 * exceptions unblock it.
 */
object AdBlockDomainInspector {

    const val AD_DNS_NOTE = "No rule here, but ad-blocking DNS (ControlD) has its own list"

    // Fixed names in AdBlockDomainInspection.matchedSources; the page shows the names of its switches for them
    const val SOURCE_OWN_SITES = "Custom Blocklist"
    const val SOURCE_DNS_GUARD = "Stop apps from going around it"
    const val SOURCE_GEOSITE = "Xray Geosite Ads"
    const val SOURCE_GLOBAL = "Global Ad-Free"
    const val SOURCE_CN = "CN Apps Ad-Free"
    const val REASON_SMS = "Sends SMS login codes"
    const val REASON_NUMBER = "Signs in with the phone number"
    const val REASON_WECHAT = "Shows pictures and videos in WeChat"
    const val REASON_EMAIL = "Keeps links in e-mails working"
    const val REASON_EXCEPTION = "Allowlisted by filter list @@ exception"
    const val OWN_LIST_PREFIX = "Custom list ("
    const val OVER_LIMIT_SUFFIX = ", but over the limit for all lists together"

    fun formatCompactRuleCount(count: Int): String = when {
        count >= 1_000 -> String.format(Locale.US, "%.1f", count / 1000.0).removeSuffix(".0") + "k"
        else -> count.coerceAtLeast(0).toString()
    }

    fun inspect(context: Context, rawInput: String, settings: VpnSettings): AdBlockDomainInspection {
        val domain = AdBlockListManager.normalizeCustomDomain(rawInput)
            ?: return AdBlockDomainInspection(rawInput.trim(), AdBlockDomainVerdict.INVALID)

        val customBlocked = settings.customBlockedDomains
            .mapNotNull { AdBlockListManager.normalizeCustomDomain(it) }
            .toSet()
        val suffixes = buildDomainSuffixes(domain)
        val allowedEntries = settings.effectiveAllowedDomains.mapNotNull { AdBlockListManager.normalizeCustomDomain(it) }.toSet()
        // The more exact of the user's entries wins, by the same rule as in the tunnel
        val ownBlockWins = XrayConfigBuilder.ownBlocksBelowAllowed(settings.customBlockedDomains, allowedEntries).any { it in suffixes }

        if (!ownBlockWins && AdBlockListManager.isDomainMatchedBySubtree(domain, settings.keptPushDomains.toSet())) {
            return AdBlockDomainInspection(domain, AdBlockDomainVerdict.ALLOWED_BY_USER, listOf("Keep push services"))
        }

        val userAllowed = settings.customAllowedDomains
            .mapNotNull { AdBlockListManager.normalizeCustomDomain(it) }
            .toSet()
        if (!ownBlockWins && AdBlockListManager.isDomainMatchedBySubtree(domain, userAllowed)) {
            return AdBlockDomainInspection(
                normalizedDomain = domain,
                verdict = AdBlockDomainVerdict.ALLOWED_BY_USER,
                matchedSources = listOf("User Allowlist")
            )
        }

        if (AdBlockListManager.isDomainMatchedBySubtree(domain, settings.keptEmailLinkDomains.toSet())) {
            val reason = when {
                AdBlockListSafety.SMS_CODE_DOMAIN in suffixes -> REASON_SMS
                AdBlockListSafety.NUMBER_LOGIN_DOMAINS.any { it in suffixes } -> REASON_NUMBER
                AdBlockListSafety.WECHAT_MEDIA_DOMAINS.any { it in suffixes } -> REASON_WECHAT
                else -> REASON_EMAIL
            }
            return AdBlockDomainInspection(domain, AdBlockDomainVerdict.NOT_BLOCKED, listOf(reason))
        }

        val sources = mutableListOf<String>()
        val blockedCustom = AdBlockListManager.isDomainMatchedBySubtree(domain, customBlocked)
        if (blockedCustom) sources += SOURCE_OWN_SITES

        if (settings.strictAdBlockDnsGuard && XrayConfigBuilder.isRefusedByDnsGuard(domain)) sources += SOURCE_DNS_GUARD

        val appCtx = context.applicationContext ?: context
        if (settings.effectiveGeositeAdsEnabled) {
            val geositeAds = runCatching { GeositeAdsReader.loadOrBuildAdsSet(appCtx) }.getOrDefault(GeositeAdsSet.EMPTY)
            if (geositeAds.matches(domain)) sources += SOURCE_GEOSITE
        }

        if (AdBlockListManager.LIST_GLOBAL_AD_FREE in settings.enabledAdBlockListIds) {
            val globalSet = (AdBlockListManager.BUILTIN_GLOBAL_AD_DOMAINS + XrayConfigBuilder.DEFAULT_ADBLOCK_DOMAINS).toSet()
            if (AdBlockListManager.isDomainMatchedBySubtree(domain, globalSet)) sources += SOURCE_GLOBAL
        }
        if (AdBlockListManager.LIST_CN_AD_FREE in settings.enabledAdBlockListIds) {
            if (AdBlockListManager.isDomainMatchedBySubtree(domain, AdBlockListManager.BUILTIN_CN_AD_DOMAINS.toSet()) ||
                AdBlockBuiltinDomains.matchesCnRegex(domain)
            ) {
                sources += SOURCE_CN
            }
        }

        // Candidate suffixes for exact/parent matching against cached remote lists and cross-list @@ exceptions.
        val remoteMatches = mutableListOf<Pair<String, Set<String>>>()
        val listAllowed = HashSet<String>()
        val remoteEntries = AdBlockListManager.BUILTIN_LISTS
            .filter { it.id in settings.enabledAdBlockListIds && it.url.isNotBlank() }
            .map { it.id to it.name } +
            settings.customAdBlockListUrls
                .filter { it.isNotBlank() }
                .map { url -> AdBlockListManager.customListId(url) to "$OWN_LIST_PREFIX${url.substringAfter("://").take(24)})" }

        for ((id, label) in remoteEntries) {
            val file = AdBlockListManager.cacheFileForListId(appCtx, id)
            if (!file.exists()) continue
            val matchedRules = HashSet<String>()
            runCatching {
                file.useLines { lines ->
                    for (rawLine in lines) {
                        val line = rawLine.trim()
                        if (line.isEmpty()) continue
                        if (line.startsWith(AdBlockListManager.ALLOW_META_PREFIX)) {
                            val allowed = line.removePrefix(AdBlockListManager.ALLOW_META_PREFIX).trim()
                            if (allowed in suffixes) listAllowed.add(allowed)
                            continue
                        }
                        if (line.startsWith("#")) continue
                        if (line in suffixes && !AdBlockListSafety.isUnsafeListRule(line)) matchedRules.add(line)
                    }
                }
            }
            if (matchedRules.isNotEmpty()) remoteMatches += label to matchedRules
        }

        // An `@@` exception removes the rules at or below it; a blocked parent above it still blocks this domain.
        val blockingLists = remoteMatches.filter { (_, rules) -> rules.any { !AdBlockListManager.isDomainMatchedBySubtree(it, listAllowed) } }.map { it.first }
        val overLimit = blockingLists.isNotEmpty() && isOverLimit(appCtx, domain, settings)
        if (!overLimit) sources += blockingLists

        return when {
            blockedCustom -> AdBlockDomainInspection(domain, AdBlockDomainVerdict.BLOCKED_CUSTOM, sources)
            sources.isNotEmpty() -> AdBlockDomainInspection(domain, AdBlockDomainVerdict.BLOCKED_FILTER, sources)
            overLimit -> AdBlockDomainInspection(
                domain, AdBlockDomainVerdict.NOT_BLOCKED, listOf("In ${blockingLists.joinToString()}$OVER_LIMIT_SUFFIX")
            )
            listAllowed.isNotEmpty() -> AdBlockDomainInspection(
                domain,
                AdBlockDomainVerdict.NOT_BLOCKED,
                listOf(REASON_EXCEPTION)
            )
            else -> AdBlockDomainInspection(
                domain,
                AdBlockDomainVerdict.NOT_BLOCKED,
                if (settings.useAdBlockDns) listOf(AD_DNS_NOTE) else emptyList()
            )
        }
    }

    /** Too many lists at once: the rules past the limit never reach the tunnel. */
    private fun isOverLimit(context: Context, domain: String, settings: VpnSettings): Boolean {
        val loaded = AdBlockListManager.loadCachedDomainsWithStatus(context, settings.enabledAdBlockListIds, settings.customAdBlockListUrls)
        return loaded.capReached && !AdBlockListManager.isDomainMatchedBySubtree(domain, loaded.domains.toSet())
    }

    private fun buildDomainSuffixes(domain: String): Set<String> {
        val out = HashSet<String>(4)
        out.add(domain)
        var dot = domain.indexOf('.')
        while (dot > 0 && dot + 1 < domain.length) {
            out.add(domain.substring(dot + 1))
            dot = domain.indexOf('.', dot + 1)
        }
        return out
    }
}
