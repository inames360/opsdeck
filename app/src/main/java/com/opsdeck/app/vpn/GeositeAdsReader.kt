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
     * The [domains] that Xray routes direct through `geosite:cn`. Google and AI services stay out because the config
     * pins them to the proxy ahead of the China rule. Streams `geosite.dat`, so call it off the main thread.
     */
    fun findCnDomains(context: Context, domains: Set<String>): Set<String> {
        if (domains.isEmpty()) return emptySet()
        val file = File(context.filesDir, "geosite.dat")
        if (!file.exists() || file.length() <= 0L) return emptySet()
        return runCatching {
            fun matching(code: String, candidates: Set<String>): Set<String> {
                if (candidates.isEmpty()) return emptySet()
                val set = BufferedInputStream(file.inputStream(), 32 * 1024).use { parseCategoryAdsAll(it, code) }
                return candidates.filterTo(LinkedHashSet()) { set.matches(it) }
            }
            val cn = matching("CN", domains)
            cn - matching("GOOGLE", cn) - matching("CATEGORY-AI-!CN", cn)
        }.getOrDefault(emptySet())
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
