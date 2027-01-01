package com.opsdeck.app.vpn

import android.content.Context
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/**
 * Compact domain matcher representing `geosite:category-ads-all` from Xray's `geosite.dat`.
 *
 * - [rootDomains]: protobuf `Domain.Type.Domain` (2) — matches exact domain or any subdomain.
 * - [fullDomains]: protobuf `Domain.Type.Full` (3) — matches exact domain only.
 */
data class GeositeAdsSet(
    val rootDomains: Set<String>,
    val fullDomains: Set<String>
) {
    val size: Int get() = rootDomains.size + fullDomains.size
    val isEmpty: Boolean get() = rootDomains.isEmpty() && fullDomains.isEmpty()

    /** Returns true if [domain] is already blocked by `geosite:category-ads-all` (exact or parent match). */
    fun matches(domain: String): Boolean {
        if (isEmpty) return false
        val clean = domain.trim().lowercase()
        if (clean.isEmpty()) return false
        if (clean in fullDomains) return true
        return matchesSubtree(clean)
    }

    /**
     * Returns true ONLY if [domain] AND all of its subdomains are already blocked by a
     * `Domain` (root/suffix) entry in `geosite:category-ads-all`.
     *
     * EasyList `||x^` blocks `x` and every subdomain of `x`, so a geosite `full:x` entry does NOT
     * cover the subtree and must NOT cause `x` to be dropped during deduplication.
     */
    fun matchesSubtree(domain: String): Boolean {
        if (rootDomains.isEmpty()) return false
        val clean = domain.trim().lowercase()
        if (clean.isEmpty()) return false
        if (clean in rootDomains) return true
        var dot = clean.indexOf('.')
        while (dot >= 0 && dot + 1 < clean.length) {
            val parent = clean.substring(dot + 1)
            if (parent in rootDomains) return true
            dot = clean.indexOf('.', dot + 1)
        }
        return false
    }

    companion object {
        val EMPTY = GeositeAdsSet(emptySet(), emptySet())
    }
}

/**
 * Zero-dependency streaming protobuf reader for Xray/V2Ray `geosite.dat`.
 *
 * Wire schema:
 * - `GeoSiteList { repeated GeoSite entry = 1; }`
 * - `GeoSite { string country_code = 1; repeated Domain domain = 2; }`
 * - `Domain { enum Type { Plain=0, Regex=1, Domain=2, Full=3 } type = 1; string value = 2; }`
 *
 * Streams `GeoSite` entries one at a time, skipping every country code other than `CATEGORY-ADS-ALL`
 * so peak RAM stays minimal, and caches the extracted set on disk keyed by `geosite.dat` length+mtime.
 */
object GeositeAdsReader {

    private const val CACHE_FILE_NAME = "geosite_ads_index.txt"
    private const val META_PREFIX = "# geosite_meta="
    private const val TRIMMED_FILE_NAME = "geosite_ads_trimmed.dat"
    private const val TRIMMED_CODE = "ADS"
    internal const val TRIMMED_RULE = "ext:$TRIMMED_FILE_NAME:ads"
    private const val TYPE_DOMAIN = 2
    private const val TYPE_FULL = 3
    private const val MAX_ENTRY_BYTES = 32L * 1024L * 1024L
    private const val MAX_DOMAIN_BYTES = 16 * 1024

    fun loadOrBuildAdsSet(context: Context): GeositeAdsSet {
        val geositeFile = File(context.filesDir, "geosite.dat")
        if (!geositeFile.exists() || geositeFile.length() <= 0L) return GeositeAdsSet.EMPTY

        val expectedMeta = "$META_PREFIX${geositeFile.length()}:${geositeFile.lastModified()}"
        val cacheDir = File(context.filesDir, "adblock_cache").apply { mkdirs() }
        val cacheFile = File(cacheDir, CACHE_FILE_NAME)

        readCachedIndex(cacheFile, expectedMeta)?.let { return it }

        val parsed = runCatching {
            BufferedInputStream(geositeFile.inputStream(), 32 * 1024).use { input ->
                parseCategoryAdsAll(input)
            }
        }.getOrDefault(GeositeAdsSet.EMPTY)

        if (!parsed.isEmpty) {
            writeCachedIndex(cacheFile, expectedMeta, parsed)
        }
        return parsed
    }

