package com.opsdeck.app.model

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FleetStoreTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()

    private class Disk(@Volatile var saved: List<FleetNode>) : FleetInventoryStore {
        val writes = CopyOnWriteArrayList<List<FleetNode>>()
        override fun loadNodes(context: Context): List<FleetNode> = saved
        override fun saveCache(context: Context, nodes: List<FleetNode>) {
            writes += nodes
            saved = nodes
        }
    }

    private fun node(name: String, ip: String = "192.0.2.1", probedAt: Long = 0L) =
        FleetNode(hostname = name, publicIp = ip, resources = NodeResources(probedAtMs = probedAt))

    private fun FleetNode.withPing(ms: Int) = copy(networkSpeed = networkSpeed.copy(pingMs = ms))

    @After
    fun tearDown() = AppContainer.resetForTests()

    @Test
    fun `changes at the same time all count`() = runBlocking {
        val disk = Disk((1..50).map { node("n$it") })
        val store = FleetStore(context, disk)
        (1..50).map { i -> async(Dispatchers.IO) { store.updateNode(node("N$i")) { it.withPing(i) } } }.awaitAll()
        assertEquals((1..50).toList(), store.current().map { it.networkSpeed.pingMs })
        store.save()
        assertEquals((1..50).toList(), disk.saved.map { it.networkSpeed.pingMs })
        assertTrue("written ${disk.writes.size} times", disk.writes.size <= 3)
    }

    @Test
    fun `new numbers reach the disk by themselves, and nothing is written without a change`() {
        val disk = Disk(listOf(node("a")))
        val store = FleetStore(context, disk, saveAfterMs = 20L)
        store.update { nodes -> nodes.map { it.copy() } }
        store.save()
        assertTrue(disk.writes.isEmpty())
        store.updateNode(node("a")) { it.withPing(7) }
        val end = System.nanoTime() + 5_000_000_000L
        while (disk.writes.isEmpty() && System.nanoTime() < end) Thread.sleep(5)
        assertEquals(7, disk.saved.single().networkSpeed.pingMs)
    }

    @Test
    fun `a check that ends late does not undo what happened meanwhile`() {
        val moved = node("a", ip = "192.0.2.99", probedAt = 50L).copy(notes = "new note")
        val store = FleetStore(context, Disk(listOf(moved, node("b", probedAt = 90L))))
        val before = store.load()
        assertSame("the old address", before, store.applyChecks(listOf(node("a", probedAt = 100L))))
        assertSame("older numbers", before, store.applyChecks(listOf(node("b", probedAt = 80L))))
        assertSame("a node that was removed", before, store.applyChecks(listOf(node("gone", probedAt = 100L))))
        val after = store.applyChecks(listOf(node("a", ip = "192.0.2.99", probedAt = 100L).copy(status = "offline", notes = "old note"))).first()
        assertEquals("offline" to "new note", after.status to after.notes)
    }

    @Test
    fun `an import does not cost the numbers that are not saved yet`() {
        val disk = Disk(listOf(node("a")))
        val store = FleetStore(context, disk, saveAfterMs = 60_000L)
        store.updateNode(node("a")) { it.withPing(7) }
        store.reload()
        assertEquals(7, store.current().single().networkSpeed.pingMs)
        disk.saved = disk.saved + node("b")
        store.reload()
        assertEquals(listOf("a", "b"), store.current().map { it.hostname })
    }

    @Test
    fun `a new, a renamed and a removed node are on the list at once and after a restart`() {
        val live = { AppContainer.get(context).fleetStore.load().map { it.hostname } }
        fun restarted(): List<String> {
            AppContainer.get(context).fleetStore.save()
            return OwnNodes.readSaved(context).map { it.hostname }
        }
        OwnNodes.put(context, node("fs-a", probedAt = 5L))
        OwnNodes.put(context, node("fs-b"))
        assertTrue(live().containsAll(listOf("fs-a", "fs-b")))
        OwnNodes.rename(context, node("fs-a"), node("fs-c"))
        assertTrue(live().containsAll(listOf("fs-c", "fs-b")) && "fs-a" !in live())
        assertTrue(restarted().containsAll(listOf("fs-c", "fs-b")))
        OwnNodes.remove(context, "FS-B")
        assertTrue("fs-b" !in live() && "fs-b" !in restarted())
        OwnNodes.remove(context, "fs-c")
    }

    @Test
    fun `a hundred nodes all keep their charts`() {
        val db = MetricsHistoryDatabase.get(context)
        val now = 1_760_000_000_000L
        fun sample(at: Long) = MetricSample(at, true, 10, 1f, 1f, 1f, 0L, 0L, 0f)
        db.appendBatchAndPrune((1..100).map { "h$it" to sample(now) } + ("old" to sample(now - 31L * 24 * 3_600_000L)), 120)
        val hosts = db.loadAll(120).keys
        assertEquals(100, hosts.count { it.startsWith("h") })
        assertTrue("older than 30 days", "old" !in hosts)
    }

    @Test
    fun `an upgrade runs each step once and keeps what is there`() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE t (a INTEGER)")
            db.execSQL("INSERT INTO t VALUES (1)")
            val ran = mutableListOf<Int>()
            val steps: Map<Int, (SQLiteDatabase) -> Unit> = mapOf(
                2 to { ran += 2 },
                3 to { ran += 3; it.execSQL("ALTER TABLE t ADD COLUMN b INTEGER NOT NULL DEFAULT 7") },
                4 to { ran += 4 }
            )
            MetricsHistoryDatabase.upgrade(db, 2, 4, steps)
            assertEquals(listOf(3, 4), ran)
            db.rawQuery("SELECT a, b FROM t", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(1 to 7, it.getInt(0) to it.getInt(1))
            }
        }
    }
}
