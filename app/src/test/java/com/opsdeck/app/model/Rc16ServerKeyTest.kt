package com.opsdeck.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 1.1.0-rc.16: a known server has to show its key at a new address too. */
@RunWith(RobolectricTestRunner::class)
class Rc16ServerKeyTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val key = blob(KeyPair.ED25519)
    private val otherKey = blob(KeyPair.ED25519)
    private val rsaKey = blob(KeyPair.RSA)

    private fun blob(type: Int): ByteArray {
        SshCredentials("", "", "").createClient()
        val pair = if (type == KeyPair.RSA) KeyPair.genKeyPair(JSch(), type, 2048) else KeyPair.genKeyPair(JSch(), type)
        return pair.publicKeyBlob.also { pair.dispose() }
    }

    private fun line(host: String, key: ByteArray) = HostKey(host, key).let { "${it.host} ${it.type} ${it.key}" }

    private class Try(val repo: TofuHostKeyRepository, val pinned: MutableList<String>, val loggedIn: MutableList<String>)

    private fun connect(known: List<String>, previous: String?, strict: Boolean = false): Try {
        val pinned = mutableListOf<String>()
        val loggedIn = mutableListOf<String>()
        val repo = TofuHostKeyRepository(JSch(), known, strict) { pinned += it }
        repo.server = SshKnownServer(previous) { loggedIn += it }
        return Try(repo, pinned, loggedIn)
    }

    @Before
    fun reset() {
        AppContainer.get(ctx).securityPreferences.sshServerAddresses.forget(FleetNode(hostname = "alpha"))
        AppContainer.get(ctx).securityPreferences.sshServerAddresses.forget(FleetNode(hostname = "beta"))
    }

    @Test
    fun `a new address is trusted only with the key of the same server`() {
        val known = listOf(line("192.0.2.1", key))
        val same = connect(known, "192.0.2.1")
        assertEquals(HostKeyRepository.OK, same.repo.check("192.0.2.2", key))
        assertEquals(listOf(line("192.0.2.2", key)), same.pinned)
        same.repo.onLoggedIn()
        assertEquals(listOf("192.0.2.2"), same.loggedIn)

        for (wrong in listOf(otherKey, rsaKey)) {
            val other = connect(known, "192.0.2.1")
            assertEquals(HostKeyRepository.CHANGED, other.repo.check("192.0.2.2", wrong))
            assertTrue(other.pinned.isEmpty())
            other.repo.onLoggedIn()
            assertTrue("a refused address is not one of the server", other.loggedIn.isEmpty())
            val session = JSch().apply { hostKeyRepository = other.repo }.getSession("root", "192.0.2.2", 22)
            val reason = SshJsch.failureReason(session, IllegalStateException("HostKey has been changed: 192.0.2.2"))
            assertTrue(reason, "remove the key of 192.0.2.1 in Settings > SSH sign-in" in reason)
        }
    }

    @Test
    fun `without a saved key of the old address the first use counts as before`() {
        assertEquals(HostKeyRepository.OK, connect(emptyList(), "192.0.2.1").repo.check("192.0.2.2", otherKey))
        assertEquals(HostKeyRepository.OK, connect(listOf(line("192.0.2.1", key)), null).repo.check("192.0.2.2", otherKey))
        // An address with a key of its own is only compared with that one
        val both = listOf(line("192.0.2.1", key), line("192.0.2.2", otherKey))
        assertEquals(HostKeyRepository.OK, connect(both, "192.0.2.1").repo.check("192.0.2.2", otherKey))
        assertEquals(HostKeyRepository.CHANGED, connect(both, "192.0.2.1").repo.check("192.0.2.2", key))
        assertEquals("only known hosts", HostKeyRepository.NOT_INCLUDED, connect(listOf(line("192.0.2.1", key)), "192.0.2.1", strict = true).repo.check("192.0.2.2", key))
    }

    @Test
    fun `the server is asked for the type of key that is saved`() {
        val repo = connect(listOf(line("[192.0.2.1]:2222", rsaKey)), "[192.0.2.1]:2222").repo
        assertEquals(listOf("ssh-rsa"), repo.getHostKey("[192.0.2.2]:2222", null).map { it.type })
        assertTrue(connect(listOf(line("192.0.2.1", rsaKey)), null).repo.getHostKey("192.0.2.2", null).isEmpty())
    }

    @Test
    fun `each network and port of a server is kept apart, and follows a rename`() {
        val node = FleetNode(hostname = "Alpha", publicIp = "192.0.2.1", tailscaleIp = "100.64.0.5")
        val addresses = AppContainer.get(ctx).securityPreferences.sshServerAddresses
        val publicSlots = SshServerAddresses.slotsOf(node, "192.0.2.1", 22)
        addresses.remember(publicSlots, "192.0.2.1")
        assertEquals("a new address is the same way to the server", publicSlots, SshServerAddresses.slotsOf(node.copy(publicIp = "192.0.2.2"), "192.0.2.2", 22))
        assertNull(addresses.previous(SshServerAddresses.slotsOf(node, "100.64.0.5", 22)))
        assertNull(addresses.previous(SshServerAddresses.slotsOf(node, "192.0.2.1", 2222)))

        NodeData.rename(ctx, "alpha", "beta")
        assertNull(addresses.previous(publicSlots))
        val renamed = SshServerAddresses.slotsOf(node.copy(hostname = "beta"), "192.0.2.1", 22)
        assertEquals("192.0.2.1", addresses.previous(renamed))
        FleetDataRepository.removeCustomNode(ctx, "beta")
        assertNull("a server added later under this name is another one", addresses.previous(renamed))
    }
}
