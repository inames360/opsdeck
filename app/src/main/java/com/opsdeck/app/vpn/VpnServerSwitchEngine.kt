package com.opsdeck.app.vpn

import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure, testable 6-rule VPN server selection & real end-to-end proxy latency probing engine.
 *
 * Unlike ICMP/TCP pings to a VPS IP, every delay measured here dials through the actual Xray-core
 * proxy outbound (VLESS/VMess/Trojan/SS + TLS/REALITY) to a real HTTP 204 endpoint
 * (`https://cp.cloudflare.com/generate_204`) via `Libv2ray.measureOutboundDelay`.
 */
object VpnServerSwitchEngine {

    const val DEFAULT_PROBE_URL = "https://cp.cloudflare.com/generate_204"
    const val FALLBACK_PROBE_URL = "https://connectivitycheck.gstatic.com/generate_204"
    const val DELAY_UNTESTED = -1L
    const val DELAY_UNREACHABLE = -2L
    const val LIVE_SWITCH_MIN_MARGIN_MS = 20L
    private const val SINGLE_PROBE_TIMEOUT_MS = 16_000L
    private const val MAX_CONCURRENT_PROBES = 2

    internal fun liveSwitchJitterMarginMs(currentDelayMs: Long): Long =
        maxOf(LIVE_SWITCH_MIN_MARGIN_MS, (currentDelayMs * 12L) / 100L)

    @Volatile
    var lastProbeError: String = ""
        private set

    data class SwitchDecision(
        val targetProfile: VpnProfile?,
        val shouldSwitch: Boolean,
        val reason: String,
        val measuredDelaysMs: Map<String, Long> = emptyMap()
    )

    /**
     * Two-letter country code of a profile: the explicit `profile.countryCode` field ("JPN" counts as "JP"), else the first flag emoji
     * (regional-indicator pair) in `profile.name`, else "OTHER". Hostnames are never used to guess a country.
     */
    @Suppress("USELESS_ELVIS")
    fun inferCountryCode(profile: VpnProfile): String {
        val explicit = (profile.countryCode ?: "").trim().uppercase()
        if (explicit.length in 2..3 && explicit.all { it.isLetter() }) return twoLetterCode(explicit)
        return flagEmojiCountry(profile.name ?: "") ?: COUNTRY_UNKNOWN
    }

    private val twoLetterCodes: Map<String, String> by lazy {
        Locale.getISOCountries().mapNotNull { code -> runCatching { Locale("", code).isO3Country.uppercase() to code }.getOrNull() }.toMap()
    }

    /** "HKG" -> "HK", so that a route to Hong Kong finds the server in both spellings. Unknown codes stay. */
    internal fun twoLetterCode(code: String): String = if (code.length == 3) twoLetterCodes[code] ?: code else code

    /** Country code of a server whose country is not known. */
    const val COUNTRY_UNKNOWN = "OTHER"

    /** The country to save with a new server; blank when it is not known, because [COUNTRY_UNKNOWN] is no country. */
    fun countryCodeToSave(profile: VpnProfile): String = inferCountryCode(profile).takeUnless { it == COUNTRY_UNKNOWN }.orEmpty()

    private const val REGIONAL_INDICATOR_A = 0x1F1E6

    /** Decodes the first flag emoji (two regional-indicator symbols) in [text] into its ISO 3166 code. */
    internal fun flagEmojiCountry(text: String): String? {
        val cps = text.codePoints().toArray()
        for (i in 0 until cps.size - 1) {
            val a = cps[i] - REGIONAL_INDICATOR_A
            val b = cps[i + 1] - REGIONAL_INDICATOR_A
            if (a in 0..25 && b in 0..25) return "${'A' + a}${'A' + b}"
        }
        return null
    }

    /** "DE" -> flag emoji + code; non-ISO codes get a globe. */
    fun countryDisplayLabel(code: String): String {
        val upper = code.uppercase()
        if (upper.length != 2 || !upper.all { it in 'A'..'Z' }) return "\uD83C\uDF10 $upper"
        val flag = upper.map { String(Character.toChars(REGIONAL_INDICATOR_A + (it - 'A'))) }.joinToString("")
        return "$flag $upper"
    }

