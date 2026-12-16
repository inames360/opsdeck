package com.opsdeck.app.domain

/**
 * Pure-JVM domain parser & shell-safe command builder for interactive Docker Compose stack
 * discovery and lifecycle control (`ls`, `pull`, `up -d`, `restart`, `logs`).
 * Zero Android framework dependencies.
 */
data class ComposeStackInfo(
    val name: String,
    val status: String,
    val configFiles: String
)

object DockerComposeCommandBuilder {

    // `docker compose ls --format` only accepts "table" or "json" (no Go templates); -a includes stopped stacks
    const val LIST_STACKS_COMMAND =
        "sudo -n docker compose ls -a --format json 2>/dev/null || docker compose ls -a --format json 2>/dev/null"

    fun parseStacks(rawOutput: String): List<ComposeStackInfo> {
        if (rawOutput.isBlank()) return emptyList()
        parseJsonStacks(rawOutput)?.let { return it }
        return rawOutput.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("ERROR:", ignoreCase = true) && it.contains("|") }
            .mapNotNull { line ->
                val parts = line.split("|")
                val name = parts.getOrNull(0)?.trim().orEmpty()
                if (name.isEmpty()) return@mapNotNull null
                ComposeStackInfo(
                    name = name,
                    status = parts.getOrNull(1)?.trim().orEmpty().ifEmpty { "unknown" },
                    configFiles = parts.getOrNull(2)?.trim().orEmpty()
                )
            }
            .distinctBy { it.name }
            .toList()
    }

    /** `docker compose ls --format json`: `[{"Name":"web","Status":"running(2)","ConfigFiles":"/srv/web/compose.yml"}]`. */
    private fun parseJsonStacks(rawOutput: String): List<ComposeStackInfo>? {
        val start = rawOutput.indexOf('[')
        val end = rawOutput.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        val array = runCatching { com.google.gson.JsonParser.parseString(rawOutput.substring(start, end + 1)).asJsonArray }.getOrNull()
            ?: return null
        return array.mapNotNull { el ->
            val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            fun str(k: String) = o.get(k)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
            val name = str("Name").ifEmpty { return@mapNotNull null }
            ComposeStackInfo(name = name, status = str("Status").ifEmpty { "unknown" }, configFiles = str("ConfigFiles"))
        }.distinctBy { it.name }
    }

    fun shellQuote(raw: String): String = "'" + raw.replace("'", "'\\''") + "'"

    /** Formats every comma-separated Compose file path as its own shell-quoted `-f` argument. */
    fun buildFileFlags(configFiles: String): String =
        configFiles.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("") { "-f ${shellQuote(it)} " }

    fun buildPullAndUpCommand(stack: ComposeStackInfo): String {
        val projectFlag = "-p ${shellQuote(stack.name)}"
        val fileFlag = buildFileFlags(stack.configFiles)
        return "sudo -n docker compose $fileFlag$projectFlag pull && sudo -n docker compose $fileFlag$projectFlag up -d 2>&1 || " +
            "(docker compose $fileFlag$projectFlag pull && docker compose $fileFlag$projectFlag up -d 2>&1)"
    }

    fun buildRestartCommand(stack: ComposeStackInfo): String {
        val projectFlag = "-p ${shellQuote(stack.name)}"
        val fileFlag = buildFileFlags(stack.configFiles)
        return "sudo -n docker compose $fileFlag$projectFlag restart 2>&1 || docker compose $fileFlag$projectFlag restart 2>&1"
    }

    fun buildLogsCommand(stack: ComposeStackInfo, tailLines: Int = 100): String {
        val safeTail = tailLines.coerceIn(20, 500)
        val projectFlag = "-p ${shellQuote(stack.name)}"
        val fileFlag = buildFileFlags(stack.configFiles)
        return "sudo -n docker compose $fileFlag$projectFlag logs -f --tail $safeTail 2>&1 || " +
            "docker compose $fileFlag$projectFlag logs -f --tail $safeTail 2>&1"
    }
}
