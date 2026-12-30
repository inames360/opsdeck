package com.opsdeck.app.model

/**
 * How fast a disk or the memory fills up, and when it is full. Servers report whole percents, so a single step of 1%
 * looks like fast growth. That is why it has to grow by a few points within a fixed time before it counts, however
 * often the node is checked.
 */
internal object UsageTrend {
    /** [perHour] in percent. [hoursUntilFull] is null while there is no clear growth. */
    data class Trend(val perHour: Double, val hoursUntilFull: Double?)

    private class Window(val lengthMs: Long, val leastMs: Long)

    private const val HOUR_MS = 3_600_000L
    private const val LEAST_RISE = 3.0

    /** A disk that fills up within hours, or slowly over a day. Memory goes up and down all day, so only the first. */
    private val FAST = Window(3 * HOUR_MS, HOUR_MS)
    private val SLOW = Window(24 * HOUR_MS, 6 * HOUR_MS)

    fun of(samples: List<MetricSample>, metric: Metric): Trend {
        val known = samples.filter { valueOf(it, metric).let { v -> v.isFinite() && v >= 0.0 } }
        val last = known.lastOrNull() ?: return Trend(0.0, null)
        val windows = if (metric == Metric.DISK) listOf(FAST, SLOW) else listOf(FAST)
        val parts = windows.map { window -> window to known.takeLastWhile { last.timestampMs - it.timestampMs <= window.lengthMs } }
        val growth = parts.filter { (window, part) ->
            last.timestampMs - part.first().timestampMs >= window.leastMs &&
                valueOf(last, metric) - valueOf(part.first(), metric) >= LEAST_RISE
        }.map { (_, part) -> slope(part, metric) }.filter { it > 0.0 }.maxOrNull()
        if (growth != null) return Trend(growth, (100.0 - valueOf(last, metric).coerceAtMost(100.0)) / growth)
        // It can still be said that it goes down
        return Trend(slope(parts.first().second, metric).coerceAtMost(0.0), null)
    }

    private fun slope(part: List<MetricSample>, metric: Metric): Double = FleetMetricsHistory.slopePerHour(part, metric, part.size)

    private fun valueOf(sample: MetricSample, metric: Metric): Double =
        (if (metric == Metric.DISK) sample.diskPercent else sample.memPercent).toDouble()
}
