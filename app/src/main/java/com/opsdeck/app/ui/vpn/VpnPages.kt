package com.opsdeck.app.ui.vpn

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.theme.AppColors

/** Pages of the VPN tab. [HOME] is the hub; every other page opens from it and has a back arrow. */
internal enum class VpnPage(@param:StringRes val titleRes: Int) {
    HOME(R.string.vpn_connect),
    SERVER(R.string.vpn_page_server),
    APPS(R.string.vpn_page_apps),
    ADBLOCK(R.string.vpn_page_adblock),
    FILTER_LISTS(R.string.adb_lists_title),
    BROKEN_SITE(R.string.adb_fix_title),
    MORE(R.string.vpn_page_more)
}

/** Back stack of the VPN tab; it survives rotation and a switch to another tab. */
@Stable
internal class VpnPageStack(opened: List<VpnPage> = emptyList()) {
    private var opened by mutableStateOf(opened)
    val current: VpnPage get() = opened.lastOrNull() ?: VpnPage.HOME

    /** Opening a page that is already below goes back to it, so Back never shows the same page twice. */
    fun open(page: VpnPage) {
        opened = opened.takeWhile { it != page } + page
    }

    fun back() {
        opened = opened.dropLast(1)
    }

    companion object {
        val Saver: Saver<VpnPageStack, String> = Saver(
            save = { stack -> stack.opened.joinToString(",") { it.name } },
            restore = { saved -> VpnPageStack(saved.split(',').mapNotNull { name -> VpnPage.entries.find { it.name == name } }) }
        )
    }
}

@Composable
internal fun rememberVpnPageStack(): VpnPageStack = rememberSaveable(saver = VpnPageStack.Saver) { VpnPageStack() }

@Composable
internal fun VpnPageHeader(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.offset(x = (-12).dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.vpn_back), tint = AppColors.textPrimary)
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = AppColors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() }
        )
        actions()
    }
}

/** Small heading above a card. */
@Composable
internal fun VpnSectionTitle(text: String, modifier: Modifier = Modifier, action: @Composable RowScope.() -> Unit = {}) {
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
internal fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        VpnSectionTitle(title)
        Spacer(Modifier.height(4.dp))
        AppCard(contentPadding = PaddingValues(vertical = 4.dp), content = content)
    }
}

/** Rows that follow each other look like one card: only the first and last one have round corners. */
internal fun groupedRowShape(index: Int, count: Int) = when {
    count == 1 -> RoundedCornerShape(20.dp)
    index == 0 -> RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    index == count - 1 -> RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
    else -> RectangleShape
}