    /** Returns the distinct ordered list of countries present in [profiles]. */
    fun availableCountries(profiles: List<VpnProfile>): List<String> =
        profiles.map { inferCountryCode(it) }.distinct()

    private val HK_CN_CODES = setOf("HK", "HKG", "CN", "CHN")

    /** Normalizes [VpnSettings.preferredCountryCode] to the same 2-letter ISO code form used by [inferCountryCode]. */
    internal fun normalizedPreferredCountry(settings: VpnSettings): String =
        twoLetterCode(settings.preferredCountryCode.trim().uppercase())

    /** True when automatic switching must not pick [profile]. A country the user chose as preferred is always allowed. */
    fun isSkippedByAutoSwitch(settings: VpnSettings, profile: VpnProfile): Boolean {
        if (!settings.autoSwitchSkipHkCn) return false
        val code = inferCountryCode(profile)
        val chosen = settings.switchRule.usesCountry && normalizedPreferredCountry(settings) == code
        return code in HK_CN_CODES && !chosen
    }

    /** Servers without a country tag: they cannot be recognised as Hong Kong or China. */
    fun untaggedProfiles(profiles: List<VpnProfile>): List<VpnProfile> =
        profiles.filter { isSyncedProfile(it) && inferCountryCode(it) == COUNTRY_UNKNOWN }

    /** True when the server has a link this app can connect to. */
    fun isSyncedProfile(profile: VpnProfile): Boolean =
        XrayConfigBuilder.parseProxyUri(profile.vlessUri)?.let { XrayConfigBuilder.validateProfileConfig(it) == null } == true

    /** Why Xray cannot use a server whose link is readable (e.g. a removed transport), or null. */
    fun unsupportedReason(profile: VpnProfile): String? =
        XrayConfigBuilder.parseProxyUri(profile.vlessUri)?.let { XrayConfigBuilder.validateProfileConfig(it) }

