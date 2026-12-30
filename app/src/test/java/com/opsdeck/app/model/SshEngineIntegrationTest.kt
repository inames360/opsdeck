package com.opsdeck.app.model

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.apache.sshd.common.config.keys.PublicKeyEntry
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

@OptIn(ExperimentalCoroutinesApi::class)
class SshEngineIntegrationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var server: SshServer
    private lateinit var node: FleetNode
    private val commands = CopyOnWriteArrayList<String>()
    /** TCP+SSH connections the server accepted, i.e. logins attempted by the app. */
    private val sessionsCreated = AtomicInteger()
    private val passwordAttempts = AtomicInteger()
    private var privateKey = ""
    private var publicKey = ""
    @Volatile
    private var truncateDownload = false
    @Volatile
    private var killOnNextSudoCp = false
    private val stagedTempFiles = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val agedOrphanFiles = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var onStagingCreated: ((String) -> Unit)? = null
    @Volatile
    private var beforeSudoCp: ((String) -> Unit)? = null
    @Volatile
    private var afterRmCleanup: ((String) -> Unit)? = null

    @Before
    fun startServer() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        SshConnectionManager.resetTestHooks()
        SshConnectionManager.setIdleTimeoutMinutes(SshConnectionManager.DEFAULT_IDLE_TIMEOUT_MINUTES)
        stagedTempFiles.clear()
        agedOrphanFiles.clear()
        killOnNextSudoCp = false
        onStagingCreated = null
        beforeSudoCp = null
        afterRmCleanup = null
        // Force the same BC implementation used on Android, not the desktop JDK's EdDSA.
        SshCredentials("", "", "").createClient()
        val key = KeyPair.genKeyPair(JSch(), KeyPair.ED25519)
        val output = ByteArrayOutputStream()
        key.writeOpenSSHv1PrivateKey(output, null)
        privateKey = output.toString("UTF-8")
        publicKey = Base64.getEncoder().encodeToString(key.publicKeyBlob)
        key.dispose()

        server = SshServer.setUpDefaultServer().apply {
            ioServiceFactoryFactory = MinaServiceFactoryFactory()
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(
                temporaryFolder.newFolder().toPath().resolve("hostkey")
            ).apply { algorithm = "RSA" }
            setPublickeyAuthenticator { username, keyValue, _ ->
                username == "test-user" &&
                    PublicKeyEntry.toString(keyValue).split(" ")[1] == publicKey
            }
            // Offered so tests can see every password the client sends; none is ever accepted
            setPasswordAuthenticator { _, _, _ ->
                passwordAttempts.incrementAndGet()
                false
            }
            addSessionListener(object : SessionListener {
                override fun sessionCreated(session: ServerSession) {
                    sessionsCreated.incrementAndGet()
                }
            })
            setCommandFactory { _, command ->
                commands.add(command)
                TestCommand(
                    command = command,
                    truncateDownload = truncateDownload,
                    stagedTempFiles = stagedTempFiles,
                    agedOrphanFiles = agedOrphanFiles,
                    onStagingCreated = { onStagingCreated?.invoke(it) },
                    beforeSudoCp = { beforeSudoCp?.invoke(it) },
                    afterRmCleanup = { afterRmCleanup?.invoke(it) },
                    shouldKillOnSudoCp = {
                        if (killOnNextSudoCp) {
                            killOnNextSudoCp = false
                            true
                        } else {
                            false
                        }
                    }
                )
            }
            setShellFactory {
                TestCommand("shell", false, stagedTempFiles, agedOrphanFiles, {}, {}, {}) { false }
            }
            start()
        }
        node = FleetDataRepository.getInitialNodes().first().copy(
            hostname = "local-test",
            tailscaleIp = "127.0.0.1",
            publicIp = "127.0.0.1",
            sshUser = "test-user",
            sshPort = server.port
        )
        SshEngine.appContext = null
        SshEngine.routingMode = "dual"
        SshEngine.configureCredentials(privateKey, "", "")
    }

    @After
    fun stopServer() {
        SshConnectionManager.setIdleTimeoutMinutes(SshConnectionManager.DEFAULT_IDLE_TIMEOUT_MINUTES)
        SshEngine.configureCredentials("", "", "")
        server.activeSessions.toList().forEach { it.close(false).await(5_000) }
        server.stop(false)
        Dispatchers.resetMain()
    }

    @Test
    fun `real Ed25519 SSH login works without opening Config again`() = runBlocking {
        assertEquals("connected", SshEngine.executeCommand(node, "echo connected"))
    }

    @Test
    fun `rc4 remote command text and SFTP staging payload never reach the logs`() = runBlocking {
        val secretCommand = "echo connected; export DB_PASSWORD=rc4-inline-secret-77"
        assertEquals("connected", SshEngine.executeCommand(node, secretCommand))
        val payload = "{\"apiKey\":\"rc4-file-secret-payload-0042\"}"
        assertTrue(SshEngine.writeFile(node, "/etc/xray/config.json", payload))
        val b64 = java.util.Base64.getEncoder().encodeToString(payload.toByteArray())
        val events = SshConnectionManager.recentEvents()
        val commandEvents = events.filter { it.contains("SSH_COMMAND") }
        assertTrue("commands are still logged as fingerprints", commandEvents.any { it.contains("len=${secretCommand.length}") })
        events.forEach { line ->
            assertFalse("command text leaked: $line", line.contains("rc4-inline-secret") || line.contains("DB_PASSWORD"))
            assertFalse("staging command leaked: $line", line.contains("base64 -d") || line.contains("printf"))
            assertFalse("staging payload leaked: $line", line.contains(b64.take(24)))
        }
        assertEquals(
            CommandLogFingerprint.of(secretCommand),
            CommandLogFingerprint.of(secretCommand)
        )
        assertTrue(CommandLogFingerprint.of("uptime -p").startsWith("uptime#"))
        assertTrue(CommandLogFingerprint.of("mysql -pSecret").startsWith("cmd#"))
    }

    @Test
    fun `parallel first connections retain the correct identity`() = runBlocking {
        val results = (1..4).map {
            async { SshEngine.executeCommand(node, "echo connected") }
        }.awaitAll()
        assertTrue(results.all { it == "connected" })
    }

    @Test
    fun `remote nonzero exit is an error even if stdout contains numbers`() = runBlocking {
        val result = SshEngine.executeCommand(node, "fail")
        assertTrue(result.startsWith("ERROR: Remote command exited 7"))
    }

    @Test
    fun `actual node to app benchmark transfers the requested five MB`() = runBlocking {
        var progress = 0f
        val speed = SshEngine.measureDownload(node, 5_000_000, onProgress = { progress = it })
        assertTrue(speed.isFinite() && speed > 0)
        assertTrue(progress > 0)
        assertTrue(commands.any { it.contains("dd if=/dev/zero bs=1000000 count=5") })
        assertFalse(commands.any { it.contains("cloudflare") })
    }

    @Test
    fun `truncated SSH payload is rejected`() = runBlocking {
        truncateDownload = true
        val error = org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            runBlocking { SshEngine.measureDownload(node, 100_000_000) }
        }
        assertTrue(error.message.orEmpty().contains("5000000 of 100000000 bytes"))
    }

    @Test
    fun `WiFi benchmark transfers the full one hundred MB`() = runBlocking {
        val speed = SshEngine.measureDownload(node, 100_000_000)
        assertTrue(speed.isFinite() && speed > 0)
        assertTrue(commands.any { it.contains("count=100") })
    }

    @Test
    fun `clearing credentials does not reuse a previous authenticated session`() = runBlocking {
        val session = SshEngine.getSession(node)
        SshEngine.configureCredentials("", "", "")
        assertFalse(session.isConnected)
        assertTrue(SshEngine.executeCommand(node, "echo connected").contains("No SSH key or password"))
    }

    @Test
    fun `command timeout is reported instead of returned as data`() = runBlocking {
        assertEquals(
            "ERROR: Command timed out after 100ms",
            SshEngine.executeCommand(node, "hang", timeoutMs = 100)
        )
    }

    @Test
    fun `cancelling an interactive login closes the shell and resets connection state`() = runBlocking {
        val connected = CompletableDeferred<Unit>()
        val disconnected = CompletableDeferred<Unit>()
        val task = launch {
            SshEngine.startInteractiveShell(
                node,
                onStateChange = { if (it) connected.complete(Unit) else disconnected.complete(Unit) },
                onOutput = {}
            )
        }
        withTimeout(5_000) { connected.await() }
        task.cancelAndJoin()
        assertTrue("Cancelled shell must report disconnected", disconnected.isCompleted)
    }

    @Test
    fun `credential changes invalidate authenticated sessions`() = runBlocking {
        val first = SshEngine.getSession(node)
        SshEngine.configureCredentials(privateKey, "unused-password", "")
        assertFalse(first.isConnected)
        val second = SshEngine.getSession(node)
        assertNotSame(first, second)
        assertTrue(second.isConnected)
    }

    @Test
    fun `changing the SSH username cannot reuse another users authenticated session`() = runBlocking {
        val first = SshEngine.getSession(node)
        val result = SshEngine.executeCommand(node.copy(sshUser = "wrong-user"), "echo connected")
        assertTrue(result.startsWith("ERROR: SSH login failed for wrong-user@"))
        assertTrue(first.isConnected)
    }

    @Test
    fun `dual routing falls back after the first endpoint is refused`() = runBlocking {
        val fallbackNode = node.copy(tailscaleIp = "127.0.0.2")
        assertEquals("connected", SshEngine.executeCommand(fallbackNode, "echo connected"))
    }

    @Test
    fun `concurrent callers share a single login`() = runBlocking {
        val results = (1..8).map {
            async { SshEngine.executeCommand(node, "echo connected") }
        }.awaitAll()
        assertTrue(results.all { it == "connected" })
        assertEquals(1, sessionsCreated.get())
        assertTrue(SshConnectionManager.recentEvents().any { it.contains("SSH_REUSE_EXISTING_SESSION") })
    }

    @Test
    fun `a rejected login backs off instead of retrying against the server`() = runBlocking {
        val wrongUser = node.copy(sshUser = "wrong-user")
        assertTrue(SshEngine.executeCommand(wrongUser, "echo connected").startsWith("ERROR: SSH login failed"))
        repeat(5) {
            assertTrue(SshEngine.executeCommand(wrongUser, "echo connected").contains("retries paused"))
        }
        assertEquals(1, sessionsCreated.get())
        assertEquals(SshConnectionManager.State.AUTH_LOCKED, SshEngine.connectionStatus(wrongUser)?.state)
    }

    @Test
    fun `a rejected login is not repeated over the fallback route`() = runBlocking {
        val wrongUser = node.copy(sshUser = "wrong-user", tailscaleIp = "127.0.0.1", publicIp = "localhost")
        SshEngine.executeCommand(wrongUser, "echo connected")
        val key = SshConnectionManager.keyFor(wrongUser)
        assertEquals(1, SshConnectionManager.recentEvents().count { it.contains("SSH_CONNECT_FAILED $key ") })
        assertEquals(1, sessionsCreated.get())
    }

    @Test
    fun `a key-only login never sends a password`() = runBlocking {
        SshEngine.executeCommand(node.copy(sshUser = "wrong-user"), "echo connected")
        assertEquals(0, passwordAttempts.get())
    }

    @Test
    fun `a rejected key and password cost at most one password attempt`() = runBlocking {
        SshEngine.configureCredentials(privateKey, "wrong-password", "")
        repeat(3) { SshEngine.executeCommand(node.copy(sshUser = "wrong-user"), "echo connected") }
        assertEquals(1, passwordAttempts.get())
    }

    @Test
    fun `callers holding the same dead session reconnect once between them`() = runBlocking {
        val stale = SshEngine.getSession(node)
        val fresh = SshEngine.getSession(node, replacing = stale)
        val again = SshEngine.getSession(node, replacing = stale)
        assertSame(fresh, again)
        assertFalse(stale.isConnected)
        assertEquals(2, sessionsCreated.get())
    }

    @Test
    fun `a server-side disconnect is replaced by one new login`() = runBlocking {
        val first = SshEngine.getSession(node)
        server.activeSessions.toList().forEach { it.close(false).await(5_000) }
        withTimeout(5_000) { while (first.isConnected) delay(20) }
        val results = (1..4).map {
            async { SshEngine.executeCommand(node, "echo connected") }
        }.awaitAll()
        assertTrue(results.all { it == "connected" })
        assertEquals(2, sessionsCreated.get())
    }

    @Test
    fun `reconnect loops are capped by the login budget`() = runBlocking {
        var session = SshEngine.getSession(node)
        repeat(4) { session = SshEngine.getSession(node, replacing = session) }
        val error = org.junit.Assert.assertThrows(SshConnectionManager.SshBackoffException::class.java) {
            runBlocking { SshEngine.getSession(node, replacing = session) }
        }
        assertTrue(error.message.orEmpty().contains("paused"))
        assertEquals(5, sessionsCreated.get())
    }

    @Test
    fun `100 sequential maintenance actions reuse 1 SSH login and report SSH Reusing Session`() = runBlocking {
        repeat(100) {
            assertEquals("connected", SshEngine.executeCommand(node, "echo connected"))
        }
        assertEquals(1, sessionsCreated.get())
        val status = SshEngine.connectionStatus(node)
        assertEquals(SshConnectionManager.State.CONNECTED, status?.state)
        assertEquals(99, status?.reuseCount)
        assertTrue(SshConnectionManager.poolSummary().statusLabel.startsWith("SSH Reusing Session"))
    }

    @Test
    fun `idle session monitor disconnects sessions after inactivity timeout`() = runBlocking {
        val session = SshEngine.getSession(node)
        assertTrue(session.isConnected)
        assertEquals(1, SshConnectionManager.poolSummary().connectedSessions)

        // Simulate 30 minutes of inactivity advancing past the configured timeout
        val thirtyMinMs = 30 * 60_000L
        val evicted = SshConnectionManager.evictIdleSessions(
            maxIdleMs = thirtyMinMs,
            nowNanos = System.nanoTime() + (thirtyMinMs + 1_000L) * 1_000_000L
        )
        assertEquals(1, evicted)
        assertFalse(session.isConnected)
        assertEquals("SSH Disconnected", SshConnectionManager.poolSummary().statusLabel)
    }

    @Test
    fun `refreshNodeTelemetry does not open out-of-pool sockets when host is throttled in backoff`() = runBlocking {
        var session = SshEngine.getSession(node)
        repeat(4) { session = SshEngine.getSession(node, replacing = session) }
        session.disconnect()
        assertEquals(5, sessionsCreated.get())

        // Host has exhausted its 5-logins/5-min budget; refreshNodeTelemetry must not bypass SshConnectionManager
        val refreshed = FleetDataRepository.refreshNodeTelemetry(node)
        assertEquals(5, sessionsCreated.get())
        assertTrue(refreshed.networkSpeed.vpnStatus.contains("paused", ignoreCase = true))
    }

    @Test
    fun `nextIdleCheckDelayMs computes exact wakeup window for background session eviction`() = runBlocking {
        val session = SshEngine.getSession(node)
        assertTrue(session.isConnected)
        val thirtyMinMs = 30 * 60_000L
        // When 29m 55s have elapsed, nextIdleCheckDelayMs schedules a 5s wakeup instead of 30s
        val delayMs = SshConnectionManager.nextIdleCheckDelayMs(
            maxIdleMs = thirtyMinMs,
            nowNanos = System.nanoTime() + (thirtyMinMs - 5_000L) * 1_000_000L
        )
        assertTrue("Expected wakeup <= 5500ms, got $delayMs", delayMs in 1_000L..5_500L)
    }

    @Test
    fun `evictIdleSessions never disconnects a session with an open shell or active transfer`() = runBlocking {
        val session = SshEngine.getSession(node)
        SshConnectionManager.acquireChannel(node)
        try {
            val thirtyMinMs = 30 * 60_000L
            val evictedWhileActive = SshConnectionManager.evictIdleSessions(
                maxIdleMs = thirtyMinMs,
                nowNanos = System.nanoTime() + (thirtyMinMs + 60_000L) * 1_000_000L
            )
            assertEquals(0, evictedWhileActive)
            assertTrue(session.isConnected)
        } finally {
            SshConnectionManager.releaseChannel(node)
        }

        // Once the active channel is closed, advancing past the idle window evicts the session cleanly
        val thirtyMinMs = 30 * 60_000L
        val evictedAfterRelease = SshConnectionManager.evictIdleSessions(
            maxIdleMs = thirtyMinMs,
            nowNanos = System.nanoTime() + (thirtyMinMs + 60_000L) * 1_000_000L
        )
        assertEquals(1, evictedAfterRelease)
        assertFalse(session.isConnected)
    }

    @Test
    fun `open interactive shell with zero IO is evicted at timeout while active shell traffic prevents eviction`() = runBlocking {
        val session = SshEngine.getSession(node)
        assertTrue(session.isConnected)
        val thirtyMinMs = 30 * 60_000L

        // Simulate shell byte traffic updating recordActivity 5 minutes before the 30-minute check
        SshConnectionManager.recordActivity(node)
        val notEvictedWhenActive = SshConnectionManager.evictIdleSessions(
            maxIdleMs = thirtyMinMs,
            nowNanos = System.nanoTime() + (thirtyMinMs - 5 * 60_000L) * 1_000_000L
        )
        assertEquals(0, notEvictedWhenActive)
        assertTrue(session.isConnected)

        // When 30 minutes pass with zero shell/log I/O and no active SFTP transfer, the session is evicted
        val evictedWhenSilent = SshConnectionManager.evictIdleSessions(
            maxIdleMs = thirtyMinMs,
            nowNanos = System.nanoTime() + (thirtyMinMs + 1_000L) * 1_000_000L
        )
        assertEquals(1, evictedWhenSilent)
        assertFalse(session.isConnected)
    }

    @Test
    fun `RealNetworkProbeEngine probeBestRoute skips raw TCP sockets when host is in anti-lockout backoff`() = runBlocking {
        var session = SshEngine.getSession(node)
        repeat(4) { session = SshEngine.getSession(node, replacing = session) }
        session.disconnect()
        assertEquals(5, sessionsCreated.get())

        // Trigger the 6th acquire attempt so the slot enters anti-lockout backoff
        try {
            SshEngine.getSession(node)
        } catch (_: Exception) {}
        assertTrue(SshConnectionManager.isHostInBackoff(node))

        val (reachable, rttMs, detail) = RealNetworkProbeEngine.probeBestRoute(node, timeoutMs = 500)
        assertFalse(reachable)
        assertEquals(-1L, rttMs)
        assertTrue(detail.contains("backoff", ignoreCase = true))
    }

    @Test
    fun `writeFile generates unique staging file and cleans up orphan after mid-write connection drop`() = runBlocking {
        // First write kills the SSH connection mid-write during sudo -n cp
        killOnNextSudoCp = true
        val firstWriteOk = SshEngine.writeFile(node, "/etc/xray/config.json", "{\"inbounds\":[]}")
        assertFalse("First write must return false when connection drops mid-write", firstWriteOk)
        assertEquals("Orphaned staging file exists immediately after mid-write connection drop", 1, stagedTempFiles.size)
        val firstStagingPath = stagedTempFiles.single()
        assertTrue(firstStagingPath.startsWith("/tmp/.od_stage_"))

        // Mark the orphaned file as older than 10 minutes (-mmin +10) so the age-based find sweep removes it
        agedOrphanFiles.add(firstStagingPath)

        // Second write uses a fresh unique staging path, succeeds, and sweeps the aged (>10m) orphan in finally
        val secondWriteOk = SshEngine.writeFile(node, "/etc/xray/config.json", "{\"inbounds\":[1]}")
        assertTrue("Second write must succeed on reconnect", secondWriteOk)
        val stageCommands = commands.filter { it.contains("base64 -d > '/tmp/.od_stage_") }
        assertEquals(2, stageCommands.size)
        org.junit.Assert.assertNotEquals("Each writeFile call must generate a unique staging path", stageCommands[0], stageCommands[1])
        assertTrue("Later writeFile call must sweep aged (>10m) /tmp/.od_stage_* orphans in finally", stagedTempFiles.isEmpty())
    }

    @Test
    fun `two concurrent writeFile calls to the same node both succeed without removing each other staging file`() = runBlocking {
        val bothStagedLatch = java.util.concurrent.CountDownLatch(2)
        val firstCleanupDoneLatch = java.util.concurrent.CountDownLatch(1)
        val firstCleanedPath = java.util.concurrent.atomic.AtomicReference<String?>(null)

        onStagingCreated = { _ ->
            bothStagedLatch.countDown()
        }
        beforeSudoCp = { path ->
            // Ensure both concurrent writes have staged their files in /tmp before either proceeds to sudo cp + cleanup
            bothStagedLatch.await(3, java.util.concurrent.TimeUnit.SECONDS)
            // Make the second writer wait until the first writer has already executed its finally rm/find cleanup
            if (firstCleanedPath.compareAndSet(null, path)) {
                // First writer proceeds immediately to sudo cp and finally cleanup
            } else {
                firstCleanupDoneLatch.await(3, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
        afterRmCleanup = { _ ->
            firstCleanupDoneLatch.countDown()
        }

        val writeA = async(Dispatchers.IO) { SshEngine.writeFile(node, "/etc/xray/a.json", "{\"a\":1}") }
        val writeB = async(Dispatchers.IO) { SshEngine.writeFile(node, "/etc/xray/b.json", "{\"b\":2}") }

        assertTrue("Concurrent write A must succeed", writeA.await())
        assertTrue("Concurrent write B must succeed without its staging file being deleted by write A", writeB.await())
        assertTrue("Both staging files must be cleaned up after both writes finish", stagedTempFiles.isEmpty())
    }

    @Test
    fun `disconnectConnectedSessions closes live sessions on demand while preserving anti-lockout login budget`() = runBlocking {
        repeat(20) {
            val s = SshEngine.getSession(node)
            assertTrue(s.isConnected)
            assertEquals(1, SshConnectionManager.disconnectConnectedSessions("test_manual_disconnect"))
            assertFalse(s.isConnected)
        }
        assertEquals(20, sessionsCreated.get())

        // These logins worked, so the strict limit of 5 leaves them out. The high one still ends a loop
        val error = org.junit.Assert.assertThrows(SshConnectionManager.SshBackoffException::class.java) {
            runBlocking { SshEngine.getSession(node) }
        }
        assertTrue(error.message.orEmpty().contains("paused"))
        assertEquals(20, sessionsCreated.get())
    }

    @Test
    fun `leaving the app again and again does not use up the logins`() = runBlocking {
        repeat(8) {
            assertEquals("connected", SshEngine.executeCommand(node, "echo connected"))
            assertEquals(1, SshConnectionManager.disconnectIdleBackgroundSessions())
        }
        assertEquals(8, sessionsCreated.get())
    }

    @Test
    fun `a session on which a transfer runs survives the report of a slow channel`() = runBlocking {
        val session = SshEngine.getSession(node)
        SshConnectionManager.acquireChannel(node)
        SshConnectionManager.recordActivity(node)
        try {
            assertTrue("same session", SshEngine.getSession(node, replacing = session) === session)
            assertEquals(1, sessionsCreated.get())
        } finally {
            SshConnectionManager.releaseChannel(node)
        }
        assertFalse("nobody else needs it now", SshEngine.getSession(node, replacing = session) === session)
        assertEquals(2, sessionsCreated.get())
    }

    @Test
    fun `a pause of the app itself keeps the last known state of the server`() = runBlocking {
        var session = SshEngine.getSession(node)
        repeat(4) { session = SshEngine.getSession(node, replacing = session) }
        session.disconnect()
        assertEquals("online", FleetDataRepository.refreshNodeTelemetry(node.copy(status = "online")).status)
        assertEquals("offline", FleetDataRepository.refreshNodeTelemetry(node.copy(status = "offline")).status)
    }

    @Test
    fun `writeFileResult returns a sanitized failure reason per call and Success on the next write`() = runBlocking {
        killOnNextSudoCp = true
        val failed = SftpClient.writeFileResult(node, "/etc/xray/config.json", "{\"inbounds\":[]}")
        assertFalse(failed.isSuccess)
        org.junit.Assert.assertNotNull(failed.errorOrNull)
        assertFalse(failed.errorOrNull.orEmpty().contains(privateKey))

        agedOrphanFiles.addAll(stagedTempFiles)
        val succeeded = SftpClient.writeFileResult(node, "/etc/xray/config.json", "{\"inbounds\":[1]}")
        assertTrue(succeeded.isSuccess)
        org.junit.Assert.assertNull(succeeded.errorOrNull)
    }

    @Test
    fun `disconnectNode closes an active interactive shell and resets session state`() = runBlocking {
        val connected = CompletableDeferred<Unit>()
        val disconnected = CompletableDeferred<Unit>()
        val shellJob = launch {
            SshEngine.startInteractiveShell(
                node = node,
                onStateChange = { if (it) connected.complete(Unit) else disconnected.complete(Unit) },
                onOutput = {}
            )
        }
        withTimeout(5_000) { connected.await() }
        assertTrue(SshConnectionManager.disconnectNode(node, "test_shell_disconnect"))
        withTimeout(5_000) { disconnected.await() }
        shellJob.cancelAndJoin()
        assertEquals("SSH Disconnected", SshConnectionManager.poolSummary().statusLabel)
    }

    @Test
    fun `onTransportHandOff drops idle pooled sockets when switching WiFi to 5G while protecting active channels`() = runBlocking {
        // Earlier tests in this JVM may have registered a transport; start from a clean baseline
        SshConnectionManager.resetForTests()
        val session = SshEngine.getSession(node)
        assertTrue(session.isConnected)
        // Baseline transport registration does not drop the session
        assertEquals(0, SshConnectionManager.onTransportHandOff("Wi-Fi", isVpnActive = true))
        assertTrue(session.isConnected)

        // Switching from Wi-Fi to 5G drops the idle pooled socket so the next command opens a clean route
        assertEquals(1, SshConnectionManager.onTransportHandOff("Cellular", isVpnActive = true))
        assertFalse(session.isConnected)
    }

    @Test
    fun `evictIdleSessions evicts sessions across deep Doze using wall clock epoch time even when nanoTime freezes`() = runBlocking {
        val session = SshEngine.getSession(node)
        assertTrue(session.isConnected)
        val frozenNanos = System.nanoTime()
        val thirtyMinMs = 30 * 60_000L

        // Simulate Android deep Doze: nanoTime has barely advanced (+1s), but wall-clock epochMs advanced by 31 minutes
        val evicted = SshConnectionManager.evictIdleSessions(
            maxIdleMs = thirtyMinMs,
            nowNanos = frozenNanos + 1_000_000_000L,
            nowEpochMs = System.currentTimeMillis() + thirtyMinMs + 60_000L
        )
        assertEquals(1, evicted)
        assertFalse(session.isConnected)
    }

    @Test
    fun `active interactive PTY shell holds acquirePtyShell for its full lifetime and survives idle eviction and transport handoff`() = runBlocking {
        val connected = CompletableDeferred<Unit>()
        val disconnected = CompletableDeferred<Unit>()
        val shellJob = launch {
            SshEngine.startInteractiveShell(
                node = node,
                onStateChange = { if (it) connected.complete(Unit) else disconnected.complete(Unit) },
                onOutput = {}
            )
        }
        withTimeout(5_000) { connected.await() }
        assertTrue("Active PTY shell must hold acquirePtyShell", SshConnectionManager.hasActivePtyShell(node))

        // 1. Idle eviction must NOT disconnect an open interactive PTY shell even after 60 minutes
        val sixtyMinMs = 60 * 60_000L
        val evicted = SshConnectionManager.evictIdleSessions(
            maxIdleMs = 1_000L,
            nowNanos = System.nanoTime() + sixtyMinMs * 1_000_000L,
            nowEpochMs = System.currentTimeMillis() + sixtyMinMs
        )
        assertEquals(0, evicted)
        assertTrue(SshConnectionManager.hasActivePtyShell(node))

        // 2. Transport handoff must NOT drop the active PTY slot out from under the shell and must log PTY_NETWORK_CHANGE
        SshConnectionManager.onTransportHandOff("Wi-Fi", isVpnActive = true)
        val dropped = SshConnectionManager.onTransportHandOff("Cellular", isVpnActive = true)
        assertEquals(0, dropped)
        assertTrue(SshConnectionManager.recentEvents().any { it.contains("PTY_NETWORK_CHANGE") })

        // 3. Disconnect on a DIFFERENT server must NOT close our active PTY shell
        val otherNode = node.copy(hostname = "other-node")
        assertFalse(SshConnectionManager.disconnectNode(otherNode, "other_node_disconnect"))
        assertFalse(disconnected.isCompleted)

        // 4.Foreground wakeup triggers immediate PTY_HEARTBEAT verification
        SshEngine.onAppForegrounded()
        withTimeout(3_000) {
            while (SshConnectionManager.recentEvents().none { it.contains("PTY_HEARTBEAT") && it.contains("status=ok") }) {
                delay(25)
            }
        }

        shellJob.cancelAndJoin()
        withTimeout(5_000) { disconnected.await() }
        assertFalse("acquirePtyShell must be released when shell exits", SshConnectionManager.hasActivePtyShell(node))
    }

    @Test
    fun `interactive PTY shell automatically reconnects and logs PTY_RECONNECT and PTY_RECOVERED after unexpected transport drop`() = runBlocking {
        val firstConnected = CompletableDeferred<Unit>()
        val reconnectingSeen = CompletableDeferred<String>()
        val recoveredSeen = CompletableDeferred<Unit>()
        val outputBuffer = StringBuilder()

        val shellJob = launch {
            SshEngine.startInteractiveShell(
                node = node,
                autoReconnect = true,
                onStatusChange = { status, reconnecting ->
                    if (reconnecting && !reconnectingSeen.isCompleted) {
                        reconnectingSeen.complete(status)
                    } else if (!reconnecting && status == "SSH Connected" && reconnectingSeen.isCompleted && !recoveredSeen.isCompleted) {
                        recoveredSeen.complete(Unit)
                    }
                },
                onStateChange = { if (it && !firstConnected.isCompleted) firstConnected.complete(Unit) },
                onOutput = { chunk ->
                    synchronized(outputBuffer) { outputBuffer.append(chunk) }
                }
            )
        }

        withTimeout(5_000) { firstConnected.await() }
        assertTrue(SshConnectionManager.recentEvents().any { it.contains("PTY_CREATE") })
        assertTrue(SshConnectionManager.recentEvents().any { it.contains("PTY_CONNECTED") })

        // Simulate abrupt server-side / NAT socket drop while PTY shell is open
        server.activeSessions.toList().forEach { it.close(true) }

        val reconnectStatus = withTimeout(5_000) { reconnectingSeen.await() }
        assertTrue("Expected Connection Lost / Reconnecting status, got $reconnectStatus", reconnectStatus.contains("Reconnecting", ignoreCase = true))

        withTimeout(8_000) { recoveredSeen.await() }
        delay(100)
        val events = SshConnectionManager.recentEvents()
        assertTrue(events.any { it.contains("PTY_DISCONNECTED") })
        assertTrue(events.any { it.contains("PTY_RECONNECT") })
        assertTrue(events.any { it.contains("PTY_RECOVERED") })
        val allOut = synchronized(outputBuffer) { outputBuffer.toString() }
        assertTrue(allOut.contains("Connection Lost"))
        assertTrue(allOut.contains("Reconnected to ${node.hostname}"))

        shellJob.cancelAndJoin()
    }

    @Test
    fun `a shell lost without a network waits for it and then logs in once`() = runBlocking {
        val online = MutableStateFlow(true)
        val statuses = CopyOnWriteArrayList<String>()
        suspend fun awaitStatus(status: String, times: Int = 1) = withTimeout(8_000) {
            while (statuses.count { it == status } < times) delay(25)
        }
        val wasInForeground = SshEngine.isAppInForeground
        SshInteractiveShellController.networkOf = { online }
        SshEngine.isAppInForeground = true
        try {
            val shellJob = launch {
                SshEngine.startInteractiveShell(node = node, onStatusChange = { status, _ -> statuses.add(status) }, onOutput = {})
            }
            awaitStatus("SSH Connected")
            online.value = false
            server.activeSessions.toList().forEach { it.close(true) }
            awaitStatus(SshInteractiveShellController.WAITING_FOR_NETWORK)
            delay(1_500)
            assertEquals("no login while there is no network", 1, sessionsCreated.get())
            online.value = true
            awaitStatus("SSH Connected", times = 2)
            assertEquals(2, sessionsCreated.get())
            shellJob.cancelAndJoin()
        } finally {
            SshInteractiveShellController.networkOf = PhoneNetwork::isOnline
            SshEngine.isAppInForeground = wasInForeground
        }
    }

    private class TestCommand(
        private val command: String,
        private val truncateDownload: Boolean,
        private val stagedTempFiles: MutableSet<String>,
        private val agedOrphanFiles: MutableSet<String>,
        private val onStagingCreated: (String) -> Unit,
        private val beforeSudoCp: (String) -> Unit,
        private val afterRmCleanup: (String) -> Unit,
        private val shouldKillOnSudoCp: () -> Boolean
    ) : Command {
        private lateinit var output: OutputStream
        private lateinit var error: OutputStream
        private lateinit var callback: ExitCallback
        private var worker: Thread? = null

        override fun setInputStream(input: InputStream) = Unit
        override fun setOutputStream(output: OutputStream) { this.output = output }
        override fun setErrorStream(error: OutputStream) { this.error = error }
        override fun setExitCallback(callback: ExitCallback) { this.callback = callback }

        override fun start(channel: ChannelSession, env: Environment) {
            worker = Thread {
                when {
                    command == "shell" -> {
                        output.write("ready\n".toByteArray())
                        output.flush()
                    }
                    command.contains("dd if=/dev/zero") -> {
                        val buffer = ByteArray(50_000)
                        val count = if (truncateDownload) 100 else 2_000
                        try {
                            repeat(count) { output.write(buffer) }
                            output.flush()
                        } catch (_: Exception) {}
                        callback.onExit(0)
                    }
                    command.contains("cat > /dev/null") -> {
                        callback.onExit(0)
                    }
                    command.contains("hang") -> {
                        try { Thread.sleep(5_000) } catch (_: InterruptedException) {}
                        callback.onExit(0)
                    }
                    command.contains("base64 -d > '/tmp/.od_stage_") -> {
                        val path = Regex("'(/tmp/\\.od_stage_[^']+)'").find(command)?.groupValues?.get(1)
                        if (path != null) {
                            stagedTempFiles.add(path)
                            onStagingCreated(path)
                        }
                        callback.onExit(0)
                    }
                    Regex("sudo -n cp (-- )?'/tmp/\\.od_stage_").containsMatchIn(command) -> {
                        val path = Regex("sudo -n cp (?:-- )?'(/tmp/\\.od_stage_[^']+)'").find(command)?.groupValues?.get(1)
                        if (path != null) beforeSudoCp(path)
                        if (shouldKillOnSudoCp()) {
                            try { channel.session.close(true) } catch (_: Exception) {}
                        } else if (path == null || !stagedTempFiles.contains(path)) {
                            // Fail if another concurrent write's cleanup deleted our in-flight staging file!
                            error.write("cp: cannot stat staging file\n".toByteArray())
                            error.flush()
                            callback.onExit(1)
                        } else {
                            // A real shell runs the echo of the command
                            output.write("od_copy_done\n".toByteArray())
                            output.flush()
                            callback.onExit(0)
                        }
                    }
                    command.contains("rm -f ") && command.contains("/tmp/.od_stage_") -> {
                        val path = Regex("rm -f '(/tmp/\\.od_stage_[^']+)'").find(command)?.groupValues?.get(1)
                        if (path != null) {
                            stagedTempFiles.remove(path)
                            agedOrphanFiles.remove(path)
                        }
                        // Age-based sweep (-mmin +10) only deletes orphans older than 10 minutes, never active in-flight files
                        if (command.contains("-mmin +10 -delete")) {
                            stagedTempFiles.removeAll(agedOrphanFiles)
                            agedOrphanFiles.clear()
                        }
                        if (path != null) afterRmCleanup(path)
                        callback.onExit(0)
                    }
                    command.contains("fail") -> {
                        output.write("12345\n".toByteArray())
                        output.flush()
                        callback.onExit(7)
                    }
                    else -> {
                        output.write("connected\n".toByteArray())
                        output.flush()
                        callback.onExit(0)
                    }
                }
            }.apply { isDaemon = true; start() }
        }

        override fun destroy(channel: ChannelSession) {
            worker?.interrupt()
        }
    }
}
