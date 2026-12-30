package com.opsdeck.app.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opsdeck.app.model.SecurityPreferences

/** The settings that change what the pages show, so that a change is seen at once. Each one is saved when it is set. */
@Stable
internal class MainSettings(private val prefs: SecurityPreferences) {
    private var serverTools by mutableStateOf(prefs.showServerTools)
    private var serverChecks by mutableStateOf(prefs.keepServerChecks)
    private var refreshSeconds by mutableIntStateOf(prefs.liveRefreshSeconds)

    /** The way to the servers that is in use now. */
    var routingMode by mutableStateOf(prefs.routingMode)

    var showServerTools: Boolean
        get() = serverTools
        set(value) {
            prefs.showServerTools = value
            serverTools = value
        }

    /** The background checks go on while the server tools are hidden. */
    var keepServerChecks: Boolean
        get() = serverChecks
        set(value) {
            prefs.keepServerChecks = value
            serverChecks = value
        }

    var liveRefreshSeconds: Int
        get() = refreshSeconds
        set(value) {
            prefs.liveRefreshSeconds = value
            refreshSeconds = value
        }

    /** A settings file has changed them. */
    fun reload() {
        serverTools = prefs.showServerTools
        serverChecks = prefs.keepServerChecks
        refreshSeconds = prefs.liveRefreshSeconds
    }
}
