package com.opsdeck.app.vpn

import android.os.ParcelFileDescriptor
import com.opsdeck.app.model.SafeLog
import java.util.concurrent.atomic.AtomicReference

/**
 * Keeps apps inside a VPN interface that nobody reads while a failed start waits for its next try. Without it they
 * would use the normal network for minutes, although the user never turned the VPN off.
 */
internal class VpnTrafficHold(private val tun: AtomicReference<ParcelFileDescriptor?>) {
    /** Opens the interface of the current start once more; null when that start has none or only blocks ads. */
    @Volatile
    var open: (() -> ParcelFileDescriptor?)? = null

    /** Always a fresh interface: the core may have closed the one it was given. False when apps are not held. */
    fun hold(): Boolean {
        val held = try {
            open?.invoke()
        } catch (e: RuntimeException) {
            SafeLog.w("VpnTrafficHold", "Cannot hold the traffic until the next try", e)
            null
        }
        tun.getAndSet(held)?.let { previous -> runCatching { previous.close() }.onFailure { SafeLog.w("VpnTrafficHold", "close", it) } }
        return held != null
    }
}
