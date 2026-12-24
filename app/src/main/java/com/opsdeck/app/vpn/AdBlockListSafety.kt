package com.opsdeck.app.vpn

/** Guards against remote filter lists that would block far more than ads. Never applied to the user's own blocklist. */
internal object AdBlockListSafety {

    /** Link shorteners listed as trackers (Peter Lowe): blocking them breaks every link shared from the app. */
    private val NEVER_BLOCK_FROM_LISTS = setOf("t.co")

    /** Country second-level suffixes such as `com.cn` or `co.uk`; `||com.cn^` would block every site under it. */
    private val COUNTRY_SUFFIX_REGEX = Regex("""^(?:com|co|net|org|gov|edu|ac|gob|mil)\.[a-z]{2}$""")

    /** Push SDK hosts (JPush, Getui) that ad lists block although many Chinese apps need them for notifications. */
    val PUSH_SERVICE_DOMAINS: List<String> =
        listOf("jpush.cn", "jpush.io", "getui.cn", "getui.com", "getui.net", "igexin.com", "gepush.com")

    /** A list this much smaller than its last good download is treated as broken, not as a real update. */
    private const val SHRINK_MIN_PREVIOUS_RULES = 1_000
    private const val SHRINK_DIVISOR = 4

    /** An old cache no longer vetoes a smaller list, so a list that really shrank recovers by itself. */
    private const val SHRINK_GUARD_MAX_CACHE_AGE_MS = 14L * 24 * 3600_000L

    fun isUnsafeListRule(domain: String): Boolean =
        domain in NEVER_BLOCK_FROM_LISTS || (domain.length <= 6 && COUNTRY_SUFFIX_REGEX.matches(domain))

    /** Both counts are taken before geosite dedupe, so toggling geosite ads never looks like a shrink. */
    fun isSuspiciousShrink(previousRawCount: Int, newRawCount: Int, cacheAgeMs: Long): Boolean =
        previousRawCount >= SHRINK_MIN_PREVIOUS_RULES &&
            newRawCount < previousRawCount / SHRINK_DIVISOR &&
            cacheAgeMs in 0L until SHRINK_GUARD_MAX_CACHE_AGE_MS
}
