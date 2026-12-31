package com.opsdeck.app.vpn

/** Guards against remote filter lists that would block far more than ads. Never applied to the user's own blocklist. */
internal object AdBlockListSafety {

    /**
     * Never blocked as a whole; rules for hosts below them stay. `t.co` is in Peter Lowe's list, and without it no link
     * shared from the app opens. The others are sites people open that EasyList and EasyPrivacy only block inside other
     * sites (`$third-party`), which a VPN cannot tell apart. `urldefense.com` carries the links in company mail.
     * `wxs.qq.com` is in anti-AD as a whole: besides ads it has the pictures and videos of WeChat Moments.
     */
    private val NEVER_BLOCK_FROM_LISTS = setOf(
        "t.co",
        "simplyhired.com", "smartasset.com", "jango.com", "ip-adress.com", "supplyframe.com", "tollfreeforwarding.com", "ziffdavis.com",
        "exchange4media.com", "whatfinger.com", "flaviar.com", "blossoms.com", "bigpulpit.com", "grabo.bg", "advcash.com",
        "urldefense.com", "ahrefs.com", "newrelic.com", "customer.io", "sendpulse.com", "db-ip.com",
        "wxs.qq.com"
    )

    /** Country second-level suffixes such as `com.cn` or `co.uk`; `||com.cn^` would block every site under it. */
    private val COUNTRY_SUFFIX_REGEX = Regex("""^(?:com|co|net|org|gov|edu|ac|gob|mil)\.[a-z]{2}$""")

    /** Push hosts (JPush, Getui, Umeng) that ad lists block although many Chinese apps need them for notifications. */
    val PUSH_SERVICE_DOMAINS: List<String> = listOf(
        "jpush.cn", "jpush.io", "jiguang.cn", "easytomessage.com",
        "getui.cn", "getui.com", "getui.net", "igexin.com", "gepush.com",
        "umengacs.m.taobao.com", "umengjmacs.m.taobao.com"
    )

    /**
     * Mail services route every link in a message through these hosts, password resets and order updates included, so
     * blocking them makes those links dead. Shopping and affiliate redirectors stay blocked.
     */
    val EMAIL_LINK_DOMAINS: List<String> = listOf(
        "awstrack.me", "pstmrk.it", "klclick.com", "klclick1.com", "klclick2.com", "klclick3.com",
        "hubspotlinks.com", "mlsend.com", "acemlnb.com",
        "rs6.net", "e.customeriomail.com", "intercom-clicks.com", "click.icptrack.com",
        // The senders' own hosts for the same: `category-ads-all` blocks them, and the links of banks, tickets and trips die
        "click.uber.com", "clicks.eventbrite.com", "click.mailing.ticketmaster.com", "click.mail.hotels.com", "click.crm.ba.com",
        "click.mkt.grab.com", "clicks.deliveroo.co.uk", "click.e.zoom.us", "click.mail.salesforce.com", "click.email.microsoftemail.com",
        "click.em.blizzard.com", "click.ccg.nintendo.com", "click.nvgaming.nvidia.com", "email.mg1.substack.com", "link.sbstck.com",
        "links.email.crunchbase.com", "link.axios.com", "link.theatlantic.com", "click.e.bbcmail.co.uk", "click.email.bbc.com",
        "clicks.monzo.com", "clicks.natwest.com", "clicks.rbs.co.uk", "link.lloydsbank.com", "link.halifax.co.uk", "link.bankofscotland.co.uk",
        "r.openai.com", "links.emails.international.lloydsbank.com", "email.alerts.deutsche-bank.de"
    )

    /** Sends the login codes of apps that use MobTech's SMS service. anti-AD excepts it, but blocks all of mob.com. */
    const val SMS_CODE_DOMAIN = "sdkapi.sms.mob.com"

    /** Chinese apps sign in "with this phone's number" through these hosts of China Telecom, Mobile and Unicom. */
    val NUMBER_LOGIN_DOMAINS: List<String> =
        listOf("id6.me", "config.cmpassport.com", "auth.wosms.cn", "enrichgw.10010.com", "opencloud.wostore.cn")

    /**
     * Pictures and videos in WeChat: Moments (`wxsnsdy…`), official accounts and mini programs (`gvideo`), and where WeChat
     * asks for the addresses of such servers. AWAvenue, OISD and anti-AD block them, and the pictures stay grey. WeChat's
     * hosts for ads only, such as `wxsnsad.tc.qq.com`, stay blocked.
     */
    val WECHAT_MEDIA_DOMAINS: List<String> = listOf(
        "wxsnsdy.wxs.qq.com", "wxsnsdythumb.wxs.qq.com", "wxsnsdy.tc.qq.com", "wxsnsdy.video.qq.com", "gvideo.qpic.cn", "dns.weixin.qq.com.cn"
    )

    /** Hosts that the lists would block, for signing in, for links in e-mails and for what people send each other. */
    val KEPT_DOMAINS: List<String> = EMAIL_LINK_DOMAINS + SMS_CODE_DOMAIN + NUMBER_LOGIN_DOMAINS + WECHAT_MEDIA_DOMAINS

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
