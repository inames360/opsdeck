package com.opsdeck.app.model

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Strict Application Versioning System.
 * Format: vYY.MM.D[suffix] (e.g. "v26.11.4a", "v26.11.4b", ..., "v26.11.4z", "v26.11.4aa").
 *
 * Rules:
 * 1. Base format: vYY.MM.D (e.g., v26.11.4).
 * 2. Every code modification on the same day increments a suffix: a -> b -> ... -> z -> aa -> ab...
 * 3. A date change resets the suffix to 'a' (e.g. v26.11.5a).
 * 4. Duplicate versions are prohibited.
 */
object AppVersion {

    /** Current base version baseline. */
    const val BASE_VERSION = "v26.11.25"

    /** Version of this build, single-sourced from Gradle `versionName` (e.g. "v1.0.0-pre.1", private: "...-private"). */
    val BUILD_VERSION: String = "v" + com.opsdeck.app.BuildConfig.VERSION_NAME

    /** Semantic versions (1.0.0-pre.1 and later) always supersede the legacy date-style versions (v26.12.01i). */
    private val SEMVER_REGEX = Regex("""^v?\d+\.\d+\.\d+(?:-[0-9A-Za-z.]+)?$""")

    fun isSemanticVersion(version: String): Boolean = SEMVER_REGEX.matches(version.trim())

    /** In-memory active version string. */
    @Volatile
    var CURRENT_VERSION = BUILD_VERSION
        private set

    data class VersionComponents(
        val raw: String,
        val baseDate: String,
        val suffix: String,
        val suffixIndex: Int
    )

    private val VERSION_REGEX = Regex("""^v?(\d{2}\.\d{2}\.\d{1,2})([a-z]*)$""", RegexOption.IGNORE_CASE)

    /**
     * Converts a zero-based integer index to an alphabetic suffix string:
     * 0 -> "a", 25 -> "z", 26 -> "aa", 27 -> "ab", 701 -> "zz", 702 -> "aaa".
     */
    fun indexToSuffix(index: Int): String {
        require(index >= 0) { "Suffix index must be non-negative: $index" }
        var n = index
        val sb = StringBuilder()
        while (true) {
            val rem = n % 26
            sb.append(('a'.code + rem).toChar())
            if (n < 26) break
            n = (n / 26) - 1
        }
        return sb.reverse().toString()
    }

    /**
     * Converts an alphabetic suffix string to its zero-based integer index:
     * "" -> -1, "a" -> 0, "z" -> 25, "aa" -> 26, "ab" -> 27, "zz" -> 701.
     */
    fun suffixToIndex(suffix: String): Int {
        val clean = suffix.trim().lowercase()
        if (clean.isEmpty()) return -1
        var result = 0
        for (char in clean) {
            require(char in 'a'..'z') { "Invalid suffix character: '$char' in '$suffix'" }
            result = result * 26 + (char - 'a' + 1)
        }
        return result - 1
    }

    /**
     * Parses a version string into structured [VersionComponents].
     */
    fun parseVersion(versionStr: String): VersionComponents {
        val clean = versionStr.trim()
        val match = VERSION_REGEX.matchEntire(clean)
            ?: return VersionComponents(
                raw = clean,
                baseDate = formatBaseDate(Date()),
                suffix = "a",
                suffixIndex = 0
            )
        val baseDate = match.groupValues[1]
        val suffix = match.groupValues[2].lowercase()
        val suffixIdx = suffixToIndex(suffix)
        return VersionComponents(
            raw = if (clean.startsWith("v", ignoreCase = true)) clean else "v$clean",
            baseDate = baseDate,
            suffix = suffix,
            suffixIndex = suffixIdx
        )
    }

