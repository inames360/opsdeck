package com.opsdeck.app.ui.vpn

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The VPN without its speed numbers. Those change every few seconds, and a page that reads them is drawn again each time. */
internal fun Flow<VpnRuntimeSnapshot>.withoutTraffic(): Flow<VpnRuntimeSnapshot> = map { it.withoutTraffic() }.distinctUntilChanged()

/** For everything but the card that shows the speed. */
@Composable
internal fun rememberVpnStatus(): State<VpnRuntimeSnapshot> =
    remember { OpsDeckVpnService.state.withoutTraffic() }
        .collectAsStateWithLifecycle(initialValue = remember { OpsDeckVpnService.state.value.withoutTraffic() })
