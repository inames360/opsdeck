package com.opsdeck.app.vpn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import com.opsdeck.app.model.SafeLog
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Sends server tests to [ServerTestService]. Its process starts with the first test and ends a while after the last
 * one. Calls block, so they must not come from the main thread: that one reports the connection.
 */
internal class ServerTestClient(
    private val context: Context,
    private val connectTimeoutMs: Long = 5_000L,
    private val idleMs: Long = 20_000L
) {
    /** Android does not start the process. A server that does not answer is a different error. */
    class Unavailable(reason: String) : IOException(reason)

    private val handler = Handler(Looper.getMainLooper())
    private val disconnectWhenIdle = Runnable { synchronized(this) { if (running == 0) link?.let(::drop) } }
    private var running = 0
    private var link: Link? = null
    private var unavailableUntilNs: Long? = null

    /** The delay in milliseconds. Throws with the reason when the server cannot be reached. */
    fun measure(configJson: String, testUrl: String): Long {
        synchronized(this) {
            running++
            handler.removeCallbacks(disconnectWhenIdle)
        }
        try {
            return try {
                call(connect(), configJson, testUrl)
            } catch (e: DeadObjectException) {
                // Android may end the process for memory, or it just went idle. Not repeated more than once, because
                // the test itself may be what ends it
                SafeLog.d(TAG, "the test process ended, once more (${e.javaClass.simpleName})")
                call(connect(), configJson, testUrl)
            }
        } catch (e: DeadObjectException) {
            throw IOException("the test process ended", e)
        } finally {
            synchronized(this) {
                running--
                if (running == 0) handler.postDelayed(disconnectWhenIdle, idleMs)
            }
        }
    }

    private fun call(to: Link, configJson: String, testUrl: String): Long {
        val binder = to.await()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(ServerTestBinder.DESCRIPTOR)
            data.writeString(configJson)
            data.writeString(testUrl)
            if (!binder.transact(ServerTestBinder.TEST, data, reply, 0)) throw IOException("the test process refused the test")
            val delayMs = reply.readLong()
            reply.readString()?.let { throw IOException(it) }
            return delayMs
        } catch (e: DeadObjectException) {
            synchronized(this) { drop(to) }
            throw e
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    @Synchronized
    private fun connect(): Link {
        link?.let { return it }
        unavailableUntilNs?.let { if (System.nanoTime() - it < 0) throw Unavailable("the test process did not start before") }
        return Link().also {
            link = it
            val isBound = context.bindService(Intent(context, ServerTestService::class.java), it, Context.BIND_AUTO_CREATE)
            if (!isBound) it.binder.complete(null)
        }
    }

    /** Also without a connection: Android would otherwise start the process again by itself. */
    private fun drop(old: Link) {
        if (link !== old) return
        link = null
        runCatching { context.unbindService(old) }.onFailure { SafeLog.d(TAG, "unbind: ${it.message}") }
    }

    private inner class Link : ServiceConnection {
        val binder = CompletableFuture<IBinder?>()

        fun await(): IBinder {
            val reason = try {
                binder.get(connectTimeoutMs, TimeUnit.MILLISECONDS)?.let { return it }
                "Android refused to start the test process"
            } catch (e: TimeoutException) {
                "the test process did not start in time (${e.javaClass.simpleName})"
            } catch (e: ExecutionException) {
                "the test process did not start: ${e.cause?.message}"
            }
            synchronized(this@ServerTestClient) {
                drop(this)
                unavailableUntilNs = System.nanoTime() + TimeUnit.MINUTES.toNanos(RETRY_START_MINUTES)
            }
            throw Unavailable(reason)
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            binder.complete(service)
        }

        override fun onServiceDisconnected(name: ComponentName?) = synchronized(this@ServerTestClient) { drop(this) }

        override fun onBindingDied(name: ComponentName?) = synchronized(this@ServerTestClient) { drop(this) }

        override fun onNullBinding(name: ComponentName?) {
            binder.complete(null)
        }
    }

    private companion object {
        const val TAG = "ServerTest"
        const val RETRY_START_MINUTES = 5L
    }
}
