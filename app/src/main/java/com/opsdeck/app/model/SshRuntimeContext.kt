package com.opsdeck.app.model

import android.content.Context
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Centralized, thread-safe process runtime context for SSH transport and routing mode.
 *
 * Replaces ad-hoc global mutations of `SshEngine.appContext` and `SshEngine.routingMode`:
 * - Always normalizes [appContext] to `applicationContext` so an Activity can never leak.
 * - Normalizes routing modes to `"dual"`, `"public"`, or `"tailscale"` (mapping legacy `"auto"`/blank to `"dual"`).
 * - Exposes a reactive [routingModeFlow] for UI observers.
 * - Supports coroutine-scoped [withRoutingMode] overrides so background workers and foreground UI
 *   can execute concurrently with isolated routing modes without clobbering global state.
 */
object SshRuntimeContext {

    const val MODE_DUAL = "dual"
    const val MODE_PUBLIC = "public"
    const val MODE_TAILSCALE = "tailscale"

    @Volatile
    private var _appContext: Context? = null

    @Volatile
    private var hydratedFromPrefs: Boolean = false

    private val _routingModeFlow = MutableStateFlow(MODE_DUAL)
    val routingModeFlow: StateFlow<String> = _routingModeFlow.asStateFlow()

    private val scopedRoutingMode = ThreadLocal<String?>()

    var appContext: Context?
        get() = _appContext
        set(value) {
            _appContext = value?.applicationContext ?: value
        }

    /**
     * Effective routing mode for the current caller: returns any active coroutine-scoped override
     * set via [withRoutingMode], otherwise the process-wide [routingModeFlow] value.
     */
    var routingMode: String
        get() = scopedRoutingMode.get() ?: _routingModeFlow.value
        set(value) {
            val normalized = normalizeRoutingMode(value)
            _routingModeFlow.value = normalized
            hydratedFromPrefs = true
        }

    fun normalizeRoutingMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
        MODE_PUBLIC -> MODE_PUBLIC
        MODE_TAILSCALE -> MODE_TAILSCALE
        else -> MODE_DUAL
    }

    /**
     * Idempotent startup initialization for [MainActivity] and background WorkManager workers.
     * Normalizes [context] to `applicationContext` and hydrates [routingMode] from
     * [SecurityPreferences] once without clobbering a live foreground routing change.
     */
    fun ensureInitialized(context: Context, fallbackRoutingMode: String? = null) {
        val appCtx = context.applicationContext ?: context
        _appContext = appCtx
        if (!hydratedFromPrefs) {
            synchronized(this) {
                if (!hydratedFromPrefs) {
                    val stored = runCatching {
                        AppContainer.get(appCtx).securityPreferences.routingMode
                    }.getOrNull()
                    _routingModeFlow.value = normalizeRoutingMode(
                        stored?.takeIf { it.isNotBlank() } ?: fallbackRoutingMode
                    )
                    hydratedFromPrefs = true
                }
            }
        }
    }

    /**
     * Runs [block] with an isolated coroutine-scoped routing mode override that never mutates
     * the global [routingModeFlow] for other concurrent callers.
     */
    suspend fun <T> withRoutingMode(mode: String?, block: suspend () -> T): T {
        val normalized = normalizeRoutingMode(mode)
        return withContext(RoutingModeThreadElement(normalized)) {
            block()
        }
    }

    internal fun resetForTesting() {
        _appContext = null
        hydratedFromPrefs = false
        _routingModeFlow.value = MODE_DUAL
        scopedRoutingMode.remove()
    }

    private class RoutingModeThreadElement(
        private val mode: String
    ) : ThreadContextElement<String?>, AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<RoutingModeThreadElement>

        override fun updateThreadContext(context: CoroutineContext): String? {
            val previous = scopedRoutingMode.get()
            scopedRoutingMode.set(mode)
            return previous
        }

        override fun restoreThreadContext(context: CoroutineContext, oldState: String?) {
            if (oldState == null) {
                scopedRoutingMode.remove()
            } else {
                scopedRoutingMode.set(oldState)
            }
        }
    }
}
