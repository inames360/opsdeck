package com.opsdeck.app.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.1.0-rc.3: blocks are counted all the time, and a server test does not end that. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BlockedSiteLogTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val store get() = ctx.getSharedPreferences("opsdeck_blocked_today", Context.MODE_PRIVATE)
    private val noon = 20_000L * 86_400_000L + 43_200_000L - java.util.TimeZone.getDefault().getOffset(20_000L * 86_400_000L)

    @Before
    fun setUp() {
        store.edit().clear().commit()
        BlockedSiteLog.resetForTests()
    }

    @After
    fun tearDown() {
        BlockedSiteLog.resetForTests()
        CoreLogKeeper.onTunnelStopped()
        CoreLogKeeper.resetForTests()
    }

    @Test
    fun `one request for both address types is one block`() {
        BlockedSiteLog.add("a.example.net", noon)
        BlockedSiteLog.add("a.example.net", noon + 20)
        BlockedSiteLog.add("b.example.net", noon + 30)
        BlockedSiteLog.add("a.example.net", noon + 5_000)
        val state = BlockedSiteLog.state.value
        assertEquals(3, state.count)
        assertEquals(listOf(BlockedSite("a.example.net", noon + 5_000, 2), BlockedSite("b.example.net", noon + 30, 1)), state.sites)
    }

    @Test
    fun `the list stays short, the count does not`() {
        repeat(80) { BlockedSiteLog.add("h$it.example.net", noon + it) }
        assertEquals(50, BlockedSiteLog.state.value.sites.size)
        assertEquals(80, BlockedSiteLog.state.value.count)
    }

    @Test
    fun `a new day starts at zero`() {
        BlockedSiteLog.add("a.example.net", noon)
        val state = BlockedSiteLog.state.value
        assertEquals(1, state.countOn(BlockedSiteLog.localDay(noon)))
        assertEquals(0, state.countOn(BlockedSiteLog.localDay(noon + 86_400_000L)))
        BlockedSiteLog.add("b.example.net", noon + 86_400_000L)
        assertEquals(1, BlockedSiteLog.state.value.count)
    }

    @Test
    fun `only the number is saved and it survives a restart`() {
        BlockedSiteLog.load(ctx)
        repeat(3) { BlockedSiteLog.add("secret$it.example.net", noon + it) }
        BlockedSiteLog.save()
        assertEquals(setOf("day", "count"), store.all.keys)
        assertTrue(store.all.values.none { it.toString().contains("example") })
        BlockedSiteLog.resetForTests()
        BlockedSiteLog.load(ctx)
        assertEquals(3, BlockedSiteLog.state.value.count)
    }

    @Test
    fun `lines of the core are read until the end`() {
        BlockedSiteLog.read(
            """
            2026/12/27 10:00:00 [Info] app/dns: returning 1 IP(s) for domain x.ads.example.net -> [0.0.0.0]
            2026/12/27 10:00:00 [Info] app/dispatcher: taking detour [direct] for [tcp:www.example.com:443]
            2026/12/27 10:00:01 [Info] app/dispatcher: taking detour [block] for [tcp:t.example.org:443]
            """.trimIndent().byteInputStream()
        )
        assertEquals(listOf("t.example.org", "x.ads.example.net"), BlockedSiteLog.state.value.sites.map { it.domain })
    }

    @Test
    fun `the log output comes back after the last of several server tests`() {
        val events = mutableListOf<String>()
        CoreLogKeeper.starter = { path -> events += "start $path"; { events += "stop" } }

        CoreLogKeeper.duringTest { }
        assertTrue("no tunnel, nothing to bring back", events.isEmpty())

        CoreLogKeeper.onTunnelStarting()
        CoreLogKeeper.onTunnelStarted("/pipe")
        assertTrue("the tunnel's own core has the output", events.isEmpty())

        CoreLogKeeper.duringTest { CoreLogKeeper.duringTest { } ; assertTrue(events.isEmpty()) }
        assertEquals(listOf("start /pipe"), events)
        runCatching { CoreLogKeeper.duringTest { error("unreachable") } }
        assertEquals("the new one starts before the old one stops", listOf("start /pipe", "start /pipe", "stop"), events)

        CoreLogKeeper.onTunnelStopped()?.invoke()
        assertEquals("stop", events.last())
        assertNull(CoreLogKeeper.onTunnelStopped())
    }

    @Test
    fun `a server test that runs while the tunnel starts is noticed`() {
        val events = mutableListOf<String>()
        CoreLogKeeper.starter = { path -> events += path; { } }
        CoreLogKeeper.duringTest {
            CoreLogKeeper.onTunnelStarting()
            CoreLogKeeper.onTunnelStarted("/pipe")
        }
        assertEquals(listOf("/pipe"), events)
    }

    @Test
    fun `without ad blocking nothing is logged`() {
        assertNull(BlockedSiteLog.sessionLogPath(ctx, blocksAds = false))
        assertNull(BlockedSiteLog.sessionPath)
    }
}
