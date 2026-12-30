package com.opsdeck.app.model

import android.content.Context
import androidx.compose.runtime.Immutable
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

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

    private const val DOCKER_PS = "docker ps --format 'table {{.Names}}\\t{{.Status}}\\t{{.Ports}}'"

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
            command = "if command -v docker >/dev/null 2>&1; then sudo -n $DOCKER_PS 2>/dev/null || $DOCKER_PS; else echo 'Docker not installed'; fi",
            description = "Running containers & health status",
            isDestructive = false,
            isBuiltIn = true
        ),
        SshSnippet(
            id = "builtin_disk_usage",
            name = "Disk Usage",
            command = "OUT=\$(df -h -x tmpfs -x devtmpfs 2>/dev/null); [ -n \"\$OUT\" ] || OUT=\$(df -h); printf '%s\\n' \"\$OUT\" | head -n 12",
            description = "Mounted filesystem capacity",
            isDestructive = false,
            isBuiltIn = true
        ),
        SshSnippet(
            id = "builtin_listening_ports",
            name = "Listening Ports",
            command = "{ ss -tulnp 2>/dev/null || netstat -tuln 2>/dev/null || echo 'Neither ss nor netstat is installed'; } | head -n 25",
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
            command = "if command -v tailscale >/dev/null 2>&1; then tailscale status 2>&1 | head -n 20; else echo 'Tailscale not installed'; fi",
            description = "Peer connectivity & DERP relay state",
            isDestructive = false,
            isBuiltIn = true
        ),
        SshSnippet(
            id = "builtin_docker_prune",
            name = "Docker Prune",
            command = "sudo -n docker system prune -f 2>/dev/null || docker system prune -f",
            description = "Remove stopped containers & dangling images",
            isDestructive = true,
            isBuiltIn = true
        )
    )

    /** The command decides whether it asks first, not what an older version or an imported file has stored. */
    fun loadCustom(context: Context): List<SshSnippet> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_SNIPPETS, null)
            .orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            gson.fromJson<List<SshSnippet>>(raw, listType).orEmpty().map { it.copy(isDestructive = looksDestructive(it.command)) }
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

    /** Programs that delete, overwrite or stop something, as a word of their own. */
    private val DESTRUCTIVE_WORDS = Regex(
        "(?:^|[^\\w.-])(?:rm|rmdir|unlink|shred|dd|truncate|mv|mkfs(?:\\.\\w+)?|wipefs|mkswap|fdisk|sfdisk|parted|lvremove|vgremove|pvremove|" +
            "reboot|shutdown|poweroff|halt|kill|killall|pkill|userdel|deluser|groupdel)(?![\\w.-])"
    )

    /** Harmless programs with a part that deletes, overwrites or stops something, and text that is run unseen. */
    private val DESTRUCTIVE_PARTS = Regex(
        "\\binit\\s+[06]\\b|\\bprune\\b|\\s-delete\\b|\\b(?:systemctl|service|rc-service|docker|compose|podman|kubectl)\\b[^;|&]*\\s(?:stop|restart|disable|mask|down|delete|kill|remove)\\b|" +
            "\\b(?:drop|truncate)\\s+(?:table|database|schema)\\b|\\bdelete\\s+from\\b|\\bflush(?:all|db)\\b|\\bzfs\\s+destroy\\b|\\bzpool\\s+destroy\\b|" +
            "\\bgit\\b[^;|&]*\\s(?:reset|clean|checkout|restore)\\b|\\b(?:apt|apt-get|dnf|yum|apk|pacman|snap)\\b[^;|&]*\\s(?:remove|purge|autoremove|del|erase|-r\\w*)(?=\\s|$)|" +
            "\\b(?:ip6?tables|nft)\\b[^;|&]*\\s(?:-f|-x|--flush|flush)(?=\\s|$)|\\bufw\\b[^;|&]*\\s(?:reset|disable|enable|delete)\\b|\\bcrontab\\s+-r\\b|" +
            "\\bsed\\b[^;|&]*\\s(?:-\\w*i|--in-place)|\\btee\\b(?!\\s+(?:-a|--append)\\b)|\\|\\s*(?:sudo\\s+(?:-\\S+\\s+)*)?(?:ba|z|da|a)?sh\\b|\\beval\\b"
    )

    /** `> file` empties the file first. `>>`, `2>&1` and `>/dev/null` do not touch one. */
    private val OVERWRITES_FILE = Regex("(?:^|[^>=-])>\\|?\\s*(?!/dev/(?:null|stdout|stderr|tty)\\b)[^>&\\s=]")

    /** Flags commands that can delete data, stop services or restart, so the UI asks before it runs them. */
    fun looksDestructive(command: String): Boolean {
        val lower = command.lowercase()
        return DESTRUCTIVE_WORDS.containsMatchIn(lower) || DESTRUCTIVE_PARTS.containsMatchIn(lower) || OVERWRITES_FILE.containsMatchIn(lower)
    }

    /** Package updates and log searches take longer than the few seconds a status query gets. */
    internal const val SNIPPET_TIMEOUT_MS = 60_000L

    private const val SERVERS_AT_ONCE = 8

    /** Executes [snippet] on [nodes], a few at a time, over the shared SSH connection pool. */
    suspend fun runOnNodes(
        context: Context,
        nodes: List<FleetNode>,
        snippet: SshSnippet
    ): List<SnippetNodeRunResult> = coroutineScope {
        val gate = Semaphore(SERVERS_AT_ONCE)
        nodes.map { node ->
            async {
                val res = gate.withPermit {
                    SshEngine.executeCommandTyped(
                        node = node,
                        command = snippet.command,
                        timeoutMs = SNIPPET_TIMEOUT_MS,
                        context = context
                    )
                }
                val body = buildString {
                    if (res.stdout.isNotBlank()) append(res.stdout.trim())
                    if (res.stderr.isNotBlank()) {
                        if (isNotEmpty()) append("\n")
                        append(res.stderr.trim())
                    }
                    if (isEmpty() && res is SshResult.Failure) append(res.asText())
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