    /**
     * The [domains] that Xray recognizes as [kind] by the site database. Google and the kinds that go first stay out of
     * the others, because their rules come before. Streams `geosite.dat` when the answer is not known yet, so call it off
     * the main thread.
     */
    fun findDomainsOf(kind: TrafficKind, context: Context, domains: Set<String>): Set<String> {
        val category = kind.geosite ?: return emptySet()
        return remembered(context, kind.tag, domains) { file ->
            val found = matching(file, category, domains)
            val before = if (kind.goesFirst) emptyList() else listOf("google") + TrafficKind.entries.filter { it.goesFirst }.mapNotNull { it.geosite }
            before.fold(found) { left, other -> left - matching(file, other, left) }
        }
    }

    /** What the rules say about a site by its name. */
    sealed interface SiteList {
        data class Of(val kind: TrafficKind) : SiteList

        /** On a list that keeps it out of every kind, like Google's. */
        data object Other : SiteList

        /** On no list, so the country of its server decides. */
        data object None : SiteList
    }

    /** The list that [domain] is on, asked in the order of the rules. Reads `geosite.dat`, so call it off the main thread. */
    fun findList(context: Context, domain: String): SiteList {
        val file = File(context.filesDir, "geosite.dat").takeIf { it.exists() && it.length() > 0L }
        fun isOn(category: String?) = file != null && category != null && runCatching { matching(file, category, setOf(domain)).isNotEmpty() }.getOrDefault(false)
        fun isOf(kind: TrafficKind) = kind.sites.any { domain == it || domain.endsWith(".$it") } || isOn(kind.geosite)
        val (first, others) = TrafficKind.entries.partition { it.goesFirst }
        return first.find(::isOf)?.let { SiteList.Of(it) }
            ?: SiteList.Other.takeIf { isOn("google") }
            ?: others.find(::isOf)?.let { SiteList.Of(it) }
            ?: SiteList.None
    }

    /** Each scan reads the whole of `geosite.dat`, and nearly every start asks for the same domains again. */
    @Synchronized
    private fun remembered(context: Context, what: String, domains: Set<String>, find: (File) -> Set<String>): Set<String> {
        val file = File(context.filesDir, "geosite.dat")
        if (domains.isEmpty() || !file.exists() || file.length() <= 0L) return emptySet()
        return runCatching {
            val key = "$META_PREFIX${file.length()}:${file.lastModified()}|" + domains.sorted().joinToString(",")
            val state = File(File(context.filesDir, "adblock_cache").apply { mkdirs() }, "geosite_names_$what.state")
            // The last line shows that the file was written to its end
            state.takeIf { it.exists() }?.readLines()?.takeIf { it.size >= 2 && it.first() == key && it.last() == STATE_END }
                ?.let { lines -> return@runCatching lines.subList(1, lines.size - 1).toSet() }
            find(file).also { found -> state.writeText((listOf(key) + found + STATE_END).joinToString("\n")) }
        }.getOrDefault(emptySet())
    }

    private const val STATE_END = "# end"

    private fun matching(file: File, category: String, candidates: Set<String>): Set<String> {
        if (candidates.isEmpty()) return emptySet()
        val set = BufferedInputStream(file.inputStream(), 32 * 1024).use { parseCategoryAdsAll(it, category.uppercase()) }
        return candidates.filterTo(LinkedHashSet()) { set.matches(it) }
    }

    /** @property sinkholeRule the rule DNS blocks with, or null when it could not be prepared. */
    data class AdsRuntime(val count: Int, val sinkholeRule: String?)

