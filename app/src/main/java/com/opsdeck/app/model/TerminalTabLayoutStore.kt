package com.opsdeck.app.model

import android.content.Context
import androidx.core.content.edit
import com.google.gson.annotations.SerializedName

/**
 * Persists which terminal tabs were open, which one was active and which host each tab was
 * using, so tabs survive Android killing the process in the background. Passwords and
 * terminal output are never stored; only the host label the tab was pointed at.
 */
object TerminalTabLayoutStore {
    private const val PREFS = "opsdeck_terminal_tabs"
    private const val KEY_LAYOUT = "layout_v1"
    private val gson = JsonCodecs.default

    data class SavedTab(
        @SerializedName("id") val id: String = "",
        @SerializedName("host") val host: String? = null,
        @SerializedName("connected") val wantsConnection: Boolean = false
    )

    data class Layout(
        @SerializedName("active") val activeId: String = TerminalTabs.DEFAULT_SHELL_SESSION_ID,
        @SerializedName("tabs") val tabs: List<SavedTab> = emptyList()
    )

    private val tabIdPattern = Regex("^(${Regex.escape(TerminalTabs.DEFAULT_SHELL_SESSION_ID)}|tab-\\d{1,6})$")

    fun encode(layout: Layout): String = gson.toJson(layout)

    /** Drops corrupt entries, duplicate ids and anything past [TerminalTabs.MAX_TERMINAL_TABS]. */
    fun decode(json: String?): Layout? {
        if (json.isNullOrBlank()) return null
        val raw = runCatching { gson.fromJson(json, Layout::class.java) }.getOrNull() ?: return null
        val tabs = (raw.tabs as List<SavedTab?>?).orEmpty()
            .filterNotNull()
            .filter { (it.id as String?)?.matches(tabIdPattern) == true }
            .distinctBy { it.id }
            .map { it.copy(host = it.host?.trim()?.takeIf { h -> h.isNotEmpty() && h.length <= 255 }) }
            .take(TerminalTabs.MAX_TERMINAL_TABS)
        if (tabs.isEmpty()) return null
        val active = (raw.activeId as String?)?.takeIf { id -> tabs.any { it.id == id } } ?: tabs.first().id
        return Layout(activeId = active, tabs = tabs)
    }

    fun save(context: Context, layout: Layout) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit { putString(KEY_LAYOUT, encode(layout)) }
        }
    }

    /** A tab of a node with a new name, or of one that was removed: then [to] is null. */
    fun renameHost(context: Context, from: String, to: String?) {
        fun changed(tab: SavedTab) = if (!tab.host.equals(from, ignoreCase = true)) tab else tab.copy(host = to, wantsConnection = to != null && tab.wantsConnection)
        val open = AppContainer.get(context).ssh.tabs
        open.restoredHosts.replaceAll { _, tab -> changed(tab) }
        open.all.forEach { it.renameTarget(from, to) }
        val saved = load(context) ?: return
        val layout = saved.copy(tabs = saved.tabs.map(::changed))
        if (layout != saved) save(context, layout)
    }

    fun load(context: Context): Layout? = runCatching {
        decode(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAYOUT, null))
    }.getOrNull()
}
