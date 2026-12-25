package com.opsdeck.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing

/** Traffic-light health used consistently across dashboard tiles, chips, beats and lists. */
enum class StatusLevel(val label: String) {
    OK("Healthy"),
    WARNING("Warning"),
    CRITICAL("Critical"),
    UNKNOWN("Unknown");

    val icon: ImageVector
        get() = when (this) {
            OK -> Icons.Default.CheckCircle
            WARNING -> Icons.Default.Warning
            CRITICAL -> Icons.Default.Error
            UNKNOWN -> Icons.Default.HourglassEmpty
        }

    companion object {
        /** Worst level wins; UNKNOWN only when nothing is known. */
        fun worstOf(levels: Iterable<StatusLevel>): StatusLevel {
            val known = levels.filter { it != UNKNOWN }
            return when {
                known.any { it == CRITICAL } -> CRITICAL
                known.any { it == WARNING } -> WARNING
                known.isNotEmpty() -> OK
                else -> UNKNOWN
            }
        }

        /** Threshold mapping for "higher is worse" metrics; negative values mean unknown. */
        fun forValue(value: Double, warning: Double, critical: Double): StatusLevel = when {
            value < 0 -> UNKNOWN
            value >= critical -> CRITICAL
            value >= warning -> WARNING
            else -> OK
        }
    }
}

@Composable
@ReadOnlyComposable
fun StatusLevel.color(): Color = when (this) {
    StatusLevel.OK -> AppColors.success
    StatusLevel.WARNING -> AppColors.warning
    StatusLevel.CRITICAL -> AppColors.danger
    StatusLevel.UNKNOWN -> AppColors.neutral
}

/** Status colour for small text on [softTint], where the plain colour can fall below 4.5:1. */
@Composable
@ReadOnlyComposable
internal fun StatusLevel.textOnTint(): Color = when {
    this == StatusLevel.UNKNOWN -> AppColors.textSecondary
    AppColors.isDark -> color()
    this == StatusLevel.OK -> Color(0xFF065F46)
    this == StatusLevel.WARNING -> Color(0xFF92400E)
    else -> color()
}

/** Soft tinted background for a status colour (chips, icon badges). */
@Composable
@ReadOnlyComposable
fun Color.softTint(): Color = copy(alpha = if (AppColors.isDark) 0.18f else 0.12f)

@Composable
private fun isLifecycleStarted(): Boolean {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return state.isAtLeast(Lifecycle.State.STARTED)
}

@Composable
fun StatusDot(
    level: StatusLevel,
    modifier: Modifier = Modifier,
    size: Dp = 10.dp,
    pulse: Boolean = false
) {
    val color = level.color()
    val base = modifier
        .size(size)
        .semantics { contentDescription = level.label }
    if (pulse && isLifecycleStarted()) {
        val transition = rememberInfiniteTransition(label = "statusPulse")
        // Read in the layer block so the pulse only redraws, never recomposes
        val alpha = transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "statusPulseAlpha"
        )
        Box(base.graphicsLayer { this.alpha = alpha.value }.background(color, CircleShape))
    } else {
        Box(base.background(color, CircleShape))
    }
}

@Composable
fun StatusChip(
    text: String,
    level: StatusLevel,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onClickLabel: String? = null,
    onClick: (() -> Unit)? = null
) {
    val color = level.color()
    val shape = RoundedCornerShape(50)
    Surface(
        shape = shape,
        color = color.softTint(),
        contentColor = level.textOnTint(),
        modifier = modifier
            // Tappable chips reserve a 48dp touch target; the level is spoken so status is never colour-only
            .then(if (onClick != null) Modifier.minimumInteractiveComponentSize() else Modifier)
            .clip(shape)
            .semantics { stateDescription = level.label }
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                }
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (icon != null) {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(14.dp))
            } else {
                Box(Modifier.size(7.dp).background(color, CircleShape))
            }
            Text(text = text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: (@Composable RowScope.() -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) { heading() }
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
            if (subtitle != null) {
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            }
        }
        action?.invoke(this)
    }
}

