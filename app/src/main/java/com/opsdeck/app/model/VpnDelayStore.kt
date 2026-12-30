package com.opsdeck.app.model

import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnSettings

/**
 * The last test result of each VPN server. No secret, so it is saved without encryption and apart from the settings:
 * the routes alone are tested every few minutes.
 */
internal class VpnDelayStore(private val store: NonSecretSettingsStore) {

    /** [link] tells whether the server still is the one that was tested, without saying what its link is. */
    data class Result(
        @SerializedName("ms") val ms: Long = VpnServerSwitchEngine.DELAY_UNTESTED,
        @SerializedName("at") val atMs: Long = 0L,
        @SerializedName("link") val link: Int = 0
    )

    fun into(settings: VpnSettings): VpnSettings {
        val results = read()
        if (results.isEmpty()) return settings
        return settings.copy(profiles = settings.profiles.map { server ->
            val result = results[server.id]
            if (result == null || result.link != server.vlessUri.hashCode() || result.atMs < server.lastDelayCheckedAtMs) server
            else server.copy(lastRealDelayMs = result.ms, lastDelayCheckedAtMs = result.atMs)
        })
    }

    fun save(servers: List<VpnProfile>) {
        val results = servers.filter { it.lastRealDelayMs != VpnServerSwitchEngine.DELAY_UNTESTED || it.lastDelayCheckedAtMs > 0L }
            .associate { it.id to Result(it.lastRealDelayMs, it.lastDelayCheckedAtMs, it.vlessUri.hashCode()) }
        val text = JsonCodecs.compact.toJson(results, TYPE)
        if (text != store.vpnServerDelaysJson) store.vpnServerDelaysJson = text
    }

    @Suppress("UNNECESSARY_SAFE_CALL")
    private fun read(): Map<String, Result> = try {
        val saved: Map<String, Result?>? = JsonCodecs.compact.fromJson(store.vpnServerDelaysJson, TYPE)
        saved.orEmpty().mapNotNull { (id, result) -> result?.let { id to it } }.toMap()
    } catch (e: com.google.gson.JsonParseException) {
        SafeLog.w("VpnDelayStore", "Server tests start again: ${e.javaClass.simpleName}")
        emptyMap()
    }

    companion object {
        private val TYPE = object : TypeToken<Map<String, Result>>() {}.type

        fun without(settings: VpnSettings): VpnSettings = settings.copy(
            profiles = settings.profiles.map { it.copy(lastRealDelayMs = VpnServerSwitchEngine.DELAY_UNTESTED, lastDelayCheckedAtMs = 0L) }
        )
    }
}
