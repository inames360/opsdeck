package com.opsdeck.app.model

/** One router on the way to a server, or the server itself. */
data class TracerouteHop(
    val hopNumber: Int,
    val ip: String,
    val hostname: String,
    val rttMs: Int,
    val isTarget: Boolean = false
)
