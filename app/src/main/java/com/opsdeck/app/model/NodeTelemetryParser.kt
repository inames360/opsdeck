package com.opsdeck.app.model

import com.google.gson.JsonParser

/**
 * Pure, JVM-testable telemetry parsers extracted from [FleetDataRepository].
 */

/** Structured representation of a UFW firewall rule for clean card UI rendering. */
data class ParsedUfwRule(
    val target: String,
    val serviceHint: String,
    val action: String,
    val direction: String,
    val source: String,
    val ipVersionLabel: String
)

object NodeTelemetryParser {

    /** Parses locale-independent decimals (supporting both `.` and `,` decimal separators). */
    fun parseLocaleDouble(raw: String?): Double? {
        val clean = raw?.trim()?.replace(',', '.') ?: return null
        if (clean.isEmpty()) return null
        return clean.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /** Clamps valid percentages to `0.0..100.0` while preserving negative `-1.0` unknown sentinel. */
    fun clampPercent(value: Double): Double = when {
        value.isNaN() || value.isInfinite() || value < 0.0 -> -1.0
        else -> value.coerceIn(0.0, 100.0)
    }

    /** Parses Linux thermal_zone millidegrees or degrees Celsius into a sane 1..150°C value. */
    fun parseThermalCelsius(raw: String?): Double? {
        val value = parseLocaleDouble(raw) ?: return null
        val celsius = if (value > 1000) value / 1000.0 else value
        return celsius.takeIf { it in 1.0..150.0 }
    }

    /** Parses semicolon-joined `ufw status` output into `(statusLabel, rulesList)`. */
    fun parseUfwStatus(rawPayload: String): Pair<String, List<String>>? {
        val clean = rawPayload.trim()
        if (clean.isEmpty()) return null
        val tokens = clean.split(";").map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val statusToken = tokens.firstOrNull { it.startsWith("Status:", ignoreCase = true) }
        val status = statusToken
            ?.removePrefix("Status:")
            ?.trim()
            ?.lowercase()
            ?.replaceFirstChar { it.uppercase() }
            ?: "Unknown"
        val rules = tokens.filterNot { it.startsWith("Status:", ignoreCase = true) }
        return status to rules
    }

    /** Parses Oracle Cloud (OCI) IMDS v2 instance JSON safely with full JsonNull protection. */
    fun parseOciMeta(jsonStr: String): OciCloudInfo {
        return try {
            val parsed = JsonParser.parseString(jsonStr)
            if (!parsed.isJsonObject) return OciCloudInfo()
            val root = parsed.asJsonObject
            val shape = root.get("shape")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val ad = root.get("availabilityDomain")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val shapeConfig = root.get("shapeConfig")?.takeIf { it.isJsonObject }?.asJsonObject
            val bw = shapeConfig?.get("networkingBandwidthInGbps")
                ?.takeIf { it.isJsonPrimitive }
                ?.let { runCatching { it.asDouble }.getOrNull() }
                ?.takeIf { it.isFinite() && it >= 0.0 }
                ?: -1.0
            val sysTags = root.get("systemTags")?.takeIf { it.isJsonObject }?.asJsonObject
            val orclCloud = sysTags?.get("orcl-cloud")?.takeIf { it.isJsonObject }?.asJsonObject
            val freeTier = orclCloud?.get("free-tier-retained")
                ?.takeIf { it.isJsonPrimitive }
                ?.asString
                ?.equals("true", ignoreCase = true) == true
            OciCloudInfo(shape = shape, availabilityDomain = ad, bandwidthGbps = bw, freeTier = freeTier)
        } catch (e: Exception) {
            SafeLog.d("NodeTelemetryParser", "L65: ${e.javaClass.simpleName}")
            OciCloudInfo()
        }
    }

    private val UFW_RULE_REGEX = Regex(
        """^(.+?)\s+(ALLOW|DENY|REJECT|LIMIT)(?:\s+(IN|OUT|FWD))?\s*(.*)$""",
        RegexOption.IGNORE_CASE
    )

    private fun inferServiceHint(target: String): String {
        val portNum = target.substringBefore('/').trim()
        return when (portNum) {
            "22", "2222" -> "SSH"
            "80" -> "HTTP"
            "443" -> "HTTPS / Xray"
            "3478" -> "STUN / DERP"
            "4000" -> "LiteLLM"
            "11434" -> "Ollama"
            "41641" -> "Tailscale"
            else -> ""
        }
    }

    /**
     * Parses raw `ufw status` lines (e.g. `"2222/tcp ALLOW Anywhere"`, `"443/tcp (v6) ALLOW Anywhere (v6)"`)
     * into structured [ParsedUfwRule] entries and merges duplicate IPv4 + `(v6)` pairs cleanly.
     */
    fun parseUfwRulesForDisplay(rawRules: List<String>): List<ParsedUfwRule> {
        data class Key(val target: String, val action: String, val direction: String, val source: String)
        val merged = LinkedHashMap<Key, MutableSet<String>>()
        val extras = mutableListOf<ParsedUfwRule>()

        for (raw in rawRules) {
            val clean = raw.trim()
            if (clean.isEmpty()) continue
            val m = UFW_RULE_REGEX.matchEntire(clean)
            if (m == null) {
                extras.add(
                    ParsedUfwRule(
                        target = clean,
                        serviceHint = "",
                        action = "RULE",
                        direction = "",
                        source = "Custom rule",
                        ipVersionLabel = ""
                    )
                )
                continue
            }
            val rawTarget = m.groupValues[1].trim()
            val action = m.groupValues[2].trim().uppercase()
            val direction = m.groupValues[3].trim().uppercase()
            val rawSource = m.groupValues[4].trim().ifEmpty { "Anywhere" }

            val isV6 = rawTarget.contains("(v6)", ignoreCase = true) || rawSource.contains("(v6)", ignoreCase = true)
            val normTarget = rawTarget.replace("(v6)", "", ignoreCase = true).trim()
            val normSource = rawSource.replace("(v6)", "", ignoreCase = true).trim().ifEmpty { "Anywhere" }

            val key = Key(normTarget, action, direction, normSource)
            merged.getOrPut(key) { linkedSetOf() }.add(if (isV6) "v6" else "v4")
        }

        val structured = merged.map { (key, versions) ->
            val ipVer = when {
                "v4" in versions && "v6" in versions -> "IPv4 & IPv6"
                "v6" in versions -> "IPv6"
                else -> "IPv4"
            }
            ParsedUfwRule(
                target = key.target.uppercase().replace("/", " / "),
                serviceHint = inferServiceHint(key.target),
                action = key.action,
                direction = key.direction,
                source = key.source,
                ipVersionLabel = ipVer
            )
        }
        return structured + extras
    }
}