    /**
     * Compares two version strings chronologically and by suffix index.
     * Returns > 0 if [v1] is newer than [v2], < 0 if older, and 0 if equal.
     */
    fun compareVersions(v1: String, v2: String): Int {
        val p1 = parseVersion(v1)
        val p2 = parseVersion(v2)
        val d1 = p1.baseDate.split('.').map { it.toIntOrNull() ?: 0 }
        val d2 = p2.baseDate.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(d1.size, d2.size)) {
            val c = (d1.getOrElse(i) { 0 }).compareTo(d2.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return p1.suffixIndex.compareTo(p2.suffixIndex)
    }

    /**
     * Formats a given Date as YY.MM.d string (e.g. "26.11.4").
     */
    fun formatBaseDate(date: Date = Date()): String {
        val sdf = SimpleDateFormat("yy.MM.d", Locale.US)
        return sdf.format(date)
    }

    /**
     * Generates the next unique version string given the previous version and current Date:
     * - Same day: increments suffix (a -> b -> ... -> z -> aa)
     * - New day: resets suffix to 'a' (v26.11.5a)
     */
    fun generateNextVersion(lastVersion: String = CURRENT_VERSION, date: Date = Date()): String {
        val todayBase = formatBaseDate(date)
        val parsed = parseVersion(lastVersion)

        return if (parsed.baseDate == todayBase) {
            val nextIndex = parsed.suffixIndex + 1
            val nextSuffix = indexToSuffix(nextIndex)
            "v$todayBase$nextSuffix"
        } else {
            "v${todayBase}a"
        }
    }

    /**
     * Detects if two version strings are identical (case-insensitive).
     */
    fun isDuplicate(v1: String, v2: String): Boolean {
        return v1.trim().equals(v2.trim(), ignoreCase = true)
    }

    /**
     * Returns the current version, upgrading any older persisted version in [SecurityPreferences]
     * so installing a newer APK never regresses to an older cached version (such as "v26.11.4a").
     */
    fun getCurrentVersion(context: Context? = null): String {
        if (isSemanticVersion(BUILD_VERSION)) {
            CURRENT_VERSION = BUILD_VERSION
            if (context != null) {
                runCatching {
                    val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
                    if (prefs.savedAppVersion != BUILD_VERSION) prefs.savedAppVersion = BUILD_VERSION
                }.onFailure { SafeLog.w("AppVersion", "persist", it) }
            }
            return CURRENT_VERSION
        }
        if (compareVersions(BUILD_VERSION, CURRENT_VERSION) > 0) {
            CURRENT_VERSION = BUILD_VERSION
        }
        if (context != null) {
            try {
                val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
                val saved = prefs.savedAppVersion
                if (saved.isNotBlank() && compareVersions(saved, CURRENT_VERSION) > 0) {
                    CURRENT_VERSION = saved
                } else if (saved != CURRENT_VERSION) {
                    prefs.savedAppVersion = CURRENT_VERSION
                }
            } catch (e: Exception) { SafeLog.w("AppVersion", "catch", e) }
        }
        return CURRENT_VERSION
    }

    /**
     * Sets and persists a new unique version string.
     */
    fun saveVersion(context: Context?, newVersion: String) {
        val clean = if (newVersion.startsWith("v", ignoreCase = true)) newVersion else "v$newVersion"
        require(!isDuplicate(clean, BASE_VERSION) && clean.isNotBlank()) {
            "Version must be unique and non-empty: $clean"
        }
        CURRENT_VERSION = clean
        if (context != null) {
            try {
                com.opsdeck.app.model.AppContainer.get(context).securityPreferences.savedAppVersion = clean
            } catch (e: Exception) { SafeLog.w("AppVersion", "catch", e) }
        }
    }

    /**
     * Formats a standardized Git commit message.
     */
    fun formatGitCommitMessage(version: String, summary: String): String {
        val cleanVer = if (version.startsWith("v")) version else "v$version"
        return "[$cleanVer] $summary"
    }

    /**
     * Formats a structured changelog entry string for CHANGELOG.md.
     */
    fun formatChangelogEntry(
        version: String,
        timestampStr: String,
        filesChanged: List<String>,
        changes: List<String>,
        reason: String
    ): String {
        val cleanVer = if (version.startsWith("v")) version else "v$version"
        val sb = StringBuilder()
        sb.append("## $cleanVer\n")
        sb.append("$timestampStr\n\n")
        sb.append("### Files:\n")
        filesChanged.forEach { sb.append("- $it\n") }
        sb.append("\n### Changes:\n")
        changes.forEach { sb.append("- $it\n") }
        sb.append("\n### Reason:\n")
        sb.append("- $reason\n\n")
        return sb.toString()
    }

    /** Backwards-compatible accessor for dynamic version. */
    val dynamicVersion: String
        get() = CURRENT_VERSION
}
