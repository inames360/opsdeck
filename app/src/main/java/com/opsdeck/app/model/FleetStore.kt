package com.opsdeck.app.model

import android.content.Context
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The one owner of the nodes and their last numbers. Screens follow [nodes], and every change goes through [update], so
 * two changes at the same time both count. New numbers reach the disk a moment later and together; what the user typed
 * is written at once.
 */
class FleetStore(
    private val context: Context,
    private val disk: FleetInventoryStore,
    writer: CoroutineDispatcher = Dispatchers.IO,
    private val saveAfterMs: Long = SAVE_AFTER_MS
) {
    private val scope = CoroutineScope(SupervisorJob() + writer)
    private val lock = Any()
    private val diskLock = ReentrantLock()
    private var hasUnsaved = false
    private var saving: Job? = null

    private val _nodes = MutableStateFlow<List<FleetNode>?>(null)

    /** Null until the saved nodes were read. */
    val nodes: StateFlow<List<FleetNode>?> = _nodes.asStateFlow()

    /** What is known now, without reading the disk. */
    fun current(): List<FleetNode> = _nodes.value.orEmpty()

    /** The nodes; the first call reads them from the disk. */
    fun load(): List<FleetNode> = _nodes.value ?: synchronized(lock) {
        _nodes.value ?: disk.loadNodes(context).also { _nodes.value = it }
    }

    /** [change] gets the list as it is now. It must be quick and may not call this store. */
    fun update(change: (List<FleetNode>) -> List<FleetNode>): List<FleetNode> = synchronized(lock) {
        val before = load()
        val after = change(before)
        if (after == before) return before
        _nodes.value = after
        hasUnsaved = true
        if (saving == null) {
            saving = scope.launch {
                delay(saveAfterMs)
                save()
            }
        }
        after
    }

    /** [node] can be from a while ago; its name may have changed since. */
    fun updateNode(node: FleetNode, change: (FleetNode) -> FleetNode): List<FleetNode> =
        update { nodes -> nodes.map { if (it.isSameNode(node)) change(it) else it } }

    /** What [node] is called now, or null when it was removed. */
    fun currentName(node: FleetNode): String? = load().firstOrNull(node::isSameNode)?.hostname

    /** Adds a finished check to the charts, unless the node was removed while it ran. */
    fun recordCheck(checked: FleetNode) {
        val name = if (checked.id.isEmpty()) checked.hostname else currentName(checked) ?: return
        FleetMetricsHistory.record(context, listOf(checked.copy(hostname = name)))
    }

    /** What checks found. A node that was removed or got a new address meanwhile stays as it is. */
    fun applyChecks(checked: List<FleetNode>): List<FleetNode> =
        update { nodes -> FleetTelemetryMerger.mergeTelemetry(nodes, checked) }

    /** Writes what is not on the disk yet. For work that ends, such as a background check. */
    fun save(): Unit = diskLock.withLock {
        val unsaved = synchronized(lock) {
            saving = null
            if (!hasUnsaved) return
            hasUnsaved = false
            _nodes.value
        } ?: return
        disk.saveCache(context, unsaved)
    }

    /** Reads the disk again: an import wrote there directly. */
    fun reload(): Unit = diskLock.withLock {
        if (_nodes.value == null) return
        save()
        val saved = disk.loadNodes(context)
        synchronized(lock) {
            // Numbers that arrived while it was read
            _nodes.value = if (hasUnsaved) FleetTelemetryMerger.mergeTelemetry(saved, current()) else saved
        }
    }

    private companion object {
        const val SAVE_AFTER_MS = 500L
    }
}
