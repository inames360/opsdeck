package com.opsdeck.app.config

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * MERGE semantics for one section's `data` (documented in docs/config-format.md §6):
 * - list of objects with an identity (uuid, then id / hostname / key / code / label / region / prefix /
 *   user@host:port): union matched by identity, the incoming item replaces the matched one, new items appended;
 * - list of primitives: union, current order first;
 * - object (nested settings, maps): key union, incoming keys win;
 * - blank text (or the default tailnet `-`) keeps a filled-in current value, except inside `settings`;
 * - anything else: incoming wins.
 * Applied only at the top level of `data`; matched items are replaced as a whole (predictable "update").
 */
object ConfigJsonMerge {

    fun merge(current: JsonElement?, incoming: JsonElement): JsonElement {
        if (current == null || !current.isJsonObject || !incoming.isJsonObject) return incoming.deepCopy()
        val out = current.asJsonObject.deepCopy()
        incoming.asJsonObject.entrySet().forEach { (k, inc) ->
            val cur = out.get(k)
            if (keepsCurrent(k, cur, inc)) return@forEach
            out.add(k, mergeValue(cur, inc, keepFilledIn = k != "settings"))
        }
        return out
    }

    /** An empty field usually means it was never filled in on the other device. */
    private fun keepsCurrent(key: String, cur: JsonElement?, inc: JsonElement): Boolean {
        fun isBlank(e: JsonElement?): Boolean {
            val text = e?.asStringOrNull() ?: return false
            return text.isBlank() || (key == "tailnet" && text.trim() == "-")
        }
        return cur?.asStringOrNull() != null && isBlank(inc) && !isBlank(cur)
    }

    private fun mergeValue(cur: JsonElement?, inc: JsonElement, keepFilledIn: Boolean): JsonElement = when {
        cur == null || cur.isJsonNull -> inc.deepCopy()
        cur.isJsonArray && inc.isJsonArray -> mergeArrays(cur.asJsonArray, inc.asJsonArray)
        cur.isJsonObject && inc.isJsonObject -> JsonObject().also { o ->
            cur.asJsonObject.entrySet().forEach { (k, v) -> o.add(k, v.deepCopy()) }
            inc.asJsonObject.entrySet().forEach { (k, v) ->
                if (!keepFilledIn || !keepsCurrent(k, o.get(k), v)) o.add(k, v.deepCopy())
            }
        }
        else -> inc.deepCopy()
    }

    private fun mergeArrays(cur: JsonArray, inc: JsonArray): JsonArray {
        val allPrimitive = (cur + inc).all { it.isJsonPrimitive }
        if (allPrimitive) {
            val out = JsonArray()
            val seen = LinkedHashSet<String>()
            (cur + inc).forEach { if (seen.add(it.toString())) out.add(it.deepCopy()) }
            return out
        }
        val withIdentity = (cur + inc).all { it.isJsonObject && identities(it.asJsonObject).isNotEmpty() }
        if (!withIdentity) return inc.deepCopy()
        val result = cur.map { it.deepCopy().asJsonObject }.toMutableList()
        val fromFile = HashSet<Int>()
        inc.forEach { el ->
            val o = el.asJsonObject
            val ids = identities(o)
            val matches = result.indices.filter { i ->
                val shared = identities(result[i]).filter { it in ids }
                // Two rules of one file can have the same label or region and are still two rules
                if (i in fromFile) shared.any { !isLooseIdentity(it) } || result[i] == o else shared.isNotEmpty()
            }
            // Among several with this label, the one that is most like it
            val idx = if (ids.any { !isLooseIdentity(it) }) matches.firstOrNull() else matches.maxByOrNull { i -> o.entrySet().count { (k, v) -> result[i].get(k) == v } }
            if (idx != null) result[idx] = o.deepCopy() else result += o.deepCopy()
            fromFile += idx ?: result.lastIndex
        }
        return JsonArray().apply { result.forEach { add(it) } }
    }

    private fun isLooseIdentity(token: String): Boolean = token.startsWith("label:") || token.startsWith("region:")

    /** All identity tokens of an item; two items match when they share any token. */
    fun identities(o: JsonObject): Set<String> {
        val ids = LinkedHashSet<String>()
        listOf("uuid", "id", "hostname", "key", "code", "label", "prefix").forEach { k ->
            o.get(k)?.asStringOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { ids += "$k:${it.lowercase()}" }
        }
        val host = o.get("host")?.asStringOrNull()
        if (!host.isNullOrBlank()) {
            val user = o.get("user")?.asStringOrNull().orEmpty()
            val port = o.get("port")?.asIntOrNull() ?: 22
            ids += "bm:${user.lowercase()}@${host.lowercase()}:$port"
        }
        if (ids.isEmpty()) o.get("region")?.asStringOrNull()?.takeIf { it.isNotBlank() }?.let { ids += "region:${it.lowercase()}" }
        return ids
    }
}
