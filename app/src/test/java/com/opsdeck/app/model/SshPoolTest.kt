package com.opsdeck.app.model

import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The door of the pool against a real SSH server: one login for all, every use counted once, every failure with its type. */
class SshPoolTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val pool = SshPool()
    private val logins = AtomicInteger()
    private lateinit var server: SshServer
    private lateinit var node: FleetNode

    @Before
    fun start() {
        SshRuntimeContext.appContext = null
        SshRuntimeContext.routingMode = "dual"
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
            setCommandFactory { _, command -> Answer(command) }
            start()
        }
        pool.identity.configure("", "test-password", "")
        node = FleetNode(hostname = "pool-test", tailscaleIp = "", publicIp = "127.0.0.1", sshUser = "test-user", sshPort = server.port)
    }

    @After
    fun stop() {
        SshVpnDialer.resetForTests()
        pool.disconnectAll("test_over")
        server.stop(true)
    }

    private fun uses(): Int = pool.sessions.usesOf(node)

    @Test
    fun `callers that come together share one login`() = runBlocking {
        val sessions = List(5) { async(Dispatchers.IO) { pool.use(node) { it.session } } }.awaitAll()
        sessions.forEach { assertSame(sessions.first(), it) }
        assertEquals(1, logins.get())
    }

    @Test
    fun `a failed login does not stand in the way of a good one`() = runBlocking {
        pool.identity.configure("", "wrong", "")
        val failures = List(3) { async(Dispatchers.IO) { pool.commands.run(node, "true") } }.awaitAll()
        assertEquals(failures.toString(), 1, failures.count { it is SshResult.LoginRefused })
        assertEquals("the others did not ask the server", 2, failures.count { it is SshResult.LoginPaused })
        assertEquals(1, logins.get())
        assertEquals(0, uses())
        pool.identity.configure("", "test-password", "")
        assertTrue(pool.commands.run(node, "true").isSuccess)
        assertEquals(2, logins.get())
    }

    @Test
    fun `a use counts from its login until it ends, whatever the end is`() = runBlocking {
        pool.use(node) { assertEquals(1, uses()) }
        assertEquals("success", 0, uses())

        val failure = runCatching { pool.use<Unit>(node) { error("broken") } }.exceptionOrNull()
        assertEquals("broken", failure?.message)
        assertEquals("failure", 0, uses())

        assertEquals("limit", pool.use(node, limitMs = 50, onLimit = { "limit" }) { delay(10_000); "" })
        assertEquals("time limit", 0, uses())

        val job = launch(Dispatchers.IO) { pool.commands.run(node, "hang", timeoutMs = 60_000) }
        withTimeout(5_000) { while (uses() == 0) delay(5) }
        delay(200)
        val started = System.nanoTime()
        job.cancelAndJoin()
        assertTrue("a cancel does not wait for the command", System.nanoTime() - started < 1_000_000_000L)
        assertEquals("cancel", 0, uses())

        val first = pool.hold(node)
        val second = pool.hold(node)
        assertEquals(2, uses())
        first.release()
        first.release()
        assertEquals("a second release does not count", 1, uses())
        second.release()
        assertEquals(0, uses())
        assertEquals("all of it on one session", 1, logins.get())
    }

    @Test
    fun `an old use does not take away the count of a new session`() = runBlocking {
        val old = pool.hold(node)
        pool.disconnectNode(node)
        val new = pool.hold(node)
        old.release()
        assertEquals(1, uses())
        assertEquals("the new one is in use", 0, pool.sessions.disconnectIdleBackgroundSessions())
        new.release()
        assertEquals(1, pool.sessions.disconnectIdleBackgroundSessions())
    }

    @Test
    fun `work on a dead session is done again only where that is safe`() = runBlocking {
        suspend fun runs(repeat: SshRepeat): Pair<Int, Boolean> {
            var count = 0
            val result = runCatching {
                pool.use(node, repeat = repeat) { lease ->
                    count++
                    lease.connect(lease.openExec("true"))
                    if (count == 1) lease.session.disconnect()
                    check(lease.session.isConnected) { "session is down" }
                }
            }
            assertEquals(0, uses())
            return count to result.isSuccess
        }
        assertEquals(1 to false, runs(SshRepeat.NEVER))
        assertEquals("it had started", 1 to false, runs(SshRepeat.BEFORE_START))
        assertEquals(2 to true, runs(SshRepeat.ALWAYS))
    }

    @Test
    fun `a tunnel uses the session until it is stopped`() = runBlocking {
        val preset = PortForwardPreset("Test", remotePort = 8080)
        val opened = pool.tunnels.startForward(node, preset).getOrThrow()
        assertSame(opened, pool.tunnels.startForward(node, preset).getOrThrow())
        assertEquals(1, uses())
        assertEquals(listOf(opened), pool.tunnels.activeForwards.value)
        assertEquals(0, pool.sessions.disconnectIdleBackgroundSessions())
        pool.tunnels.stopForward(opened.id)
        assertEquals(0, uses())
        assertTrue(pool.tunnels.activeForwards.value.isEmpty())
    }

    @Test
    fun `a refused login and the wait after it`() = runBlocking {
        pool.identity.configure("", "wrong", "")
        val refused = pool.commands.run(node, "true")
        assertTrue(refused.toString(), refused is SshResult.LoginRefused)
        assertTrue(refused.asText(), refused.asText().startsWith("ERROR: SSH login failed for test-user@pool-test. 127.0.0.1:${server.port}: "))
        assertTrue(refused.asText(), "Next attempt allowed in" in refused.asText())

        val paused = pool.commands.run(node, "true") as SshResult.LoginPaused
        assertTrue(paused.afterRefusal && paused.retryInMs > 0)
        assertTrue(paused.asText(), paused.asText().startsWith("ERROR: ") && "retries paused" in paused.asText())
    }

    @Test
    fun `too many logins in a short time`() = runBlocking {
        var session = pool.sessionOf(node)
        repeat(4) { session = pool.sessionOf(node, replacing = session) }
        session.disconnect()
        val paused = pool.commands.run(node, "true") as SshResult.LoginPaused
        assertFalse(paused.afterRefusal)
        assertTrue(paused.asText(), paused.asText().startsWith("ERROR: SSH to test-user@pool-test paused: 5 logins in 5 min. Retrying in "))
    }

    @Test
    fun `a server that shows another key`() = runBlocking {
        val trusted = CopyOnWriteArrayList<String>()
        val other = SshJsch.createSession("test-user", "127.0.0.1", server.port, SshCredentials("", "test-password", ""), false, null, { _, _ -> }, { trusted += it })
        SshJsch.connect(other, SshCredentials("", "test-password", ""), SshSocketFactory(3_000), 10_000, 45_000)
        SshJsch.disconnect(other)
        val (name, type) = trusted.single().split(" ")
        // A key of the same type, but not the one the server has
        val foreign = com.jcraft.jsch.KeyPair.genKeyPair(com.jcraft.jsch.JSch(), com.jcraft.jsch.KeyPair.RSA)
        val saved = "$name $type ${java.util.Base64.getEncoder().encodeToString(foreign.publicKeyBlob)}"
        pool.identity.configure("", "test-password", "", listOf(saved))
        val changed = pool.commands.run(node, "true")
        assertTrue(changed.toString(), changed is SshResult.HostKeyChanged)
        assertTrue(changed.asText(), changed.asText().startsWith("ERROR: SSH login failed for test-user@pool-test. "))
    }

    @Test
    fun `no address of the server answers`() = runBlocking {
        SshVpnDialer.connectDirect = { _, _, _ -> throw NoRouteToHostException("No route to host") }
        val result = pool.commands.run(node, "true")
        assertTrue(result.toString(), result is SshResult.NoRoute)
        assertTrue(result.asText(), result.asText().startsWith("ERROR: SSH login failed for test-user@pool-test. 127.0.0.1:${server.port}: "))
        assertEquals(0, logins.get())
    }

    @Test
    fun `commands that take too long, that fail and that work`() = runBlocking {
        val late = pool.commands.run(node, "hang", timeoutMs = 200)
        assertEquals(SshResult.TimedOut("Command timed out after 200ms"), late)
        assertEquals("ERROR: Command timed out after 200ms", late.asText())

        val failed = pool.commands.run(node, "fail")
        assertEquals("ERROR: Remote command exited 3: it broke", failed.asText())
        assertFalse(failed.isSuccess)

        val printed = pool.commands.run(node, "echo ERROR: only a log line")
        assertTrue("what a command prints does not decide", printed.isSuccess)
        assertEquals("ERROR: only a log line", printed.asText())
    }

    @Test
    fun `without a sign-in or an address there is nothing to try`() = runBlocking {
        pool.identity.configure("", "", "")
        val noLogin = pool.commands.run(node, "true")
        assertEquals("ERROR: No SSH key or password is saved. Add one in Settings > SSH sign-in.", noLogin.asText())
        assertTrue(noLogin is SshResult.Failed)
        pool.identity.configure("", "test-password", "")
        val noAddress = pool.commands.run(node.copy(publicIp = ""), "true")
        assertEquals("ERROR: No candidate host IP configured for pool-test", noAddress.asText())
    }

    @Test
    fun `another server does not wait for one that hangs`() = runBlocking {
        val accepted = CopyOnWriteArrayList<Socket>()
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { silent ->
            thread(isDaemon = true) { while (!silent.isClosed) accepted += runCatching { silent.accept() }.getOrNull() ?: break }
            val hanging = node.copy(hostname = "silent", sshPort = silent.localPort)
            val job = launch(Dispatchers.IO) { pool.commands.run(hanging, "true") }
            withTimeout(5_000) { while (accepted.isEmpty()) delay(10) }
            val started = System.nanoTime()
            job.cancelAndJoin()
            assertTrue(System.nanoTime() - started < 1_000_000_000L)
            assertEquals(0, pool.sessions.usesOf(hanging))
            assertTrue(pool.commands.run(node, "true").isSuccess)
        }
    }

    @Test
    fun `two pools know nothing of each other`() = runBlocking {
        val other = SshPool()
        other.identity.configure("", "test-password", "")
        try {
            assertNotSame(pool.sessionOf(node), other.sessionOf(node))
            pool.disconnectAll("test")
            assertEquals(1, other.sessions.poolSummary().connectedSessions)
        } finally {
            other.disconnectAll("test_over")
        }
    }

    /** Commands of this test: "true", "echo …", "fail" and "hang". */
    private class Answer(command: String) : Command {
        private val wanted = command.substringAfter("; ")
        private lateinit var output: java.io.OutputStream
        private lateinit var errors: java.io.OutputStream
        private lateinit var end: ExitCallback

        override fun setInputStream(input: java.io.InputStream) = Unit
        override fun setOutputStream(out: java.io.OutputStream) {
            output = out
        }
        override fun setErrorStream(err: java.io.OutputStream) {
            errors = err
        }
        override fun setExitCallback(callback: ExitCallback) {
            end = callback
        }
        override fun start(channel: ChannelSession, env: Environment) {
            if (wanted == "hang") return
            thread(isDaemon = true) {
                if (wanted.startsWith("echo ")) output.write((wanted.removePrefix("echo ") + "\n").toByteArray())
                if (wanted == "fail") errors.write("it broke".toByteArray())
                output.flush()
                errors.flush()
                end.onExit(if (wanted == "fail") 3 else 0)
            }
        }
        override fun destroy(channel: ChannelSession) = Unit
    }
}
