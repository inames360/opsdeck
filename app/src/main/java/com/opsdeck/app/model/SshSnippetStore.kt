package com.opsdeck.app.model

import android.content.Context
import androidx.compose.runtime.Immutable
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

@Immutable
data class SshSnippet(
    val id: String,
    val name: String,
    val command: String,
    val description: String = "",
    val isDestructive: Boolean = false,
    val isBuiltIn: Boolean = false
)

data class SnippetNodeRunResult(
    val hostname: String,
    val exitCode: Int,
    val output: String
) {
    val isSuccess: Boolean get() = exitCode == 0
}

/**
 * Reusable single-node and multi-node SSH snippet library (inspired by flutter_server_box's
 * snippet runner, adapted for OpsDeck's pooled JSch transport).
 */
object SshSnippetStore {
    internal const val PREFS_NAME = "opsdeck_snippets"
    internal const val KEY_CUSTOM_SNIPPETS = "custom_snippets_json"
    private val gson = JsonCodecs.default
    private val listType = object : TypeToken<List<SshSnippet>>() {}.type

    val BUILTIN_SNIPPETS: List<SshSnippet> = listOf(
        SshSnippet(
            id = "builtin_uptime_load",
            name = "Uptime & Load",
            command = "uptime && free -h | head -n 2",
            description = "Quick uptime, load average & RAM snapshot",
            isDestructive = false,
            isBuiltIn = true
        ),
        SshSnippet(
            id = "builtin_docker_ps",
            name = "Docker Status",
            command = "docker ps --format 'table {{.Names}}\\t{{.Status}}\\t{{.Ports}}' 2>/dev/null || echo 'Docker not installed'",
            description = "Running containers & health status",
            isDestructive = false,
            isBuiltIn = true
        ),
        SshSnippet(
            id = "builtin_disk_usage",
            name = "Disk Usage",
            command = "df -h -x tmpfs -x devtmpfs | head -n 12",
            description = "Mounted filesystem capacity",
            isDestructive = false,
            isBuiltIn = true
        ),
        SshSnippet(
            id = "builtin_listening_ports",
            name = "Listening Ports",
            command = "ss -tulnp 2>/dev/null | head -n 25 || netstat -tuln 2>/dev/null | head -n 25",
            description = "Open TCP/UDP sockets",
            isDestructive = false,
            isBuiltIn = true
        ),
        SshSnippet(
            id = "builtin_journal_errors",
            name = "Recent Errors",
            command = "journalctl -p err -n 15 --no-pager 2>/dev/null || dmesg | tail -n 15",
            description = "Last 15 system error lines",
            isDestructive = false,
            isBuiltIn = true
        ),
        SshSnippet(
            id = "builtin_tailscale_status",
            name = "Tailscale Status",
            command = "tailscale status 2>/dev/null | head -n 20 || echo 'Tailscale not installed'",
            description = "Peer connectivity & DERP relay state",
            isDestructive = false,
            isBuiltIn = true
        ),
        SshSnippet(
            id = "builtin_docker_prune",
            name = "Docker Prune",
            command = "docker system prune -f",
            description = "Remove stopped containers & dangling images",
            isDestructive = true,
            isBuiltIn = true
        )
    )

    fun loadCustom(context: Context): List<SshSnippet> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_SNIPPETS, null)
            .orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            gson.fromJson<List<SshSnippet>>(raw, listType).orEmpty()
        }.getOrDefault(emptyList())
    }

    fun loadAll(context: Context): List<SshSnippet> = BUILTIN_SNIPPETS + loadCustom(context)

    fun saveCustom(context: Context, snippets: List<SshSnippet>) {
        val clean = snippets.filter { !it.isBuiltIn && it.name.isNotBlank() && it.command.isNotBlank() }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CUSTOM_SNIPPETS, gson.toJson(clean))
            .apply()
    }

    fun addCustom(context: Context, name: String, command: String, description: String = ""): SshSnippet {
        val existing = loadCustom(context)
        val baseId = "custom_${System.currentTimeMillis()}"
        val existingIds = existing.map { it.id }.toSet()
        val uniqueId = generateSequence(1) { it + 1 }.map { n -> if (n == 1) baseId else "${baseId}_$n" }.first { it !in existingIds }
        val snippet = SshSnippet(
            id = uniqueId,
            name = name.trim(),
            command = command.trim(),
            description = description.trim(),
            isDestructive = looksDestructive(command),
            isBuiltIn = false
        )
        saveCustom(context, existing + snippet)
        return snippet
    }

    fun deleteCustom(context: Context, id: String) {
        saveCustom(context, loadCustom(context).filterNot { it.id == id })
    }

    /** Flags commands containing destructive primitives so UI asks for confirmation before running. */
    fun looksDestructive(command: String): Boolean {
        val lower = command.lowercase()
        return listOf("rm -", "reboot", "shutdown", "poweroff", "mkfs", "dd if=", "prune", "kill -9", "systemctl stop")
            .any { it in lower }
    }

    /** Package updates and log searches take longer than the few seconds a status query gets. */
    internal const val SNIPPET_TIMEOUT_MS = 60_000L

    /** Executes [snippet] concurrently across [nodes] over the shared SSH connection pool. */
    suspend fun runOnNodes(
        context: Context,
        nodes: List<FleetNode>,
        snippet: SshSnippet
    ): List<SnippetNodeRunResult> = coroutineScope {
        nodes.map { node ->
            async {
                val res = SshEngine.executeCommandTyped(
                    node = node,
                    command = snippet.command,
                    timeoutMs = SNIPPET_TIMEOUT_MS,
                    context = context
                )
                val body = buildString {
                    if (res.stdout.isNotBlank()) append(res.stdout.trim())
                    if (res.stderr.isNotBlank()) {
                        if (isNotEmpty()) append("\n")
                        append(res.stderr.trim())
                    }
                    if (isEmpty() && !res.error.isNullOrBlank()) append(res.error)
                }.ifBlank { if (res.isSuccess) "(ok, no output)" else "Exit ${res.exitCode}" }
                SnippetNodeRunResult(
                    hostname = node.hostname,
                    exitCode = res.exitCode,
                    output = body
                )
            }
        }.awaitAll()
    }
}
