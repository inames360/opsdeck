package com.opsdeck.app.vpn

enum class PerAppProxyMode {
    ALL_APPS,

    /** The selected apps connect directly, all others use the VPN. */
    BYPASS_SELECTED,

    /** Only the selected apps use the VPN. */
    ONLY_SELECTED
}

enum class PerAppPresetApplyMode {
    REPLACE,
    MERGE
}

data class PerAppPreset(
    val id: String,
    val label: String,
    val shortLabel: String,
    val description: String,
    val targetMode: PerAppProxyMode,
    val exactPackages: List<String>,
    val packagePrefixes: List<String> = emptyList(),
    val excludedPackages: Set<String> = emptySet()
)

data class ResolvedPerAppPreset(
    val exactMatched: List<String>,
    val prefixMatched: List<String>
) {
    val packages: List<String> get() = exactMatched + prefixMatched
    val totalCount: Int get() = exactMatched.size + prefixMatched.size
    val autoDetectedCount: Int get() = prefixMatched.size
}

data class PerAppPresetApplyResult(
    val mode: PerAppProxyMode,
    val packages: List<String>,
    val addedCount: Int,
    val autoDetectedCount: Int,
    val matchedCount: Int
)

/**
 * Curated Per-App VPN presets and publisher-prefix auto-detection rules.
 *
 * Known exact package IDs cover existing apps (including Claude Duet `com.anthropic.aibo`,
 * Sora `com.openai.sora`, Google Flow `com.google.android.apps.labs.whisk`, Google Antigravity,
 * Genspark, etc.), while `packagePrefixes` auto-detect newly released sibling apps from the same
 * AI/Labs publisher on the device without waiting for a hardcoded list update.
 */
object PerAppPresets {

    const val DEFAULT_SELF_PACKAGE = "com.opsdeck.app"

    /** In the AI group because AI apps need them, but not AI apps themselves. */
    val NON_EXCLUSIVE_AI_RUNTIME_PACKAGES = setOf(
        "com.google.android.gms",
        "com.github.android",
        "com.microsoft.office.officehubrow"
    )

    private val AI_PACKAGE_PREFIXES = listOf(
        "com.anthropic.",
        "com.openai.",
        "ai.perplexity.",
        "ai.x.",
        "ai.mistral.",
        "io.elevenlabs.",
        "com.suno.",
        "tech.butterfly.",
        "ai.character.",
        "ai.inflection.",
        "ai.mainfunc.",
        "com.replit.",
        "com.poe.",
        "com.heygen.",
        "com.google.android.apps.labs."
    ).distinct()

    private val GOOGLE_EXACT_PACKAGES = listOf(
        "com.android.vending",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.gm",
        "com.google.android.youtube",
        "com.google.android.apps.youtube.music",
        "com.google.android.apps.maps",
        "com.google.android.apps.photos",
        "com.google.android.apps.docs",
        "com.google.android.apps.docs.editors.docs",
        "com.google.android.apps.docs.editors.sheets",
        "com.google.android.apps.docs.editors.slides",
        "com.google.android.keep",
        "com.google.android.calendar",
        "com.google.android.apps.translate",
        "com.google.android.googlequicksearchbox",
        "com.google.android.apps.tachyon",
        "com.google.android.apps.dynamite",
        "com.google.android.apps.googlevoice",
        "com.google.android.apps.magazines",
        "com.google.android.apps.subscriptions.red",
        "com.google.android.apps.chromecast.app",
        "com.google.android.apps.walletnfcrel",
        "com.google.android.apps.authenticator2",
        "com.google.android.apps.bard",
        "com.google.android.apps.labs.language.tailwind",
        "com.google.android.apps.labs.whisk",
        "com.google.android.apps.antigravity",
        "com.android.chrome"
    ).distinct()

    private val GOOGLE_PACKAGE_PREFIXES = listOf(
        "com.google.android.apps.docs.",
        "com.google.android.apps.labs."
    ).distinct()

