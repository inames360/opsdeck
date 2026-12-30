package com.opsdeck.app.ui

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.config.SectionMappers
import com.opsdeck.app.config.SnippetItem
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.DefaultSftpGateway
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.PartialDownload
import com.opsdeck.app.model.RemoteFiles
import com.opsdeck.app.model.SftpDirectoryEntry
import com.opsdeck.app.model.SftpGateway
import com.opsdeck.app.model.SftpResult
import com.opsdeck.app.model.SshCommandCatalog
import com.opsdeck.app.model.SshPool
import com.opsdeck.app.model.SshSnippet
import com.opsdeck.app.model.SshSnippetStore
import com.opsdeck.app.model.TransferGateway
import com.opsdeck.app.model.TransferProgress
import com.opsdeck.app.model.UploadSource
import com.opsdeck.app.ui.components.FleetSnippetsCard
import com.opsdeck.app.ui.components.SftpExplorerViewModel
import com.opsdeck.app.ui.components.SftpFileItem
import com.opsdeck.app.ui.components.finishedDownload
import com.opsdeck.app.ui.components.removeOldDownloads
import com.opsdeck.app.ui.components.snippetTargets
import com.opsdeck.app.ui.screens.MaintenanceViewModel
import com.opsdeck.app.ui.theme.OpsDeckTheme
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Commands on servers with and without sudo, Docker or systemd, own commands, and the file list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2400dp")
class CommandsAndFilesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val node = FleetNode(hostname = "a", publicIp = "192.0.2.1", tailscaleIp = "", region = "", provider = "", status = "online")

    @Before
    @After
    fun clean() {
        AppContainer.resetForTests()
        app.getSharedPreferences(SshSnippetStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private enum class Login { ROOT_WITHOUT_SUDO, SUDO, NEITHER }

    /** Runs [command] in a shell that finds only a few tools and the [programs] given here, never those of this computer. */
    private fun run(command: String, login: Login, vararg programs: Pair<String, String>): Pair<Int, String> {
        val bin = folder.newFolder()
        listOf("sh", "head", "awk", "sort", "cat", "true").forEach { tool ->
            val real = listOf("/usr/bin/$tool", "/bin/$tool").first { File(it).exists() }
            Files.createSymbolicLink(File(bin, tool).toPath(), File(real).toPath())
        }
        val user = if (login == Login.ROOT_WITHOUT_SUDO) 0 else 1000
        val sudo = if (login == Login.SUDO) "shift; ROOT=1 exec \"\$@\"" else "echo 'sudo: a password is required' >&2; exit 1"
        val all = programs.toList() + ("id" to "[ \"\$ROOT\" = 1 ] && echo 0 || echo $user") +
            if (login == Login.ROOT_WITHOUT_SUDO) emptyList() else listOf("sudo" to sudo)
        all.forEach { (name, body) -> File(bin, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) } }
        val process = ProcessBuilder("/bin/sh", "-c", command).redirectErrorStream(true)
            .apply { environment()["PATH"] = bin.path }.start()
        val text = process.inputStream.bufferedReader().readText().trim()
        return process.waitFor() to text
    }

    private val needsRoot = "[ \"\$(id -u)\" = 0 ] || { echo 'permission denied' >&2; exit 1; }; "

    private fun docker(vararg containers: String) = "docker" to needsRoot +
        "case \"\$1 \$2\" in 'ps -q') ;; 'ps -a') printf '%s\\n' ${containers.joinToString(" ") { "'$it'" }};; 'inspect -f') echo running;; *) echo \"\$*\";; esac"

    private fun systemctl(activeUnit: String) = "systemctl" to
        "case \"\$1 \$2\" in 'is-active $activeUnit') echo active;; is-active*) echo inactive; exit 3;; restart*) ${needsRoot}echo \"restarted \$2\";; esac"

    @Test
    fun aContainerIsFoundByAPartOfItsName() {
        val compose = docker("litellm-db-1|postgres:16|Up 2 days", "litellm-litellm-1|ghcr.io/berriai/litellm:main|Exited (1) 1 hour ago")
        for (login in listOf(Login.ROOT_WITHOUT_SUDO, Login.SUDO)) {
            assertEquals(0 to "restart litellm-litellm-1", run(SshCommandCatalog.RESTART_LITELLM, login, compose, systemctl("none")))
            assertEquals(0 to "logs --tail 50 litellm-litellm-1", run(SshCommandCatalog.LITELLM_LOGS, login, compose, systemctl("none")))
        }
        val two = docker("xray|teddysun/xray|Exited (0) 3 months ago", "xray-new|teddysun/xray|Up 1 hour", "xray-exporter|x/xray-exporter|Up 1 hour")
        assertEquals("the running one", 0 to "restart xray-new", run(SshCommandCatalog.RESTART_XRAY, Login.SUDO, two, systemctl("none")))
        val old = docker("xray|teddysun/xray|Exited (0) 3 months ago")
        assertEquals("a stopped one", 0 to "restart xray", run(SshCommandCatalog.RESTART_XRAY, Login.SUDO, old, systemctl("none")))
        assertEquals("the system service took over", 0 to "restarted xray\nactive", run(SshCommandCatalog.RESTART_XRAY, Login.SUDO, old, systemctl("xray")))
    }

    @Test
    fun theStateOfAnAiServiceIsUnknownWhenDockerCannotBeAsked() {
        val running = docker("ai-ollama-1|ollama/ollama|Up 1 hour")
        fun states(login: Login) = run(SshCommandCatalog.AI_STATUS, login, running, systemctl("litellm")).second
        val asked = states(Login.SUDO)
        assertTrue(asked, "RUNNING" in MaintenanceViewModel.aiStateText(asked, "LiteLLM") && "RUNNING" in MaintenanceViewModel.aiStateText(asked, "Ollama"))
        val refused = states(Login.NEITHER)
        assertTrue(refused, "RUNNING" in MaintenanceViewModel.aiStateText(refused, "LiteLLM") && "UNKNOWN" in MaintenanceViewModel.aiStateText(refused, "Ollama"))
        val none = run(SshCommandCatalog.AI_STATUS, Login.SUDO, docker(), systemctl("none")).second
        assertTrue(none, "STOPPED" in MaintenanceViewModel.aiStateText(none, "Ollama"))
    }

    @Test
    fun rootDoesNotNeedSudo() {
        val tools = arrayOf(
            "ufw" to needsRoot + "echo \"ufw \$*\"",
            "certbot" to needsRoot + "echo \"certbot \$1\"",
            "journalctl" to needsRoot + "echo \"journal \$2\"",
            systemctl("xray")
        )
        for (login in listOf(Login.ROOT_WITHOUT_SUDO, Login.SUDO)) {
            assertEquals(0 to "ufw status verbose", run(SshCommandCatalog.UFW_STATUS, login, *tools))
            assertEquals(0 to "ufw reload", run(SshCommandCatalog.RELOAD_UFW, login, *tools))
            assertEquals(0 to "certbot renew", run(SshCommandCatalog.RENEW_CERTS, login, *tools))
            assertEquals(0 to "certbot certificates", run(SshCommandCatalog.CERT_STATUS, login, *tools))
            assertEquals(0 to "journal xray", run(SshCommandCatalog.XRAY_LOGS, login, *tools))
            assertEquals(0 to "restarted xray\nactive", run(SshCommandCatalog.RESTART_XRAY, login, *tools))
        }
        assertTrue("a refused firewall status is a failure", run(SshCommandCatalog.UFW_STATUS, Login.NEITHER, *tools).first != 0)
        val failed = run(SshCommandCatalog.RENEW_CERTS, Login.ROOT_WITHOUT_SUDO, "certbot" to "exit 1")
        assertTrue(failed.first != 0 && "passwordless sudo" !in failed.second)
    }

    @Test
    fun aMissingToolIsSaidOrReplaced() {
        fun builtin(id: String) = SshSnippetStore.BUILTIN_SNIPPETS.first { it.id == id }.command
        val root = Login.ROOT_WITHOUT_SUDO
        val noSystemd = run(SshCommandCatalog.processesOrFailedUnits(true), root, "ps" to "exit 1", "top" to "echo busy").second
        assertTrue(noSystemd, "does not use systemd" in noSystemd && "busy" in noSystemd)
        assertEquals("ports", run(builtin("builtin_listening_ports"), root, "netstat" to "echo ports").second)
        assertEquals("Tailscale not installed", run(builtin("builtin_tailscale_status"), root).second)
        assertEquals("disks", run(builtin("builtin_disk_usage"), root, "df" to "[ \$# = 1 ] && echo disks || { echo usage >&2; exit 1; }").second)
        assertEquals("Docker not installed", run(builtin("builtin_docker_ps"), Login.NEITHER).second)
        val refused = run(builtin("builtin_docker_ps"), Login.NEITHER, docker())
        assertTrue(refused.first != 0 && "permission denied" in refused.second)
        assertEquals(0 to "system prune -f", run(builtin("builtin_docker_prune"), Login.SUDO, docker()))
    }

    @Test
    fun aCutOffDiskScanKeepsWhatItHas() {
        val (code, text) = run(SshCommandCatalog.DISK_USAGE, Login.ROOT_WITHOUT_SUDO, "df" to "echo free", "timeout" to "echo '5G /var'; exit 124")
        assertEquals(0, code)
        assertTrue(text, "free" in text && "5G /var" in text && "not complete" in text)
    }

    @Test
    fun theCommandDecidesWhetherItAsks() {
        listOf("rm notes", "sudo rm -rf /x", "docker rm web", "docker compose down -v", "dd if=/dev/zero of=/dev/sda", "echo x > /etc/passwd",
            "curl -s example.com/x | sudo bash", "find / -name x -delete", "apt-get -y purge nginx", "systemctl restart xray", "kill 12", "sed -i s/a/b/ f",
            "/sbin/reboot", "mkfs.ext4 /dev/sdb").forEach { assertTrue(it, SshSnippetStore.looksDestructive(it)) }
        listOf("uptime && df -h", "docker ps 2>/dev/null", "ls >/dev/null 2>&1", "echo x >> log", "docker run --rm alpine date", "systemctl status xray",
            "cat /etc/alarm.conf", "journalctl -u xray --no-pager").forEach { assertFalse(it, SshSnippetStore.looksDestructive(it)) }
        assertTrue(SectionMappers.itemToSnippet(SnippetItem(id = "x", name = "x", command = "rm -rf /x", isDestructive = false)).isDestructive)
        SshSnippetStore.saveCustom(app, listOf(SshSnippet(id = "old", name = "old", command = "rm -rf /x", isDestructive = false)))
        assertTrue("one imported by an older version", SshSnippetStore.loadCustom(app).single().isDestructive)
    }

    @Test
    fun withNoNodeOnlineNothingRuns() {
        val off = node.copy(status = "offline")
        assertEquals(emptyList<FleetNode>(), snippetTargets(true, off, listOf(off)))
        assertEquals(listOf(off), snippetTargets(false, off, listOf(off)))
        assertEquals(listOf(node), snippetTargets(true, off, listOf(off, node)))
    }

    @Test
    fun ownCommandsAskBeforeTheyRunAndCanBeDeleted() {
        val ran = mutableListOf<String>()
        // Typing it is tested on the emulator: Robolectric never gets idle with a text field in a dialog
        SshSnippetStore.addCustom(app, "My task", "rm notes")
        composeRule.setContent {
            OpsDeckTheme { FleetSnippetsCard(selectedNode = node, allNodes = listOf(node), isBusy = false, onRunSnippet = { _, s -> ran += s.command }) }
        }
        composeRule.onNodeWithText("My task").performClick()
        assertEquals("asks first", emptyList<String>(), ran)
        composeRule.onNodeWithText("Run").performClick()
        assertEquals(listOf("rm notes"), ran)
        composeRule.onNodeWithContentDescription("Delete the command My task").performClick()
        assertEquals(1, SshSnippetStore.loadCustom(app).size)
        composeRule.onNodeWithText("Delete").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithText("My task").fetchSemanticsNodes().size)
        assertEquals(emptyList<SshSnippet>(), SshSnippetStore.loadCustom(app))
    }

    @Test
    fun creatingAndDeletingTellTheTruth() {
        val dir = folder.newFolder("dir")
        File(dir, "file").writeText("x")
        val tools = listOf("mkdir", "rm").map { tool -> tool to "exec ${listOf("/bin/$tool", "/usr/bin/$tool").first { File(it).exists() }} \"\$@\"" }.toTypedArray()
        fun shell(command: String) = run(command, Login.NEITHER, *tools)
        val again = shell(RemoteFiles.createFolderCommand(dir.path))
        assertTrue(again.second, again.first != 0 && "already exists" in again.second)
        assertEquals(0, shell(RemoteFiles.createFolderCommand("${dir.path}/it's new")).first)
        assertTrue(File(dir, "it's new").isDirectory)
        val missing = shell(RemoteFiles.deleteCommand("${dir.path}/\uFFFD.txt", isDirectory = false))
        assertTrue(missing.second, missing.first != 0 && "Nothing was deleted" in missing.second)
        assertEquals(0, shell(RemoteFiles.deleteCommand(dir.path, isDirectory = true)).first)
        assertFalse(dir.exists())
    }

    @Test
    fun onlyTheNewestDownloadStaysInTheCache() {
        val dir = folder.newFolder("sftp")
        fun file(name: String, time: Long) = File(dir, name).apply { writeText("x"); setLastModified(time) }
        val now = 1_800_000_000_000L
        file("old", now - 9_000_000L)
        file("newest", now - 8_000_000L)
        file("left.part", now - 7_200_000L)
        file("running.part", now - 1_000L)
        removeOldDownloads(dir, now)
        assertEquals(setOf("newest", "running.part"), dir.list().orEmpty().toSet())
        file("listed", now - 9_000_000L)
        val waiting = file("waiting.part", now - 7_200_000L)
        removeOldDownloads(dir, now, inUse = setOf(File(dir, "listed"), waiting))
        assertEquals(setOf("newest", "running.part", "listed", "waiting.part"), dir.list().orEmpty().toSet())
    }

    @Test
    fun theFileListIsReadAgainAfterReopeningAndAfterAFailedDelete() {
        var reads = 0
        val gateway = object : SftpGateway by DefaultSftpGateway(SshPool()) {
            override suspend fun listFiles(node: FleetNode, remotePath: String, context: Context): List<SftpDirectoryEntry> {
                reads++
                return listOf(SftpDirectoryEntry("big", true, 0))
            }
            override suspend fun deletePath(node: FleetNode, remotePath: String, isDirectory: Boolean, context: Context): SftpResult = SftpResult.Failure("no")
        }
        val transfers = object : TransferGateway {
            override suspend fun upload(node: FleetNode, remotePath: String, source: UploadSource, uploadId: String, onProgress: TransferProgress) = 3L
            override suspend fun download(node: FleetNode, remotePath: String, target: PartialDownload, onProgress: TransferProgress): Long {
                target.file.parentFile?.mkdirs()
                target.file.writeText("abc")
                return 3L
            }
        }
        val container = AppContainer(app, sftpGateway = gateway, transferGateway = transfers)
        val model = SftpExplorerViewModel(app, container)
        fun settle() = repeat(40) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
        fun open() { model.bindHost(node, {}, {}); settle() }
        open()
        open()
        assertEquals("turning the phone keeps the list", 1, reads)
        model.leave()
        open()
        assertEquals(2, reads)
        val messages = mutableListOf<String>()
        model.deleteItem(node, SftpFileItem("big", "/big", "DIR", true), {}, { messages += it }, {}, {})
        settle()
        assertEquals(3, reads)
        assertEquals(listOf("no"), messages)
        assertFalse(model.uiState.value.isLoading)
        assertNull(model.uiState.value.deletingName)
        model.downloadFile(node, SftpFileItem("f", "/f", "3 B", false, 3))
        settle()
        val download = model.transfers.value.single()
        assertEquals("f" to 3L, download.finishedDownload(emptySet())?.let { it.name to it.bytes })
        assertEquals("abc", download.file?.readText())
        // Another folder can have a file of the same name, and both are still in the list
        model.downloadFile(node, SftpFileItem("f", "/other/f", "3 B", false, 3))
        settle()
        assertEquals(2, model.transfers.value.mapNotNull { it.file }.filter { it.exists() }.toSet().size)

        // The open folder is read again after an upload into it, and only once
        fun refresh() { model.refreshAfterUploads(node, {}, {}); settle() }
        refresh()
        assertEquals(3, reads)
        val source = UploadSource("up", 3L) { "abc".byteInputStream() }
        container.transfers.upload(node, "/elsewhere/up", source)
        settle()
        refresh()
        assertEquals(3, reads)
        container.transfers.upload(node, "/up", source)
        settle()
        refresh()
        refresh()
        assertEquals(4, reads)
    }
}
