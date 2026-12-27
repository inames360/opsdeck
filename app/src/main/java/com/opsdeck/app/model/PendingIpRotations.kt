package com.opsdeck.app.model

import android.content.Context
import android.content.SharedPreferences

/**
 * A cloud VM whose public IP [oldIp] is being replaced. [target] names the VM at its [provider], in region or zone
 * [place]: after the release nobody can find it by its old address any more. [extra]: compartment (Oracle) or network tier (Google).
 */
data class PendingIpRotation(
    val oldIp: String,
    val provider: String,
    val place: String,
    val target: String,
    val extra: String = ""
)

/** Written before the old IP is released and kept until the node has its new one, also when Android ends the app. */
class PendingIpRotations internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("opsdeck_pending_ip_rotation", Context.MODE_PRIVATE))

    fun find(oldIp: String): PendingIpRotation? {
        val raw = prefs.getString(oldIp.trim(), null) ?: return null
        return try {
            FleetDataRepository.gson.fromJson(raw, PendingIpRotation::class.java)
        } catch (e: com.google.gson.JsonParseException) {
            SafeLog.w("PendingIpRotations", "Ignoring an unreadable entry", e)
            null
        }
    }

    /** Waits until it is on disk, because the next step cannot be undone. */
    fun remember(rotation: PendingIpRotation) {
        check(prefs.edit().putString(rotation.oldIp, FleetDataRepository.gson.toJson(rotation)).commit()) {
            "Could not note the change on this phone, so the IP was not released."
        }
    }

    fun forget(oldIp: String) = prefs.edit().remove(oldIp.trim()).apply()
}
