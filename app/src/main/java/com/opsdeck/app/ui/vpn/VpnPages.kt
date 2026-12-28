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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.theme.AppColors

/** Pages of the VPN. A tab starts at [HOME] or [ADBLOCK]; every other page opens from there and has a back arrow. */
internal enum class VpnPage(@param:StringRes val titleRes: Int) {
    HOME(R.string.vpn_connect),
    SERVER(R.string.vpn_page_server),
    APPS(R.string.vpn_page_apps),
    ADBLOCK(R.string.vpn_page_adblock),
    FILTER_LISTS(R.string.adb_lists_title),
    BROKEN_SITE(R.string.adb_fix_title),
    ROUTES(R.string.vpn_page_routes),
    ROUTE_EDIT(R.string.vpn_page_routes),
    MORE(R.string.vpn_page_more)
}

/** Back stack of a tab that starts at [root]; it survives rotation and a switch to another tab. */
@Stable
internal class VpnPageStack(opened: List<VpnPage> = emptyList(), val root: VpnPage = VpnPage.HOME) {
    private var opened by mutableStateOf(opened)
    val current: VpnPage get() = opened.lastOrNull() ?: root

    /** Opening a page that is already below goes back to it, so Back never shows the same page twice. */
    fun open(page: VpnPage) {
        opened = if (page == root) emptyList() else opened.takeWhile { it != page } + page
    }

    fun back() {
        opened = opened.dropLast(1)
    }

    companion object {
        fun saver(root: VpnPage): Saver<VpnPageStack, String> = Saver(
            save = { stack -> stack.opened.joinToString(",") { it.name } },
            restore = { saved -> VpnPageStack(saved.split(',').mapNotNull { name -> VpnPage.entries.find { it.name == name } }, root) }
        )
    }
}

@Composable
internal fun rememberVpnPageStack(root: VpnPage): VpnPageStack =
    rememberSaveable(saver = remember(root) { VpnPageStack.saver(root) }) { VpnPageStack(root = root) }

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

/** The settings changed while the tunnel runs; they work after a new start. */
@Composable
internal fun VpnApplyButton(onApply: () -> Unit) {
    Button(onClick = onApply, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.vpn_apply_reconnect), fontWeight = FontWeight.SemiBold)
    }
}

/** Rows that follow each other look like one card: only the first and last one have round corners. */
internal fun groupedRowShape(index: Int, count: Int) = when {
    count == 1 -> RoundedCornerShape(20.dp)
    index == 0 -> RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    index == count - 1 -> RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
    else -> RectangleShape
}