    /**
     * Probes real end-to-end proxy latency for [profiles] with bounded concurrency (`MAX_CONCURRENT_PROBES = 2`)
     * so mobile RAM/CPU stay lean. Returns `profileId -> realDelayMs` (`>0` ms or [DELAY_UNREACHABLE]).
     */
    suspend fun probeProfilesRealDelay(
        profiles: List<VpnProfile>,
        testUrl: String = DEFAULT_PROBE_URL,
        activeConnectedProfileId: String? = null,
        probeFn: (VpnProfile) -> Long = { p -> defaultOutboundProbe(p, testUrl, activeConnectedProfileId) }
    ): Map<String, Long> = withContext(Dispatchers.IO) {
        val synced = profiles.filter { isSyncedProfile(it) }
        if (synced.isEmpty()) return@withContext emptyMap()
        // Outside the time limit of a single test
        XrayCoreBridge.serverTests?.prepare()
        lastProbeError = ""
        val firstFailureRef = java.util.concurrent.atomic.AtomicReference("")
        val semaphore = Semaphore(MAX_CONCURRENT_PROBES)
        val results = coroutineScope {
            synced.map { profile ->
                async {
                    semaphore.withPermit {
                        val ms = try {
                            withTimeoutOrNull(SINGLE_PROBE_TIMEOUT_MS) {
                                probeFn(profile)
                            } ?: run {
                                firstFailureRef.compareAndSet("", "Timed out after ${SINGLE_PROBE_TIMEOUT_MS / 1000}s")
                                DELAY_UNREACHABLE
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            val msg = t.message?.trim().orEmpty().ifEmpty { t.javaClass.simpleName }
                            firstFailureRef.compareAndSet("", msg)
                            DELAY_UNREACHABLE
                        }
                        profile.id to (if (ms > 0L) ms else DELAY_UNREACHABLE)
                    }
                }
            }.awaitAll().toMap()
        }
        if (lastProbeError.isBlank() && firstFailureRef.get().isNotBlank()) {
            lastProbeError = firstFailureRef.get()
        }
        val ok = results.values.count { it > 0L }
        if (ok == 0) {
            com.opsdeck.app.model.SafeLog.e(
                "VpnSwitch",
                "Real MS probe failed (0/${synced.size} reachable)${if (lastProbeError.isNotBlank()) ": $lastProbeError" else ""}"
            )
        } else {
            com.opsdeck.app.model.SafeLog.i("VpnSwitch", "Real MS probe: $ok/${synced.size} reachable")
        }
        results
    }

    /** Servers whose last test could only open a connection, because the phone did not start the test process. */
    internal val onlyConnected: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** False when the last result of a server is the time its port took to open, which says nothing about its traffic. */
    fun isRealDelay(profileId: String): Boolean = profileId !in onlyConnected

    fun defaultOutboundProbe(
        profile: VpnProfile,
        testUrl: String = DEFAULT_PROBE_URL,
        activeConnectedProfileId: String? = null
    ): Long {
        val primaryUrl = testUrl.ifBlank { DEFAULT_PROBE_URL }
        onlyConnected -= profile.id
        // If this profile is currently connected, measure directly over the active CoreController without spawning a second core
        if (activeConnectedProfileId != null && profile.id == activeConnectedProfileId && XrayCoreBridge.isRunning()) {
            val coreGen = XrayCoreBridge.currentGeneration()
            val liveMs = XrayCoreBridge.measureDelay(primaryUrl, expectedGeneration = coreGen)
            if (liveMs > 0L) return liveMs
            if (primaryUrl != FALLBACK_PROBE_URL) {
                val liveFallback = XrayCoreBridge.measureDelay(FALLBACK_PROBE_URL, expectedGeneration = coreGen)
                if (liveFallback > 0L) return liveFallback
            }
            // Fall through to a fresh-socket probe so a stale pooled connection on the live core does not falsely mark this server offline.
        }
        val usesOnlyHttp3 = XrayConfigBuilder.parseProxyUri(profile.vlessUri)?.let(XrayOutboundBuilder::usesOnlyHttp3) == true
        // Fast TCP pre-check (2.5s) so intermittently powered-off servers fail fast instead of blocking 16s
        val endpoint = XrayConfigBuilder.resolveProbeEndpoint(profile.vlessUri, profile.cdnAddressOverride, profile.cdnPortOverride) ?: run {
            lastProbeError = "Invalid proxy URI for ${profile.name}"
            return DELAY_UNREACHABLE
        }
        // An HTTP/3 server listens on UDP only
        val connectStartNs = System.nanoTime()
        val tcpReachable = usesOnlyHttp3 || try {
            java.net.Socket().use { sock ->
                sock.connect(java.net.InetSocketAddress(endpoint.first, endpoint.second), 2_500)
                true
            }
        } catch (t: Throwable) {
            lastProbeError = "${profile.name} offline (${t.message?.take(60) ?: "TCP unreachable"})"
            false
        }
        if (!tcpReachable) return DELAY_UNREACHABLE
        val connectMs = ((System.nanoTime() - connectStartNs) / 1_000_000L).coerceAtLeast(1L)

        val probeConfig = XrayConfigBuilder.buildProbeConfigJson(profile.vlessUri, resolvedAddressOverride = endpoint.first, cdnAddressOverride = profile.cdnAddressOverride, cdnPortOverride = profile.cdnPortOverride) ?: run {
            lastProbeError = "Invalid proxy URI for ${profile.name}"
            return DELAY_UNREACHABLE
        }
        val (ms, err) = XrayCoreBridge.measureOutboundRealDelayDetailed(probeConfig, primaryUrl)
        if (ms > 0L) return ms
        if (err == XrayCoreBridge.NO_TEST_PROCESS) {
            // Better than no failover at all: a server that accepts connections is worth a try, and the check after
            // connecting finds out whether it carries traffic
            if (!usesOnlyHttp3) {
                onlyConnected += profile.id
                return connectMs
            }
            lastProbeError = err
            return DELAY_UNREACHABLE
        }
        val primaryTimedOut = err?.let {
            it.contains("timed out", ignoreCase = true) ||
                it.contains("i/o timeout", ignoreCase = true) ||
                it.contains("context deadline", ignoreCase = true)
        } ?: false
        if (primaryTimedOut) {
            // A timed-out primary probe means the outbound is unresponsive; probing the fallback URL
            // would just block for another full timeout.
            lastProbeError = err.orEmpty()
        } else if (primaryUrl != FALLBACK_PROBE_URL) {
            val (fallbackMs, fallbackErr) = XrayCoreBridge.measureOutboundRealDelayDetailed(probeConfig, FALLBACK_PROBE_URL)
            if (fallbackMs > 0L) return fallbackMs
            if (!fallbackErr.isNullOrBlank()) lastProbeError = fallbackErr
        } else if (!err.isNullOrBlank()) {
            lastProbeError = err.orEmpty()
        }
        return DELAY_UNREACHABLE
    }

    /**
     * Pure deterministic decision function implementing all 6 VPN server switching rules.
     *
     * @param settings Current user VPN settings (contains rule, preferredCountryCode, hysteresisMarginMs, profiles).
     * @param currentProfileId Currently connected (or requested) profile ID.
     * @param experience Lets an unreliable server count as slower than it was measured.
     * @param measuredDelaysMs Map of `profileId -> realDelayMs` (`>0` = reachable, `<=0` = unreachable/failed).
     */
    fun evaluateSwitchRule(
        settings: VpnSettings,
        currentProfileId: String?,
        measuredDelaysMs: Map<String, Long>,
        liveTunnelActive: Boolean = false,
        experience: ServerExperience = ServerExperience()
    ): SwitchDecision {
        val synced = settings.profiles.filter { isSyncedProfile(it) }
        if (synced.isEmpty()) {
            return SwitchDecision(
                targetProfile = settings.activeProfile,
                shouldSwitch = false,
                reason = "No synced VPN servers available",
                measuredDelaysMs = measuredDelaysMs
            )
        }

        val current = synced.find { it.id == currentProfileId }
            ?: synced.find { it.id == settings.activeProfileId }
        val currentDelay = current?.let { measuredDelaysMs[it.id] ?: DELAY_UNTESTED } ?: DELAY_UNTESTED
        val isCurrentHealthy = current != null && currentDelay > 0L
        // Only automatic picks are limited; the current server may be one the user chose by hand
        val allowed = synced.filterNot { isSkippedByAutoSwitch(settings, it) }
        val isCurrentAllowed = current != null && current in allowed
        val fallbackTarget = current ?: allowed.firstOrNull()
        val skippedNote = if (allowed.size < synced.size) " (Hong Kong and China servers skipped)" else ""

        fun fastestOf(candidates: List<VpnProfile>): Pair<VpnProfile, Long>? =
            candidates
                .mapNotNull { p ->
                    val d = measuredDelaysMs[p.id] ?: DELAY_UNTESTED
                    if (d > 0L) p to d else null
                }
                .minByOrNull { (server, ms) -> ms + experience.penaltyMs(server.id) }

        /** How much better [other] is than the current server, reliability included. */
        fun gainOf(other: Pair<VpnProfile, Long>): Long =
            currentDelay + (current?.let { experience.penaltyMs(it.id) } ?: 0L) - other.second - experience.penaltyMs(other.first.id)

        val targetCountry = normalizedPreferredCountry(settings)
        val countryProfiles = synced.filter { inferCountryCode(it) == targetCountry }

        return when (settings.switchRule) {
            VpnServerSwitchRule.AUTO_BEST_MS -> {
                val best = fastestOf(allowed)
                if (best == null) {
                    SwitchDecision(
                        targetProfile = fallbackTarget,
                        shouldSwitch = false,
                        reason = if (isCurrentHealthy) "Staying on ${current?.name}: no other server reachable$skippedNote"
                        else "All servers unreachable during latency test$skippedNote",
                        measuredDelaysMs = measuredDelaysMs
                    )
                } else {
                    val margin = if (current != null) liveSwitchJitterMarginMs(currentDelay) else 0L
                    if (liveTunnelActive && isCurrentAllowed && current != null && currentDelay > 0L && best.first.id != current.id && gainOf(best) < margin) {
                        SwitchDecision(
                            targetProfile = current,
                            shouldSwitch = false,
                            reason = "Auto Best MS: staying on ${current.name} ($currentDelay ms, within ${margin} ms anti-flap margin)",
                            measuredDelaysMs = measuredDelaysMs
                        )
                    } else {
                        val switched = current?.id != best.first.id
                        SwitchDecision(
                            targetProfile = best.first,
                            shouldSwitch = switched,
                            reason = if (switched) {
                                "Auto Best MS: ${best.first.name} (${best.second} ms)"
                            } else {
                                "Already on fastest server (${best.second} ms)"
                            },
                            measuredDelaysMs = measuredDelaysMs
                        )
                    }
                }
            }

            VpnServerSwitchRule.COUNTRY_BEST -> {
                val bestInCountry = fastestOf(countryProfiles)
                if (bestInCountry != null) {
                    val margin = if (current != null) liveSwitchJitterMarginMs(currentDelay) else 0L
                    if (liveTunnelActive && current != null && currentDelay > 0L && inferCountryCode(current) == targetCountry && bestInCountry.first.id != current.id && gainOf(bestInCountry) < margin) {
                        SwitchDecision(
                            targetProfile = current,
                            shouldSwitch = false,
                            reason = "Country Best ($targetCountry): staying on ${current.name} ($currentDelay ms, within ${margin} ms anti-flap margin)",
                            measuredDelaysMs = measuredDelaysMs
                        )
                    } else {
                        val switched = current?.id != bestInCountry.first.id
                        SwitchDecision(
                            targetProfile = bestInCountry.first,
                            shouldSwitch = switched,
                            reason = if (switched) {
                                "Country Best ($targetCountry): ${bestInCountry.first.name} (${bestInCountry.second} ms)"
                            } else {
                                "Already on fastest $targetCountry server (${bestInCountry.second} ms)"
                            },
                            measuredDelaysMs = measuredDelaysMs
                        )
                    }
                } else {
                    val fallbackInCountry = current?.takeIf { inferCountryCode(it) == targetCountry }
                        ?: countryProfiles.firstOrNull()
                    SwitchDecision(
                        targetProfile = fallbackInCountry,
                        shouldSwitch = fallbackInCountry != null && current?.id != fallbackInCountry.id,
                        reason = if (countryProfiles.isEmpty()) {
                            "No synced servers found in $targetCountry"
                        } else {
                            "All $targetCountry servers unreachable (staying in $targetCountry)"
                        },
                        measuredDelaysMs = measuredDelaysMs
                    )
                }
            }

            VpnServerSwitchRule.MANUAL_FAILOVER -> {
                if (isCurrentHealthy) {
                    SwitchDecision(
                        targetProfile = current,
                        shouldSwitch = false,
                        reason = "Manual server healthy ($currentDelay ms)",
                        measuredDelaysMs = measuredDelaysMs
                    )
                } else {
                    val bestBackup = fastestOf(allowed.filter { it.id != current?.id })
                    if (bestBackup != null) {
                        SwitchDecision(
                            targetProfile = bestBackup.first,
                            shouldSwitch = true,
                            reason = "Manual server unreachable → failed over to ${bestBackup.first.name} (${bestBackup.second} ms)",
                            measuredDelaysMs = measuredDelaysMs
                        )
                    } else {
                        SwitchDecision(
                            targetProfile = fallbackTarget,
                            shouldSwitch = false,
                            reason = "Manual server unreachable and no healthy backup found$skippedNote",
                            measuredDelaysMs = measuredDelaysMs
                        )
                    }
                }
            }

            VpnServerSwitchRule.MANUAL_STRICT -> {
                val locked = current ?: synced.first()
                SwitchDecision(
                    targetProfile = locked,
                    shouldSwitch = false,
                    reason = "Manual Strict Lock: staying on ${locked.name}",
                    measuredDelaysMs = measuredDelaysMs
                )
            }

            VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL -> {
                val bestInCountry = fastestOf(countryProfiles)
                if (bestInCountry != null) {
                    val margin = if (current != null) liveSwitchJitterMarginMs(currentDelay) else 0L
                    if (liveTunnelActive && current != null && currentDelay > 0L && inferCountryCode(current) == targetCountry && bestInCountry.first.id != current.id && gainOf(bestInCountry) < margin) {
                        SwitchDecision(
                            targetProfile = current,
                            shouldSwitch = false,
                            reason = "Country ($targetCountry): staying on ${current.name} ($currentDelay ms, within ${margin} ms anti-flap margin)",
                            measuredDelaysMs = measuredDelaysMs
                        )
                    } else {
                        val switched = current?.id != bestInCountry.first.id
                        SwitchDecision(
                            targetProfile = bestInCountry.first,
                            shouldSwitch = switched,
                            reason = if (switched) {
                                "Country ($targetCountry) best: ${bestInCountry.first.name} (${bestInCountry.second} ms)"
                            } else {
                                "Already on fastest $targetCountry server (${bestInCountry.second} ms)"
                            },
                            measuredDelaysMs = measuredDelaysMs
                        )
                    }
                } else {
                    val bestGlobal = fastestOf(allowed)
                    val margin = liveSwitchJitterMarginMs(currentDelay)
                    if (bestGlobal != null && liveTunnelActive && current != null && isCurrentAllowed && currentDelay > 0L && bestGlobal.first.id != current.id && gainOf(bestGlobal) < margin) {
                        SwitchDecision(
                            targetProfile = current,
                            shouldSwitch = false,
                            reason = "$targetCountry unavailable: staying on ${current.name} ($currentDelay ms, within ${margin} ms anti-flap margin)",
                            measuredDelaysMs = measuredDelaysMs
                        )
                    } else if (bestGlobal != null) {
                        val switched = current?.id != bestGlobal.first.id
                        SwitchDecision(
                            targetProfile = bestGlobal.first,
                            shouldSwitch = switched,
                            reason = "$targetCountry unavailable → global fallback ${bestGlobal.first.name} (${bestGlobal.second} ms)",
                            measuredDelaysMs = measuredDelaysMs
                        )
                    } else {
                        SwitchDecision(
                            targetProfile = fallbackTarget,
                            shouldSwitch = false,
                            reason = "$targetCountry and global backups unreachable$skippedNote",
                            measuredDelaysMs = measuredDelaysMs
                        )
                    }
                }
            }

            VpnServerSwitchRule.SMART_STICKY -> {
                val margin = settings.hysteresisMarginMs.coerceAtLeast(10)
                val best = fastestOf(allowed)
                if (!isCurrentHealthy) {
                    if (best != null) {
                        val switched = current?.id != best.first.id
                        SwitchDecision(
                            targetProfile = best.first,
                            shouldSwitch = switched,
                            reason = "Smart Sticky failover: ${best.first.name} (${best.second} ms)",
                            measuredDelaysMs = measuredDelaysMs
                        )
                    } else {
                        SwitchDecision(
                            targetProfile = fallbackTarget,
                            shouldSwitch = false,
                            reason = "Smart Sticky: no reachable servers found$skippedNote",
                            measuredDelaysMs = measuredDelaysMs
                        )
                    }
                } else if (best != null && best.first.id != current.id && gainOf(best) >= margin) {
                    val gain = currentDelay - best.second
                    SwitchDecision(
                        targetProfile = best.first,
                        shouldSwitch = true,
                        reason = if (gain > 0L) "Smart Sticky: ${best.first.name} is ${gain} ms faster (${best.second} vs $currentDelay ms)"
                        else "Smart Sticky: ${best.first.name} is steadier than ${current.name}",
                        measuredDelaysMs = measuredDelaysMs
                    )
                } else {
                    SwitchDecision(
                        targetProfile = current,
                        shouldSwitch = false,
                        reason = "Smart Sticky: staying on ${current?.name} ($currentDelay ms, within ${margin} ms threshold)",
                        measuredDelaysMs = measuredDelaysMs
                    )
                }
            }
        }
    }
}
