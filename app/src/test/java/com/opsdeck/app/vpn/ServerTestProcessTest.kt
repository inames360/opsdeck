package com.opsdeck.app.vpn

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.AppProcess
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Server tests run in a process of their own, so they cannot change the DNS or the log of a running VPN. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerTestProcessTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val name = ComponentName(app, ServerTestService::class.java)

    /** Stands in for Android. [binder] is what the service returns, null when its process does not start. */
    private inner class Phone(private val accepts: Boolean = true, private val binder: () -> IBinder?) : ContextWrapper(app) {
        val starts = AtomicInteger()
        val stops = AtomicInteger()
        var connection: ServiceConnection? = null

        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            starts.incrementAndGet()
            connection = conn
            if (accepts) binder()?.let { found -> thread { conn.onServiceConnected(name, found) } }
            return accepts
        }

        override fun unbindService(conn: ServiceConnection) {
            stops.incrementAndGet()
        }
    }

    private class DeadBinder : android.os.Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = throw DeadObjectException()
    }

    @After
    fun tearDown() {
        XrayCoreBridge.serverTests = null
        XrayCoreBridge.ownProcessTest = libv2ray.Libv2ray::measureOutboundDelay
        XrayCoreBridge.coreStarterOverride = null
        XrayCoreBridge.stop()
        BlockedSiteLog.resetForTests()
    }

    @Test
    fun `the service has its own process and is closed to other apps`() {
        val info = app.packageManager.getServiceInfo(name, 0)
        assertEquals("${app.packageName}:servertest", info.processName)
        assertFalse(info.exported)
        assertTrue("the tests run as the app itself", AppProcess.isMain(app))
    }

    @Test
    fun `configuration and address arrive and the delay and the reason come back`() {
        val seen = mutableListOf<String>()
        val client = ServerTestClient(Phone { ServerTestBinder { config, url -> seen += "$config $url"; if (url == "bad") error("EOF") else 42L } })
        assertEquals(42L, client.measure("{}", "https://example.com/"))
        assertEquals("EOF", assertThrows(IOException::class.java) { client.measure("{}", "bad") }.message)
        assertEquals(listOf("{} https://example.com/", "{} bad"), seen)
    }

    @Test
    fun `one process serves all tests and ends when none follows`() {
        val phone = Phone { ServerTestBinder { _, _ -> 1L } }
        val client = ServerTestClient(phone, idleMs = 20_000L)
        List(12) { thread { client.measure("{}", "u") } }.forEach { it.join() }
        assertEquals(1, phone.starts.get())
        shadowOf(Looper.getMainLooper()).idleFor(19, TimeUnit.SECONDS)
        assertEquals(0, phone.stops.get())
        client.measure("{}", "u")
        shadowOf(Looper.getMainLooper()).idleFor(19, TimeUnit.SECONDS)
        assertEquals("the wait starts again", 0, phone.stops.get())
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals(1, phone.stops.get())
        client.measure("{}", "u")
        assertEquals(2, phone.starts.get())
    }

    @Test
    fun `a process that Android ended is started again, once`() {
        val binders = ArrayDeque(listOf(DeadBinder(), ServerTestBinder { _, _ -> 7L }))
        assertEquals(7L, ServerTestClient(Phone { binders.removeFirst() }).measure("{}", "u"))

        // The test itself may end the process. It must not run in the process of the VPN then
        var isRunHere = false
        XrayCoreBridge.ownProcessTest = { _, _ -> isRunHere = true; 1L }
        val phone = Phone { DeadBinder() }
        XrayCoreBridge.serverTests = ServerTestClient(phone)
        assertThrows(IOException::class.java) { XrayCoreBridge.testServer("{}", "u") }
        assertEquals(2, phone.starts.get())
        assertEquals("nothing stays connected", 2, phone.stops.get())
        assertFalse(isRunHere)
    }

    @Test
    fun `a test that ended the process runs nowhere else, also when Android does not start the process again`() {
        var isRunHere = false
        XrayCoreBridge.ownProcessTest = { _, _ -> isRunHere = true; 1L }
        val binders = ArrayDeque<IBinder?>(listOf(DeadBinder(), null))
        XrayCoreBridge.serverTests = ServerTestClient(Phone { binders.removeFirst() }, connectTimeoutMs = 100L)
        assertThrows(IOException::class.java) { XrayCoreBridge.testServer("{}", "u") }
        // The same server with the second test address
        assertThrows(ServerTestClient.Unavailable::class.java) { XrayCoreBridge.testServer("{}", "u2") }
        assertFalse(isRunHere)
    }

    @Test
    fun `a slow start is tried twice before the tests, and not again for a while`() {
        val phone = Phone { null }
        val client = ServerTestClient(phone, connectTimeoutMs = 100L)
        client.prepare()
        assertEquals(2, phone.starts.get())
        client.prepare()
        assertEquals(2, phone.starts.get())

        val binders = ArrayDeque<IBinder?>(listOf(null, ServerTestBinder { _, _ -> 5L }))
        val slow = Phone { binders.removeFirst() }
        val second = ServerTestClient(slow, connectTimeoutMs = 100L)
        second.prepare()
        assertEquals(5L, second.measure("{}", "u"))
        assertEquals("the test uses the process that was prepared", 2, slow.starts.get())
        shadowOf(Looper.getMainLooper()).idleFor(21, TimeUnit.SECONDS)
        assertEquals("nothing stays connected", 2, slow.stops.get())
    }

    @Test
    fun `a phone that does not start the process still gets its tests`() {
        listOf(Phone(accepts = false) { null }, Phone { null }).forEach { phone ->
            XrayCoreBridge.serverTests = ServerTestClient(phone, connectTimeoutMs = 100L)
            XrayCoreBridge.ownProcessTest = { _, _ -> 9L }
            assertEquals(9L, XrayCoreBridge.testServer("{}", "u"))
            assertEquals(9L, XrayCoreBridge.testServer("{}", "u"))
            assertEquals("not tried again for each server", 1, phone.starts.get())
            assertEquals(1, phone.stops.get())
        }
        assertEquals("no VPN was running", BlockedSiteLog.Counting.ON, BlockedSiteLog.counting.value)
    }

    @Test
    fun `no second core ever starts beside the VPN, and the servers can still be told apart`() {
        var isRunHere = false
        XrayCoreBridge.ownProcessTest = { _, _ -> isRunHere = true; 9L }
        XrayCoreBridge.coreStarterOverride = { _, _, _ -> Result.success {} }
        assertTrue(XrayCoreBridge.start("{}", 0).isSuccess)
        val phone = Phone { null }
        XrayCoreBridge.serverTests = ServerTestClient(phone, connectTimeoutMs = 100L)
        java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")).use { listening ->
            val closedPort = java.net.ServerSocket(0).use { it.localPort }
            fun server(id: String, port: Int) = VpnProfile(id = id, name = id, vlessUri = "vless://11111111-2222-3333-4444-555555555555@127.0.0.1:$port?security=tls&type=ws")
            val measured = kotlinx.coroutines.runBlocking {
                VpnServerSwitchEngine.probeProfilesRealDelay(listOf(server("up", listening.localPort), server("down", closedPort)))
            }
            assertTrue("$measured", measured.getValue("up") in 1L..2_500L)
            assertEquals(VpnServerSwitchEngine.DELAY_UNREACHABLE, measured.getValue("down"))
        }
        assertFalse(isRunHere)
        assertEquals("two tries for the whole group", 2, phone.starts.get())
        assertEquals("the output of the VPN is untouched", BlockedSiteLog.Counting.ON, BlockedSiteLog.counting.value)
    }

    @Test
    fun `the test process sets up nothing of the app`() {
        try {
            org.robolectric.shadows.ShadowApplication.setProcessName("${app.packageName}:servertest")
            assertFalse(AppProcess.isMain(app))
            com.opsdeck.app.OpsDeckApp().also { second ->
                ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java).apply { isAccessible = true }.invoke(second, app)
                XrayCoreBridge.serverTests = null
                second.onCreate()
            }
            assertEquals("no tests from within the test process", null, XrayCoreBridge.serverTests)
        } finally {
            org.robolectric.shadows.ShadowApplication.setProcessName(app.packageName)
        }
    }
}
