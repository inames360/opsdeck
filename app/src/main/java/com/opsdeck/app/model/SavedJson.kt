package com.opsdeck.app.model

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.lang.reflect.Type

/**
 * Reads what the app saved as JSON. A part that cannot be read does not cost the rest, and the original text is kept
 * before anything is saved over it.
 */
internal object SavedJson {
    /** [value] is null when nothing was saved or nothing of it can be read. */
    class Saved<T>(val value: T?, val isDamaged: Boolean)

    private val _damaged = MutableStateFlow<Set<String>>(emptySet())

    /** What could not be read completely since the app started, in the words of the user. */
    val damaged: StateFlow<Set<String>> = _damaged.asStateFlow()

    /** [keepCopy] gets the text when any part of it cannot be read. */
    fun <T> read(raw: String, type: Type, what: String, keepCopy: (String) -> Unit): Saved<T> {
        try {
            return Saved(JsonCodecs.compact.fromJson<T>(raw, type), isDamaged = false)
        } catch (e: Exception) {
            // Only the kind of error: its message can quote the text, which may hold a password
            if (what !in _damaged.value) SafeLog.w("SavedJson", "Saved $what cannot be read completely (${e.javaClass.simpleName}); keeping a copy")
        }
        keepCopy(raw)
        _damaged.update { it + what }
        return Saved(salvage(raw, type), isDamaged = true)
    }

    internal fun resetForTests() {
        _damaged.value = emptySet()
    }

    private fun <T> salvage(raw: String, type: Type): T? = runCatching {
        val readable = readablePart(JsonParser.parseString(raw)) { part ->
            runCatching { JsonCodecs.compact.fromJson<T>(part, type) }.isSuccess
        }
        readable?.let { JsonCodecs.compact.fromJson<T>(it, type) }
    }.getOrNull()

    /** [element] without the parts for which [isReadable] fails when they stand in it alone. */
    private fun readablePart(element: JsonElement, isReadable: (JsonElement) -> Boolean): JsonElement? {
        if (isReadable(element)) return element
        val rest: JsonElement = when (element) {
            is JsonArray -> JsonArray().also { kept ->
                element.forEach { item -> readablePart(item) { isReadable(JsonArray().apply { add(it) }) }?.let(kept::add) }
            }
            is JsonObject -> JsonObject().also { kept ->
                element.entrySet().forEach { (name, value) ->
                    readablePart(value) { isReadable(JsonObject().apply { add(name, it) }) }?.let { kept.add(name, it) }
                }
            }
            else -> return null
        }
        return rest.takeIf(isReadable)
    }
}
