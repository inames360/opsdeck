package com.opsdeck.app.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** State of the phone running the app: battery, connectivity and whether a VPN (Tailscale) is up. */
@Immutable
data class PhoneStatus(
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val batteryTempC: Float = -1f,
    val networkType: String = "Checking…",
    val isOnline: Boolean = true,
    val isVpnActive: Boolean = false,
    val isMetered: Boolean = false
)

private data class BatteryInfo(val percent: Int = -1, val charging: Boolean = false, val tempC: Float = -1f)
private data class NetworkInfo(val type: String = "Checking…", val online: Boolean = true, val vpn: Boolean = false, val metered: Boolean = false)

@Composable
fun rememberPhoneStatus(): State<PhoneStatus> {
    val context = LocalContext.current.applicationContext
    // Battery updates arrive on the main thread and network callbacks on a binder thread, so they live in separate states
    val battery = remember { mutableStateOf(BatteryInfo()) }
    val network = remember { mutableStateOf(NetworkInfo()) }

    val appContext = remember(context) { context.applicationContext ?: context }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(appContext, lifecycleOwner) {
        var active = false
        var receiverRegistered = false
        var callbackRegistered = false
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val mainHandler = Handler(Looper.getMainLooper())

        fun readBattery(intent: Intent?) {
            if (!active || intent == null) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val tenthsC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
            battery.value = BatteryInfo(
                percent = normalizeBatteryPercent(level, scale),
                charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
                tempC = normalizeBatteryTempC(tenthsC)
            )
        }
        val batteryReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) = readBattery(intent)
        }
        fun readNetwork() {
            if (!active || cm == null) return
            val next = try {
                snapshotNetwork(cm)
            } catch (_: SecurityException) {
                NetworkInfo(type = "Unknown")
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                if (active && network.value != next) network.value = next
            } else {
                mainHandler.post {
                    if (active && network.value != next) network.value = next
                }
            }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) = readNetwork()
            override fun onLost(n: Network) = readNetwork()
            override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) = readNetwork()
        }

        fun registerListeners() {
            if (active) return
            active = true
            runCatching {
                val sticky = ContextCompat.registerReceiver(
                    appContext,
                    batteryReceiver,
                    IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                receiverRegistered = true
                readBattery(sticky)
            }.onFailure { e -> com.opsdeck.app.model.SafeLog.w("PhoneStatus", "registerReceiver", e) }
            runCatching {
                cm?.registerDefaultNetworkCallback(callback)
                if (cm != null) callbackRegistered = true
            }.onFailure { e -> com.opsdeck.app.model.SafeLog.w("PhoneStatus", "registerNetworkCallback", e) }
            readNetwork()
        }

        fun unregisterListeners() {
            active = false
            mainHandler.removeCallbacksAndMessages(null)
            if (receiverRegistered) {
                receiverRegistered = false
                try {
                    appContext.unregisterReceiver(batteryReceiver)
                } catch (e: Exception) { com.opsdeck.app.model.SafeLog.w("PhoneStatus", "catch", e) }
            }
            if (callbackRegistered) {
                callbackRegistered = false
                try {
                    cm?.unregisterNetworkCallback(callback)
                } catch (e: Exception) { com.opsdeck.app.model.SafeLog.w("PhoneStatus", "catch", e) }
            }
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> registerListeners()
                Lifecycle.Event.ON_STOP -> unregisterListeners()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            registerListeners()
        }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            unregisterListeners()
        }
    }

    return remember {
        derivedStateOf {
            val b = battery.value
            val n = network.value
            PhoneStatus(
                batteryPercent = b.percent,
                isCharging = b.charging,
                batteryTempC = b.tempC,
                networkType = n.type,
                isOnline = n.online,
                isVpnActive = n.vpn,
                isMetered = n.metered
            )
        }
    }
}

@Suppress("DEPRECATION")
private fun snapshotNetwork(cm: ConnectivityManager): NetworkInfo {
    val active = cm.activeNetwork
    val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
    // allNetworks is deprecated but is the only pre-API-31 way to see the physical network underneath a VPN
    val allCaps = cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
    val vpn = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
        allCaps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
    val physical = (listOfNotNull(activeCaps) + allCaps).firstOrNull {
        !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
    val type = when {
        physical == null && activeCaps == null -> "Offline"
        physical?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
        physical?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Mobile data"
        physical?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
        vpn -> "VPN"
        else -> "Other"
    }
    return NetworkInfo(
        type = type,
        online = activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
        vpn = vpn,
        metered = cm.isActiveNetworkMetered
    )
}

internal fun normalizeBatteryPercent(level: Int, scale: Int): Int =
    if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else -1

internal fun normalizeBatteryTempC(tenthsC: Int): Float =
    if (tenthsC in 1..1000) tenthsC / 10f else -1f
