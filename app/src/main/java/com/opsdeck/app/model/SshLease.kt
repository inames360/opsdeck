package com.opsdeck.app.model

import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.Session
import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/**
 * One use of the shared session of a server. [SshPool] gives it out and takes it back. The session stays open while it
 * is in use. Channels are opened here, so that a cancel ends all of them at once and none is left behind.
 */
internal class SshLease(
    val node: FleetNode,
    private val scope: CoroutineScope,
    /** The shell of a terminal is not counted as a channel; [SshConnectionManager.whileShellIsOpen] looks after it. */
    private val isCounted: Boolean = true
) {
    private var slot: SshPoolSlot? = null
    private var used: Session? = null
    private var isReleased = false
    private val channels = ArrayList<Channel>()
    private val streams = ArrayList<Closeable>()

    /** The server has got something to do, so doing it again could do it twice. */
    @Volatile
    var hasStarted = false
        private set

    val session: Session get() = used ?: error("There is no SSH session")

    /** Bytes the session has got from its server, or null when the pool has dropped it. */
    val receivedBytes: Long? get() = slot?.takeIf { it.session === used }?.sockets?.receivedBytes

    /** While something else uses the line, the answer to a new channel waits behind its data. */
    val openTimeoutMs: Int get() = if ((slot?.uses?.size ?: 0) > 1) BUSY_OPEN_MS else SshPool.STRICT_TIMEOUT_MS

    @Synchronized
    fun attach(slot: SshPoolSlot, session: Session) {
        check(!isReleased) { "This use of the SSH session is over" }
        this.slot = slot
        used = session
        if (isCounted) slot.uses += this
        slot.touch()
    }

    fun openExec(command: String): ChannelExec = keep(session.openChannel("exec") as ChannelExec).apply { setCommand(command) }

    fun openSftp(): ChannelSftp = keep(session.openChannel("sftp") as ChannelSftp)

    fun openShell(): ChannelShell = keep(session.openChannel("shell") as ChannelShell)

    @Synchronized
    private fun <T : Channel> keep(channel: T): T {
        if (isReleased) {
            channel.disconnect()
            error("This use of the SSH session is over")
        }
        channels += channel
        return channel
    }

    /** A read from [stream] may wait without end, so it is closed first when this use ends. */
    @Synchronized
    fun <T : Closeable> closeAtEnd(stream: T): T = stream.also { streams += it }

    /** Waits for the server to open [channel]. A cancel ends the wait. */
    suspend fun connect(channel: Channel, timeoutMs: Int = openTimeoutMs) {
        runInterruptible { channel.connect(timeoutMs) }
        hasStarted = true
        sawTraffic()
    }

    /** The server sent or took data. */
    fun sawTraffic() {
        slot?.let {
            it.lastTrafficNanos = System.nanoTime()
            it.touch()
        }
    }

    /** Ends what waits for the server now, from any thread. The session stays, and new channels can be opened to clean up. */
    fun interrupt() {
        val (openStreams, openChannels) = takeOpen()
        openStreams.forEach { closeQuietly(it) }
        if (openChannels.isNotEmpty()) scope.launch { openChannels.forEach { disconnect(it) } }
    }

    /** Runs [block], and a cancel or a time limit of the caller ends what it waits for. */
    suspend fun <T> interruptible(block: suspend CoroutineScope.() -> T): T = runWithCancelCleanup(::interrupt, block)

    fun close(channel: Channel) {
        synchronized(this) { channels -= channel }
        disconnect(channel)
    }

    fun release() {
        synchronized(this) {
            if (isReleased) return
            isReleased = true
        }
        val (openStreams, openChannels) = takeOpen()
        openStreams.forEach { closeQuietly(it) }
        openChannels.forEach { disconnect(it) }
        slot?.let {
            it.uses -= this
            it.touch()
        }
    }

    @Synchronized
    private fun takeOpen(): Pair<List<Closeable>, List<Channel>> {
        val open = streams.toList() to channels.toList()
        streams.clear()
        channels.clear()
        return open
    }

    private fun closeQuietly(stream: Closeable) {
        try { stream.close() } catch (e: Exception) { SafeLog.w("SshLease", "closeStream", e) }
    }

    private fun disconnect(channel: Channel) {
        try { channel.disconnect() } catch (e: Exception) { SafeLog.w("SshLease", "disconnect", e) }
    }

    companion object {
        const val BUSY_OPEN_MS = 10_000
    }
}
