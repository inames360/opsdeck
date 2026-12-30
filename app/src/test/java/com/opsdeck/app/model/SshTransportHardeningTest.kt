package com.opsdeck.app.model

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.KeyPair
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.SocketException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SshTransportHardeningTest {

    private fun keyBlob(type: Int): ByteArray {
        // Initialize BouncyCastle EdDSA config in JSch
        SshCredentials("", "", "").createClient()
        val kp = if (type == KeyPair.RSA) KeyPair.genKeyPair(JSch(), type, 2048) else KeyPair.genKeyPair(JSch(), type)
        return kp.publicKeyBlob.also { kp.dispose() }
    }

    private fun knownHostsLine(host: String, blob: ByteArray): String {
        val hostKey = HostKey(host, blob)
        return "${hostKey.host} ${hostKey.type} ${hostKey.key}"
    }

    @Test
    fun `isDeadSessionError ignores local IO errors but detects transport failures`() {
        assertFalse(SshEngine.isDeadSessionError(FileNotFoundException("/sdcard/Download/x (Permission denied)")))
        assertFalse(SshEngine.isDeadSessionError(IOException("No space left on device")))
        assertFalse(SshEngine.isDeadSessionError(IllegalStateException("File exceeds 1 MB text editor limit — use Download instead")))
        assertFalse(SshEngine.isDeadSessionError(RuntimeException("SFTP download timed out for /var/log/syslog")))

        assertTrue(SshEngine.isDeadSessionError(JSchException("session is down")))
        assertTrue(SshEngine.isDeadSessionError(SocketException("Connection reset")))
        assertTrue(SshEngine.isDeadSessionError(EOFException()))
        assertTrue(SshEngine.isDeadSessionError(IOException("Broken pipe")))
        assertTrue(SshEngine.isDeadSessionError(JSchException("Packet corrupt")))
        assertTrue(SshEngine.isDeadSessionError(RuntimeException("wrapped", JSchException("session is down"))))
    }

    @Test
    fun `TOFU rejects a pinned host presenting a key of a different type`() {
        val ed25519 = keyBlob(KeyPair.ED25519)
        val rsa = keyBlob(KeyPair.RSA)
        val pinned = mutableListOf<String>()
        val repo = TofuHostKeyRepository(
            jsch = JSch(),
            knownHostsLines = listOf(knownHostsLine("[10.0.0.1]:2222", ed25519)),
            strictChecking = false,
            onTrustNewHost = { pinned.add(it) }
        )

        // JSch's KnownHosts reports a different key TYPE as NOT_INCLUDED; it must not be silently re-pinned
        assertEquals(HostKeyRepository.CHANGED, repo.check("[10.0.0.1]:2222", rsa))
        assertTrue(pinned.isEmpty())
        assertEquals(HostKeyRepository.OK, repo.check("[10.0.0.1]:2222", ed25519))

        // Port 22 of the same address can be another server, so its key does not speak for this port, and the other way round
        val other = TofuHostKeyRepository(JSch(), listOf(knownHostsLine("10.0.0.1", ed25519)), strictChecking = false)
        assertEquals(HostKeyRepository.OK, other.check("[10.0.0.1]:2222", rsa))
        assertEquals(HostKeyRepository.CHANGED, other.check("[10.0.0.1]:2222", keyBlob(KeyPair.RSA)))
        assertEquals(HostKeyRepository.CHANGED, other.check("10.0.0.1", rsa))
        val strict = TofuHostKeyRepository(JSch(), listOf(knownHostsLine("10.0.0.1", ed25519)), strictChecking = true)
        assertEquals(HostKeyRepository.NOT_INCLUDED, strict.check("[10.0.0.1]:2222", rsa))

        // A genuinely unseen host is still trusted on first use
        assertEquals(HostKeyRepository.OK, repo.check("[10.0.0.9]:2222", rsa))
        assertEquals(1, pinned.size)
    }

    @Test
    fun `SFTP transfer budget scales with payload size and is capped`() {
        assertEquals(10_000L, RemoteFiles.transferTimeoutMs(0))
        assertEquals(13_000L, RemoteFiles.transferTimeoutMs(100_000))
        assertEquals(42_000L, RemoteFiles.transferTimeoutMs(1_048_576))
        assertEquals(10_000L + 3_200_000L, RemoteFiles.transferTimeoutMs(100L * 1_048_576))
        assertEquals(7_200_000L, RemoteFiles.transferTimeoutMs(10L * 1_073_741_824))
    }

    @Test
    fun `timeout unblocks a read stuck on a silent stream via the cancel watchdog`() = runBlocking {
        val writer = PipedOutputStream()
        val reader = PipedInputStream(writer)
        var cleanups = 0
        val started = System.nanoTime()
        val result = withTimeoutOrNull(200) {
            SshStreamExecutor.runWithCancelCleanup(onCancel = {
                cleanups++
                writer.close()
            }) {
                async(Dispatchers.IO) { reader.read() }.await()
            }
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertNull(result)
        assertEquals(1, cleanups)
        assertTrue("blocked read must end promptly after timeout, took ${elapsedMs}ms", elapsedMs < 3_000)
    }

    @Test
    fun `successful completion does not run the cancel cleanup`() = runBlocking {
        var cleanups = 0
        val value = SshStreamExecutor.runWithCancelCleanup(onCancel = { cleanups++ }) { 42 }
        assertEquals(42, value)
        assertEquals(0, cleanups)

        val failure = runCatching {
            SshStreamExecutor.runWithCancelCleanup<Int>(onCancel = { cleanups++ }) { throw IOException("sftp: permission denied") }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("a genuine failure leaves cleanup to the caller", 0, cleanups)
    }
}
