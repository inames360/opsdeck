package com.opsdeck.app.model

import android.content.Context

/**
 * What web requests, SSH, the log and the alerts need to know about the VPN of this app. The VPN plugs itself in when the
 * app starts, so these parts do not depend on it and can be tested without it.
 */
object OwnVpn {
    /** Xray's proxy on this phone. The app's own traffic stays out of the tunnel and uses this instead. */
    data class LocalProxy(
        val port: Int,
        val username: String,
        val password: String,
        /** Second login of the same proxy, so routing can tell SSH from the app's other requests. */
        val sshUsername: String,
        val sessionId: Long,
        /** Only traffic with a route of its own uses a server now. */
        val restDirect: Boolean
    )

    interface Source {
        val isConnected: Boolean

        /** It holds the one place that Android has for a VPN, so another VPN such as Tailscale is off. */
        fun holdsAndroidVpn(context: Context): Boolean

        /** Null while no server is in use, also with Ads only. */
        val localProxy: LocalProxy?

        /** Loads the events of earlier starts of the app, before the log is shown or shared. */
        fun loadEvents(context: Context)

        /** For the error log, with the time of each. */
        fun recentEvents(): List<Pair<Long, String>>
    }

    private object Off : Source {
        override val isConnected = false
        override fun holdsAndroidVpn(context: Context) = false
        override val localProxy: LocalProxy? = null
        override fun loadEvents(context: Context) = Unit
        override fun recentEvents(): List<Pair<Long, String>> = emptyList()
    }

    @Volatile
    private var plugged: Source = Off
    val now: Source get() = plugged

    fun plugIn(source: Source) {
        plugged = source
    }
}
