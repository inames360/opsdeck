package com.opsdeck.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.theme.AppColors
import java.util.Locale

@Immutable
data class ChartSeries(
    val label: String,
    val points: List<Float>,
    val color: Color,
    val latestLabel: String? = null
)

private val GRID_DASH_EFFECT = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))

/**
 * Lightweight time-series line chart (no chart library): gridlines with round y labels, a gradient area under the
 * first series, and a legend with each series' latest value. Negative points are treated as gaps.
 */
@Composable
fun TimeSeriesChart(
    series: List<ChartSeries>,
    description: String,
    modifier: Modifier = Modifier,
    height: Dp = 140.dp,
    fixedMax: Float? = null,
    axisFormatter: (Float) -> String = ::formatAxisValue,
    emptyMessage: String = "Collecting data — appears after a few refreshes"
) {
    val drawable = remember(series) { series.filter { s -> s.points.count { it.isFinite() && it >= 0f } >= 2 } }
    val gridColor = AppColors.chartGrid
    val labelColor = AppColors.textMuted
    val measurer = rememberTextMeasurer()
    val labelStyle = remember(labelColor) { TextStyle(fontSize = 11.sp, color = labelColor) }
    val linePath = remember { Path() }
    val areaPath = remember { Path() }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (drawable.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(height)
                    .background(AppColors.surfaceVariant.copy(alpha = 0.5f), MaterialTheme.shapes.medium)
                    .semantics { contentDescription = "$description. $emptyMessage" },
                contentAlignment = Alignment.Center
            ) {
                Text(text = emptyMessage, style = MaterialTheme.typography.bodySmall, color = AppColors.textMuted)
            }
        } else {
            val dataMax = remember(drawable) {
                var maxVal = 0f
                for (s in drawable) {
                    for (pt in s.points) {
                        if (pt.isFinite() && pt > maxVal) maxVal = pt
                    }
                }
                maxVal
            }
            // Fixed 0–100 % charts step by 25; data-driven ones get round steps (0 / 50 / 100 / 150)
            val safeFixed = fixedMax?.takeIf { it.isFinite() }
            val (yMax, gridLines) = remember(safeFixed, dataMax) {
                if (safeFixed != null) safeFixed.coerceAtLeast(1f) to 4 else niceAxis(dataMax)
            }
            val yLayouts = remember(yMax, gridLines, labelStyle, measurer, axisFormatter) {
                (0..gridLines).map { i ->
                    val value = yMax * (gridLines - i) / gridLines
                    measurer.measure(axisFormatter(value), labelStyle)
                }
            }
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(height)
                    .semantics { contentDescription = description }
            ) {
                val axisWidth = 30.dp.toPx()
                val chartWidth = size.width - axisWidth
                val chartHeight = size.height - 6.dp.toPx()
                if (chartWidth <= 0f || chartHeight <= 0f) return@Canvas
                val lineStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                for (i in 0..gridLines) {
                    val y = chartHeight * i / gridLines
                    drawLine(
                        color = gridColor,
                        start = Offset(axisWidth, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = if (i == gridLines) null else GRID_DASH_EFFECT
                    )
                    val layout = yLayouts.getOrNull(i) ?: continue
                    val textHeight = layout.size.height.toFloat()
                    val maxTop = (size.height - textHeight).coerceAtLeast(0f)
                    drawText(layout, topLeft = Offset(0f, (y - textHeight / 2f).coerceIn(0f, maxTop)))
                }

                drawable.forEachIndexed { index, s ->
                    val count = s.points.size
                    if (count < 2) return@forEachIndexed
                    val stepX = chartWidth / (count - 1)
                    fun yFor(v: Float) = chartHeight - (v / yMax).coerceIn(0f, 1f) * chartHeight
                    // Reuse remembered Path instances via rewind() to keep Canvas drawing zero-allocation per frame
                    linePath.rewind()
                    areaPath.rewind()
                    var runStartX = -1f
                    var previousX = 0f
                    var previousY = 0f
                    var runPoints = 0
                    fun closeRun() {
                        if (runStartX >= 0f) {
                            if (runPoints == 1) {
                                drawCircle(color = s.color, radius = 2.5.dp.toPx(), center = Offset(previousX, previousY))
                            }
                            areaPath.lineTo(previousX, chartHeight)
                            areaPath.close()
                        }
                        runStartX = -1f
                        runPoints = 0
                    }
                    s.points.forEachIndexed { i, v ->
                        if (!v.isFinite() || v < 0f) {
                            closeRun()
                            return@forEachIndexed
                        }
                        val x = axisWidth + i * stepX
                        val y = yFor(v)
                        if (runStartX < 0f) {
                            linePath.moveTo(x, y)
                            areaPath.moveTo(x, chartHeight)
                            areaPath.lineTo(x, y)
                            runStartX = x
                        } else {
                            linePath.lineTo(x, y)
                            areaPath.lineTo(x, y)
                        }
                        previousX = x
                        previousY = y
                        runPoints++
                    }
                    closeRun()
                    if (index == 0) {
                        drawPath(
                            path = areaPath,
                            brush = Brush.verticalGradient(listOf(s.color.copy(alpha = 0.28f), s.color.copy(alpha = 0f)), endY = chartHeight)
                        )
                    }
                    drawPath(
                        path = linePath,
                        color = s.color,
                        style = lineStroke
                    )
                    val lastIndex = s.points.indexOfLast { it.isFinite() && it >= 0f }
                    if (lastIndex >= 0) {
                        drawCircle(color = s.color, radius = 3.5.dp.toPx(), center = Offset(axisWidth + lastIndex * stepX, yFor(s.points[lastIndex])))
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            series.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(8.dp).background(s.color, CircleShape))
                    Text(
                        text = if (s.latestLabel != null) "${s.label} ${s.latestLabel}" else s.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = AppColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Round y-axis for data-driven charts: the lowest top made of 3 or 4 equal steps of 1, 2 or 5 x 10^n (and 25, 250, ...),
 * so ticks read 0 / 50 / 100 / 150 instead of thirds of an arbitrary maximum. Returns the top and the number of steps.
 */
internal fun niceAxis(dataMax: Float): Pair<Float, Int> {
    val safeMax = if (dataMax.isFinite()) dataMax else 0f
    val target = safeMax.coerceIn(1f, 1e12f)
    return listOf(3, 4).map { steps -> niceStep(target / steps) * steps to steps }.minBy { it.first }
}

private fun niceStep(raw: Float): Float {
    if (!raw.isFinite() || raw <= 0f) return 1f
    var magnitude = 1f
    var guard = 0
    while (magnitude * 10f <= raw && magnitude < 1e12f && guard < 32) {
        magnitude *= 10f
        guard++
    }
    guard = 0
    while (magnitude > raw && magnitude > 1e-6f && guard < 32) {
        magnitude /= 10f
        guard++
    }
    // 2.5 only from 25 up, so small-scale ticks never need a second decimal
    val multipliers = if (magnitude >= 10f) listOf(1f, 2f, 2.5f, 5f, 10f) else listOf(1f, 2f, 5f, 10f)
    return multipliers.map { it * magnitude }.firstOrNull { it >= raw } ?: (10f * magnitude)
}

/** Axis label: whole numbers without decimals ("150", "0"), anything else with one ("1.5"). */
internal fun formatAxisValue(value: Float): String {
    if (!value.isFinite()) return "0"
    return if (value == value.toInt().toFloat()) value.toInt().toString() else String.format(Locale.US, "%.1f", value)
}
