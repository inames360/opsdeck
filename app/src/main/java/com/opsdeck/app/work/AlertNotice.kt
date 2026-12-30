package com.opsdeck.app.work

import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ops.AlertKind

/** What a background check does with the critical alerts it found, compared with those the user was already told about. */
internal class AlertNotice private constructor(
    /** Alerts the user has not been told about yet. Without any there is no notification. */
    val fresh: List<FleetAlert>,
    /** The old notification is about nothing any more. */
    val clearsOld: Boolean,
    /** To keep when nothing is posted: an alert that is over and comes back is new again. */
    val toldBefore: String,
    /** To keep once the new ones are posted. */
    val toldNow: String,
    val summary: String
) {
    companion object {
        /** When every node fails at once, the way to them is the likely cause, and a list of all names says less. */
        fun allGone(nodes: List<FleetNode>, notice: AlertNotice): String? =
            if (nodes.size < 2 || nodes.any { !it.status.equals("offline", ignoreCase = true) } || notice.fresh.none { it.kind == AlertKind.OFFLINE }) null
            else "None of your ${nodes.size} nodes can be reached. The internet connection of this phone may be the cause"

        /** [told] is what the last check kept, [alerts] are critical and not muted or snoozed. */
        fun of(told: String, alerts: List<FleetAlert>): AlertNotice {
            val toldIds = told.split(',').filter { it.isNotEmpty() }.toSet()
            val (known, fresh) = alerts.partition { it.id in toldIds }
            fun names(list: List<FleetAlert>) = list.joinToString(", ") { "${it.hostname}: ${it.kind.label}" }
            return AlertNotice(
                fresh = fresh,
                clearsOld = alerts.isEmpty() && toldIds.isNotEmpty(),
                toldBefore = known.map { it.id }.sorted().joinToString(","),
                toldNow = alerts.map { it.id }.sorted().joinToString(","),
                summary = names(fresh) + if (known.isEmpty()) "" else " · Since before: ${names(known)}"
            )
        }
    }
}
