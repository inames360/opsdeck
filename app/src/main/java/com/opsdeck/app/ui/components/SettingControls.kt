package com.opsdeck.app.ui.components

import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.theme.AppColors

/** Largest font scale for labels in fixed-width slots (navigation bar, segmented buttons); larger ones get cut off. */
private const val MAX_SLOT_FONT_SCALE = 1.3f

/** Follows the system font size up to [MAX_SLOT_FONT_SCALE]. Only for short labels that cannot wrap or grow. */
@Composable
fun CappedFontScale(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(MAX_SLOT_FONT_SCALE)),
        content = content
    )
}

/** One on/off setting. The whole row toggles, and the text always keeps clear of the switch. */
@Composable
fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color = AppColors.primary,
    titleStyle: TextStyle = MaterialTheme.typography.bodyMedium
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = titleStyle, color = AppColors.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** One choice out of a few fixed ones. Use chips instead when the options wrap or several can be on. */
@Composable
fun <T> SegmentedChoice(
    options: List<T>,
    selected: T?,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { if (option != selected) onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                icon = {}
            ) {
                CappedFontScale { Text(label(option), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

/** One option of a list where exactly one is on. The whole row is the target; give the list `selectableGroup()`. */
@Composable
fun ChoiceRow(title: String, subtitle: String, selected: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .background(if (selected) AppColors.primary.copy(alpha = 0.12f) else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        TitleAndHint(title, subtitle, Modifier.weight(1f))
    }
}

/** Opens a page, sheet or dialog. With [value] the title becomes a small label above the current setting. */
@Composable
fun NavRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
    value: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = AppColors.primary,
    showChevron: Boolean = true,
    enabled: Boolean = true,
    titleColor: Color = AppColors.textPrimary,
    valueColor: Color = AppColors.textPrimary,
    valueMaxLines: Int = 2,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable () -> Unit = {}
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) leading()
        if (icon != null) Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
        if (value == null) {
            TitleAndHint(title, hint, Modifier.weight(1f), titleColor)
        } else {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(title, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                Text(value, style = MaterialTheme.typography.titleSmall, color = valueColor, maxLines = valueMaxLines, overflow = TextOverflow.Ellipsis)
                if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            }
        }
        trailing()
        if (showChevron) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = AppColors.textMuted, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun TitleAndHint(title: String, hint: String, modifier: Modifier = Modifier, titleColor: Color = AppColors.textPrimary) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = titleColor)
        if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
    }
}

/** Small heading above a card. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, action: @Composable RowScope.() -> Unit = {}) {
    Row(modifier = modifier.fillMaxWidth().heightIn(min = 32.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = AppColors.textSecondary,
            modifier = Modifier.weight(1f).semantics { heading() }
        )
        action()
    }
}

/** A titled card of rows; the rows bring their own side padding. */
@Composable
fun SettingsGroup(
    title: String,
    modifier: Modifier = Modifier,
    action: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = modifier) {
        SectionTitle(title, action = action)
        Spacer(Modifier.height(4.dp))
        AppCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp), content = content)
    }
}

/** The menu behind three dots, for actions that are not needed every day. Call `close` before acting. */
@Composable
fun MoreMenu(label: String, modifier: Modifier = Modifier, tint: Color = AppColors.textSecondary, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        IconButton(onClick = { isOpen = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = label, tint = tint)
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            content { isOpen = false }
        }
    }
}

@Composable
fun MoreMenuItem(title: String, icon: ImageVector, onClick: () -> Unit, enabled: Boolean = true, color: Color = AppColors.textPrimary) {
    DropdownMenuItem(
        text = { Text(title, color = if (enabled) color else AppColors.textMuted) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = if (enabled) color else AppColors.textMuted) },
        enabled = enabled,
        onClick = onClick
    )
}
