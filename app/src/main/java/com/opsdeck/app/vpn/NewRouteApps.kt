package com.opsdeck.app.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.opsdeck.app.config.VpnImportSignal
import com.opsdeck.app.model.SafeLog

/**
 * The core gets the apps of each route when it starts, so one that is installed later takes the way of all other traffic
 * until the next connection. The VPN page then offers to connect again.
 */
internal object NewRouteApps {
    /** Watches until the returned function is called. */
    fun watch(context: Context, readSettings: () -> VpnSettings): () -> Unit {
        if (!ConnectionApps.isSupported || !readSettings().usesTrafficRoutes) return {}
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val name = intent.data?.schemeSpecificPart ?: return
                // An update keeps the ID of the app
                if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                if (readSettings().hasRouteFor(name, context.packageName)) VpnImportSignal.markChanged()
            }
        }
        val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") }
        val isWatching = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        }.onFailure { SafeLog.w("NewRouteApps", "New apps are not noticed: ${it.message}") }.isSuccess
        return {
            if (isWatching) runCatching { context.unregisterReceiver(receiver) }.onFailure { SafeLog.d("NewRouteApps", "${it.message}") }
        }
    }

    internal fun VpnSettings.hasRouteFor(packageName: String, selfPackage: String): Boolean =
        usesTrafficRoutes && TrafficKind.entries.any { routeOf(it).target.isNotEmpty() && appsOf(it, setOf(packageName), selfPackage).isNotEmpty() }
}
