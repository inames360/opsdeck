package com.opsdeck.app.ui.components

import com.opsdeck.app.model.TracerouteHop

/** How many stops away the server is, or null when it did not answer or answered only over TCP. */
internal fun List<TracerouteHop>.hopsToTarget(): Int? = lastOrNull()?.takeIf { it.isTarget && it.hopNumber > 0 }?.hopNumber

/** One line about a finished trace: "12 hops to 192.0.2.1". Routers that do not answer count too. */
internal fun routeSummary(hops: List<TracerouteHop>, target: String): String {
    val last = hops.lastOrNull() ?: return "$target did not answer"
    val count = hops.hopsToTarget()
    return when {
        count != null -> "$count ${if (count == 1) "hop" else "hops"} to $target"
        last.isTarget -> "$target answered, hops unknown"
        else -> "Reached hop ${last.hopNumber}. $target did not answer"
    }
}