/** Standard surface card: flat in dark mode, hairline border in light mode so cards separate from the background. */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    contentPadding: PaddingValues = PaddingValues(Spacing.lg),
    containerColor: Color = AppColors.surface,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = MaterialTheme.shapes.large
    Card(
        modifier = modifier
            .clip(shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                }
            ),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = AppColors.textPrimary),
        border = if (AppColors.isDark) null else BorderStroke(1.dp, AppColors.outline)
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
fun UsageBar(
    fraction: Float,
    level: StatusLevel,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp
) {
    // Animated so live refreshes glide instead of jumping; the value is read in the draw-time lambda (no recomposition)
    val safeTarget = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    val animated = animateFloatAsState(targetValue = safeTarget, animationSpec = tween(600), label = "usage")
    LinearProgressIndicator(
        progress = { animated.value },
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        color = level.color(),
        trackColor = AppColors.surfaceVariant,
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {}
    )
}

/** Grafana-style stat panel: label, big value coloured by threshold, optional usage bar and caption. */
@Composable
fun MetricTile(
    label: String,
    value: String,
    level: StatusLevel,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    unit: String? = null,
    progress: Float? = null,
    caption: String? = null,
    loading: Boolean = false,
    // Lets the bar reflect the value shown (e.g. an average) while the dot/icon reflect the worst member
    progressLevel: StatusLevel = level,
    onClick: (() -> Unit)? = null
) {
    AppCard(
        modifier = modifier.semantics(mergeDescendants = true) {},
        onClick = onClick,
        onClickLabel = "Show $label details",
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(imageVector = icon, contentDescription = null, tint = level.color(), modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = AppColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            StatusDot(level = level, size = 8.dp)
        }
        Spacer(Modifier.height(8.dp))
        if (loading) {
            ShimmerBox(Modifier.fillMaxWidth(0.6f).height(26.dp))
        } else {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(text = value, style = AppTextStyles.metricLarge, color = AppColors.textPrimary, maxLines = 1)
                if (unit != null) {
                    Text(
                        text = " $unit",
                        style = MaterialTheme.typography.labelMedium,
                        color = AppColors.textSecondary,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }
            }
        }
        if (progress != null) {
            Spacer(Modifier.height(8.dp))
            UsageBar(fraction = progress, level = progressLevel)
        }
        if (caption != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Big round icon + label; sized for thumbs (48dp icon, >= 64dp wide hit area). */
@Composable
fun QuickActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = AppColors.primary,
    enabled: Boolean = true
) {
    Column(
        modifier = modifier
            .widthIn(min = 64.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(tint.softTint(), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = tint)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = AppColors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.xl, horizontal = Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .background(AppColors.primary.softTint(), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = AppColors.primary)
        }
        Text(text = title, style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary, textAlign = TextAlign.Center)
        Text(text = message, style = MaterialTheme.typography.bodyMedium, color = AppColors.textSecondary, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(Spacing.xs))
            OutlinedButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

/** Shimmer placeholder; the sweep is read in the draw phase so skeletons never trigger recomposition. */
@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp)
) {
    val base = AppColors.surfaceVariant
    if (!isLifecycleStarted()) {
        Box(modifier = modifier.clip(shape).background(base))
        return
    }
    val highlight = lerp(base, Color.White, if (AppColors.isDark) 0.08f else 0.55f)
    val transition = rememberInfiniteTransition(label = "shimmer")
    val sweep = transition.animateFloat(
        initialValue = -1f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
        label = "shimmerSweep"
    )
    Box(
        modifier = modifier
            .clip(shape)
            .drawBehind {
                val x = size.width * sweep.value
                drawRect(
                    Brush.linearGradient(
                        colors = listOf(base, highlight, base),
                        start = Offset(x - size.width / 2f, 0f),
                        end = Offset(x + size.width / 2f, size.height)
                    )
                )
            }
    )
}

@Composable
fun ConfirmActionDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = true,
    icon: ImageVector = Icons.Default.Warning
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = icon, contentDescription = null, tint = if (destructive) AppColors.danger else AppColors.primary) },
        title = { Text(text = title) },
        text = { Text(text = message, color = AppColors.textSecondary) },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (destructive) AppColors.danger else AppColors.primary,
                    contentColor = AppColors.onStatus
                )
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** Heartbeat-style beat history, newest on the right; empty slots render as faint placeholders. */
internal fun clampHeartbeatSlots(slots: Int): Int = slots.coerceAtLeast(1)

