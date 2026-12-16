package com.opsdeck.app.model

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * Pure-JVM persistence codec for pinned ad-hoc SSH bookmarks (`user`, `host`, `port` only;
 * ephemeral passwords are NEVER persisted to disk).
 */
object SshAdHocBookmarkStore {
    internal const val MAX_BOOKMARKS = 12
    private val gson = JsonCodecs.default
    private val listType = object : TypeToken<List<SshQuickConnectTarget>>() {}.type

    fun decode(json: String?): List<SshQuickConnectTarget> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val raw: List<SshQuickConnectTarget?> = gson.fromJson(json, listType) ?: emptyList()
            raw.mapNotNull { item ->
                // Gson may leave host/user null in corrupt JSON: skip that entry instead of failing the whole list
                if (item == null || (item.host as String?).isNullOrBlank() || (item.user as String?).isNullOrBlank() || item.port !in 1..65535) {
                    null
                } else {
                    SshQuickConnectTarget(item.user.trim(), item.host.trim(), item.port)
                }
            }.take(MAX_BOOKMARKS)
        }.getOrDefault(emptyList())
    }

    fun encode(bookmarks: List<SshQuickConnectTarget>): String =
        gson.toJson(bookmarks.take(MAX_BOOKMARKS))

    fun addOrPromote(
        existing: List<SshQuickConnectTarget>,
        target: SshQuickConnectTarget
    ): List<SshQuickConnectTarget> {
        val filtered = existing.filterNot {
            it.host.equals(target.host, ignoreCase = true) &&
                it.user.equals(target.user, ignoreCase = true) &&
                it.port == target.port
        }
        return (listOf(target) + filtered).take(MAX_BOOKMARKS)
    }

    fun remove(
        existing: List<SshQuickConnectTarget>,
        node: FleetNode
    ): List<SshQuickConnectTarget> = existing.filterNot {
        (it.host.equals(node.publicIp, ignoreCase = true) || it.host.equals(node.hostname, ignoreCase = true)) &&
            it.user.equals(node.sshUser, ignoreCase = true) &&
            it.port == node.sshPort
    }

    fun loadNodes(prefs: SecurityPreferences): List<FleetNode> =
        decode(prefs.adHocSshBookmarksJson).map { it.toAdHocNode() }

    fun saveTarget(prefs: SecurityPreferences, target: SshQuickConnectTarget): List<FleetNode> {
        val updated = addOrPromote(decode(prefs.adHocSshBookmarksJson), target)
        prefs.adHocSshBookmarksJson = encode(updated)
        return updated.map { it.toAdHocNode() }
    }

    fun removeNode(prefs: SecurityPreferences, node: FleetNode): List<FleetNode> {
        val updated = remove(decode(prefs.adHocSshBookmarksJson), node)
        prefs.adHocSshBookmarksJson = encode(updated)
        return updated.map { it.toAdHocNode() }
    }

    fun clearAll(prefs: SecurityPreferences) {
        prefs.adHocSshBookmarksJson = "[]"
    }
}
