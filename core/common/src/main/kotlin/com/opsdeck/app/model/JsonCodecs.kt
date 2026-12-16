package com.opsdeck.app.model

import com.google.gson.Gson
import com.google.gson.GsonBuilder

/**
 * Shared, thread-safe [Gson] instances across the codebase.
 * Centralizing codecs avoids duplicate [Gson] allocations and keeps escaping/null rules consistent.
 */
object JsonCodecs {

    /** Standard Gson instance (skips null fields). */
    val default: Gson = Gson()

    /** Compact JSON without HTML escaping (safe for URLs, Xray configs, and envelopes). */
    val compact: Gson = GsonBuilder()
        .disableHtmlEscaping()
        .create()

    /** Pretty-printed JSON without HTML escaping (human-readable config exports). */
    val pretty: Gson = GsonBuilder()
        .disableHtmlEscaping()
        .setPrettyPrinting()
        .create()

    /** Compact JSON without HTML escaping that preserves explicit null fields (config snapshots). */
    val nullSafe: Gson = GsonBuilder()
        .disableHtmlEscaping()
        .serializeNulls()
        .create()
}
