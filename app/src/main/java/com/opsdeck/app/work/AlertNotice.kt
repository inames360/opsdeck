package com.opsdeck.app.work

import com.opsdeck.app.model.FleetAlert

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
        /** [told] is what the last check kept, [alerts] are critical and not muted or snoozed. */
        fun of(told: String, alerts: List<FleetAlert>): AlertNotice {
            val toldIds = told.split(',').filter { it.isNotEmpty() }.toSet()
            val (known, fresh) = alerts.partition { it.id in toldIds }
            fun names(list: List<FleetAlert>) = list.joinToString(", ") { "${it.hostname}: ${it.title}" }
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
