package com.opsdeck.app.ops

/** From which value on something is a warning, and from which on it is critical. */
class Limit(val warning: Double, val critical: Double) {
    fun severityOf(value: Double): AlertSeverity? = when {
        value >= critical -> AlertSeverity.CRITICAL
        value >= warning -> AlertSeverity.WARNING
        else -> null
    }
}

/** The one place that says when a number of a server is bad. Colors, alerts and forecasts all ask here. */
object HealthLimits {
    val CPU_PERCENT = Limit(75.0, 90.0)
    val MEMORY_PERCENT = Limit(85.0, 95.0)
    val DISK_PERCENT = Limit(80.0, 90.0)
    val TEMPERATURE_C = Limit(75.0, 85.0)

    /** For a server that reports no percentage: waiting programs for each core. */
    val LOAD_PER_CORE = Limit(0.85, 1.50)

    /** A small server is fine with a few hundred MB free, so only this little is an alert. */
    const val LOW_MEMORY_MB = 100
    const val HIGH_SWAP_SHARE = 0.80
    const val MANY_FAILED_LOGINS = 20
}
