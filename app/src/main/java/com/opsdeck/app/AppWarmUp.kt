package com.opsdeck.app

import android.content.Context
import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.vpn.VpnLatencyHistoryStore
import kotlin.concurrent.thread

/**
 * Reads what the first screens need while Android still builds them. Each secret takes the Android Keystore a moment,
 * and the main thread then finds the answers in memory.
 */
internal object AppWarmUp {
    fun start(context: Context) {
        val app = context.applicationContext ?: context
        thread(name = "warm-up", isDaemon = true) {
            runCatching {
                AppContainer.get(app).securityPreferences.loadVpnSettings()
                AppCatalog.current
                VpnLatencyHistoryStore.init(app)
            }.onFailure { SafeLog.w("AppWarmUp", "Reading ahead failed; each screen reads by itself", it) }
        }
    }
}
