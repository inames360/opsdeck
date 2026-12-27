package com.opsdeck.app.vpn

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import com.opsdeck.app.AppProcess
import com.opsdeck.app.model.SafeLog
import libv2ray.Libv2ray
import kotlin.system.exitProcess

/**
 * Tests servers in a process of its own.
 *
 * A server test starts a second Xray core, and Xray keeps some things once per process: which DNS client looks up the
 * names of direct traffic, and where the log goes. The last core that started owns them for good. In the process of the
 * VPN, a test would therefore move direct traffic to the phone's own DNS and end the block count until the next connect.
 */
class ServerTestService : Service() {
    override fun onBind(intent: Intent?): IBinder = ServerTestBinder(Libv2ray::measureOutboundDelay)

    override fun onDestroy() {
        super.onDestroy()
        // Gives the memory of the core back at once. Posted, so that Android sees the service end first
        if (!AppProcess.isMain(this)) Handler(Looper.getMainLooper()).post { exitProcess(0) }
    }
}

/** Runs one test for each call; Android gives every call a thread. */
internal class ServerTestBinder(private val test: (String, String) -> Long) : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != TEST || reply == null) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(DESCRIPTOR)
        val result = runCatching { test(data.readString().orEmpty(), data.readString().orEmpty()) }
            .onFailure { SafeLog.d("ServerTest", "failed: ${it.javaClass.simpleName}") }
        reply.writeLong(result.getOrDefault(-1L))
        reply.writeString(result.exceptionOrNull()?.let { (it.message ?: it.javaClass.simpleName).take(MAX_ERROR) })
        return true
    }

    companion object {
        const val DESCRIPTOR = "com.opsdeck.app.vpn.ServerTest"
        const val TEST = IBinder.FIRST_CALL_TRANSACTION
        private const val MAX_ERROR = 1_000
    }
}
