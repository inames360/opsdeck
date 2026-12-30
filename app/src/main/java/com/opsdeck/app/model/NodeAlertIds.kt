package com.opsdeck.app.model

import com.opsdeck.app.ops.AlertKind

/** Muted and reported alerts are kept by an id with the name of the node in it: "offline_web1", "web1|Low Disk Space" or both joined by "|". */
internal object NodeAlertIds {

    /** What stands before the name; nothing in the ids of incidents. */
    private val kinds = listOf("") + AlertKind.entries.map { it.idPrefix }.distinct()

    /** [entry] may end with "@" and the time until which it is muted. */
    fun renamed(entry: String, oldName: String, newName: String): String {
        val at = entry.lastIndexOf('@').takeIf { it > 0 && entry.substring(it + 1).toLongOrNull() != null } ?: entry.length
        val id = entry.substring(0, at).split('|').joinToString("|") { part ->
            val kind = kinds.firstOrNull { part.equals(it + oldName, ignoreCase = true) }
            if (kind != null) kind + newName else part
        }
        return id + entry.substring(at)
    }

    fun isAbout(entry: String, name: String): Boolean = renamed(entry, name, "") != entry

    /** [change] returns the new entry, or null to drop it. */
    fun editSaved(prefs: SecurityPreferences, change: (String) -> String?) {
        val muted: List<String> = try {
            JsonCodecs.default.fromJson<List<String>>(prefs.dismissedAlertsJson, FleetDataRepository.STRING_LIST_TYPE).orEmpty()
        } catch (e: com.google.gson.JsonParseException) {
            SafeLog.w("NodeAlertIds", "The muted alerts cannot be read", e)
            emptyList()
        }
        val mutedNow = muted.mapNotNull(change)
        if (mutedNow != muted) prefs.dismissedAlertsJson = JsonCodecs.default.toJson(mutedNow)
        // The alerts of the last notification. The user is not told a second time because of a new name
        val told = prefs.lastCriticalAlertFingerprint
        val toldNow = told.split(',').mapNotNull(change).joinToString(",")
        if (toldNow != told) prefs.lastCriticalAlertFingerprint = toldNow
    }
}