    private val SOCIAL_EXACT_PACKAGES = listOf(
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.thunderdog.challegram",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.thoughtcrime.securesms",
        "com.discord",
        "com.twitter.android",
        "com.instagram.android",
        "com.instagram.barcelona",
        "com.facebook.katana",
        "com.facebook.orca",
        "com.reddit.frontpage",
        "xyz.blueskyweb.app",
        "jp.naver.line.android",
        "com.linkedin.android",
        "com.Slack",
        "com.snapchat.android",
        "com.pinterest",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill"
    ).distinct()

    private val BROWSERS_EXACT_PACKAGES = listOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.canary",
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.fenix",
        "com.brave.browser",
        "com.microsoft.emmx",
        "com.vivaldi.browser",
        "com.duckduckgo.mobile.android",
        "company.thebrowser.arc",
        "ai.perplexity.comet",
        "com.opera.browser",
        "com.sec.android.app.sbrowser",
        "org.torproject.torbrowser",
        "com.you.browser"
    ).distinct()

    private val DEV_CLOUD_EXACT_PACKAGES = listOf(
        "com.github.android",
        "com.google.android.apps.antigravity",
        "com.replit.app",
        "com.termux",
        "notion.id",
        "md.obsidian",
        "com.dropbox.android",
        "com.microsoft.skydrive",
        "com.microsoft.office.outlook",
        "com.microsoft.office.officehubrow",
        "com.microsoft.teams",
        "com.azure.authenticator",
        "com.Slack",
        "us.zoom.videomeetings",
        "ch.protonmail.android",
        "me.proton.android.drive",
        "proton.android.pass",
        "com.x8bit.bitwarden",
        "com.onepassword.android"
    ).distinct()

    private val MEDIA_NEWS_EXACT_PACKAGES = listOf(
        "com.google.android.youtube",
        "com.google.android.apps.youtube.music",
        "com.spotify.music",
        "com.netflix.mediaclient",
        "tv.twitch.android.app",
        "com.disney.disneyplus",
        "org.wikipedia",
        "com.substack.app",
        "com.medium.reader",
        "com.lemon.lvoverseas"
    ).distinct()

    private val CN_LOCAL_EXACT_PACKAGES = listOf(
        "com.tencent.mm",
        "com.eg.android.AlipayGphone",
        "com.taobao.taobao",
        "com.jingdong.app.mall",
        "com.sankuai.meituan",
        "me.ele",
        "com.ss.android.ugc.aweme",
        "com.xingin.xhs",
        "tv.danmaku.bili",
        "com.autonavi.minimap",
        "com.baidu.BaiduMap",
        "com.sdu.didi.psnger",
        "com.didiglobal.passenger",
        "com.sina.weibo",
        "com.tencent.mobileqq",
        "com.netease.cloudmusic",
        "com.tencent.qqmusic",
        "com.xunmeng.pinduoduo",
        "com.alibaba.android.rimet",
        "com.ss.android.lark",
        "com.unionpay",
        "ctrip.android.view",
        "com.MobileTicket",
        "com.tencent.qqlive",
        "com.qiyi.video",
        // Shopping. Many of these are only in the stores of Chinese phone makers, not on Google Play.
        "com.taobao.idlefish",                            // Xianyu
        "com.tmall.wireless",                             // Tmall
        "com.alibaba.wireless",                           // 1688
        "com.jd.jxj",                                     // Jingxi
        "com.thestore.main",                              // Yihaodian
        "com.smzdm.client.android",                       // SMZDM
        "com.dianping.v1",                                // Dianping
        "com.oppo.store",
        // Reading, files and input
        "com.dragon.read",                                // Fanqie novels
        "com.phoenix.read",                               // Hongguo short dramas
        "com.heytap.reader",
        "com.quark.browser",
        "com.baidu.netdisk",
        "com.baidu.input_oppo",
        // Bank, phone, traffic police and trains. ICBC (Asia) is a Hong Kong app of its own.
        "com.icbc",
        "com.unionpay.tsmservice",
        "com.sinovatech.unicom.ui",                       // China Unicom
        "com.tmri.app.main",                              // 12123
        "com.yipiao",                                     // Zhixing
        // Home
        "com.xiaomi.smarthome",
        "com.midea.ai.appliances",
        "com.tcl.tclplus",
        "com.videogo",                                    // EZVIZ
        // Chinese AI services, which work without a VPN
        "com.larus.nova",
        "com.aliyun.tongyi",                              // Qwen
        "com.bytedance.android.doubaoime",
        "com.moonshot.kimichat",
        "com.deepseek.chat",
        // Verified additions (1.1.0-rc.11)
        "cmb.pb",                                         // China Merchants Bank
        "cn.gov.pbc.dcep",                                // Digital RMB (e-CNY)
        "com.greenpoint.android.mc10086.activity",        // China Mobile
        "com.ct.client",                                  // China Telecom
        "com.sf.activity",                                // SF Express CN (HK uses com.sf.hmto)
        "com.cainiao.wireless",                           // Cainiao
        "com.starbucks.cn",                               // Starbucks China (HK uses com.starbucks.hk)
        "com.mcdonalds.gma.cn",                           // McDonald's China (HK uses com.mcdonalds.mobileapp)
        "com.tencent.wemeet.app",                         // Tencent Meeting
        "com.tencent.wework",                             // WeCom
        "com.tencent.androidqqmail",                      // QQ Mail
        "com.smile.gifmaker",                             // Kuaishou
        "com.zhihu.android",                              // Zhihu
        "com.baidu.searchbox",                            // Baidu App
        "com.ss.android.article.news",                    // Toutiao
        "com.ximalaya.ting.android",                      // Ximalaya
        "com.kugou.android",                              // Kugou Music
        "com.hunantv.imgo.activity",                      // MangoTV CN
        "com.youku.phone",                                // Youku
        // Verified additions (1.1.0-rc.12, Tencent MyApp sj.qq.com)
        "com.chinamworld.main",                           // CCB CN (HK uses com.ccb.InternationalMobileBanking)
        "com.chinamworld.bocmbci",                        // BOC CN (HK uses com.bochk.app.aos)
        "com.android.bankabc",                            // Agricultural Bank of China
        "com.bankcomm.Bankcomm",                          // BOCOM CN (HK uses com.bankcomm.hkmb)
        "com.pingan.paces.ccms",                          // Ping An Pocket Bank
        "com.yitong.mbank.psbc",                          // Postal Savings Bank of China
        "com.Qunar",                                      // Qunar
        "com.taobao.trip",                                // Fliggy
        "com.wudaokou.hippo",                             // Freshippo (Hema)
        "com.douban.frodo",                               // Douban
        "com.baidu.tieba",                                // Baidu Tieba
        "com.umetrip.android.msky.app",                   // Umetrip
        "com.csair.mbp",                                  // China Southern Airlines
        "com.rytong.ceair",                               // China Eastern Airlines
        "cn.caocaokeji.user"                              // CaoCao Mobility
    ).distinct()

    val AI_APPS = PerAppPreset(
        id = "ai_apps",
        label = "AI & Agents",
        shortLabel = "AI & Agents",
        description = "Claude, Claude Duet, ChatGPT, Sora, Gemini, Grok, Perplexity & publisher auto-detect",
        targetMode = PerAppProxyMode.ONLY_SELECTED,
        exactPackages = AiCatalog.APPS,
        packagePrefixes = AI_PACKAGE_PREFIXES
    )

    val GOOGLE_SUITE = PerAppPreset(
        id = "google_suite",
        label = "Google Suite",
        shortLabel = "Google",
        description = "Play Store, Play Services, Gmail, YouTube, Maps, Photos, Docs, Wallet & Authenticator",
        targetMode = PerAppProxyMode.ONLY_SELECTED,
        exactPackages = GOOGLE_EXACT_PACKAGES,
        packagePrefixes = GOOGLE_PACKAGE_PREFIXES
    )

    val SOCIAL_CHAT = PerAppPreset(
        id = "social_chat",
        label = "Social & Chat",
        shortLabel = "Social",
        description = "Telegram, WhatsApp, Signal, Discord, X, Instagram, Threads, Reddit, Bluesky & LINE",
        targetMode = PerAppProxyMode.ONLY_SELECTED,
        exactPackages = SOCIAL_EXACT_PACKAGES
    )

    val BROWSERS = PerAppPreset(
        id = "browsers",
        label = "Browsers",
        shortLabel = "Browsers",
        description = "Chrome, Firefox, Brave, Edge, Vivaldi, DuckDuckGo, Arc Search, Comet & Tor",
        targetMode = PerAppProxyMode.ONLY_SELECTED,
        exactPackages = BROWSERS_EXACT_PACKAGES
    )

    val DEV_CLOUD = PerAppPreset(
        id = "dev_cloud",
        label = "Dev & Cloud",
        shortLabel = "Dev & Cloud",
        description = "GitHub, Termux, Notion, Obsidian, Microsoft 365, Teams, Proton, Bitwarden & 1Password",
        targetMode = PerAppProxyMode.ONLY_SELECTED,
        exactPackages = DEV_CLOUD_EXACT_PACKAGES
    )

    val MEDIA_NEWS = PerAppPreset(
        id = "media_news",
        label = "Media & Reading",
        shortLabel = "Media",
        description = "YouTube, Spotify, Netflix, Twitch, Disney+, Wikipedia, Substack & Medium",
        targetMode = PerAppProxyMode.ONLY_SELECTED,
        exactPackages = MEDIA_NEWS_EXACT_PACKAGES
    )

    val GFW_GLOBAL = PerAppPreset(
        id = "gfw_global",
        label = "GFW Global",
        shortLabel = "GFW Global",
        description = "AI & Agents + Google + Social + Browsers + Dev & Cloud + Media (all else goes direct)",
        targetMode = PerAppProxyMode.ONLY_SELECTED,
        exactPackages = (
            AiCatalog.APPS +
                GOOGLE_EXACT_PACKAGES +
                SOCIAL_EXACT_PACKAGES +
                BROWSERS_EXACT_PACKAGES +
                DEV_CLOUD_EXACT_PACKAGES +
                MEDIA_NEWS_EXACT_PACKAGES
            ).distinct(),
        packagePrefixes = (AI_PACKAGE_PREFIXES + GOOGLE_PACKAGE_PREFIXES).distinct()
    )

    val BYPASS_CN_LOCAL = PerAppPreset(
        id = "bypass_cn_local",
        label = "Bypass CN Local",
        shortLabel = "Bypass CN",
        description = "Proxy all apps EXCEPT WeChat, Alipay, Taobao, JD, Meituan, Douyin, Bilibili & CN maps",
        targetMode = PerAppProxyMode.BYPASS_SELECTED,
        exactPackages = CN_LOCAL_EXACT_PACKAGES
    )

    /** For the Hong Kong route only, so it is not one of the groups offered on the Apps page. */
    val HONG_KONG_APPS = PerAppPreset(
        id = "hong_kong_apps",
        label = "Hong Kong",
        shortLabel = "Hong Kong",
        description = "Banks, government, transport, shopping, TV and news apps of Hong Kong",
        targetMode = PerAppProxyMode.ONLY_SELECTED,
        exactPackages = HongKongCatalog.APPS,
        packagePrefixes = HongKongCatalog.APP_PREFIXES
    )

    val ALL_BUILT_IN: List<PerAppPreset> = listOf(
        AI_APPS,
        GFW_GLOBAL,
        GOOGLE_SUITE,
        SOCIAL_CHAT,
        BROWSERS,
        DEV_CLOUD,
        MEDIA_NEWS,
        BYPASS_CN_LOCAL
    )

    fun findById(id: String): PerAppPreset? = ALL_BUILT_IN.find { it.id == id }

    fun matches(
        preset: PerAppPreset,
        packageName: String,
        selfPackageName: String = DEFAULT_SELF_PACKAGE
    ): Boolean {
        val clean = packageName.trim()
        if (clean.isEmpty() || clean == selfPackageName || clean in preset.excludedPackages) return false
        return clean in preset.exactPackages || preset.packagePrefixes.any { clean.startsWith(it) }
    }

    /**
     * Resolves [preset] against [installedPackages], returning curated exact matches in preset order
     * followed by any newly installed sibling apps matched by [PerAppPreset.packagePrefixes] sorted
     * alphabetically. When [installedPackages] is empty (device list still loading), falls back to
     * [PerAppPreset.exactPackages].
     */
    fun resolve(
        preset: PerAppPreset,
        installedPackages: Set<String>,
        selfPackageName: String = DEFAULT_SELF_PACKAGE
    ): ResolvedPerAppPreset {
        if (installedPackages.isEmpty()) {
            val fallback = preset.exactPackages
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != selfPackageName && it !in preset.excludedPackages }
                .distinct()
                .toList()
            return ResolvedPerAppPreset(exactMatched = fallback, prefixMatched = emptyList())
        }
        val exactSet = preset.exactPackages.toSet()
        val exactMatched = preset.exactPackages
            .asSequence()
            .filter { it in installedPackages && it != selfPackageName && it !in preset.excludedPackages }
            .distinct()
            .toList()
        val prefixMatched = if (preset.packagePrefixes.isEmpty()) {
            emptyList()
        } else {
            installedPackages
                .asSequence()
                .filter { pkg ->
                    pkg != selfPackageName &&
                        pkg !in preset.excludedPackages &&
                        pkg !in exactSet &&
                        preset.packagePrefixes.any { prefix -> pkg.startsWith(prefix) }
                }
                .distinct()
                .sorted()
                .toList()
        }
        return ResolvedPerAppPreset(exactMatched = exactMatched, prefixMatched = prefixMatched)
    }

    /**
     * Applies [preset] using either [PerAppPresetApplyMode.REPLACE] or [PerAppPresetApplyMode.MERGE].
     * Merging only keeps existing selections when [currentMode] already matches [PerAppPreset.targetMode],
     * so allowlist ("Only") and blocklist ("Bypass") packages are never mixed.
     */
    fun applyPreset(
        preset: PerAppPreset,
        currentMode: PerAppProxyMode,
        currentSelected: List<String>,
        installedPackages: Set<String>,
        applyMode: PerAppPresetApplyMode,
        selfPackageName: String = DEFAULT_SELF_PACKAGE
    ): PerAppPresetApplyResult {
        val resolved = resolve(preset, installedPackages, selfPackageName)
        val targetPackages = resolved.packages
        if (targetPackages.isEmpty()) {
            return PerAppPresetApplyResult(
                mode = currentMode,
                packages = currentSelected,
                addedCount = 0,
                autoDetectedCount = 0,
                matchedCount = 0
            )
        }
        val prefixSet = resolved.prefixMatched.toSet()
        if (applyMode == PerAppPresetApplyMode.REPLACE || currentMode != preset.targetMode) {
            return PerAppPresetApplyResult(
                mode = preset.targetMode,
                packages = targetPackages,
                addedCount = targetPackages.size,
                autoDetectedCount = resolved.autoDetectedCount,
                matchedCount = targetPackages.size
            )
        }
        val cleanExisting = currentSelected
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != selfPackageName }
            .distinct()
            .toList()
        val existingSet = cleanExisting.toSet()
        val newlyAdded = targetPackages.filter { it !in existingSet }
        return PerAppPresetApplyResult(
            mode = preset.targetMode,
            packages = (cleanExisting + newlyAdded).distinct(),
            addedCount = newlyAdded.size,
            autoDetectedCount = newlyAdded.count { it in prefixSet },
            matchedCount = targetPackages.size
        )
    }

    /** Applies a user-saved custom package list with the same mode-isolation guarantee as [applyPreset]. */
    fun applyCustomPackages(
        targetMode: PerAppProxyMode,
        presetPackages: List<String>,
        currentMode: PerAppProxyMode,
        currentSelected: List<String>,
        installedPackages: Set<String>,
        applyMode: PerAppPresetApplyMode,
        selfPackageName: String = DEFAULT_SELF_PACKAGE
    ): PerAppPresetApplyResult {
        val safeTargetMode = if (targetMode == PerAppProxyMode.ALL_APPS) PerAppProxyMode.ONLY_SELECTED else targetMode
        val cleanPreset = presetPackages
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != selfPackageName }
            .distinct()
            .toList()
        val resolved = resolveInstalledPresetPackages(cleanPreset, installedPackages)
        if (resolved.isEmpty()) {
            return PerAppPresetApplyResult(
                mode = currentMode,
                packages = currentSelected,
                addedCount = 0,
                autoDetectedCount = 0,
                matchedCount = 0
            )
        }
        if (applyMode == PerAppPresetApplyMode.REPLACE || currentMode != safeTargetMode) {
            return PerAppPresetApplyResult(
                mode = safeTargetMode,
                packages = resolved,
                addedCount = resolved.size,
                autoDetectedCount = 0,
                matchedCount = resolved.size
            )
        }
        val cleanExisting = currentSelected
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != selfPackageName }
            .distinct()
            .toList()
        val existingSet = cleanExisting.toSet()
        val newlyAdded = resolved.filter { it !in existingSet }
        return PerAppPresetApplyResult(
            mode = safeTargetMode,
            packages = (cleanExisting + newlyAdded).distinct(),
            addedCount = newlyAdded.size,
            autoDetectedCount = 0,
            matchedCount = resolved.size
        )
    }

    /**
     * When the user already routes at least one dedicated AI app in [PerAppProxyMode.ONLY_SELECTED] mode,
     * returns installed AI apps (e.g., a newly installed Claude Duet `com.anthropic.aibo`) not yet in
     * [currentSelected]. Excludes shared general/runtime packages so non-AI selections never trigger prompts.
     */
    fun findUnselectedAiApps(
        currentMode: PerAppProxyMode,
        currentSelected: Set<String>,
        installedPackages: Set<String>,
        selfPackageName: String = DEFAULT_SELF_PACKAGE
    ): List<String> {
        if (currentMode != PerAppProxyMode.ONLY_SELECTED || installedPackages.isEmpty()) return emptyList()
        val hasCoreAiSelected = currentSelected.any { pkg ->
            pkg !in NON_EXCLUSIVE_AI_RUNTIME_PACKAGES && matches(AI_APPS, pkg, selfPackageName)
        }
        if (!hasCoreAiSelected) return emptyList()
        return resolve(AI_APPS, installedPackages, selfPackageName).packages
            .filter { it !in NON_EXCLUSIVE_AI_RUNTIME_PACKAGES && it !in currentSelected }
    }

    fun categoryTagFor(packageName: String): String? {
        val clean = packageName.trim()
        if (clean.isEmpty()) return null
        return when {
            clean !in NON_EXCLUSIVE_AI_RUNTIME_PACKAGES && matches(AI_APPS, clean) -> "AI"
            matches(BROWSERS, clean) -> "Browser"
            matches(GOOGLE_SUITE, clean) -> "Google"
            matches(SOCIAL_CHAT, clean) -> "Social"
            matches(DEV_CLOUD, clean) -> "Dev"
            matches(MEDIA_NEWS, clean) -> "Media"
            matches(BYPASS_CN_LOCAL, clean) -> "CN"
            else -> null
        }
    }
}

/**
 * Per-App Proxy preset for AI assistants, AI agents, coding agents, and generative AI apps that are often
 * geo-restricted. Routing only these apps through Xray-core keeps every other app direct.
 */
val AI_ONLY_SELECTED_PRESET_PACKAGES: List<String> = PerAppPresets.AI_APPS.exactPackages

/**
 * Filters a Per-App VPN [preset] to packages actually installed on the device when [installedPackages]
 * is already loaded; returns the full [preset] if the installed list is not yet loaded.
 */
fun resolveInstalledPresetPackages(preset: List<String>, installedPackages: Set<String>): List<String> =
    if (installedPackages.isEmpty()) preset else preset.filter { it in installedPackages }

/**
 * Broader "Only Selected" Per-App Proxy preset for networks that block common global services: the AI preset plus
 * messaging, Google core apps, mainstream browsers, dev tools, and media apps. Everything else stays direct.
 */
val GFW_ONLY_SELECTED_PRESET_PACKAGES: List<String> = PerAppPresets.GFW_GLOBAL.exactPackages
