package com.opsdeck.app.vpn

/**
 * Kinds of traffic that can take another way out than the VPN server in use. Saved by their names, so these must not
 * change. What belongs to a kind is here; its texts and apps are in `TrafficKindInfo.kt` of the app.
 */
enum class TrafficKind(
    /** Its short name in the core. */
    val tag: String,
    /** Its name in the event list, which is English only. */
    val label: String,
    /** Known sites, each with everything below it. */
    val sites: List<String> = emptyList(),
    /** The category of the bundled site database that has more of its sites. */
    val geosite: String? = null,
    /** The country of the bundled address database whose addresses belong to it. */
    val geoip: String? = null,
    /** Countries with servers that suit it, the best first. None: without a choice of the user it goes direct. */
    val countries: List<String> = emptyList(),
    /** Countries its services refuse, in both spellings a server can have. */
    val refusedCountries: Set<String> = emptySet(),
    /**
     * It does not work without a server in a country it accepts. So it is never sent direct because its servers fail, and
     * servers of other countries stand in for them. The other kinds use what all other traffic uses then.
     */
    val needsServer: Boolean = false,
    /**
     * Its sites answer from addresses of other kinds and are opened inside their apps, so its rules come before theirs.
     * Without a route of its own it leaves like all other traffic, also where its addresses belong to another country.
     */
    val goesFirst: Boolean = false
) {
    AI(
        tag = "ai", label = "AI", sites = AiCatalog.SITES, geosite = "category-ai-!cn",
        // The United States have every service. After them the nearest to China and Hong Kong, which only stand in
        countries = listOf("US", "JP", "KR", "SG", "TW", "GB", "DE"),
        refusedCountries = setOf(
            "HK", "HKG", "CN", "CHN", "MO", "MAC", "RU", "RUS", "BY", "BLR", "IR", "IRN", "KP", "PRK", "SY", "SYR", "CU", "CUB"
        ),
        needsServer = true, goesFirst = true
    ),
    HONG_KONG(tag = "hk", label = "Hong Kong sites", sites = listOf("hk") + HongKongCatalog.SITES, geoip = "hk", countries = listOf("HK")),
    CHINA(tag = "cn", label = "Chinese sites", geosite = "cn", geoip = "cn")
}
