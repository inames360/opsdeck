package com.opsdeck.app.model

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.sshd.common.session.Session as ServerSession
import org.apache.sshd.common.session.SessionListener
import org.apache.sshd.mina.MinaServiceFactoryFactory
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Whole files over a real SSH connection, to a server with real files and a real shell. */
class SftpTransfersIntegrationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var server: SshServer
    private lateinit var node: FleetNode
    private lateinit var remote: File
    private lateinit var phone: File
    private val logins = AtomicInteger()
    private val scopes = mutableListOf<CoroutineScope>()

    @Before
    fun start() {
        remote = folder.newFolder("remote")
        phone = folder.newFolder("phone")
        server = SshServer.setUpDefaultServer().apply {
            ioServiceFactoryFactory = MinaServiceFactoryFactory()
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(folder.newFolder("key").toPath().resolve("k")).apply { algorithm = "RSA" }
            setPasswordAuthenticator { _, password, _ -> password == "test-password" }
            addSessionListener(object : SessionListener {
                override fun sessionCreated(session: ServerSession) {
                    logins.incrementAndGet()
                }
            })
            subsystemFactories = listOf(SftpSubsystemFactory.Builder().build())
            setCommandFactory { _, command -> ShellCommand(command) }
            start()
        }
        SshConnectionManager.resetTestHooks()
        SshEngine.appContext = null
        SshEngine.routingMode = "dual"
        SshEngine.configureCredentials("", "test-password", "")
        node = FleetNode(hostname = "transfer-test", tailscaleIp = "127.0.0.1", publicIp = "127.0.0.1", sshUser = "test-user", sshPort = server.port)
    }

    @After
    fun stop() {
        scopes.forEach { it.cancel() }
        SshEngine.configureCredentials("", "", "")
        server.stop(true)
    }

    private fun bytes(count: Int) = Random(count).nextBytes(count)
    private fun source(data: ByteArray, name: String = "data.bin") = UploadSource(name, data.size.toLong()) { data.inputStream() }
    private fun names(directory: File) = directory.list().orEmpty().toSet()
    private fun cutTheConnection() = server.activeSessions.toList().forEach { it.close(true) }

    private fun assertOnlyGrows(seen: List<Long>, last: Long) {
        assertEquals(seen.sorted(), seen)
        assertEquals(last, seen.last())
        assertTrue("many small steps", seen.size > 20)
    }

    private fun manager(): TransferManager {
        val gateway = object : TransferGateway {
            override suspend fun upload(node: FleetNode, remotePath: String, source: UploadSource, uploadId: String, onProgress: TransferProgress) =
                SftpTransfers.upload(node, remotePath, source, uploadId, onProgress = onProgress)

            override suspend fun download(node: FleetNode, remotePath: String, target: PartialDownload, onProgress: TransferProgress) =
                SftpTransfers.download(node, remotePath, target, onProgress = onProgress)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        return TransferManager(gateway, scope, retryDelaysMs = listOf(50L, 100L))
    }

    private suspend fun TransferManager.ended(id: Long): Transfer =
        withTimeout(30_000) { transfers.first { list -> list.any { it.id == id && !it.isActive } } }.first { it.id == id }

    @Test
    fun `an upload replaces the content and keeps the mode and a link`() = runBlocking {
        val data = bytes(5_000_000)
        val real = File(remote, "real").apply { writeText("old") }
        val mode = PosixFilePermissions.fromString("rwxr-----")
        Files.setPosixFilePermissions(real.toPath(), mode)
        val link = File(remote, "link")
        Files.createSymbolicLink(link.toPath(), real.toPath())
        val seen = mutableListOf<Long>()
        assertEquals(5_000_000L, SftpTransfers.upload(node, link.path, source(data), "one") { bytes, total ->
            seen += bytes
            assertEquals(5_000_000L, total)
        })
        assertOnlyGrows(seen, 5_000_000L)
        assertArrayEquals(data, real.readBytes())
        assertEquals(mode, Files.getPosixFilePermissions(real.toPath()))
        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertEquals(setOf("real", "link"), names(remote))
    }

    @Test
    fun `a download brings every byte`() = runBlocking {
        val data = bytes(5_000_000)
        File(remote, "a file*?.bin").writeBytes(data)
        val part = PartialDownload(File(phone, "part"))
        val seen = mutableListOf<Long>()
        assertEquals(5_000_000L, SftpTransfers.download(node, "${remote.path}/a file*?.bin", part) { bytes, _ ->
            seen += bytes
            // Neither a long wait nor leaving the app may close the connection meanwhile
            assertEquals(0, SshConnectionManager.evictIdleSessions(maxIdleMs = 1L, nowNanos = System.nanoTime() + 60_000_000_000L))
            assertEquals(0, SshConnectionManager.disconnectIdleBackgroundSessions())
        })
        assertOnlyGrows(seen, 5_000_000L)
        assertArrayEquals(data, part.file.readBytes())
    }

    @Test
    fun `cancelling an upload leaves the old file, no temporary one and the connection`() = runBlocking {
        for (withSftp in listOf(true, false)) {
            if (!withSftp) server.subsystemFactories = emptyList()
            val target = File(remote, "keep").apply { writeText("old") }
            val isHalfway = AtomicBoolean()
            val data = bytes(5_000_000)
            val job = launch(Dispatchers.IO) {
                SftpTransfers.upload(node, target.path, source(data), "two") { bytes, _ -> if (bytes > 2_000_000L) isHalfway.set(true); if (isHalfway.get()) Thread.sleep(20) }
            }
            withTimeout(20_000) { while (!isHalfway.get()) delay(5) }
            val session = SshEngine.getSession(node)
            withTimeout(10_000) { job.cancelAndJoin() }
            assertEquals("old", target.readText())
            withTimeout(5_000) { while (names(remote) != setOf("keep")) delay(20) }
            assertTrue("other users of the connection keep it", session.isConnected)
            assertEquals("here", SshEngine.executeCommandTyped(node, "echo here").stdout)
        }
        assertEquals(1, logins.get())
    }

    @Test
    fun `a download that was cut goes on where it stopped`() = runBlocking {
        val data = bytes(5_000_000)
        val file = File(remote, "big").apply { writeBytes(data) }
        val part = PartialDownload(File(phone, "part"))
        val first = runCatching {
            SftpTransfers.download(node, file.path, part) { bytes, _ -> if (bytes > 2_000_000L) cutTheConnection() }
        }.exceptionOrNull()
        assertTrue("$first", first is TransferCutException)
        val have = part.file.length()
        assertTrue("$have", have in 2_000_000L..4_999_999L)
        val seen = mutableListOf<Long>()
        SftpTransfers.download(node, file.path, part) { bytes, _ -> seen += bytes }
        assertEquals("starts with what it has", have, seen.first())
        assertArrayEquals(data, part.file.readBytes())

        // The old bytes do not fit to a file that has changed
        part.file.writeBytes(ByteArray(1_000))
        file.writeText("new content")
        SftpTransfers.download(node, file.path, part)
        assertEquals("new content", part.file.readText())
    }

    @Test
    fun `the manager connects again by itself after a cut`() = runBlocking {
        val data = bytes(5_000_000)
        File(remote, "big").writeBytes(data)
        val transfers = manager()
        val isCut = AtomicBoolean()
        val watch = launch(Dispatchers.Default) {
            transfers.transfers.first { list -> list.any { it.bytes > 0L } }
            cutTheConnection()
            isCut.set(true)
        }
        val down = transfers.download(node, "${remote.path}/big", "big", File(phone, "big"))
        val ended = transfers.ended(down)
        watch.join()
        assertTrue(isCut.get())
        assertEquals("${ended.reason}", TransferState.DONE, ended.state)
        assertArrayEquals(data, File(phone, "big").readBytes())
        assertEquals("no part is left", setOf("big"), names(phone))

        var opened = 0
        val source = UploadSource("up", data.size.toLong()) {
            opened++
            val isFirst = opened == 1
            object : java.io.FilterInputStream(data.inputStream()) {
                var read = 0
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also {
                    read += it
                    if (isFirst && read > 2_000_000) cutTheConnection()
                }
            }
        }
        val up = transfers.ended(transfers.upload(node, "${remote.path}/up", source))
        assertEquals("${up.reason}", TransferState.DONE, up.state)
        assertEquals(2, opened)
        assertArrayEquals(data, File(remote, "up").readBytes())
        assertEquals("the cut try left nothing", setOf("big", "up"), names(remote))
    }

    @Test
    fun `a large file with an unusual name arrives without SFTP`() = runBlocking {
        server.subsystemFactories = emptyList()
        val data = bytes(300_000)
        val name = "it's a \"test\" \$HOME `x` \\ file.bin"
        val seen = mutableListOf<Long>()
        assertEquals(300_000L, SftpTransfers.upload(node, "${remote.path}/$name", source(data), "three") { bytes, _ -> seen += bytes })
        assertEquals(300_000L, seen.last())
        assertArrayEquals(data, File(remote, name).readBytes())
        assertTrue("others may read a new file as usual", Files.getPosixFilePermissions(File(remote, name).toPath()).contains(java.nio.file.attribute.PosixFilePermission.OWNER_WRITE))

        // A second one keeps the mode, and an empty file is a file
        val mode = PosixFilePermissions.fromString("rwxr-x---")
        Files.setPosixFilePermissions(File(remote, name).toPath(), mode)
        SftpTransfers.upload(node, "${remote.path}/$name", source(ByteArray(0)), "four")
        assertEquals(0L, File(remote, name).length())
        assertEquals(mode, Files.getPosixFilePermissions(File(remote, name).toPath()))
        assertEquals(setOf(name), names(remote))
    }

    @Test
    fun `the editor saves a large text without SFTP`() = runBlocking {
        server.subsystemFactories = emptyList()
        val text = "a line of text\n".repeat(20_000)
        val target = File(remote, "config").apply { writeText("old") }
        val result = SftpClient.writeFileResult(node, target.path, text)
        assertTrue(result.errorOrNull.orEmpty(), result.isSuccess)
        assertEquals(text, target.readText())
    }

    @Test
    fun `what cannot work is refused before any data and changes nothing`() = runBlocking {
        for (withSftp in listOf(true, false)) {
            if (!withSftp) server.subsystemFactories = emptyList()
            File(remote, "directory").mkdirs()
            fun failure(path: String) = runCatching { runBlocking { SftpTransfers.upload(node, path, source(bytes(10)), "five") } }.exceptionOrNull()
            assertEquals(UploadCommands.IS_FOLDER, failure("${remote.path}/directory")?.message)
            assertTrue(failure("${remote.path}/missing/file") is TransferException)
            assertEquals(setOf("directory"), names(remote))
        }
        val broken = UploadSource("x", 10L) { throw SecurityException("no access") }
        val failure = runCatching { SftpTransfers.upload(node, "${remote.path}/x", broken, "six") }.exceptionOrNull()
        assertTrue("$failure", failure is TransferException && "on this phone" in failure.message.orEmpty())
        assertEquals(setOf("directory"), names(remote))
    }

    @Test
    fun `a transfer without any data ends`() = runBlocking {
        val release = CountDownLatch(1)
        val failure = runCatching {
            SftpTransfers.withDataWatch(200L) { watch ->
                SshStreamExecutor.runWithCancelCleanup(onCancel = { release.countDown() }) {
                    // Data comes slowly at first, and all of it takes longer than the limit
                    repeat(4) { delay(100); watch.onData() }
                    release.await(20, TimeUnit.SECONDS)
                }
            }
        }.exceptionOrNull()
        assertTrue("$failure", failure?.message.orEmpty().startsWith("No data for"))
        assertEquals(0L, release.count)
        assertEquals(7, SftpTransfers.withDataWatch(200L) { 7 })
    }

    @Test
    fun `a file of another owner is written in place`() {
        val bin = folder.newFolder("bin")
        fun tool(name: String, text: String) = File(bin, name).apply { writeText("#!/bin/sh\n$text\n"); setExecutable(true) }
        val shell = CopyOnWriteArrayList<String>()
        fun run(command: String): String {
            val process = ProcessBuilder("sh", "-c", command).apply { environment()["PATH"] = "${bin.path}:/usr/bin:/bin" }.start()
            process.outputStream.close()
            shell += process.errorStream.bufferedReader().readText()
            return process.inputStream.bufferedReader().readText()
        }
        tool("sudo", "exit 1")
        tool("chown", "exit 1")
        // The first name is the old file, which belongs to somebody else
        tool("stat", "case \"\$2\" in %a) echo 640;; *) case \"\$3\" in */.od_upload_*) echo 5:5;; *) echo 7:7;; esac;; esac")
        val target = File(remote, "shared").apply { writeText("old") }
        val link = File(remote, "same").also { Files.createLink(it.toPath(), target.toPath()) }
        val place = UploadCommands.placeOf(run(UploadCommands.prepare(target.path, "seven", 3L)))
        assertEquals("$shell", UploadCommands.Place("${remote.path}/.od_upload_seven", target.path, false), place)
        File(remote, ".od_upload_seven").writeText("new")
        assertEquals("${RemoteFiles.COPY_FAILED}\n", run(UploadCommands.finish(UploadCommands.Place("${remote.path}/.od_upload_seven", target.path, false), 4L)))
        assertEquals("old", target.readText())
        run(UploadCommands.prepare(target.path, "seven", 3L))
        File(remote, ".od_upload_seven").writeText("new")
        assertEquals("${RemoteFiles.COPY_DONE}\n", run(UploadCommands.finish(UploadCommands.Place("${remote.path}/.od_upload_seven", target.path, false), 3L)))
        assertEquals("still the same file", "new", link.readText())
        assertEquals(setOf("shared", "same"), names(remote))
        tool("df", "printf 'Filesystem\\n/dev/x 100 98 2 98%% /\\n'")
        val full = run(UploadCommands.prepare(target.path, "eight", 5_000L))
        assertTrue(full, UploadCommands.wasRefused(full) && UploadCommands.placeOf(full) == null)
        assertTrue("$shell", UploadCommands.DISK_FULL in shell.last())
        assertFalse(File(remote, ".od_upload_eight").exists())
    }

    /** Runs the command like sshd does, with the login shell. */
    private class ShellCommand(private val command: String) : Command {
        private lateinit var input: InputStream
        private lateinit var output: OutputStream
        private lateinit var error: OutputStream
        private lateinit var callback: ExitCallback
        private var process: Process? = null

        override fun setInputStream(input: InputStream) { this.input = input }
        override fun setOutputStream(output: OutputStream) { this.output = output }
        override fun setErrorStream(error: OutputStream) { this.error = error }
        override fun setExitCallback(callback: ExitCallback) { this.callback = callback }

        override fun start(channel: ChannelSession, env: Environment) {
            val started = ProcessBuilder("sh", "-c", command).start()
            process = started
            thread(isDaemon = true) {
                runCatching { started.outputStream.use { input.copyTo(it) } }
            }
            thread(isDaemon = true) {
                val errors = thread(isDaemon = true) { runCatching { started.errorStream.copyTo(error); error.flush() } }
                runCatching { started.inputStream.copyTo(output); output.flush() }
                errors.join()
                callback.onExit(started.waitFor())
            }
        }

        override fun destroy(channel: ChannelSession) {
            process?.destroy()
        }
    }
}