    /**
     * What a tunnel start needs to know about the ad category, without holding its 200,000 domains in memory.
     *
     * DNS blocks by domain, before the allow rule for a connection can help. So when [allowed] overlaps the category,
     * DNS uses a copy without the overlapping entries. Connections still use the full category, after the allow rule.
     */
    @Synchronized
    fun prepareAdsRuntime(context: Context, allowed: Set<String>): AdsRuntime {
        val geositeFile = File(context.filesDir, "geosite.dat")
        if (!geositeFile.exists() || geositeFile.length() <= 0L) return AdsRuntime(0, null)
        return runCatching {
            val meta = "$META_PREFIX${geositeFile.length()}:${geositeFile.lastModified()}"
            val index = File(File(context.filesDir, "adblock_cache"), CACHE_FILE_NAME)
            val isCurrent = index.exists() && index.bufferedReader(Charsets.UTF_8).use { it.readLine()?.trim() } == meta
            if (!isCurrent && loadOrBuildAdsSet(context).isEmpty) return AdsRuntime(0, null)

            val trimmed = File(context.filesDir, TRIMMED_FILE_NAME)
            val stateFile = File(index.parentFile, "geosite_ads_trimmed.state")
            val key = meta + "|" + allowed.sorted().joinToString(",")
            stateFile.takeIf { it.exists() }?.readLines()?.takeIf { it.size == 3 && it[0] == key }?.let { (_, count, isTrimmed) ->
                val count0 = count.toIntOrNull()
                if (count0 != null && isTrimmed == "0") return AdsRuntime(count0, XrayConfigBuilder.GEOSITE_ADS_RULE)
                if (count0 != null && trimmed.length() > 0L) return AdsRuntime(count0, TRIMMED_RULE)
            }

            val parentsOfAllowed = HashSet<String>()
            allowed.forEach { d ->
                var dot = d.indexOf('.')
                while (dot >= 0) {
                    parentsOfAllowed += d.substring(dot + 1)
                    dot = d.indexOf('.', dot + 1)
                }
            }
            var count = 0
            var kept = 0
            var bodyLength = 0L
            fun forEachKept(action: (type: Int, domain: ByteArray) -> Unit) = index.useLines { lines ->
                lines.forEach { line ->
                    val type = if (line.startsWith("r:")) TYPE_DOMAIN else if (line.startsWith("f:")) TYPE_FULL else return@forEach
                    count++
                    val domain = line.substring(2)
                    val coversAllowed = type == TYPE_DOMAIN && domain in parentsOfAllowed
                    if (!coversAllowed && !AdBlockListManager.isDomainMatchedBySubtree(domain, allowed)) {
                        action(type, domain.toByteArray(Charsets.UTF_8))
                    }
                }
            }
            if (allowed.isNotEmpty()) {
                forEachKept { _, d ->
                    kept++
                    val message = 3 + varintSize(d.size) + d.size
                    bodyLength += 1 + varintSize(message) + message
                }
            } else {
                index.useLines { lines -> count = lines.count { it.startsWith("r:") || it.startsWith("f:") } }
                kept = count
            }
            val total = count
            if (kept < total) {
                val code = TRIMMED_CODE.toByteArray(Charsets.UTF_8)
                val tmp = File.createTempFile(TRIMMED_FILE_NAME, ".tmp", context.filesDir)
                try {
                    tmp.outputStream().buffered(64 * 1024).use { out ->
                        out.write(0x0A)
                        writeVarint(out, 1L + varintSize(code.size) + code.size + bodyLength)
                        out.write(0x0A)
                        writeVarint(out, code.size.toLong())
                        out.write(code)
                        forEachKept { type, d ->
                            out.write(0x12)
                            writeVarint(out, (3 + varintSize(d.size) + d.size).toLong())
                            out.write(0x08)
                            out.write(type)
                            out.write(0x12)
                            writeVarint(out, d.size.toLong())
                            out.write(d)
                        }
                    }
                    if (!tmp.renameTo(trimmed)) {
                        tmp.copyTo(trimmed, overwrite = true)
                    }
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
            }
            stateFile.writeText("$key\n$total\n${if (kept < total) 1 else 0}\n")
            AdsRuntime(total, if (kept < total) TRIMMED_RULE else XrayConfigBuilder.GEOSITE_ADS_RULE)
        }.getOrDefault(AdsRuntime(0, null))
    }

    private fun varintSize(value: Int): Int {
        var size = 1
        var rest = value ushr 7
        while (rest != 0) {
            size++
            rest = rest ushr 7
        }
        return size
    }

    private fun writeVarint(out: java.io.OutputStream, value: Long) {
        var rest = value
        while (rest >= 0x80L) {
            out.write(((rest and 0x7F) or 0x80).toInt())
            rest = rest ushr 7
        }
        out.write(rest.toInt())
    }

    private fun readCachedIndex(cacheFile: File, expectedMeta: String): GeositeAdsSet? {
        if (!cacheFile.exists()) return null
        return runCatching {
            val roots = HashSet<String>(16_384)
            val fulls = HashSet<String>(2_048)
            var validHeader = false
            cacheFile.bufferedReader(Charsets.UTF_8).use { reader ->
                val first = reader.readLine()?.trim() ?: return null
                if (first != expectedMeta) return null
                validHeader = true
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("r:") -> roots.add(line.substring(2))
                        line.startsWith("f:") -> fulls.add(line.substring(2))
                    }
                }
            }
            if (validHeader) GeositeAdsSet(roots, fulls) else null
        }.getOrNull()
    }

    private fun writeCachedIndex(cacheFile: File, metaLine: String, set: GeositeAdsSet) {
        runCatching {
            val tmp = File.createTempFile(cacheFile.name, ".tmp", cacheFile.parentFile)
            try {
                tmp.bufferedWriter(Charsets.UTF_8).use { out ->
                    out.write(metaLine)
                    out.newLine()
                    set.rootDomains.forEach { d -> out.write("r:"); out.write(d); out.newLine() }
                    set.fullDomains.forEach { d -> out.write("f:"); out.write(d); out.newLine() }
                }
                if (!tmp.renameTo(cacheFile)) tmp.copyTo(cacheFile, overwrite = true)
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
    }

    fun parseCategoryAdsAll(
        input: InputStream,
        targetCode: String = "CATEGORY-ADS-ALL"
    ): GeositeAdsSet {
        val roots = HashSet<String>()
        val fulls = HashSet<String>()
        while (true) {
            val tag = readVarintOrMinusOne(input)
            if (tag < 0L) break
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            if (fieldNum == 1 && wireType == 2) {
                val entryLenLong = readVarintOrMinusOne(input)
                if (entryLenLong < 0L || entryLenLong > MAX_ENTRY_BYTES) break
                val entryLen = entryLenLong.toInt()
                if (entryLen == 0) continue
                val matched = parseGeoSiteEntry(input, entryLen, targetCode, roots, fulls)
                if (matched) break
            } else {
                if (!skipField(input, wireType)) break
            }
        }
        return GeositeAdsSet(roots, fulls)
    }

    private fun parseGeoSiteEntry(
        input: InputStream,
        entryLen: Int,
        targetCode: String,
        roots: MutableSet<String>,
        fulls: MutableSet<String>
    ): Boolean {
        val limited = BoundedInputStream(input, entryLen)
        var isTarget = false
        var sawCode = false
        while (limited.remaining > 0) {
            val tag = readVarintOrMinusOne(limited)
            if (tag < 0L) break
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when {
                fieldNum == 1 && wireType == 2 -> {
                    val code = readUtf8String(limited)
                    sawCode = true
                    isTarget = code.equals(targetCode, ignoreCase = true)
                    if (!isTarget) {
                        limited.skipAllRemaining()
                        return false
                    }
                }
                fieldNum == 2 && wireType == 2 -> {
                    if (sawCode && !isTarget) {
                        limited.skipAllRemaining()
                        return false
                    }
                    val domLenLong = readVarintOrMinusOne(limited)
                    if (domLenLong < 0L || domLenLong > MAX_DOMAIN_BYTES.toLong() || domLenLong > limited.remaining.toLong()) {
                        limited.skipAllRemaining()
                        break
                    }
                    val domLen = domLenLong.toInt()
                    if (domLen > 0) {
                        val domBytes = readExactBytes(limited, domLen)
                        if (isTarget || !sawCode) {
                            parseDomainMessage(domBytes, roots, fulls)
                        }
                    }
                }
                else -> if (!skipField(limited, wireType)) {
                    limited.skipAllRemaining()
                    break
                }
            }
        }
        if (!isTarget) {
            roots.clear()
            fulls.clear()
        }
        return isTarget
    }

    private fun parseDomainMessage(
        bytes: ByteArray,
        roots: MutableSet<String>,
        fulls: MutableSet<String>
    ) {
        val bin = ByteArrayInputStream(bytes)
        var type = 0
        var value = ""
        while (true) {
            val tag = readVarintOrMinusOne(bin)
            if (tag < 0L) break
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when {
                fieldNum == 1 && wireType == 0 -> type = readVarintOrMinusOne(bin).toInt()
                fieldNum == 2 && wireType == 2 -> value = readUtf8String(bin)
                else -> if (!skipField(bin, wireType)) break
            }
        }
        val clean = value.trim().lowercase()
        if (clean.isEmpty()) return
        when (type) {
            TYPE_DOMAIN -> roots.add(clean)
            TYPE_FULL -> fulls.add(clean)
        }
    }

    private fun readVarintOrMinusOne(input: InputStream): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            val b = input.read()
            if (b < 0) return if (shift == 0) -1L else -1L
            result = result or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        return -1L
    }

    private fun readUtf8String(input: InputStream): String {
        val lenLong = readVarintOrMinusOne(input)
        if (lenLong <= 0L || lenLong > MAX_DOMAIN_BYTES.toLong()) return ""
        return String(readExactBytes(input, lenLong.toInt()), Charsets.UTF_8)
    }

    private fun readExactBytes(input: InputStream, len: Int): ByteArray {
        val buf = ByteArray(len)
        var offset = 0
        while (offset < len) {
            val n = input.read(buf, offset, len - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == len) buf else buf.copyOf(offset)
    }

    private fun skipBytesExact(input: InputStream, count: Long) {
        var left = count
        while (left > 0L) {
            val skipped = input.skip(left)
            if (skipped > 0L) {
                left -= skipped
            } else {
                if (input.read() < 0) break
                left--
            }
        }
    }

    private fun skipField(input: InputStream, wireType: Int): Boolean {
        return when (wireType) {
            0 -> readVarintOrMinusOne(input) >= 0L
            1 -> {
                skipBytesExact(input, 8L)
                true
            }
            2 -> {
                val len = readVarintOrMinusOne(input)
                if (len < 0L || len > MAX_ENTRY_BYTES) false else {
                    if (len > 0L) skipBytesExact(input, len)
                    true
                }
            }
            5 -> {
                skipBytesExact(input, 4L)
                true
            }
            else -> false
        }
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        limit: Int
    ) : InputStream() {
        var remaining: Int = limit
            private set

        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = delegate.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val n = delegate.read(b, off, minOf(len, remaining))
            if (n > 0) remaining -= n
            return n
        }

        override fun skip(n: Long): Long {
            if (remaining <= 0 || n <= 0L) return 0L
            val s = delegate.skip(minOf(n, remaining.toLong()))
            if (s > 0L) remaining -= s.toInt()
            return s
        }

        fun skipAllRemaining() {
            if (remaining > 0) skipBytesExact(this, remaining.toLong())
        }
    }
}