@Composable
fun HeartbeatBar(
    beats: List<StatusLevel>,
    modifier: Modifier = Modifier,
    slots: Int = 24
) {
    val safeSlots = clampHeartbeatSlots(slots)
    val okColor = StatusLevel.OK.color()
    val warnColor = StatusLevel.WARNING.color()
    val critColor = StatusLevel.CRITICAL.color()
    val unknownColor = StatusLevel.UNKNOWN.color()
    val emptyColor = AppColors.surfaceVariant
    val recent = remember(beats, safeSlots) { beats.takeLast(safeSlots) }
    val up = remember(recent) { recent.count { it == StatusLevel.OK || it == StatusLevel.WARNING } }
    Canvas(
        modifier = modifier
            .height(16.dp)
            .semantics {
                contentDescription = if (recent.isEmpty()) "No checks recorded yet" else "$up of ${recent.size} recent checks up"
            }
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val gap = 2.dp.toPx()
        val barWidth = ((size.width - gap * (safeSlots - 1)) / safeSlots).coerceAtLeast(1f)
        val padding = safeSlots - recent.size
        for (i in 0 until safeSlots) {
            val level = recent.getOrNull(i - padding)
            val color = when (level) {
                null -> emptyColor
                StatusLevel.OK -> okColor
                StatusLevel.WARNING -> warnColor
                StatusLevel.CRITICAL -> critColor
                StatusLevel.UNKNOWN -> unknownColor
            }
            val radius = minOf(barWidth / 2f, 3.dp.toPx())
            drawRoundRect(
                color = color,
                topLeft = Offset(i * (barWidth + gap), 0f),
                size = Size(barWidth, size.height),
                cornerRadius = CornerRadius(radius, radius)
            )
        }
    }
}

/** Compact skeleton used for list items while the first probe is in flight. */
@Composable
fun SkeletonListCard(modifier: Modifier = Modifier) {
    AppCard(modifier = modifier.semantics { contentDescription = "Loading" }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ShimmerBox(Modifier.size(12.dp), CircleShape)
            Spacer(Modifier.width(10.dp))
            ShimmerBox(Modifier.width(120.dp).height(16.dp))
            Spacer(Modifier.weight(1f))
            ShimmerBox(Modifier.width(64.dp).height(22.dp), RoundedCornerShape(50))
        }
        Spacer(Modifier.height(14.dp))
        ShimmerBox(Modifier.fillMaxWidth().height(8.dp))
        Spacer(Modifier.height(8.dp))
        ShimmerBox(Modifier.fillMaxWidth(0.7f).height(8.dp))
    }
}

/** Inline icon + text row used for secondary facts ("Uptime 4 days"). */
@Composable
fun InfoLine(icon: ImageVector, text: String, modifier: Modifier = Modifier, tint: Color = AppColors.textMuted) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
        Text(text = text, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Small labelled badge for neutral facts (role, region) — not a status. */
@Composable
fun TagChip(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Surface(shape = RoundedCornerShape(6.dp), color = AppColors.surfaceVariant, contentColor = AppColors.textSecondary, modifier = modifier) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(12.dp))
            Text(text = text, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
