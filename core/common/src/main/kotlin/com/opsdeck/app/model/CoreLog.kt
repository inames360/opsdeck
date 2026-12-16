package com.opsdeck.app.model

/**
 * Debug log hook for the core modules, which cannot see the app's SafeLog. The app sets [debugSink] at start-up;
 * with no sink, messages are dropped. Callers pass exception class names only, never payloads.
 */
object CoreLog {
    @Volatile
    var debugSink: ((tag: String, message: String) -> Unit)? = null

    fun d(tag: String, message: String) {
        debugSink?.invoke(tag, message)
    }
}
