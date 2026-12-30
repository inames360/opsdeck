package com.opsdeck.app.model

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A cloud VM whose public IP [oldIp] is being replaced. [target] names the VM at its [provider], in region or zone
 * [place]: after the release nobody can find it by its old address any more. [extra]: compartment (Oracle) or network tier (Google).
 */
data class PendingIpRotation(
    val oldIp: String,
    val provider: String,
    val place: String,
    val target: String,
    val extra: String = "",
    /** The name of the node in the app; blank in notes of versions before 1.1.0-rc.17. */
    val node: String = ""
) {
    /** A node that was added by its domain does not hold the IP, so the name counts too. */
    fun isOf(other: FleetNode): Boolean = node.equals(other.hostname, ignoreCase = true) || (node.isBlank() && oldIp == other.publicIp)
}

/** Written before the old IP is released and kept until the node has its new one, also when Android ends the app. */
class PendingIpRotations private constructor(
    private val prefs: SharedPreferences,
    private val openNotes: MutableStateFlow<List<PendingIpRotation>>,
    private val node: String
) {
    internal constructor(prefs: SharedPreferences) : this(prefs, MutableStateFlow(emptyList()), node = "") {
        openNotes.value = readAll()
    }
    constructor(context: Context) : this(context.getSharedPreferences("opsdeck_pending_ip_rotation", Context.MODE_PRIVATE))

    /** All changes that are not finished, for Home. */
    val open: StateFlow<List<PendingIpRotation>> = openNotes.asStateFlow()

    /** The same notes, with the name of the [node] in new ones. */
    fun of(node: FleetNode): PendingIpRotations = PendingIpRotations(prefs, openNotes, node.hostname)

    fun find(oldIp: String): PendingIpRotation? = read(oldIp.trim())

    private fun readAll(): List<PendingIpRotation> = prefs.all.keys.sorted().mapNotNull(::read)

    @Suppress("SENSELESS_COMPARISON", "USELESS_ELVIS")
    private fun read(key: String): PendingIpRotation? {
        val raw = prefs.getString(key, null) ?: return null
        return try {
            FleetDataRepository.gson.fromJson(raw, PendingIpRotation::class.java)?.takeIf { it.oldIp != null }?.let { it.copy(extra = it.extra ?: "", node = it.node ?: "") }
        } catch (e: com.google.gson.JsonParseException) {
            SafeLog.w("PendingIpRotations", "Ignoring an unreadable entry", e)
            null
        }
    }

    /** Waits until it is on disk, because the next step cannot be undone. */
    fun remember(rotation: PendingIpRotation) {
        val note = rotation.copy(node = rotation.node.ifBlank { node })
        check(prefs.edit().putString(note.oldIp, FleetDataRepository.gson.toJson(note)).commit()) {
            "Could not note the change on this phone, so the IP was not released."
        }
        openNotes.value = readAll()
    }

    fun forget(oldIp: String) {
        prefs.edit().remove(oldIp.trim()).apply()
        openNotes.value = readAll()
    }

    fun renameNode(from: String, to: String) {
        val notes = readAll().filter { it.node.equals(from, ignoreCase = true) }
        if (notes.isEmpty()) return
        val edit = prefs.edit()
        notes.forEach { edit.putString(it.oldIp, FleetDataRepository.gson.toJson(it.copy(node = to))) }
        edit.apply()
        openNotes.value = readAll()
    }

    /** The node was removed, and with it the only place that showed the note. */
    fun forgetNode(node: FleetNode) = readAll().filter { it.isOf(node) }.forEach { forget(it.oldIp) }
}
