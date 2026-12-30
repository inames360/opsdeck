package com.opsdeck.app.model

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The list of transfers with a server that is only played. */
class TransferManagerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Job() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    /** Each try waits until the test ends it. */
    private class PlayedServer : TransferGateway {
        val tries = ConcurrentHashMap<String, MutableList<CompletableDeferred<Long>>>()
        val progress = ConcurrentHashMap<String, TransferProgress>()

        private suspend fun wait(path: String, onProgress: TransferProgress): Long {
            val answer = CompletableDeferred<Long>()
            progress[path] = onProgress
            tries.computeIfAbsent(path) { java.util.Collections.synchronizedList(mutableListOf()) } += answer
            return answer.await()
        }

        override suspend fun upload(node: FleetNode, remotePath: String, source: UploadSource, uploadId: String, onProgress: TransferProgress): Long =
            wait(remotePath, onProgress)

        override suspend fun download(node: FleetNode, remotePath: String, target: PartialDownload, onProgress: TransferProgress): Long {
            target.file.appendText("x")
            return wait(remotePath, onProgress)
        }

        suspend fun awaitTry(path: String, number: Int = 1): CompletableDeferred<Long> = withTimeout(5_000) {
            while ((tries[path]?.size ?: 0) < number) kotlinx.coroutines.delay(5)
            tries.getValue(path)[number - 1]
        }
    }

    private val server = PlayedServer()
    private val manager = TransferManager(server, scope, retryDelaysMs = listOf(1L, 1L))

    private fun node(name: String) = FleetNode(hostname = name)
    private fun upload(host: String, path: String) = manager.upload(node(host), path, UploadSource(path.removePrefix("/"), 10L) { ByteArray(10).inputStream() })
    private fun download(path: String) = manager.download(node("a"), path, path.removePrefix("/"), File(folder.root, path), 10L)
    private fun stateOf(id: Long) = manager.transfers.value.first { it.id == id }.state
    private suspend fun awaitState(id: Long, state: TransferState): Transfer =
        withTimeout(5_000) { manager.transfers.first { list -> list.any { it.id == id && it.state == state } } }.first { it.id == id }

    @Test
    fun `two run on one server and three in all`() = runBlocking<Unit> {
        val ids = listOf("a" to "/1", "A" to "/2", "a" to "/3", "b" to "/4", "c" to "/5").map { (host, path) -> upload(host, path) }
        val waiting = TransferState.WAITING
        val running = TransferState.RUNNING
        assertEquals(listOf(running, running, waiting, running, waiting), ids.map(::stateOf))
        server.awaitTry("/4").complete(10L)
        awaitState(ids[3], TransferState.DONE)
        awaitState(ids[4], running)
        assertEquals("the first server is still busy", waiting, stateOf(ids[2]))
        server.awaitTry("/1").complete(10L)
        awaitState(ids[2], running)
        assertEquals(setOf("/1", "/2", "/4", "/5", "/3"), withTimeout(5_000) { server.awaitTry("/3"); server.awaitTry("/5"); server.tries.keys.toSet() })
        // An ended one makes room, also when it was cancelled before it ran
        manager.cancel(upload("a", "/6"))
        assertNull(server.tries["/6"])
    }

    @Test
    fun `progress shows and a cancelled one leaves nothing`() = runBlocking<Unit> {
        val id = download("/file")
        server.awaitTry("/file")
        server.progress.getValue("/file")(4L, 10L)
        assertEquals(4L to 10L, manager.transfers.value.single().let { it.bytes to it.total })
        val part = File(folder.root, "file.part")
        assertTrue(part.exists())
        manager.cancel(id)
        assertEquals("at once", TransferState.CANCELLED, stateOf(id))
        server.progress.getValue("/file")(10L, 10L)
        assertEquals(4L, manager.transfers.value.single().bytes)
        withTimeout(5_000) { while (part.exists()) kotlinx.coroutines.delay(5) }
        manager.clear(id)
        assertEquals(emptyList<Transfer>(), manager.transfers.value)
    }

    @Test
    fun `a cut connection is tried twice more, then the user decides`() = runBlocking<Unit> {
        val id = download("/file")
        repeat(3) { server.awaitTry("/file", it + 1).completeExceptionally(TransferCutException("The connection was lost.")) }
        assertEquals("The connection was lost.", awaitState(id, TransferState.FAILED).reason)
        assertEquals(id, withTimeout(5_000) { manager.endings.first() }.id)
        assertEquals(3, server.tries.getValue("/file").size)
        assertEquals("what has arrived stays for the next try", "xxx", File(folder.root, "file.part").readText())
        manager.retry(id)
        server.awaitTry("/file", 4).complete(4L)
        val done = awaitState(id, TransferState.DONE)
        assertNull(done.reason)
        assertEquals("xxxx", done.file?.readText())
        assertFalse(File(folder.root, "file.part").exists())
        manager.retry(id)
        assertEquals("nothing to try again", TransferState.DONE, stateOf(id))
    }

    @Test
    fun `other failures are not tried again`() = runBlocking<Unit> {
        val refused = upload("a", "/refused")
        server.awaitTry("/refused").completeExceptionally(TransferException("This login may not write to /."))
        assertEquals("This login may not write to /.", awaitState(refused, TransferState.FAILED).reason)
        // No connection at the start needs the user. After a cut it may only take a moment
        val offline = upload("b", "/offline")
        server.awaitTry("/offline").completeExceptionally(TransferConnectException("No route"))
        awaitState(offline, TransferState.FAILED)
        val cut = upload("c", "/cut")
        server.awaitTry("/cut").completeExceptionally(TransferCutException("cut"))
        server.awaitTry("/cut", 2).completeExceptionally(TransferConnectException("No route"))
        server.awaitTry("/cut", 3).complete(10L)
        awaitState(cut, TransferState.DONE)
        assertEquals(1, server.tries.getValue("/refused").size)
        assertEquals(1, server.tries.getValue("/offline").size)
        val active = upload("d", "/active")
        manager.clearFinished()
        assertEquals(listOf(active), manager.transfers.value.map { it.id })
    }
}
